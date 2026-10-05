package io.yosemitekids.app.data

import okhttp3.Dns
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Response
import okhttp3.dnsoverhttps.DnsOverHttps
import java.io.IOException
import java.net.InetAddress
import java.util.concurrent.Callable
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * One shared OkHttpClient for the whole app (extractor, whitelist, thumbnails).
 *
 * DNS strategy — built for devices behind flaky or filtering resolvers:
 *  - successful lookups are cached for 10 minutes (a stall can never repeat per-host)
 *  - the system resolver gets at most 2 seconds before we race to DNS-over-HTTPS
 *  - after one system failure, DoH is preferred for the next 5 minutes
 */
object Http {

    /**
     * The hub's outbound allow-list. Null on a phone or TV, where the client
     * fetches whatever the kid's screen needs; the hub arms it at startup
     * with [HUB_HOSTS], and from then on this client reaches YouTube and
     * nothing else, at every hop of a call. A 3xx from an allowed host is a
     * second request to wherever that host says, and OkHttp follows it below
     * the interceptors a call passes through once, so checking the request
     * as asked was checking only the first hop.
     *
     *  - the request as asked: before DNS ([HostAllowList], first in line);
     *  - a redirect to a name: before DNS ([ResilientDns]);
     *  - a redirect to an address, which needs no lookup: after the
     *    connection opens (and, for https, its handshake), before any byte of
     *    the request ([HostAllowList] again, on the network side).
     *
     * A refusal is a [Refused] and is never retried. Guard 7 in scripts/check.*
     * checks the hub arms it, that the list names only YouTube's hosts, and
     * that the redirect hops are checked too.
     */
    @Volatile private var allowedHosts: Set<String>? = null

    /**
     * A host the armed list does not name. An [java.net.UnknownHostException]
     * because that is what a resolver may throw, and to this hub such a host
     * is unknown on purpose. Callers that care tell it apart by type:
     * [OkHttpDownloader] reads a redirect refused here as a bot wall, and the
     * retry below never asks again, because the answer cannot change and the
     * request it would repeat is the allowed first hop, a request to YouTube.
     */
    class Refused(val host: String) :
        java.net.UnknownHostException("refused: $host is not on this hub's allow-list")

    /** YouTube and the CDNs its pages and thumbnails come from. Bare domains; subdomains match. */
    // youtubei.googleapis.com is the PLAYER endpoint. The crawl reaches
    // InnerTube through www.youtube.com/youtubei/v1/ and never needed it;
    // resolving a stream for the web player is the first thing that does.
    // Named in full rather than as googleapis.com, because matching is
    // `host == it || host.endsWith(".$it")` and the bare domain would admit
    // every Google API there is.
    //
    // The reason sits ABOVE the declaration on purpose: guard 7 scrapes the
    // three lines after it, so a comment between the hosts would push one
    // out of the window and the guard would go blind rather than fail.
    val HUB_HOSTS: Set<String> = setOf(
        "youtube.com", "youtu.be", "googlevideo.com", "ytimg.com", "ggpht.com",
        "googleusercontent.com", "youtubei.googleapis.com"
    )

    fun restrictTo(hosts: Set<String>?) { allowedHosts = hosts }

    /** [host] itself, or any subdomain of it — never a lookalike such as youtube.com.evil.example. */
    fun hostAllowed(host: String, allowed: Set<String>): Boolean =
        allowed.any { host == it || host.endsWith(".$it") }

    /** Throws [Refused] when the list is armed and does not name [host]; a phone or TV passes everything. */
    private fun enforce(host: String) {
        val allowed = allowedHosts ?: return
        if (!hostAllowed(host, allowed)) throw Refused(host)
    }

    /**
     * Registered twice on [client]. As an application interceptor it sees a
     * call once, as asked, before DNS. As a network interceptor it sees every
     * request the call sends, each redirect included, which is the only place
     * a redirect to a bare address can be stopped, since no lookup precedes it.
     */
    private object HostAllowList : Interceptor {
        override fun intercept(chain: Interceptor.Chain): Response {
            enforce(chain.request().url.host)
            return chain.proceed(chain.request())
        }
    }

    private val bootstrap = OkHttpClient()

    private val doh = DnsOverHttps.Builder()
        .client(bootstrap)
        .url("https://1.1.1.1/dns-query".toHttpUrl())
        .bootstrapDnsHosts(
            InetAddress.getByName("1.1.1.1"),
            InetAddress.getByName("1.0.0.1")
        )
        // IPv4 answers only: devices on broken-IPv6 networks get IPv6-only DNS
        // responses and then ENETUNREACH on every connect.
        .includeIPv6(false)
        .build()

    private object ResilientDns : Dns {
        private const val CACHE_TTL_MS = 10 * 60 * 1000L
        private const val SYSTEM_DNS_BUDGET_S = 2L
        private const val DOH_PREFERRED_MS = 5 * 60 * 1000L

        /**
         * googlevideo stream hosts are effectively unique per video
         * (rr3---sn-….googlevideo.com), so without a cap a TV that stays up for
         * weeks accumulates hostnames forever. Entries expire on read but were
         * never removed.
         */
        private const val MAX_CACHE_ENTRIES = 256

        private val cache = ConcurrentHashMap<String, Pair<Long, List<InetAddress>>>()
        private val executor = Executors.newCachedThreadPool { r ->
            Thread(r, "YosemiteKids-dns").apply { isDaemon = true }
        }

        @Volatile
        private var dohPreferredUntil = 0L

        override fun lookup(hostname: String): List<InetAddress> {
            // An armed client is the hub: it has a resolver of its own, and
            // DNS-over-HTTPS would make 1.1.1.1 a silent third outbound host.
            // A name reaches here unchecked only as a redirect's target (the
            // request as asked was checked first), so it is refused before
            // the lookup tells anyone the hub was asked to go there.
            if (allowedHosts != null) {
                enforce(hostname)
                return Dns.SYSTEM.lookup(hostname)
            }
            val now = System.currentTimeMillis()
            cache[hostname]?.let { (ts, addrs) -> if (now - ts < CACHE_TTL_MS) return addrs }

            val addrs = if (now < dohPreferredUntil) {
                runCatching { doh.lookup(hostname) }
                    .getOrElse { Dns.SYSTEM.lookup(hostname) }
            } else {
                systemWithBudget(hostname)
            }
            // IPv4 first: routers with broken IPv6 silently blackhole connections.
            // If the answer is IPv6-ONLY, it's useless on such networks — force an
            // IPv4 answer via DoH rather than fail with ENETUNREACH.
            val v4 = addrs.filter { it is java.net.Inet4Address }
            val sorted = if (v4.isNotEmpty()) {
                v4 + (addrs - v4.toSet())
            } else {
                println("Yosemite Kids: IPv6-only DNS answer for $hostname — fetching IPv4 via DoH")
                runCatching { doh.lookup(hostname).filter { it is java.net.Inet4Address } }
                    .getOrNull()?.takeIf { it.isNotEmpty() } ?: addrs
            }
            if (cache.size >= MAX_CACHE_ENTRIES) {
                cache.entries.removeIf { now - it.value.first >= CACHE_TTL_MS }
                // All still fresh (a burst of unique hosts): dropping everything
                // costs one extra lookup each, versus growing without bound.
                if (cache.size >= MAX_CACHE_ENTRIES) cache.clear()
            }
            cache[hostname] = now to sorted
            return sorted
        }

        /** System DNS with a hard 2s budget, then DoH. */
        private fun systemWithBudget(hostname: String): List<InetAddress> {
            val task = executor.submit(Callable { Dns.SYSTEM.lookup(hostname) })
            return try {
                task.get(SYSTEM_DNS_BUDGET_S, TimeUnit.SECONDS)
            } catch (e: Exception) {
                task.cancel(true)
                println("Yosemite Kids: system DNS slow/failed for $hostname — using DoH")
                dohPreferredUntil = System.currentTimeMillis() + DOH_PREFERRED_MS
                doh.lookup(hostname)
            }
        }
    }

    /** One quick retry for failed GETs (network hiccup or 5xx) — covers thumbnails too. */
    private object RetryInterceptor : Interceptor {
        override fun intercept(chain: Interceptor.Chain): Response {
            val request = chain.request()
            return try {
                val response = chain.proceed(request)
                if (request.method == "GET" && response.code in 500..599) {
                    response.close()
                    Thread.sleep(400)
                    chain.proceed(request)
                } else response
            } catch (e: IOException) {
                // A refusal is the allow-list's answer, not a hiccup: asking
                // again re-sends the first hop to YouTube for the same no.
                if (request.method != "GET" || e is Refused) throw e
                Thread.sleep(400)
                chain.proceed(request)
            }
        }
    }

    /**
     * High-latency links are round-trip-bound: OkHttp's default of 5 concurrent
     * requests per host loads a 30-thumbnail grid in six serial waves. Widen it so
     * the visible grid loads in roughly one.
     */
    private val dispatcher = okhttp3.Dispatcher().apply {
        maxRequests = 64
        maxRequestsPerHost = 16
    }

    val client: OkHttpClient = OkHttpClient.Builder()
        .dispatcher(dispatcher)
        .dns(ResilientDns)
        // First, so a refused host never reaches the retry or the network.
        .addInterceptor(HostAllowList)
        .addInterceptor(RetryInterceptor)
        // And again below the redirect loop, where every hop passes.
        .addNetworkInterceptor(HostAllowList)
        // Short connect timeout: a dead address (broken IPv6 route) fails over
        // to the next one quickly instead of stalling the whole request.
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .build()
}

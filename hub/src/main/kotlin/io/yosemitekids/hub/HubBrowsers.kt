package io.yosemitekids.hub

import io.yosemitekids.app.data.writeAtomically
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.security.SecureRandom

/**
 * Which browsers may watch, and the short codes a parent hands out to let one
 * in.
 *
 * A child must never hold the admin secret — the whole point of the wall
 * between the kid routes and the console is that the credential a tablet
 * carries can do nothing but play video. `Profile.pin` is not a candidate
 * either: four D-pad characters, stored in plaintext in a config every device
 * holds, whose stated threat model is a six-year-old. A child's own password
 * (`Profile.webPassword`, `KidPassword`) is the second door to the same
 * cookie, through `POST /kid/claim {kid, password}`.
 *
 * So a browser is claimed the way a device is enrolled, and deliberately in
 * the same two halves ([HubTokens.startEnrolment] / [HubTokens.approve]):
 *
 * 1. **A parent mints**, inside their own session, and says which child it is
 *    for. The code is bound to that profile at that moment, so nothing the
 *    tablet sends afterwards can change whose rules it watches under.
 * 2. **The tablet redeems** it (the QR's `/kid?c=<code>`, posted to
 *    `/kid/claim`), and is handed a cookie.
 *
 * Neither half is enough on its own: the code is worthless without someone
 * standing at the tablet, and the tablet can mint nothing.
 *
 * The cookie is long-lived on purpose ([CLAIM_TTL_MS]). A child re-typing a
 * code every week is a feature nobody wants, and the way to cut a lost iPad
 * off is [revoke] — a control on the admin page — not an expiry short enough
 * to be a nuisance to a family that has lost nothing.
 *
 * On disk beside `config.json` and `devices.json`, because it is family setup:
 * a hub that forgot its claimed browsers on every restart would send every
 * child back to the parent for a fresh code after a `docker pull`.
 */
class HubBrowsers(dataDir: File) {

    private val file = File(dataDir, "browsers.json")
    private val lock = Any()
    private val rng = SecureRandom()

    /** A code a parent has minted, waiting for a tablet to type it. */
    data class Pending(val code: String, val kid: String, val createdAt: Long, val tries: Int)

    /**
     * A browser that redeemed one.
     *
     * [kid] is the profile it was bound to at mint time and is never taken
     * from a request: it is the whole reason this row exists rather than a
     * `kid=` parameter on the media URL, which a child could edit into a
     * sibling's budget.
     */
    data class Browser(
        val token: String,
        val kid: String,
        val claimedAt: Long,
        val lastSeenAt: Long = 0L,
        /** What kind of screen, from [hintFrom]: "iPad", "Windows PC", or "". */
        val device: String = "",
        /** Which browser on it, from [hintFrom]: "Safari", "Chrome", or "". */
        val app: String = ""
    ) {
        /** What the admin page names it by. Never the token: that is a bearer credential. */
        val ref: String get() = token.take(8)
    }

    companion object {
        /**
         * Six characters, not the eight a device gets.
         *
         * A device's code is read off a television across a room by an adult;
         * this one is typed by a child on a tablet, and every character is a
         * chance to give up. Six from [HubTokens.CODE_ALPHABET] is 887 million
         * codes, and the space only ever has to beat [MAX_TRIES] guesses
         * inside [CODE_TTL_MS] — a wrong code burns a try on every live one,
         * exactly as `HubTokens.approve` does, so guessing is not a thing you
         * get to do here either.
         */
        const val CODE_LENGTH = 6

        /** A code is for the minute you are standing at the tablet, not for later. */
        const val CODE_TTL_MS = 10 * 60 * 1000L

        /** Wrong guesses before every outstanding code is burned. */
        const val MAX_TRIES = 5

        /**
         * Codes outstanding at once. Lower than `HubTokens.MAX_PENDING`
         * because minting one costs an admin session — nothing unauthenticated
         * can grow this file, so the cap is a bound on a parent's own
         * mis-taps rather than on a stranger's flood.
         */
        const val MAX_PENDING = 5

        /**
         * Claimed browsers kept at once. A household has a handful of screens;
         * anything past this is a family who never revoked, and refusing is
         * honest where evicting the oldest would silently cut off the tablet
         * somebody is watching on.
         */
        const val MAX_BROWSERS = 20

        /**
         * How long a claim lasts without being used — six months since the
         * last request it made, not since it was claimed.
         *
         * Long by design: this is the cookie a child's browser carries, and
         * the failure a short one produces is a parent being asked for a fresh
         * code every Saturday morning. A browser that is *actually* lost is
         * cut off with [revoke], which takes effect on the next request.
         *
         * This KDoc said "without being used or renewed" from the day it was
         * written, and [lastSeenAt] has been recorded since `noteSeen` was,
         * but both places that judged a claim compared `now - claimedAt`.
         * So the tablet a child uses every single day was cut off exactly six
         * months after it was set up - in the middle of an afternoon, with
         * "Ask a grown-up" and no reason on any screen - and the one
         * abandoned in a drawer on the same day was cut off at the same
         * moment, which is the only half that behaved. [lastUsed] is the
         * comparison the words always described.
         */
        const val CLAIM_TTL_MS = 180L * 24 * 60 * 60 * 1000L

        /**
         * How often "last watched" is written down. Every media request would
         * otherwise rewrite this file for the length of every video.
         */
        const val SEEN_WRITE_INTERVAL_MS = 60 * 60 * 1000L

        /**
         * A coarse name for the screen a claim came from, and the browser on
         * it, so the console can tell a parent "Ada's iPad" from "Ada's
         * Windows PC" where it once listed two rows that both read "Ada's
         * browser". Words from a fixed list, never the User-Agent itself: the
         * raw string is a fingerprint, and this file needs only enough to
         * tell two of one child's screens apart. "" when the string says
         * nothing this list knows, and the console falls back to "browser".
         *
         * Order matters. An iPad on iPadOS asks for desktop pages and calls
         * itself a Macintosh, so that answer is "Mac or iPad"; Edge and
         * Samsung Internet both also say Chrome, and Chrome also says Safari.
         */
        fun hintFrom(userAgent: String?): Pair<String, String> {
            val ua = userAgent.orEmpty().take(512)
            val device = when {
                "iPad" in ua -> "iPad"
                "iPhone" in ua -> "iPhone"
                "CrOS" in ua -> "Chromebook"
                "SmartTV" in ua || "Tizen" in ua || "Web0S" in ua -> "TV"
                "Android" in ua && "Mobile" in ua -> "Android phone"
                "Android" in ua -> "Android tablet"
                "Macintosh" in ua -> "Mac or iPad"
                "Windows" in ua -> "Windows PC"
                "Linux" in ua -> "Linux PC"
                else -> ""
            }
            val app = when {
                "Edg/" in ua || "EdgA/" in ua || "EdgiOS/" in ua -> "Edge"
                "SamsungBrowser/" in ua -> "Samsung Internet"
                "Firefox/" in ua || "FxiOS/" in ua -> "Firefox"
                "Chrome/" in ua || "CriOS/" in ua -> "Chrome"
                "Safari/" in ua -> "Safari"
                else -> ""
            }
            return device to app
        }
    }

    private fun read(): JSONObject = synchronized(lock) {
        runCatching { JSONObject(file.readText()) }.getOrDefault(JSONObject())
    }

    /**
     * Whole, through AtomicWrite (guard 107), keeping bytes that will not
     * parse as `browsers.json.unreadable` instead of writing over them, for
     * the reason `HubTokens.write` gives: [read] turns them into an empty
     * document, and the next mint would otherwise sign every tablet out with
     * no copy of what it held.
     */
    private fun write(root: JSONObject) = synchronized(lock) {
        file.writeAtomically(root.toString(2), keepUnreadable = { runCatching { JSONObject(it) }.isFailure })
    }

    /**
     * Mint a code for [kid], or null when [MAX_PENDING] are already
     * outstanding.
     *
     * The cap is checked and the row appended under one lock, like
     * [HubTokens.startEnrolment], so a cap tested from outside is not a cap
     * two worker threads walk past together.
     */
    fun mint(kid: String, now: Long): String? = synchronized(lock) {
        val code = (1..CODE_LENGTH)
            .map { HubTokens.CODE_ALPHABET[rng.nextInt(HubTokens.CODE_ALPHABET.length)] }
            .joinToString("")
        val root = read()
        val kept = livePending(root, now)
        // After the sweep, not before it: a queue full of expired codes is an
        // empty queue, and refusing on the strength of them would leave a
        // parent unable to add a tablet for ten minutes after a run of
        // abandoned attempts.
        if (kept.length() >= MAX_PENDING) return null
        kept.put(JSONObject().put("code", code).put("kid", kid).put("createdAt", now).put("tries", 0))
        root.put("pending", kept)
        write(root)
        code
    }

    fun pending(now: Long): List<Pending> {
        val arr = read().optJSONArray("pending") ?: return emptyList()
        return (0 until arr.length()).mapNotNull { i ->
            arr.optJSONObject(i)?.let {
                Pending(it.optString("code"), it.optString("kid"), it.optLong("createdAt"), it.optInt("tries"))
            }
        }.filter { now - it.createdAt < CODE_TTL_MS }
    }

    /** Why a claim failed, so the tablet can say something true. */
    enum class Refusal { UNKNOWN_CODE, TOO_MANY_TRIES, TOO_MANY_BROWSERS, WRONG_PASSWORD }

    /** What a claim produced: the cookie value, and the child it plays as. */
    data class Claimed(val token: String, val kid: String)

    /**
     * Redeem a code. Single use: the row is consumed whether or not the caller
     * ever comes back with the cookie.
     *
     * A wrong code burns a try on **every** live code rather than on the one
     * it resembles, for the reason `HubTokens.approve` gives: per-code tries
     * hand an attacker five guesses per outstanding code.
     */
    fun claim(code: String, now: Long, hint: Pair<String, String> = "" to ""): Result<Claimed> = synchronized(lock) {
        val root = read()
        val arr = root.optJSONArray("pending") ?: JSONArray()
        val wanted = code.trim().uppercase()

        var found: JSONObject? = null
        val kept = JSONArray()
        for (i in 0 until arr.length()) {
            val p = arr.optJSONObject(i) ?: continue
            if (now - p.optLong("createdAt") >= CODE_TTL_MS) continue
            if (p.optString("code").equals(wanted, ignoreCase = true)) found = p else kept.put(p)
        }

        if (found == null) {
            val survivors = JSONArray()
            var burned = false
            for (i in 0 until kept.length()) {
                val p = kept.optJSONObject(i) ?: continue
                val tries = p.optInt("tries") + 1
                if (tries < MAX_TRIES) survivors.put(p.put("tries", tries)) else burned = true
            }
            root.put("pending", survivors)
            write(root)
            return Result.failure(
                ClaimRefused(if (burned) Refusal.TOO_MANY_TRIES else Refusal.UNKNOWN_CODE)
            )
        }

        // The code is spent either way — it was typed, and a code that
        // survived a refusal would be a code an attacker gets to keep trying
        // against a full list until somebody revokes something.
        root.put("pending", kept)   // the redeemed one is consumed
        return admit(root, found.optString("kid"), now, hint)
    }

    /**
     * Let a browser in as [kid] because the hub has already decided it may —
     * a parent's code was redeemed, or the child typed the password their
     * parent set on their profile ([io.yosemitekids.app.data.KidPassword]).
     *
     * The decision is the caller's; this only mints the credential and holds
     * the cap. Which child a browser watches as is bound here and never
     * afterwards taken from a request (guard 60).
     */
    fun admit(kid: String, now: Long, hint: Pair<String, String> = "" to ""): Result<Claimed> = synchronized(lock) {
        admit(read(), kid, now, hint)
    }

    private fun admit(root: JSONObject, kid: String, now: Long, hint: Pair<String, String>): Result<Claimed> {
        val live = liveBrowsers(root, now)
        if (live.length() >= MAX_BROWSERS) {
            root.put("browsers", live)
            write(root)
            return Result.failure(ClaimRefused(Refusal.TOO_MANY_BROWSERS))
        }
        val token = (1..32).map { "0123456789abcdef"[rng.nextInt(16)] }.joinToString("")
        live.put(
            JSONObject().put("token", token).put("kid", kid)
                .put("claimedAt", now).put("lastSeenAt", 0L)
                .put("device", hint.first).put("app", hint.second)
        )
        root.put("browsers", live)
        write(root)
        return Result.success(Claimed(token, kid))
    }

    /**
     * When this claim was last any use to anybody.
     *
     * A browser that has never come back since it was claimed has a
     * `lastSeenAt` of 0 - [watching] only writes one when a request arrives -
     * so the claim itself is the floor.
     */
    private fun lastUsed(claimedAt: Long, lastSeenAt: Long) = maxOf(claimedAt, lastSeenAt)

    /**
     * A resolved claim, and whether this sighting renewed it.
     *
     * [renewed] is true at most once per [SEEN_WRITE_INTERVAL_MS], and it is
     * the kid server's cue to re-date the browser's own cookie. Without that
     * the sliding window below is unobservable: the server would keep a row
     * alive for ever while the browser discarded the only thing that can
     * address it, at exactly the old deadline.
     */
    data class Seen(val browser: Browser, val renewed: Boolean)

    /**
     * The browser a cookie names, with the sighting recorded — or null, which
     * every kid route reads as "show the sign-in screen".
     *
     * One lock, one read of browsers.json, and a write only when there is
     * something to write: `lastSeenAt` is re-dated at most once per
     * [SEEN_WRITE_INTERVAL_MS], like `HubTokens.notePull`, because a tablet
     * watching an afternoon of video would otherwise rewrite this file every
     * two megabytes. (This used to be two calls, a resolve and a note, each
     * reading the file on every poster, beat and chunk.) The reported
     * `lastSeenAt` is the value from before this sighting.
     *
     * Compared with [MessageDigest.isEqual] rather than `==`: a bearer
     * credential off the LAN, and the length-independent compare costs
     * nothing. Expiry (a sliding [CLAIM_TTL_MS] from last use) is checked here
     * and never written back.
     */
    fun watching(token: String?, now: Long): Seen? = synchronized(lock) {
        if (token.isNullOrBlank()) return null
        val root = read()
        val arr = root.optJSONArray("browsers") ?: return null
        val given = token.toByteArray(Charsets.UTF_8)
        for (i in 0 until arr.length()) {
            val b = arr.optJSONObject(i) ?: continue
            val stored = b.optString("token")
            if (!MessageDigest.isEqual(given, stored.toByteArray(Charsets.UTF_8))) continue
            val claimedAt = b.optLong("claimedAt")
            val lastSeenAt = b.optLong("lastSeenAt")
            if (now - lastUsed(claimedAt, lastSeenAt) >= CLAIM_TTL_MS) return null
            var renewed = false
            if (now - lastSeenAt >= SEEN_WRITE_INTERVAL_MS) {
                b.put("lastSeenAt", now)
                write(root)
                renewed = true
            }
            return Seen(
                Browser(stored, b.optString("kid"), claimedAt, lastSeenAt, b.optString("device"), b.optString("app")),
                renewed
            )
        }
        return null
    }

    fun browsers(): List<Browser> {
        val arr = read().optJSONArray("browsers") ?: return emptyList()
        return (0 until arr.length()).mapNotNull { i ->
            arr.optJSONObject(i)?.let {
                // A row from before the hint was stored reads blank, and the
                // console names it "browser" as it always did.
                Browser(
                    it.optString("token"), it.optString("kid"),
                    it.optLong("claimedAt"), it.optLong("lastSeenAt"),
                    it.optString("device"), it.optString("app")
                )
            }
        }
    }

    /** Cut a browser off, by the short reference the admin page holds. */
    fun revoke(ref: String): Boolean = synchronized(lock) {
        val root = read()
        val arr = root.optJSONArray("browsers") ?: return false
        val kept = JSONArray()
        var removed = false
        for (i in 0 until arr.length()) {
            val b = arr.optJSONObject(i) ?: continue
            if (b.optString("token").take(8) == ref) removed = true else kept.put(b)
        }
        if (!removed) return false
        root.put("browsers", kept)
        write(root)
        true
    }

    /** Every browser claimed for [kid] goes, when a parent deletes the child. */
    fun revokeFor(kid: String): Int = synchronized(lock) {
        val root = read()
        val arr = root.optJSONArray("browsers") ?: return 0
        val kept = JSONArray()
        var removed = 0
        for (i in 0 until arr.length()) {
            val b = arr.optJSONObject(i) ?: continue
            if (b.optString("kid") == kid) removed++ else kept.put(b)
        }
        if (removed == 0) return 0
        root.put("browsers", kept)
        write(root)
        removed
    }

    private fun livePending(root: JSONObject, now: Long): JSONArray {
        val arr = root.optJSONArray("pending") ?: JSONArray()
        val kept = JSONArray()
        for (i in 0 until arr.length()) {
            val p = arr.optJSONObject(i) ?: continue
            if (now - p.optLong("createdAt") < CODE_TTL_MS) kept.put(p)
        }
        return kept
    }

    private fun liveBrowsers(root: JSONObject, now: Long): JSONArray {
        val arr = root.optJSONArray("browsers") ?: JSONArray()
        val kept = JSONArray()
        for (i in 0 until arr.length()) {
            val b = arr.optJSONObject(i) ?: continue
            val used = lastUsed(b.optLong("claimedAt"), b.optLong("lastSeenAt"))
            if (now - used < CLAIM_TTL_MS) kept.put(b)
        }
        return kept
    }
}

class ClaimRefused(val reason: HubBrowsers.Refusal) : Exception(reason.name)

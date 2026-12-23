package io.yosemitekids.app.data

import java.net.URLDecoder
import java.net.URLEncoder

/**
 * The `source=` of `/index`, written and read in one place because a device
 * and the hub both serve that route and a device asks it of both.
 *
 * The value is a whitelist entry's id, and a channel added by its link keeps
 * the link's form: "@natgeokids", "user/scishowkids". Both servers accepted
 * only `[A-Za-z0-9_-]`, so every such channel was refused and what one device
 * had crawled of it never reached another: its search held page one for ever.
 *
 * Still a closed alphabet and a bounded length after decoding: it arrives
 * from the LAN and names a file ([ChannelIndex] flattens it for that).
 */
object IndexSourceParam {
    private const val MAX_CHARS = 100
    private val PARAM = Regex("(?:^|[?&])source=([^&\\s]{1,${MAX_CHARS * 3}})(?:&|$)")
    private val ID = Regex("[A-Za-z0-9_@./-]{1,$MAX_CHARS}")

    /** The id in [target], a raw query or a whole request target; null when absent or refused. */
    fun read(target: String): String? {
        val raw = PARAM.find(target)?.groupValues?.get(1) ?: return null
        val id = runCatching { URLDecoder.decode(raw, "UTF-8") }.getOrNull() ?: return null
        return id.takeIf { ID.matches(it) && ".." !in it }
    }

    /** The path and query that ask for [sourceId]. A YouTube id reads as it always did. */
    fun path(sourceId: String): String = "/index?source=" + URLEncoder.encode(sourceId, "UTF-8")
}

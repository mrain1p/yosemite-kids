package io.yosemitekids.app.data

import android.content.Context

/** Counts how often each source is opened — drives the popularity-ordered home grid. */
class UsageStore(context: Context, profileSuffix: String = "") {

    private val prefs = context.applicationContext
        .getSharedPreferences("usage$profileSuffix", Context.MODE_PRIVATE)

    fun opens(sourceId: String): Int = prefs.getInt("opens_$sourceId", 0)

    fun bump(sourceId: String) {
        prefs.edit().putInt("opens_$sourceId", opens(sourceId) + 1).apply()
    }

    /** Latest video URL the kid has seen for this source — drives the NEW badge. */
    fun lastSeenLatest(sourceId: String): String? =
        prefs.getString("latest_$sourceId", null)

    /**
     * When that video was uploaded, if the extractor had a date. It places the
     * new count when the video itself has left the cache — the channel pulled
     * it — so the count is not a guess and not a silent zero.
     */
    fun lastSeenAt(sourceId: String): Long? =
        prefs.getLong("latestAt_$sourceId", -1L).takeIf { it >= 0 }

    /** Both halves in one edit, so a url never pairs with another video's date. */
    fun setLastSeenLatest(sourceId: String, video: Video) {
        val edit = prefs.edit().putString("latest_$sourceId", video.url)
        val at = video.publishedAt
        if (at != null) edit.putLong("latestAt_$sourceId", at) else edit.remove("latestAt_$sourceId")
        edit.apply()
    }
}

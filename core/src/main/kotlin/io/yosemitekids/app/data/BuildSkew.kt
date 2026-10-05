package io.yosemitekids.app.data

/**
 * Which of two builds is older, by version name, and the one sentence that
 * says what it costs when the older one is the hub.
 *
 * **Names, not versionCode.** The hub is not an APK. It says `hubVersion` on
 * `GET /status` and `version` on `/health`, never a code; guard 39 keeps that
 * string equal to the app's `versionName`, so the two are counted in one
 * numbering and compare.
 *
 * **Why the hub, of every peer.** `HubStore.edit` writes the document back
 * through `ConfigJson.toJson`, which writes only the fields THIS build
 * models — and it is not only a console save that calls it: a restore,
 * setting the AI key and, while the hub holds the search-index slot, its own
 * heartbeat every six hours (`HubMaster`) all do. So a hub behind a peer that
 * has written a newer field drops it, the field's stamp does not move, and the
 * next merge with a phone settles that unit by the tie-break, so the loss can
 * travel. A phone or a TV re-serialises on save too, but those update
 * themselves (`Updater`); a hub is updated by a person, by hand, so it is the
 * peer that lags.
 *
 * Neither face blocks anything on this. A push is merged as JSON
 * (`ConfigMerge.merge` rebuilds from the stored document) and drops nothing
 * the hub already holds, so refusing to sync would protect nothing and would
 * stall every device that sweeps the hub. Both faces warn, in these words:
 * the phone's Devices page and hub card (`hubBehindText`), and the console
 * (`HubWeb.behindJson`).
 *
 * Pure: no clock, no disk.
 */
object BuildSkew {

    /**
     * Negative when [a] is older than [b], zero when they are the same build,
     * positive when newer; null when either does not read as dotted numbers
     * ("1.15.0"). A missing part reads as zero ("1.15" == "1.15.0") and
     * anything after the numbers is ignored ("1.15.0-debug", "0.12.2-fork").
     */
    fun compare(a: String?, b: String?): Int? {
        val x = parts(a) ?: return null
        val y = parts(b) ?: return null
        for (i in 0 until maxOf(x.size, y.size)) {
            val d = x.getOrElse(i) { 0 }.compareTo(y.getOrElse(i) { 0 })
            if (d != 0) return d
        }
        return 0
    }

    /**
     * Strictly older. Unknown is never older: an amber mark has to mean that
     * something is known, not that something is not.
     */
    fun older(a: String?, than: String?): Boolean = (compare(a, than) ?: 0) < 0

    private fun parts(v: String?): List<Int>? {
        val head = v?.trim()?.takeWhile { it.isDigit() || it == '.' }?.trimEnd('.') ?: return null
        if (head.isEmpty()) return null
        return head.split('.').map { it.toIntOrNull() ?: return null }
    }

    /**
     * What a hub behind a peer costs, for a parent. [hub] is how the face
     * names the hub ("The hub" on the phone, "This hub" on its own console),
     * [peer] the newer device ("this phone", or an enrolled device's name).
     */
    fun hubBehind(hub: String, hubVersion: String, peer: String, peerVersion: String): String =
        "$hub runs $hubVersion and $peer runs $peerVersion. Whenever the hub saves — a change " +
            "made on the hub's page, a restore, or its own upkeep while it builds the search " +
            "index — it keeps only the settings $hubVersion knows, so one added since can be " +
            "lost for the whole family."

    /** The one thing that fixes it, on either face. */
    const val UPDATE_HUB = "Update it where it runs: docker compose pull, then docker compose up -d."
}

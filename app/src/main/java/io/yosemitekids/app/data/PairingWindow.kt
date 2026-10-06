package io.yosemitekids.app.data

/**
 * Open only while the TV is actually showing its pairing QR, and gates
 * first-admin approval.
 *
 * Without it, any device on the LAN — including a web page in a browser, since
 * a cross-site POST needs no preflight — could claim the admin slot on a fresh
 * install just by asking first. That is worse than it sounds: only an approved
 * phone can approve another one, so a stolen slot leaves the family with no
 * route back except an uninstall, which wipes their curation.
 *
 * The QR on screen is the parent's consent. [keepOpen] is pumped by the
 * pairing screen's existing tick, so the window lapses seconds after that
 * screen goes away.
 */
object PairingWindow {
    internal const val LINGER_MS = 15_000L

    @Volatile
    private var openUntil = 0L

    // elapsedRealtime, not wall clock: an NTP correction or timezone change
    // while the QR is up must not silently close (or stretch) the window.
    // The clock is a parameter so PairBootstrapTest can state the lapse on
    // the JVM; every caller in the app takes the default.
    fun keepOpen(now: Long = android.os.SystemClock.elapsedRealtime()) {
        openUntil = now + LINGER_MS
    }

    fun close() {
        openUntil = 0L
    }

    fun isOpen(now: Long = android.os.SystemClock.elapsedRealtime()): Boolean = now < openUntil
}

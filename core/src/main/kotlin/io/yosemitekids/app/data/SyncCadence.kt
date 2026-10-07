package io.yosemitekids.app.data

/**
 * How often a face checks, written once for all of them.
 *
 * Fifteen minutes was spelled four times - the device's sync worker, its
 * index crawl, the hub's crawl and the hub's master tick - and each KDoc
 * vouched for the others ("the device worker's period", "kept in step").
 * Nothing made them agree, so a change to one would have left the hub
 * crawling at a pace no phone has, or heartbeating the master slot later
 * than a phone would. Guard 106 holds every one of them to this object.
 *
 * In `:core`, with no clock and no Android: the hub reads it as plainly as
 * the app, and `scripts/check.*` keeps it on the clockless list beside the
 * merge, so it can only ever be numbers.
 */
object SyncCadence {

    /**
     * The backstop: WorkManager's floor for periodic work
     * (`PeriodicWorkRequest.MIN_PERIODIC_INTERVAL_MILLIS`), not a number
     * anyone chose, and Doze stretches it further. It is the honest ceiling
     * on how stale a sleeping device can be, and never the delivery path: a
     * parent's own edit goes out at once, and the hub nudges every device
     * after a console edit.
     *
     * The hub keeps step on purpose. `HubCrawl.PERIOD_MS` waits this long
     * after each run ends, so a hub's footprint on YouTube is one phone's,
     * and `HubMaster.TICK_MS` ticks at it, so the hub's heartbeat on the
     * master slot is never later than a phone's would have been.
     */
    const val BACKSTOP_MS = 15 * 60_000L

    /**
     * The sweep while a screen is up: `MainViewModel`'s loop reconciles the
     * config, re-anchors the time pill and refreshes Home if it is idle, on
     * any screen, only while that ViewModel is the one on screen. Tighter
     * than [BACKSTOP_MS] because a television can sit on Home for hours, and
     * `docs/HOW-IT-WORKS.md` §5 builds its staleness bound on a parked Home
     * from it.
     */
    const val IN_APP_MS = 5 * 60_000L
}

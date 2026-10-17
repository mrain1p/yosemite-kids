package io.yosemitekids.app.data

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicInteger

/**
 * The config reconcile, off the ViewModel so something with no UI can run it.
 *
 * This is the *backstop*, not the delivery mechanism. A parent's edit is
 * pushed the moment it is saved (`Settings.pushAll`, plus two retries), and a
 * grant goes straight out over `POST /grant`. What lands here is the case
 * those miss: a device that was off for the whole minute someone was editing,
 * and — because a hub has no outbound anything — every edit made in the hub's
 * own admin GUI.
 *
 * It converges rather than pushing: [syncAction] compares both fingerprints,
 * and the answer between two sectioned-format peers is only ever "nothing" or
 * "merge". A merge fetches theirs, merges here, and sends the result back, so
 * it does not matter which side edited or in which order.
 */
object ConfigSync {

    /**
     * One sweep at a time, across every caller, and a nudge that finds one
     * running is owed a pass rather than dropped ([SweepGate]).
     *
     * This was a `@Volatile var` read-then-written by [MainViewModel] alone,
     * which was fine while the main thread was the only caller. A periodic
     * worker is a second caller on a second thread, and two sweeps overlapping
     * would have both sides pushing a config the other is mid-merge on — so
     * the claim has to be atomic, not merely visible. Then it was an
     * AtomicBoolean, and a nudge that met it returned with nothing done: the
     * hub's nudge after a console edit lands while the device is still
     * sweeping for its own push, every time, and the edit waited for the
     * worker's next tick.
     */
    private val gate = SweepGate()

    /** True while a sweep is running, for the ring around the avatar. */
    val running: Boolean get() = gate.running

    /**
     * Reconcile this device's config with every paired peer.
     *
     * Returns false without doing anything when there is nothing paired or a
     * sweep is already running — the caller uses that to decide whether to
     * show progress, and the worker to decide whether the tick did any work.
     * A [nudged] call that finds a sweep running is not dropped: it leaves
     * word, and the owner goes round once more, config only, before it lets
     * go. However many nudges arrive during one pass, they owe one pass.
     *
     * @param onChanged run when a merge actually changed this device's config,
     *   so a UI caller can redraw. No-op for a background caller. A redraw
     *   only: enforcement does not wait on it, because every caller in :app
     *   passes [applyArrived] as [onConfigApplied], and that has rewritten
     *   every kid's rules mirror before this runs (guard 81).
     * @param onSweeping true once this call owns the sweep, false when it is
     *   done. Raised *after* the claim, never before: a device with nothing
     *   paired, or one whose worker already holds the sweep, must not flash
     *   the ring round the avatar as though something synced.
     */
    suspend fun reconcile(
        store: ConfigStore,
        pairing: PairingStore,
        syncNotices: SyncNotices? = null,
        onConfigApplied: ((Whitelist, Whitelist) -> Unit)? = null,
        mergeLooks: (String) -> Boolean = { false },
        onChanged: () -> Unit = {},
        onSweeping: (Boolean) -> Unit = {},
        /** This device's search index, for the pull from a hub. Null skips the pull. */
        index: ChannelIndex? = null,
        /**
         * This device, for the watch-ledger trade at the end of the sweep.
         * Null skips it — the ledger needs `filesDir` and a `SessionGuard`,
         * which no JVM test has, and a family on the default scope trades
         * nothing either way.
         *
         * After [index], because two call sites pass everything before it
         * positionally.
         */
        context: Context? = null,
        /**
         * A peer said its copy moved (`POST /sync-now`). A nudge that finds a
         * sweep running is owed one more pass; any other caller finding one
         * running has nothing the pass in flight will not read.
         */
        nudged: Boolean = false
    ): Boolean {
        val devices = pairing.paired()
        // Init and ON_START both fire this at launch — one reconcile is plenty.
        if (devices.isEmpty()) return false
        if (!gate.claim(nudged)) {
            if (nudged) Diag.i("config sync: a nudge arrived mid-sweep; one more pass follows this one")
            return false
        }
        onSweeping(true)
        var hubs: List<PairedDevice> = emptyList()
        var released = false
        try {
            withContext(Dispatchers.IO) {
                hubs = sweep(
                    store, pairing, devices, syncNotices, onConfigApplied, mergeLooks, onChanged, index, context,
                    configOnly = false
                )
                // Config only: the nudge is about the document, and the
                // election, the index pull and the ledger trade ran a moment
                // ago in the pass this one follows. The hub nudges every
                // device after every change, the device whose own push caused
                // it included, so a full second sweep would double them on
                // every console edit.
                while (gate.again()) {
                    Diag.i("config sync: going round once more for a nudge that arrived mid-sweep")
                    sweep(
                        store, pairing, pairing.paired(), syncNotices, onConfigApplied, mergeLooks, onChanged, index,
                        context, configOnly = true
                    )
                }
                // again() let go in the same step it said nothing was owed,
                // and nothing suspends between it and this line: a claim taken
                // since is another caller's, and abandon() must not reset it.
                released = true
            }
        } finally {
            // Let go in a finally for the reason the old flag was: one
            // escaping exception must not latch it and kill sync for good.
            // A pass owed at that moment is dropped with it; the next tick
            // retries.
            if (!released) gate.abandon()
            onSweeping(false)
        }
        // This phone's share of screening the hub's catalogue, if a parent
        // turned it on here (CatalogueSweep decides, and mostly says "not
        // yet"). After the claim is released, never inside it: an AI reply
        // can take two minutes, and the ring round the avatar and every
        // other caller of the sweep would wait on it.
        if (context != null && hubs.isNotEmpty()) {
            withContext(Dispatchers.IO) { CatalogueSweep.run(context, store, hubs.first()) }
        }
        return true
    }

    /**
     * One pass over every paired peer. Returns the hubs that answered, for a
     * parent's phone whose store is readable - the hubs whose catalogue this
     * phone could screen once the claim is released - and nothing otherwise.
     * Picked by [PairedDevice.isHub], the identity this phone recorded at
     * enrolment, never by what a peer says about itself.
     */
    private suspend fun sweep(
        store: ConfigStore,
        pairing: PairingStore,
        devices: List<PairedDevice>,
        syncNotices: SyncNotices?,
        onConfigApplied: ((Whitelist, Whitelist) -> Unit)?,
        mergeLooks: (String) -> Boolean,
        onChanged: () -> Unit,
        index: ChannelIndex?,
        context: Context?,
        /** An owed pass: the per-peer loop and nothing after it (see [reconcile]). */
        configOnly: Boolean
    ): List<PairedDevice> {
        val isParent = pairing.role() != PairingStore.Role.KID
        val me = pairing.deviceToken()
        // Every peer that answered this sweep, for the election and the
        // pull below. The master election used to run here, before the
        // loop; it now runs after it, because a holder that answered is
        // live whatever its stamp says (MasterElection.decide, holderSeen).
        val answered = LinkedHashMap<PairedDevice, LanClient.DeviceStatus>()
        // A kid may have restyled themselves on a device. Adopt that
        // first, so the hash compared below already carries the new
        // look and the push that follows delivers it everywhere —
        // otherwise the device's overlaid hash would read as "differs
        // but newer" forever. Only parents adopt; a kid device's
        // pending looks are for its phone to collect.
        if (isParent) {
            devices.forEach { d ->
                LanClient.looks(d)?.let { json ->
                    if (mergeLooks(json)) {
                        android.util.Log.i("YosemiteKids", "config sync: adopted a new look from ${d.name}")
                    }
                }
            }
        }
        devices.forEach { stored ->
            var device = stored
            var answer = LanClient.fullStatus(device)
            // Whether to sweep the LAN for it. Silence always earns one (on
            // SweepBackoff's clock): likely a DHCP re-lease while the TV sat
            // off, or server port drift. A refusal earns one per episode and
            // then none: a TV that moved can leave a sibling Yosemite Kids
            // device at its old address, which answers 403 too, and one sweep
            // tells the two apart - but for a device that really revoked this
            // phone the sweep can never succeed, and repeating it was the bug.
            val sweepFor = when (answer) {
                is LanClient.StatusAnswer.Ok -> false
                LanClient.StatusAnswer.Unreachable -> true
                is LanClient.StatusAnswer.Refused -> LanClient.refusals.begin(device.key)
            }
            var moved = false
            if (sweepFor) {
                // Re-point the entry if our device is somewhere else.
                LanClient.rediscover(device)?.let { found ->
                    pairing.replacePaired(device, found)
                    android.util.Log.i("YosemiteKids",
                        "config sync: ${device.name} moved " +
                            "${device.host}:${device.port} -> ${found.host}:${found.port}"
                    )
                    device = found
                    moved = true
                    answer = LanClient.fullStatus(device)
                }
            }
            val status = when (val a = answer) {
                is LanClient.StatusAnswer.Ok -> {
                    LanClient.refusals.end(stored.key)
                    LanClient.refusals.end(device.key)
                    a.status
                }
                is LanClient.StatusAnswer.Refused -> {
                    // Once per episode, into the ring the Devices page shows
                    // and the next sweep drains to a hub: this is not a TV
                    // that is asleep, and re-pairing is the only fix.
                    if (sweepFor) Diag.w("config sync: ${device.name} answered HTTP ${a.code}: ${LanClient.NO_LONGER_TRUSTS}")
                    return@forEach
                }
                LanClient.StatusAnswer.Unreachable -> {
                    android.util.Log.i("YosemiteKids", "config sync: ${device.name} unreachable")
                    return@forEach
                }
            }
            if (!moved && device.id == null && status.deviceToken != null) {
                // Legacy entry (paired before identities were stored):
                // learn who this is, so a future re-discovery can prove
                // it found the same device and not a sibling's tablet.
                device = device.copy(id = status.deviceToken)
                pairing.replacePaired(stored, device)
                // The key just became that identity, which a refusal episode
                // opened before a re-introduction may still be filed under
                // (/join-hub writes the entry back id-less). Left open, a
                // TV's /status says hub:false until the next sweep, and a
                // "Connect my TVs" in between mints a second enrolment.
                LanClient.refusals.end(device.key)
            }
            // A hub that has started holding the family's API key — or stopped.
            // Recorded here, on the one path that talks to every peer, so the
            // devices list and the reconcile agree without asking twice.
            //
            // Only for a hub, and only about the hub's own storage. A kid
            // device never reports this and could not be believed if it did:
            // the flag it would be setting decides whether this phone checks
            // the key at all, and a television holding a revoked one would
            // then read "in sync" while its screening was dead. A hub cannot
            // gain anything by lying either way — claiming false leaves the
            // comparison exactly where it is today, and claiming true makes
            // this phone compare a hash the liar then has to produce.
            if (device.isHub && device.secretless == status.holdsKey) {
                // Against `device`, not `stored`: replacePaired matches on
                // host:port, and a hub that had just moved was already
                // written back at its new address a few lines above.
                val at = device
                device = device.copy(secretless = !status.holdsKey)
                pairing.replacePaired(at, device)
                android.util.Log.i("YosemiteKids",
                    "config sync: ${device.name} " +
                        (if (status.holdsKey) "holds the AI key" else "no longer holds the AI key")
                )
            }
            answered[device] = status
            // A device that was off when this phone stopped using a hub
            // "everywhere" hears it now, on the call that found it awake. A
            // device that no longer has a hub owes nothing; one that refuses
            // stays owed for the next sweep. The debt is read per device, not
            // once for the sweep: "Connect my TVs" settles it before handing
            // the device a new hub, and a sweep still holding the old set
            // would then tell it to drop the hub it was just given.
            val owed = pairing.hubLeaveOwed()
            if (!device.isHub && (device.key in owed || stored.key in owed) &&
                (!status.hasHub || LanClient.clearHub(device))
            ) pairing.settleHubLeave(listOf(device.key, stored.key))
            // The hub answered, so tell it what has gone wrong here since it
            // last heard — the diagnostic ring, drained on the one path that
            // already talks to it. No timer of its own: a device that is
            // failing to reach the hub has nobody to tell, and says so the
            // moment it can. Only a hub keeps a log; a television does not.
            if (device.isHub) {
                Diag.pendingReport(context?.let { DeviceKind.of(it) })?.let { (body, newest) ->
                    if (LanClient.report(device, body)) Diag.forgetUpTo(newest)
                }
            }
            // Read per iteration, not hoisted above the loop. With two
            // TVs, merging the first one lands a co-parent's channel —
            // and comparing the second against the pre-merge hash
            // would take the do-nothing arm and leave it stale, while
            // the devices list cheerfully reported it in sync.
            // Without the API key for a peer that holds none. A peer
            // that strips secrets before writing and cannot put them
            // back has a hash that is permanently the keyless one —
            // and judged against the full form this took the merge arm
            // on every sweep forever, fetching and re-merging a config
            // that had never changed. Everything else is judged on the
            // full form, so a rotated key still forces a push to a TV.
            //
            // Both sides of the comparison move together: a hub that
            // holds the key advertises a keyed fingerprint of its own
            // (hashWithKey) and is judged on the full form like a TV.
            val localHash =
                ConfigJson.fingerprint(store.load(), includeSecrets = !device.secretless)
            val localSyncHash = store.syncHash()
            val localAt = store.updatedAt()
            val remoteHash = status.hashFor(device.secretless)
            when (
                syncAction(
                    localHash = localHash,
                    localSyncHash = localSyncHash,
                    localAt = localAt,
                    remoteHash = remoteHash,
                    remoteSyncHash = status.syncHash,
                    remoteSyncV = status.syncV,
                    remoteAt = status.updatedAt
                )
            ) {
                SyncAction.Nothing -> {}

                // The rendezvous. Their copy comes here, both sides are
                // merged, and the result goes back — so a co-parent's
                // edit reaches this phone without anyone pressing
                // anything, which is the whole point of the milestone.
                SyncAction.Merge -> {
                    val theirs = LanClient.fetchConfig(device)
                    if (theirs == null) {
                        // A peer that advertises the sync format and
                        // then serves nothing is almost always a hub
                        // with an empty volume: it answers 404 until
                        // its first write. Bailing here left it empty
                        // forever, because a hub never initiates and
                        // a TV has no Push button — only a parent
                        // opening settings and saving would break the
                        // deadlock. Seeding it is the obvious repair
                        // and costs nothing when the peer is simply
                        // unreachable, since the push fails too.
                        val seeded = LanClient.pushConfig(device, store.rawJson())
                        android.util.Log.i("YosemiteKids",
                            "config sync: ${device.name} advertised sync but served no config " +
                                "→ seeded it ${if (seeded) "accepted" else "REJECTED"}"
                        )
                        return@forEach
                    }
                    val outcome = store.mergeIncoming(theirs, device.name)
                    if (outcome == null) {
                        Diag.w(
                            "config sync: ${device.name} sent a config we couldn't read"
                        )
                        return@forEach
                    }
                    if (outcome.changed) {
                        ConfigEvents.onConfigChanged?.invoke()
                        // Exactly what an inbound push does. Without
                        // it this device never clears its kid's
                        // pending restyle, so its hash differs from
                        // the peer's forever and this arm runs again
                        // every five minutes — and the kid is never
                        // told their rules moved.
                        onConfigApplied?.invoke(outcome.before, outcome.after)
                        onChanged()
                    }
                    // Recorded, never raised. A parent finds out when
                    // they next open Settings; a background sweep does
                    // not get to interrupt them. Parents only — a kid
                    // must not learn that their parents disagreed
                    // about their bedtime.
                    if (isParent && outcome.collisions.isNotEmpty()) {
                        syncNotices?.record(
                            outcome.collisions.map {
                                SyncNotices.describe(it, device.name)
                            }
                        )
                    }
                    // The key is judged as the hashes above judge it: a
                    // peer that keeps none is never owed one, and any other
                    // is owed ours when it served another or none. Neither
                    // `changed` nor `peerBehind` sees the key (it is stripped
                    // before the merge compares), so without this a TV
                    // missing only the key, or tied with us on the `ai`
                    // stamp, was never sent it and took the merge arm on
                    // every sweep.
                    val keyBehind = outcome.keyBehind && !device.secretless
                    if (outcome.changed || outcome.peerBehind || keyBehind) {
                        val ok = LanClient.pushConfig(device, store.rawJson())
                        android.util.Log.i("YosemiteKids",
                            "config sync: merged with ${device.name} " +
                                "(learned=${outcome.changed} theyLagged=${outcome.peerBehind} " +
                                "keyLagged=$keyBehind) " +
                                "→ pushed back ${if (ok) "accepted" else "REJECTED"}"
                        )
                    }
                }

                SyncAction.PushWhole -> {
                    val ok = LanClient.pushConfig(device, store.rawJson())
                    android.util.Log.i("YosemiteKids",
                        "config sync: pushed #$localHash to ${device.name} " +
                            "(had #$remoteHash, pre-merge build) → " +
                            if (ok) "accepted" else "REJECTED"
                    )
                }

                SyncAction.LeaveForParent -> android.util.Log.i("YosemiteKids",
                    "config sync: ${device.name} differs (#$remoteHash) and is on a " +
                        "pre-merge build whose copy claims to be newer — leaving for Push/Pull"
                )
            }
        }

        // A pass owed to a nudge stops here, with nothing to screen either:
        // the pass it follows chose the hubs for that.
        if (configOnly) return emptyList()

        // --- the search index -------------------------------------------
        // The election (MasterElection): a parent claims a vacant slot —
        // empty, or whose holder has not said it is alive for a day — and
        // the holder heartbeats every six hours. Kid devices never claim,
        // however empty the slot: only the master crawls, the crawl is
        // rate-limit-expensive, and the family pays it once. Two co-parents
        // can still both claim in one window; the merge's tie rule settles
        // it and the loser's next worker run stops crawling.
        //
        // Never while the store is degraded: `update` re-serializes the
        // whole config, and claiming on a config that only looks empty
        // because the file failed to parse would write that emptiness over
        // the real file and push it to every paired device.
        if (isParent && !store.degraded) {
            val config = store.load()
            val holderSeen = config.masterDeviceToken != null &&
                answered.values.any { it.deviceToken == config.masterDeviceToken }
            val decision = MasterElection.decide(
                config, me, now = System.currentTimeMillis(), holderSeen = holderSeen
            )
            val wrote = when (decision) {
                MasterElection.Decision.CLAIM -> {
                    // Locked read-modify-write inside update: a stale config
                    // handed to the stamper reads a merged-in channel as a
                    // fresh add, which clears its tombstone and resurrects a
                    // deleted channel. No change-log line: claiming the
                    // index is not a parent's action.
                    store.update(refresh = setOf(ConfigStamp.MASTER)) { it.copy(masterDeviceToken = me.value) }
                    android.util.Log.i("YosemiteKids", "claimed the search index (master)")
                    true
                }
                MasterElection.Decision.HEARTBEAT -> {
                    store.update(refresh = setOf(ConfigStamp.MASTER)) { it }
                    true
                }
                MasterElection.Decision.NOTHING -> false
            }
            // Say so now rather than next sweep: the devices list would
            // otherwise read "out of sync" for a quarter of an hour.
            if (wrote) answered.keys.forEach { LanClient.pushConfig(it, store.rawJson()) }
        }

        // The pull. Every device, kid or parent, takes the index from a hub
        // it is paired with, and asking is what arms the hub to build it
        // (X-Index-Pull, HubTokens.armed). A phone that is still master
        // pulls too, harmlessly, and that first pull is the handover: the
        // hub claims on its next tick and this phone's worker stands down.
        if (index != null) {
            val wanted = store.load().sources.map { it.id }.toSet()
            answered.filterValues { it.kind == "hub" }.keys.forEach { hub ->
                val n = IndexPull.pull(index, wanted, LanClient.indexStatus(hub, pull = true)) {
                    LanClient.fetchIndexSource(hub, it)
                }
                if (n > 0) android.util.Log.i("YosemiteKids", "index: pulled $n source(s) from ${hub.name}")
            }
        }

        // --- a kid's hearts and history, with the hub ---------------------
        // A phone trades watch state with every peer from
        // MainViewModel.syncWatchState while it is open; a television has no
        // such sweep, and the hub is the only peer it reaches on its own. So
        // this is how a browser's hearts reach the television, and its hearts
        // reach the browser, with no phone in the room. Device-initiated, like
        // everything else here (guard 7), and against `answered`, so a hub
        // that has just failed to answer costs nothing. Quiet against a hub
        // too old to answer: see WatchSync.exchange.
        if (context != null) {
            answered.filterValues { it.kind == "hub" }.keys.forEach { hub ->
                WatchSync.exchange(context, hub)
            }
        }

        // --- the watch ledger -------------------------------------------
        // Only for a family that shares a budget; UsageSync.exchange returns
        // on the first line for everybody else, so a household on the default
        // scope pays no traffic and writes no file for a feature it does not
        // use. Last in the sweep on purpose: it is a backstop and not the
        // mechanism (D7), and it must never delay the config reconcile, which
        // is the thing a parent is actually waiting on.
        //
        // Deliberately after the peers have answered, and against `answered`
        // rather than `devices`: pushing minutes at an address that has just
        // been proved dead is a timeout per peer, per sweep, for nothing.
        if (context != null) {
            val shared = UsageSync.exchange(context, store.load(), answered.keys.toList())
            if (shared > 0) {
                android.util.Log.i("YosemiteKids", "usage: traded the watch ledger with $shared peer(s)")
            }
        }

        return if (isParent && !store.degraded) answered.keys.filter { it.isHub } else emptyList()
    }

    // --- what every arrival path has to do ---------------------------------
    //
    // These were lambdas built in MainActivity and handed to BOTH the LAN
    // server and the ViewModel, under a comment reading "one lambda, both
    // callers, so they cannot drift". A background worker is a third caller
    // with no Activity to build them in, so they move here rather than being
    // written out a second time and drifting exactly as that comment feared.

    /**
     * Whose device this is: its dedicated assignment, else the last pick that
     * still names a real kid.
     *
     * A remembered pick can outlive its kid (deleted on the phone, the picker
     * not used since) and [ProfileNamespace.suffixFor] would auto-register an
     * orphan namespace, so it is validated against the config it came with.
     */
    fun kidHere(context: Context, config: Whitelist): String? =
        if (config.profiles.isEmpty()) null
        else config.deviceProfiles[PairingStore(context).deviceToken()]
            ?: ActiveProfileStore(context).activeId()?.takeIf { config.profile(it) != null }

    /**
     * What must happen whenever a config lands, however it arrived.
     *
     * Every arrival runs this — an inbound push to the LAN server, and a
     * merge this device started itself, whether its own sweep, the hub's
     * nudge or the worker began it. Hanging it off the inbound path alone
     * was harmless only while phones were the only things that swept: a device
     * that merged on its own never cleared its kid's pending restyle, so its
     * hash stayed different from the peer's forever and it re-merged every
     * five minutes, and its kid never saw the pill that says a rule moved.
     *
     * The same reasoning is why the enforcer's mirror is rewritten here and
     * not by whichever caller had a screen to redraw. For a season only the
     * redraw wrote it, so the nudge and the worker — and, with no activity
     * alive, even a phone's push — merged a rule, told the child it changed,
     * and enforced the old one.
     */
    fun applyArrived(context: Context, before: Whitelist, after: Whitelist) {
        // The phone adopted (or overrode) a look this device's kid chose: the
        // pending copy has done its job.
        ProfileLooks(context).ack(after)
        // The pill is the only thing that says a rule moved; otherwise the kid
        // finds out by hitting it. Judged on this device's own kid, so a change
        // to their sibling's rules stays quiet here.
        val kid = kidHere(context, after)
        val guard = SessionGuard(context, ProfileNamespace(context).suffixFor(kid))

        // The rule first, then everything that talks about it. SessionGuard
        // enforces from its own prefs mirror, not from this document, and
        // this is the one place every arrival meets: a phone's push, the
        // hub's nudge and the worker, the last two often with no screen up
        // to refresh. Every kid's, not only this device's own, and read
        // fresh from the file under the writer's lock rather than from
        // `after`, so two arrivals landing out of order cannot leave the
        // older rules in force (guard 81).
        guard.mirrorEveryKid()

        // Grants travel in the config so a device that was asleep when the
        // parent tapped "Add time" still finds the minutes when it wakes.
        // Nothing was reading them: Whitelist.grantsFor had no caller
        // anywhere, and every path that computes a budget passes the default
        // empty list, so only the granting phone itself and the LAN fast path
        // ever applied one. A television that missed the call simply never
        // got its time, which is exactly the case config-carried grants were
        // added for.
        //
        // Here rather than at each budget read: this runs on every arrival
        // path (the worker, an inbound push, a merge), applyGrants is
        // idempotent by grant id so the fast path cannot double-count, and a
        // read path that quietly writes preferences is a worse shape.
        //
        // The family's day, not this device's: the day SessionGuard.applyGrants
        // keeps, which mirrorEveryKid above has just pointed at after.homeZone,
        // and the day the phone dated the grant by.
        val granted = guard.applyGrants(after.grantsFor(kid, UsageSync.today(after)))

        // A parent may have just turned a shared budget on, and the minutes
        // this device needs for it are already on disk — the ledger is its own
        // document and does not travel with the config. Refreshing the mirror
        // here means the switch binds on arrival rather than at the next
        // sweep, which is the difference between "it worked" and "it took a
        // quarter of an hour". Nothing happens for any other scope.
        UsageSync.mirror(context, after)

        val fresh = after.limitsHere(context, kid)
        KidNotices.configChange(
            before.limitsHere(context, kid), fresh, guard.remainingTodayMin(fresh)
        )?.let { KidNotices.post(it) }

        // Same sentence the fast path posts, so a kid cannot tell which route
        // the minutes took. Only when something was actually new here.
        val minutes = granted.sumOf { it.minutes }
        if (minutes > 0) KidNotices.post(KidNotices.grant(minutes))
    }

    /**
     * Adopt a peer's pending kid looks into this device's config. True when the
     * config changed — the sweep then pushes it.
     */
    fun adoptLooks(store: ConfigStore, pairing: PairingStore, json: String): Boolean {
        // update{} rather than load-then-save: the read and the write must be
        // one locked step. A co-parent's push landing in between would look to
        // the stamper like this device adding whatever it brought, which clears
        // that unit's tombstone and can resurrect a channel a parent deleted.
        var adopted = false
        store.update(who = pairing.myName(), by = pairing.by()) { c ->
            ProfileLooks.mergeInto(c, json)?.also { adopted = true } ?: c
        }
        // The header avatar on this device follows too.
        if (adopted) ConfigEvents.onConfigChanged?.invoke()
        return adopted
    }
}


/**
 * Who holds the config sweep, and whether a nudge is owed a pass.
 *
 * Three states in one atomic, so "the owner checked for word" and "the owner
 * let go" cannot interleave with a nudge. Two booleans would leave that
 * window open: the owner reads "nothing owed", a nudge finds the sweep still
 * held and leaves word, the owner lets go, and the word is read by nobody
 * until the next tick - the drop this replaces, only rarer.
 *
 * Many nudges during one pass owe one pass, the coalescing HubNudge already
 * applies on its own end, so no peer is asked for more than the sweep a nudge
 * a second later would have caused. Only a nudge leaves word: the worker or
 * a screen finding a sweep running has nothing the pass in flight will not
 * read.
 */
internal class SweepGate {

    private val state = AtomicInteger(IDLE)

    /** True while someone holds the sweep, for the ring around the avatar. */
    val running: Boolean get() = state.get() != IDLE

    /**
     * Take the sweep, true for the caller that now owns it. A [nudged] caller
     * that finds it held leaves word that one more pass is owed.
     */
    fun claim(nudged: Boolean): Boolean {
        while (true) {
            when (state.get()) {
                IDLE -> if (state.compareAndSet(IDLE, RUNNING)) return true
                RUNNING -> if (!nudged || state.compareAndSet(RUNNING, OWED)) return false
                else -> return false
            }
        }
    }

    /**
     * The owner, at the end of a pass: true when a nudge left word, and the
     * owner keeps the sweep for one more pass; false when nothing is owed,
     * and the sweep is let go in the same step.
     */
    fun again(): Boolean {
        while (true) {
            when (state.get()) {
                OWED -> if (state.compareAndSet(OWED, RUNNING)) return true
                RUNNING -> if (state.compareAndSet(RUNNING, IDLE)) return false
                else -> return false
            }
        }
    }

    /** Let go after a pass that threw, forgetting anything owed: the next tick retries. */
    fun abandon() = state.set(IDLE)

    private companion object {
        const val IDLE = 0
        const val RUNNING = 1
        const val OWED = 2
    }
}

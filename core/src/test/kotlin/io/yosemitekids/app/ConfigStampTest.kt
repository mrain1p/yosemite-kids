package io.yosemitekids.app

import io.yosemitekids.app.data.BUDGET_SCOPE_SHARED
import io.yosemitekids.app.data.ConfigStamp
import io.yosemitekids.app.data.FamilyDay
import io.yosemitekids.app.data.Grant
import io.yosemitekids.app.data.Limits
import io.yosemitekids.app.data.PAUSE_UNTIL_RESUMED
import io.yosemitekids.app.data.PairingToken
import io.yosemitekids.app.data.Profile
import io.yosemitekids.app.data.SourceKind
import io.yosemitekids.app.data.SyncMeta
import io.yosemitekids.app.data.Whitelist
import io.yosemitekids.app.data.WhitelistEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId

/**
 * The three-way stamper.
 *
 * The case that matters most here is the one a reader would not think to look
 * for: a co-parent's channel arriving via `POST /config` while a parent has
 * Settings open. It is on disk (`previous`) and absent from what the editor
 * opened with (`base`), and reading that as a deletion would mint a durable,
 * propagating tombstone at the form's next autosave — quietly deleting a
 * channel nobody touched. See [stampedDoesNotTombstoneWhatItNeverSaw].
 */
class ConfigStampTest {

    private val T0 = 1_780_000_000_000L
    private val DAD = "a1b2c3d4"
    private val MUM = "99887766"

    private fun entry(id: String, label: String? = null) = WhitelistEntry(
        id = id,
        url = "https://www.youtube.com/channel/$id",
        label = label,
        kind = SourceKind.CHANNEL
    )

    /** A device's own pairing token — 32 hex, the shape PairingStore mints. */
    private val DEV = PairingToken("aa11bb22cc33dd44ee55ff6600112233")

    private fun config(
        sources: List<WhitelistEntry> = emptyList(),
        blocked: Set<String> = emptySet(),
        profiles: List<Profile> = emptyList(),
        limits: Limits = Limits(),
        sync: SyncMeta = SyncMeta.EMPTY,
        autoplay: Boolean = true,
        deviceProfiles: Map<PairingToken, String> = emptyMap(),
        devicePaused: Map<PairingToken, Long> = emptyMap()
    ) = Whitelist(
        sources = sources,
        blockedVideoIds = blocked,
        limits = limits,
        profiles = profiles,
        autoplayNext = autoplay,
        deviceProfiles = deviceProfiles,
        devicePaused = devicePaused,
        sync = sync
    )

    private fun stamp(
        previous: Whitelist,
        base: Whitelist,
        next: Whitelist,
        now: Long = T0,
        by: String = DAD,
        who: String = "Dad's phone"
    ) = ConfigStamp.stamped(previous, base, next, now, who, by)

    // --- what gets stamped ---------------------------------------------

    @Test
    fun onlyWhatChangedIsStamped() {
        val base = config(sources = listOf(entry("UCaaa")), limits = Limits(sessionMinutes = 45))
        val next = base.copy(limits = Limits(sessionMinutes = 30))

        val sync = stamp(base, base, next).config.sync
        assertEquals(
            "the untouched channel must not be restamped",
            setOf(ConfigStamp.LIM_RULES), sync.at.keys
        )
        assertEquals(T0, sync.at.getValue(ConfigStamp.LIM_RULES))
    }

    @Test
    fun anAddStampsTheChannelAndLogsIt() {
        val base = config()
        val next = config(sources = listOf(entry("UCaaa", "SciShow Kids")))

        val sync = stamp(base, base, next).config.sync
        assertEquals(setOf(ConfigStamp.src("UCaaa")), sync.at.keys)
        assertEquals(listOf("added SciShow Kids"), sync.log.map { it.text })
        assertEquals("Dad's phone", sync.log.first().who)
        assertEquals(DAD, sync.log.first().by)
    }

    @Test
    fun aSettingsToggleStampsTheGroupNotTheChannels() {
        val base = config(sources = listOf(entry("UCaaa")))
        val next = base.copy(autoplayNext = false)

        val sync = stamp(base, base, next).config.sync
        assertEquals(setOf(ConfigStamp.SETTINGS), sync.at.keys)
    }

    @Test
    fun aKidsPinIsItsOwnUnitSeparateFromTheirName() {
        // A credential riding inside an object. Without its own unit, fixing a
        // kid's name on a stale copy silently removes the code a co-parent set
        // an hour ago, and the picker then lets a sibling into that profile.
        val kid = Profile(id = "k1", name = "Leo")
        val base = config(profiles = listOf(kid))
        val next = config(profiles = listOf(kid.copy(pin = "1234")))

        val sync = stamp(base, base, next).config.sync
        assertEquals(setOf(ConfigStamp.kidPin("k1")), sync.at.keys)
    }

    @Test
    fun aKidsRulesWindowsAndPauseAreThreeSeparateUnits() {
        val kid = Profile(id = "k1", name = "Leo", limits = Limits(sessionMinutes = 45))
        val base = config(profiles = listOf(kid))
        val next = config(
            profiles = listOf(kid.copy(limits = Limits(sessionMinutes = 30, pausedUntilMillis = T0)))
        )

        val sync = stamp(base, base, next).config.sync
        assertEquals(
            setOf(ConfigStamp.kidRules("k1"), ConfigStamp.kidPause("k1")),
            sync.at.keys
        )
    }

    @Test
    fun sharingAKidsBudgetIsARulesEditAndNothingElse() {
        // The switch is a limits scalar, so it must stamp the unit the rest of
        // the rules ride and mint no unit of its own — a `budget|<kid>` would
        // slot into the table looking perfectly ordinary and give the family a
        // second thing to reconcile for the same edit.
        val kid = Profile(id = "k1", name = "Leo", limits = Limits(sessionMinutes = 45))
        val base = config(profiles = listOf(kid))
        val next = config(
            profiles = listOf(kid.copy(limits = kid.limits.copy(budgetScope = BUDGET_SCOPE_SHARED)))
        )

        val sync = stamp(base, base, next).config.sync
        assertEquals(setOf(ConfigStamp.kidRules("k1")), sync.at.keys)

        // And the family-wide default lands on lim.rules for the same reason.
        val famBase = config(limits = Limits(sessionMinutes = 45))
        val famNext = famBase.copy(limits = famBase.limits.copy(budgetScope = BUDGET_SCOPE_SHARED))
        assertEquals(
            setOf(ConfigStamp.LIM_RULES),
            stamp(famBase, famBase, famNext).config.sync.at.keys
        )
    }

    @Test
    fun cappingTheDayIsARulesEditAndNothingElse() {
        // Same contract as the scope below it, and the same trap: the cap is a
        // limits scalar, so it stamps the unit the rest of the rules ride. Left
        // out of ConfigStamp.sameRules it mints NOTHING, which is worse than a
        // spurious unit — the save looks clean and the new limit never leaves
        // the phone, so a parent sets ninety minutes and the television never
        // hears about it.
        val kid = Profile(id = "k1", name = "Leo", limits = Limits(sessionMinutes = 45))
        val base = config(profiles = listOf(kid))
        val next = config(profiles = listOf(kid.copy(limits = kid.limits.copy(weekdayMinutes = 90))))
        assertEquals(
            setOf(ConfigStamp.kidRules("k1")),
            stamp(base, base, next).config.sync.at.keys
        )

        // The weekend half is its own value on the same unit.
        val weekend = config(profiles = listOf(kid.copy(limits = kid.limits.copy(weekendMinutes = 120))))
        assertEquals(
            setOf(ConfigStamp.kidRules("k1")),
            stamp(base, base, weekend).config.sync.at.keys
        )

        // And the family-wide cap lands on lim.rules, for the same reason.
        val famBase = config(limits = Limits(sessionMinutes = 45))
        val famNext = famBase.copy(limits = famBase.limits.copy(weekdayMinutes = 60))
        assertEquals(
            setOf(ConfigStamp.LIM_RULES),
            stamp(famBase, famBase, famNext).config.sync.at.keys
        )
    }

    @Test
    fun aScopeThisBuildDoesNotKnowStillMovesTheStamp() {
        // Two values that both mean "count per device" here are still two
        // different parent choices. Comparing through Limits.sharesBudget
        // would mint nothing, and the newer one would never leave this phone.
        val base = config(limits = Limits(budgetScope = "school-nights"))
        val next = config(limits = Limits(budgetScope = "holidays"))
        assertEquals(setOf(ConfigStamp.LIM_RULES), stamp(base, base, next).config.sync.at.keys)
    }

    // --- deletes -------------------------------------------------------

    @Test
    fun freezingAScreenStampsItsOwnUnitAndNothingElse() {
        // The unit is dev.pause|<token>, split from dev|<token> for the reason
        // kid.pause is split from kid: one parent reassigning the lounge TV and
        // one turning it off are different edits, and on one unit the later
        // stamp would silently discard the other.
        //
        // And NOT `settings`, which is where the device assignment a few lines
        // away reports itself: a freeze is a daily action, far likelier to land
        // while a co-parent has the form open, and it already has units of
        // its own to resolve by.
        //
        // A kid the family has: an assignment to an id nobody holds is a stale
        // reference, and the stamper resolves those in whatever write meets them.
        val base = config(deviceProfiles = mapOf(DEV to "k1"), profiles = listOf(Profile(id = "k1", name = "Leo")))
        val frozen = base.copy(devicePaused = mapOf(DEV to T0 + 3_600_000))
        assertEquals(
            setOf(ConfigStamp.devPause(DEV.value)),
            stamp(base, base, frozen).config.sync.at.keys
        )
    }

    @Test
    fun resumingAScreenWritesATombstone() {
        // Without one, a co-parent whose phone still carries the freeze
        // re-asserts it on the next sweep: the screen a parent just turned back
        // on goes dark again, every quarter of an hour, for ever. Absence is the
        // resumed state, so absence needs the evidence.
        val frozen = config(devicePaused = mapOf(DEV to T0 + 3_600_000))
        val stamped = stamp(frozen, config(), frozen).config
        assertTrue(stamped.sync.at.containsKey(ConfigStamp.devPause(DEV.value)))

        val resumed = stamp(
            stamped, stamped, stamped.copy(devicePaused = emptyMap()), now = T0 + 1000
        ).config.sync
        assertNull(
            "keeping both would let the freeze satisfy its own causality check",
            resumed.at[ConfigStamp.devPause(DEV.value)]
        )
        assertEquals(T0 + 1000, resumed.gone.getValue(ConfigStamp.devPause(DEV.value)))
    }

    @Test
    fun aRemovalWritesATombstoneAndDropsTheStamp() {
        val base = config(sources = listOf(entry("UCaaa", "SciShow Kids")))
        val afterAdd = stamp(base, config(), base).config
        assertTrue(afterAdd.sync.at.containsKey(ConfigStamp.src("UCaaa")))

        val gone = stamp(afterAdd, afterAdd, afterAdd.copy(sources = emptyList()), now = T0 + 1000)
            .config.sync

        assertNull(
            "keeping both would let the unit satisfy its own causality check and come back",
            gone.at[ConfigStamp.src("UCaaa")]
        )
        assertEquals(T0 + 1000, gone.gone.getValue(ConfigStamp.src("UCaaa")))
        assertEquals(listOf("removed SciShow Kids"), gone.log.takeLast(1).map { it.text })
    }

    @Test
    fun aReAddKeepsItsTombstoneAndOutstampsIt() {
        // The tombstone is the evidence that this add came *after* the delete.
        // Clearing it — the shape SavedListStore.add uses — would make the
        // re-added channel vanish again on the next sweep, forever.
        val withIt = config(sources = listOf(entry("UCaaa")))
        val afterAdd = stamp(config(), config(), withIt).config
        val afterRemove = stamp(afterAdd, afterAdd, afterAdd.copy(sources = emptyList()), now = T0 + 1000).config
        val afterReAdd = stamp(
            afterRemove, afterRemove, afterRemove.copy(sources = listOf(entry("UCaaa"))),
            now = T0 + 2000
        ).config.sync

        val key = ConfigStamp.src("UCaaa")
        assertEquals(T0 + 2000, afterReAdd.at.getValue(key))
        assertEquals(
            "the tombstone must survive a re-add, not be cleared by it",
            T0 + 1000, afterReAdd.gone.getValue(key)
        )
        assertTrue("and the add must out-stamp it", afterReAdd.at.getValue(key) > afterReAdd.gone.getValue(key))
    }

    @Test
    fun stampedDoesNotTombstoneWhatItNeverSaw() {
        // Mum opened Settings holding one channel. While the form sat open,
        // Dad's push landed a second one on disk. Her next autosave must carry
        // his channel forward untouched — not delete it.
        val base = config(sources = listOf(entry("UCaaa")))
        val previous = config(sources = listOf(entry("UCaaa"), entry("UCbbb", "Dad's add")))
        val next = base.copy(autoplayNext = false)

        val out = stamp(previous, base, next, by = MUM, who = "Mum's phone").config

        assertEquals(
            "the co-parent's channel must survive an unrelated autosave",
            setOf("UCaaa", "UCbbb"), out.sources.map { it.id }.toSet()
        )
        assertFalse(
            "and must not be tombstoned",
            out.sync.gone.containsKey(ConfigStamp.src("UCbbb"))
        )
        assertEquals(setOf(ConfigStamp.SETTINGS), out.sync.at.keys)
    }

    @Test
    fun aBlockThatArrivedUnderTheOpenFormIsAlsoCarried() {
        val base = config(blocked = setOf("v1"))
        val previous = config(blocked = setOf("v1", "v2"))
        val next = base.copy(autoplayNext = false)

        val out = stamp(previous, base, next).config
        assertEquals(setOf("v1", "v2"), out.blockedVideoIds)
        assertFalse(out.sync.gone.containsKey(ConfigStamp.blk("v2")))
    }

    // --- a save that changes nothing, and the save after a carry ----------
    //
    // The form's contract with the stamper: after a save, the form adopts
    // the stamped result — carried units and all — as both its baseline and
    // its own state. These pin what that contract buys. Without it, a unit
    // the stamper carried sat in `base` and not in `next` on the very next
    // save, and the stamper — correctly, from what it was shown — read that
    // as the editor deleting it. A co-parent's channel that landed under an
    // open form was deleted by this phone's second tap.

    @Test
    fun aSaveThatChangesNothingMintsNothing() {
        val opened = config(sources = listOf(entry("UCaaa")), blocked = setOf("v1"))
        val onDisk = stamp(opened, config(), opened).config
        assertTrue(onDisk.sync.at.isNotEmpty())

        // The same document three ways: nothing on disk moved, the editor
        // touched nothing. A Push button does exactly this.
        val again = stamp(onDisk, onDisk, onDisk, now = T0 + 60_000).config

        assertEquals("no stamp may move", onDisk.sync.at, again.sync.at)
        assertEquals("no tombstone may appear", onDisk.sync.gone, again.sync.gone)
        assertEquals("no log line may be written", onDisk.sync.log, again.sync.log)
        assertEquals("docAt is the highest stamp carried, and none was minted", onDisk.sync.docAt, again.sync.docAt)
        assertEquals("and the document itself is unchanged", onDisk, again)
    }

    @Test
    fun aCarriedUnitIsNotTombstonedOnTheFollowingSave() {
        // Save 1: Dad's channel arrived under Mum's open form and is carried.
        val base = config(sources = listOf(entry("UCaaa")))
        val previous = config(sources = listOf(entry("UCaaa"), entry("UCbbb", "Dad's add")))
        val first = stamp(previous, base, base.copy(autoplayNext = false), by = MUM).config
        assertEquals(setOf("UCaaa", "UCbbb"), first.sources.map { it.id }.toSet())

        // Save 2: the form adopted `first` as its baseline AND its state, so
        // base and next both list Dad's channel. Then Mum taps something
        // unrelated.
        val second = stamp(first, first, first.copy(sponsorSkip = false), now = T0 + 1000, by = MUM).config

        assertTrue("the carried channel is still there", second.sources.any { it.id == "UCbbb" })
        assertFalse(
            "a channel nobody removed must not be tombstoned",
            second.sync.gone.containsKey(ConfigStamp.src("UCbbb"))
        )
        assertFalse(
            "and adopting it is not an add either — no stamp is minted for it",
            second.sync.at.containsKey(ConfigStamp.src("UCbbb"))
        )
        assertEquals(setOf(ConfigStamp.SETTINGS), second.sync.at.keys)
    }

    @Test
    fun aSectionTheEditorLeftAloneKeepsWhatDiskHolds() {
        // A co-parent's screening edit merged in under the open form. The
        // form's copy of `ai` is stale, but the editor never touched it, so
        // the disk's copy stands and no AI stamp is minted — every tap used
        // to re-mint it and write "changed screening" with nobody touching
        // screening.
        val opened = config(sources = listOf(entry("UCaaa")))
        val onDisk = opened.copy(ai = opened.ai.copy(rules = "no pranks", rulesVersion = 3))

        val out = stamp(onDisk, opened, opened.copy(autoplayNext = false)).config

        assertEquals("no pranks", out.ai.rules)
        assertEquals(3, out.ai.rulesVersion)
        assertFalse(out.sync.at.containsKey(ConfigStamp.AI))
        assertEquals(listOf("turned autoplay off"), out.sync.log.map { it.text })
    }

    @Test
    fun anUntouchedSettingsToggleKeepsWhatDiskHolds() {
        // The same rule for the loose scalars. `next.copy` alone wrote the
        // form's copy over a co-parent's merged-in toggle under the
        // co-parent's own stamp, and the next merge broke that tie by string
        // order.
        val opened = config(sources = listOf(entry("UCaaa")))
        val onDisk = opened.copy(sponsorSkip = false, showVideoAge = true)

        // The editor changed the blocked list, not the settings group.
        val out = stamp(onDisk, opened, opened.copy(blockedVideoIds = setOf("v1"))).config

        assertFalse("the co-parent's toggle stands", out.sponsorSkip)
        assertTrue(out.showVideoAge)
        assertFalse(out.sync.at.containsKey(ConfigStamp.SETTINGS))

        // And when the editor did change the group, theirs wins outright.
        val edited = stamp(onDisk, opened, opened.copy(showVideoAge = true)).config
        assertTrue("the editor's group, all of it", edited.sponsorSkip)
        assertTrue(edited.sync.at.containsKey(ConfigStamp.SETTINGS))
    }

    // --- a channel the editor left alone, or left half alone --------------
    //
    // The same rule one level down, for channels. The form's stale copy of a
    // channel used to be written over a co-parent's edit that landed under
    // the open form, under the co-parent's own stamp, and the next merge
    // settled that tie by string order: their restriction survived about
    // half the time.

    private val leo = Profile(id = "k1", name = "Leo")
    private val mia = Profile(id = "k2", name = "Mia")

    @Test
    fun anEditThatLandedUnderTheOpenFormIsKeptForAChannelTheEditorLeftAlone() {
        val coStamp = T0 + 5
        val opened = config(sources = listOf(entry("UCaaa")))
        val onDisk = opened.copy(
            sources = listOf(entry("UCaaa").copy(aiNote = "co")),
            sync = SyncMeta(docAt = coStamp, at = mapOf(ConfigStamp.src("UCaaa") to coStamp))
        )

        val out = stamp(onDisk, opened, opened.copy(autoplayNext = false), now = T0 + 10).config

        assertEquals("the co-parent's note stands", "co", out.sources.single().aiNote)
        assertEquals("under the co-parent's stamp", coStamp, out.sync.at[ConfigStamp.src("UCaaa")])
        assertFalse(out.sync.log.any { it.code.startsWith("src.") })
    }

    @Test
    fun aCosmeticEditKeepsTheRestrictionTheDiskHolds() {
        val opened = config(sources = listOf(entry("UCaaa")), profiles = listOf(leo, mia))
        val onDisk = opened.copy(sources = listOf(entry("UCaaa").copy(profileIds = setOf("k2"))))
        val next = opened.copy(sources = listOf(entry("UCaaa").copy(timeMultiplierPercent = 50)))

        val out = stamp(onDisk, opened, next).config

        val x = out.sources.single()
        assertEquals("the co-parent's restriction survives a cosmetic tap", setOf("k2"), x.profileIds)
        assertEquals("and the tap lands", 50, x.timeMultiplierPercent)
        assertEquals(T0, out.sync.at[ConfigStamp.src("UCaaa")])
    }

    @Test
    fun aRestrictionEditStillReplacesTheDisksList() {
        val opened = config(sources = listOf(entry("UCaaa")), profiles = listOf(leo, mia))
        val onDisk = opened.copy(sources = listOf(entry("UCaaa").copy(profileIds = setOf("k2"))))
        val next = opened.copy(sources = listOf(entry("UCaaa").copy(profileIds = setOf("k1"))))

        assertEquals(setOf("k1"), stamp(onDisk, opened, next).config.sources.single().profileIds)
    }

    @Test
    fun anUnreadableDiskLosesNothingTheFormHolds() {
        // ConfigStore reads a file it cannot parse as an empty Whitelist, so
        // the form is the only copy of every channel in it, edited or not.
        val opened = config(sources = listOf(entry("UCaaa").copy(aiNote = "mine"), entry("UCbbb")), profiles = listOf(leo))
        val next = opened.copy(sources = listOf(entry("UCaaa").copy(aiNote = "mine, edited"), entry("UCbbb")))

        val out = stamp(Whitelist(emptyList(), emptySet()), opened, next).config

        assertEquals(next.sources, out.sources)
    }

    @Test
    fun aKidRemovedByTheEditorTombstonesEveryUnitOfTheirs() {
        val kid = Profile(id = "k1", name = "Leo", pin = "1234")
        val base = config(profiles = listOf(kid))
        val out = stamp(base, base, config()).config.sync

        assertTrue(out.gone.containsKey(ConfigStamp.kid("k1")))
        assertTrue(out.gone.containsKey(ConfigStamp.kidPin("k1")))
        assertTrue(out.gone.containsKey(ConfigStamp.kidRules("k1")))
        assertTrue(out.gone.containsKey(ConfigStamp.kidWindows("k1")))
    }

    // --- the clock -----------------------------------------------------

    @Test
    fun stampNeverGoesBackwardsFromDocAt() {
        // A TV that boots after a power cut with a 2019 clock otherwise loses
        // every unit it touches until someone notices the date.
        val previous = config(sync = SyncMeta(docAt = T0 + 60_000))
        val base = previous
        val next = previous.copy(autoplayNext = false)

        val out = stamp(previous, base, next, now = T0 - 999_999_999L).config.sync
        assertEquals(T0 + 60_001, out.at.getValue(ConfigStamp.SETTINGS))
        assertEquals(T0 + 60_001, out.docAt)
    }

    @Test
    fun aFutureDocAtRecordsAClockNoticeAndStillMintsHigher() {
        val previous = config(
            sync = SyncMeta(docAt = T0 + ConfigStamp.CLOCK_SKEW_MAX_MS + 60_000)
        )
        val next = previous.copy(autoplayNext = false)

        val result = stamp(previous, previous, next, now = T0)
        assertTrue("a wildly future document must be reported", result.clockLooksWrong)
        assertTrue(
            "and the parent must still be able to win their edit",
            result.config.sync.at.getValue(ConfigStamp.SETTINGS) > previous.sync.docAt
        )
    }

    @Test
    fun anOrdinaryClockRaisesNoNotice() {
        val previous = config(sync = SyncMeta(docAt = T0 - 1000))
        val result = stamp(previous, previous, previous.copy(autoplayNext = false))
        assertFalse(result.clockLooksWrong)
    }

    @Test
    fun theLogShowsTheRawClockEvenWhenTheStampIsForcedForward() {
        // shownAt exists so a forced-monotonic stamp is never rendered to a
        // parent as a fictional time.
        val previous = config(sync = SyncMeta(docAt = T0 + 60_000))
        val out = stamp(previous, previous, previous.copy(autoplayNext = false), now = T0)
            .config.sync.log.last()
        assertEquals(T0 + 60_001, out.at)
        assertTrue("the displayed time is the minting device's own", out.shownAt >= out.at)
    }

    // --- the log -------------------------------------------------------

    @Test
    fun aBurstCoalescesIntoOneLogLine() {
        var c = config()
        // Three channel adds from one phone inside the coalesce window.
        c = stamp(c, c, c.copy(sources = listOf(entry("UCa", "A"))), now = T0).config
        c = stamp(c, c, c.copy(sources = c.sources + entry("UCb", "B")), now = T0 + 1000).config
        c = stamp(c, c, c.copy(sources = c.sources + entry("UCc", "C")), now = T0 + 2000).config

        assertEquals(1, c.sync.log.size)
        assertEquals("added C", c.sync.log.first().text)
    }

    @Test
    fun anEditPastTheWindowStartsANewLine() {
        var c = config()
        c = stamp(c, c, c.copy(sources = listOf(entry("UCa", "A"))), now = T0).config
        c = stamp(
            c, c, c.copy(sources = c.sources + entry("UCb", "B")),
            now = T0 + ConfigStamp.LOG_COALESCE_MS + 1
        ).config

        assertEquals(listOf("added A", "added B"), c.sync.log.map { it.text })
    }

    @Test
    fun twoDevicesWithTheSameModelNameDoNotCoalesce() {
        // Both parents carry a Pixel 7 Pro, so `who` is identical. Coalescing
        // on the display name would have Mum's line silently replace Dad's,
        // destroying the attribution the log exists to provide.
        var c = config()
        c = stamp(
            c, c, c.copy(sources = listOf(entry("UCa", "A"))),
            now = T0, by = DAD, who = "Pixel 7 Pro"
        ).config
        c = stamp(
            c, c, c.copy(sources = c.sources + entry("UCb", "B")),
            now = T0 + 1000, by = MUM, who = "Pixel 7 Pro"
        ).config

        assertEquals(listOf("added A", "added B"), c.sync.log.map { it.text })
        assertEquals(listOf(DAD, MUM), c.sync.log.map { it.by })
    }

    @Test
    fun differentKindsOfEditDoNotCoalesceEither() {
        var c = config()
        c = stamp(c, c, c.copy(sources = listOf(entry("UCa", "A"))), now = T0).config
        c = stamp(c, c, c.copy(autoplayNext = false), now = T0 + 1000).config
        assertEquals(listOf("added A", "turned autoplay off"), c.sync.log.map { it.text })
    }

    @Test
    fun theLogIsCapped() {
        var c = config()
        // Alternating devices so nothing coalesces, spaced past the window.
        repeat(SyncMeta.MAX_LOG + 10) { i ->
            c = stamp(
                c, c, c.copy(sources = c.sources + entry("UC$i", "Ch$i")),
                now = T0 + (i + 1L) * (ConfigStamp.LOG_COALESCE_MS + 1),
                by = if (i % 2 == 0) DAD else MUM
            ).config
        }
        assertEquals(SyncMeta.MAX_LOG, c.sync.log.size)
        assertEquals("added Ch${SyncMeta.MAX_LOG + 9}", c.sync.log.last().text)
    }

    @Test
    fun aLogLineCarriesNoValueOnlyADescription() {
        // The Change record has no value field at all, which is a stronger
        // guarantee than filtering credentials out of one: there is nowhere for
        // an API key or a PIN to sit.
        val fields = io.yosemitekids.app.data.ConfigMerge.Change::class.java.declaredFields.map { it.name }
        assertFalse(fields.any { it.contains("value", ignoreCase = true) })
        assertFalse(fields.any { it.contains("key", ignoreCase = true) })
    }

    // --- pruning -------------------------------------------------------

    @Test
    fun pruningRaisesTheFloorByWhateverItDrops() {
        val gone = (1..SyncMeta.MAX_TOMBSTONES + 5).associate {
            ConfigStamp.src("UC$it") to T0 + it
        }
        val pruned = ConfigStamp.prune(SyncMeta(gone = gone))

        assertEquals(SyncMeta.MAX_TOMBSTONES, pruned.gone.size)
        assertEquals(
            "the newest tombstone dropped becomes the floor, so its subject still cannot return",
            T0 + 5, pruned.floor.getValue("src")
        )
        assertTrue("and the newest survive", pruned.gone.containsKey(ConfigStamp.src("UC${SyncMeta.MAX_TOMBSTONES + 5}")))
    }

    @Test
    fun pruningIsANoOpUnderTheCap() {
        val sync = SyncMeta(gone = mapOf(ConfigStamp.src("UCa") to T0))
        assertEquals(sync, ConfigStamp.prune(sync))
    }

    @Test
    fun aFloorOnlyEverRises() {
        val gone = (1..SyncMeta.MAX_TOMBSTONES + 2).associate { ConfigStamp.src("UC$it") to T0 + it }
        val pruned = ConfigStamp.prune(
            SyncMeta(gone = gone, floor = mapOf("src" to T0 + 9_999_999))
        )
        assertEquals(T0 + 9_999_999, pruned.floor.getValue("src"))
    }

    // --- refresh ---------------------------------------------------------

    @Test
    fun aRefreshMovesAStampWithoutAChange() {
        val base = config(
            sources = listOf(entry("UCaaa")),
            sync = SyncMeta(docAt = T0, at = mapOf(ConfigStamp.MASTER to T0, ConfigStamp.src("UCaaa") to T0))
        ).copy(masterDeviceToken = MUM)
        val out = ConfigStamp.stamped(base, base, base, T0 + 10, "hub", DAD, refresh = setOf(ConfigStamp.MASTER)).config
        assertEquals(T0 + 10, out.sync.at.getValue(ConfigStamp.MASTER))
        assertEquals("the untouched channel keeps its stamp", T0, out.sync.at.getValue(ConfigStamp.src("UCaaa")))
        assertEquals("docAt follows the mint", T0 + 10, out.sync.docAt)
        assertEquals("the value itself is unchanged", MUM, out.masterDeviceToken)
        assertEquals(base.sources, out.sources)
    }

    @Test
    fun withoutARefreshAnUnchangedDocumentIsLeftAlone() {
        val base = config(sync = SyncMeta(docAt = T0, at = mapOf(ConfigStamp.MASTER to T0))).copy(masterDeviceToken = MUM)
        val out = ConfigStamp.stamped(base, base, base, T0 + 10, "hub", DAD).config
        assertEquals(T0, out.sync.at.getValue(ConfigStamp.MASTER))
        assertEquals(T0, out.sync.docAt)
    }

    // --- a grant's day ---------------------------------------------------

    /**
     * A grant is dated by the family's day (`UsageSync.today` on the phone
     * that made it), so the write that adds it must judge expiry by that same
     * day. At 22:00 on the 5th in Los Angeles it is already the 6th in
     * Auckland: a parent's phone in Auckland that judged by its own day
     * tombstoned the grant it had just dated, in the same write, and no
     * device ever saw the minutes. `ConfigStore` hands the stamper the
     * family's day for that reason.
     */
    @Test
    fun aGrantDatedByTheHomeDaySurvivesItsOwnSave() {
        val phone = ZoneId.of("Pacific/Auckland")
        val tap = 1_788_670_800_000L // 2026-09-06 05:00 UTC
        val before = config().copy(homeZone = "America/Los_Angeles")
        val date = FamilyDay.of(tap, FamilyDay.zoneOf(before.homeZone, phone))
        assertEquals("the family's day, not the phone's", "2026-09-05", date)
        val tapped = before.copy(grants = listOf(Grant("aaaa0001", null, date, 15, tap)))

        val familyDay = FamilyDay.of(tap, FamilyDay.zoneOf(tapped.homeZone, phone))
        val kept = ConfigStamp.stamped(before, before, tapped, tap, "Mum's phone", MUM, today = familyDay).config
        assertEquals(listOf("aaaa0001"), kept.grants.map { it.id })
        assertFalse(ConfigStamp.grant("aaaa0001") in kept.sync.gone)
        assertEquals(tap, kept.sync.at[ConfigStamp.grant("aaaa0001")])

        // The phone's own day, which is what the stamper used to be handed.
        val lost = ConfigStamp.stamped(
            before, before, tapped, tap, "Mum's phone", MUM, today = FamilyDay.of(tap, phone)
        ).config
        assertTrue(lost.grants.isEmpty())
        assertEquals(tap, lost.sync.gone[ConfigStamp.grant("aaaa0001")])
    }

    // --- what the change feed says ---------------------------------------

    @Test
    fun oneLinePerSettingThatMoved() {
        val c = config()
        val out = stamp(c, c, c.copy(autoplayNext = false, qualityTv = 720)).config
        assertEquals(listOf("turned autoplay off", "set TV picture quality to 720p"), out.sync.log.map { it.text })
        assertEquals(listOf("settings.autoplay", "settings.qualityTv"), out.sync.log.map { it.code })
        assertTrue("still one stamp for the unit", out.sync.at.containsKey(ConfigStamp.SETTINGS))
    }

    @Test
    fun aBurstOnOneSwitchIsOneLine() {
        var c = config()
        c = stamp(c, c, c.copy(autoplayNext = false), now = T0).config
        c = stamp(c, c, c.copy(autoplayNext = true), now = T0 + 60_000).config
        assertEquals(listOf("turned autoplay on"), c.sync.log.map { it.text })
    }

    @Test
    fun aSecondSwitchIsNotSwallowed() {
        // Under one shared code the coalescer kept only the later line, so
        // the feed would have said quality changed and never that autoplay did.
        var c = config()
        c = stamp(c, c, c.copy(autoplayNext = false), now = T0).config
        c = stamp(c, c, c.copy(qualityPhone = 480), now = T0 + 60_000).config
        assertEquals(
            listOf("turned autoplay off", "set phone picture quality to 480p"),
            c.sync.log.map { it.text }
        )
    }

    @Test
    fun aPauseOnlyEditNamesThePause() {
        val emma = Profile(id = "k1", name = "Emma")
        val c = config(profiles = listOf(emma))
        val paused = c.copy(profiles = listOf(emma.copy(limits = emma.limits.copy(pausedUntilMillis = PAUSE_UNTIL_RESUMED))))
        val out = stamp(c, c, paused).config
        assertEquals(listOf("turned off Emma's watching until a grown-up turns it back on"), out.sync.log.map { it.text })
        assertEquals(listOf(ConfigStamp.kidPause("k1")), out.sync.log.map { it.code })
    }

    @Test
    fun aPauseWithARenameSaysBoth() {
        val emma = Profile(id = "k1", name = "Emma")
        val c = config(profiles = listOf(emma))
        val next = c.copy(profiles = listOf(emma.copy(name = "Em", limits = emma.limits.copy(pausedUntilMillis = T0 + 3_600_000))))
        assertEquals(
            listOf("turned off Em's watching until midnight", "changed Em's settings"),
            stamp(c, c, next).config.sync.log.map { it.text }
        )
    }

    @Test
    fun twoKidsPausedInARowKeepTwoLines() {
        // The root's two cards, one after the other: each pause is its own
        // unit's line, so the second does not fold the first away.
        val emma = Profile(id = "k1", name = "Emma")
        val leo = Profile(id = "k2", name = "Leo")
        var c = config(profiles = listOf(emma, leo))
        fun pause(w: Whitelist, id: String) = w.copy(profiles = w.profiles.map {
            if (it.id == id) it.copy(limits = it.limits.copy(pausedUntilMillis = T0 + 3_600_000)) else it
        })
        c = stamp(c, c, pause(c, "k1"), now = T0).config
        c = stamp(c, c, pause(c, "k2"), now = T0 + 30_000).config
        assertEquals(
            listOf("turned off Emma's watching until midnight", "turned off Leo's watching until midnight"),
            c.sync.log.map { it.text }
        )
    }

    @Test
    fun theFamilyPauseNamesItself() {
        val c = config()
        val paused = stamp(c, c, c.copy(limits = c.limits.copy(pausedUntilMillis = T0 + 3_600_000))).config
        assertEquals(listOf("turned off everyone's watching until midnight"), paused.sync.log.map { it.text })
        assertEquals(listOf(ConfigStamp.LIM_PAUSE), paused.sync.log.map { it.code })
        val ruled = stamp(c, c, c.copy(limits = c.limits.copy(sessionMinutes = 30))).config
        assertEquals(listOf("changed everyone's rules"), ruled.sync.log.map { it.text })
    }
}

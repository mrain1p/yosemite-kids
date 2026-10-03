package io.yosemitekids.app

import io.yosemitekids.app.data.ConfigJson
import io.yosemitekids.app.data.ConfigMerge
import io.yosemitekids.app.data.ConfigStamp
import io.yosemitekids.app.data.KidRefs
import io.yosemitekids.app.data.PairingToken
import io.yosemitekids.app.data.Profile
import io.yosemitekids.app.data.SourceKind
import io.yosemitekids.app.data.SyncMeta
import io.yosemitekids.app.data.Whitelist
import io.yosemitekids.app.data.WhitelistEntry
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A kid who is gone, resolved one way.
 *
 * There were three: the merge wrote the [KidRefs.PROFILE_NONE] sentinel, the
 * console kept the stale id, and the phone's autosave intersected the list
 * down to EMPTY - which means everyone - on the first tap after the merge, and
 * won. Now [KidRefs.scrub] is the rule, and exactly two traversals call it:
 * `ConfigStamp.stamped` through `Whitelist.withKidRefsTo`, on every write on
 * every face, and `ConfigMerge.scrubReferences`, its JSON twin after every
 * merge. These pin the rule, both callers, and that the two agree.
 */
class DeletedKidTest {

    private val T0 = 1_780_000_000_000L
    private val leo = Profile(id = "k1", name = "Leo")
    private val mia = Profile(id = "k2", name = "Mia")

    private fun entry(id: String, kids: Set<String> = emptySet(), label: String? = null) = WhitelistEntry(
        id = id,
        url = "https://www.youtube.com/channel/$id",
        label = label,
        kind = SourceKind.CHANNEL,
        profileIds = kids
    )

    private fun stamp(previous: Whitelist, base: Whitelist, next: Whitelist, now: Long = T0) =
        ConfigStamp.stamped(previous, base, next, now, "Mum's phone", "99887766").config

    private fun source(w: Whitelist, id: String) = w.sources.single { it.id == id }

    // --- the rule ------------------------------------------------------

    @Test
    fun aListThatLosesItsLastKidBecomesTheSentinelNeverEveryone() {
        assertEquals(setOf(KidRefs.PROFILE_NONE), KidRefs.scrub(setOf("k1"), setOf("k2")))
    }

    @Test
    fun everyoneStaysEveryone() {
        assertTrue(KidRefs.scrub(emptySet(), setOf("k1")).isEmpty())
        assertTrue("and with no kids at all", KidRefs.scrub(emptySet(), emptySet()).isEmpty())
    }

    @Test
    fun aListKeepsTheKidsWhoAreLeft() {
        assertEquals(setOf("k2"), KidRefs.scrub(setOf("k1", "k2"), setOf("k2")))
    }

    @Test
    fun theSentinelIsAFixedPointAndAPickedKidReplacesIt() {
        assertEquals(setOf(KidRefs.PROFILE_NONE), KidRefs.scrub(setOf(KidRefs.PROFILE_NONE), setOf("k1")))
        // What the console sends when a parent picks a kid for a reserved
        // channel: the sentinel it was drawn from, plus the kid.
        assertEquals(setOf("k1"), KidRefs.scrub(setOf(KidRefs.PROFILE_NONE, "k1"), setOf("k1")))
    }

    // --- the stamper: every write, every face ---------------------------

    @Test
    fun theStamperResolvesAKidTheFormRemoved() {
        val opened = Whitelist(
            sources = listOf(entry("UCx", setOf("k1"), "Teen gaming"), entry("UCy", setOf("k1", "k2"))),
            blockedVideoIds = emptySet(),
            profiles = listOf(leo, mia),
            blockedFor = mapOf("v1" to setOf("k1"))
        )
        // The form's shape: the kid list without Leo, every other list as it
        // was - the form no longer scrubs anything itself.
        val out = stamp(opened, opened, opened.copy(profiles = listOf(mia)))

        assertEquals(
            "hidden from every kid, not widened to everyone",
            setOf(KidRefs.PROFILE_NONE), source(out, "UCx").profileIds
        )
        assertEquals(setOf("k2"), source(out, "UCy").profileIds)
        assertEquals("the conversion is this save's own stamped edit", T0, out.sync.at[ConfigStamp.src("UCx")])
        assertTrue(out.sync.log.any { it.code == "src.edit" })
        assertTrue("Leo's ruling goes with him, tombstoned", out.sync.gone.containsKey(ConfigStamp.forKid("v1", "k1")))
        assertTrue(out.blockedFor.isEmpty())
    }

    @Test
    fun theStamperResolvesAKidAConsolePatchDropped() {
        // HubStore.edit's shape: previous and base are the document as it
        // stands, next is the patch applied - here the kid list without Leo
        // and nothing else, which is what the console sends.
        val current = Whitelist(
            sources = listOf(entry("UCx", setOf("k1"))),
            blockedVideoIds = emptySet(),
            profiles = listOf(leo, mia),
            deviceProfiles = mapOf(PairingToken("tv-token") to "k1")
        )
        val out = stamp(current, current, current.copy(profiles = listOf(mia)))

        assertEquals(setOf(KidRefs.PROFILE_NONE), source(out, "UCx").profileIds)
        assertTrue("a device dedicated to Leo is shared again", out.deviceProfiles.isEmpty())
        assertTrue(out.sync.gone.containsKey(ConfigStamp.dev("tv-token")))
    }

    @Test
    fun aLaterUnrelatedSaveLeavesAReservedChannelAlone() {
        // The regression: a reserved channel turned into everyone 1.5 s after
        // the merge reserved it, on whatever the parent tapped next.
        val reservedAt = T0 - 60_000
        val onDisk = Whitelist(
            sources = listOf(entry("UCx", setOf(KidRefs.PROFILE_NONE))),
            blockedVideoIds = emptySet(),
            profiles = listOf(mia),
            sync = SyncMeta(docAt = reservedAt, at = mapOf(ConfigStamp.src("UCx") to reservedAt))
        )
        val out = stamp(onDisk, onDisk, onDisk.copy(autoplayNext = false))

        assertEquals(setOf(KidRefs.PROFILE_NONE), source(out, "UCx").profileIds)
        assertEquals(reservedAt, out.sync.at[ConfigStamp.src("UCx")])
        assertFalse(out.sync.log.any { it.code.startsWith("src.") })
    }

    @Test
    fun aCarriedChannelThatNamesARemovedKidIsReservedToo() {
        // A co-parent restricted a channel to Leo under the open form, and
        // this parent then removed Leo. The carried channel is resolved in the
        // same write, unstamped, exactly as the merge would resolve it.
        val opened = Whitelist(sources = emptyList(), blockedVideoIds = emptySet(), profiles = listOf(leo, mia))
        val onDisk = opened.copy(sources = listOf(entry("UCy", setOf("k1"))))
        val out = stamp(onDisk, opened, opened.copy(profiles = listOf(mia)))

        assertEquals(setOf(KidRefs.PROFILE_NONE), source(out, "UCy").profileIds)
        assertFalse("carried, never stamped by this save", out.sync.at.containsKey(ConfigStamp.src("UCy")))
    }

    @Test
    fun aCoParentsNarrowerListUnderTheFormSurvivesTheKidsDeletion() {
        // Mum's form opened with UCx for Leo and Mia. Dad took Mia off it on
        // his phone and the merge put that on Mum's disk; Mum then deleted
        // Leo. Read off the scrubbed form, the delete made UCx look edited,
        // and the form's stale list minus Leo - Mia - went out over Dad's.
        val opened = Whitelist(
            sources = listOf(entry("UCx", setOf("k1", "k2"))),
            blockedVideoIds = emptySet(),
            profiles = listOf(leo, mia)
        )
        val onDisk = opened.copy(sources = listOf(entry("UCx", setOf("k1"))))
        val out = stamp(onDisk, opened, opened.copy(profiles = listOf(mia)))

        assertEquals(
            "Dad's list resolved by the delete - Reserved, never Mum's stale list minus Leo",
            setOf(KidRefs.PROFILE_NONE), source(out, "UCx").profileIds
        )
    }

    @Test
    fun aKidListTheEditorChangedStillWinsWhenTheyAlsoDeleteAKid() {
        // The other side of the same line: a list this parent did change is
        // their edit, with or without a delete in the same save, and it is
        // the later word over the co-parent's.
        val opened = Whitelist(
            sources = listOf(entry("UCx", setOf("k1", "k2"))),
            blockedVideoIds = emptySet(),
            profiles = listOf(leo, mia)
        )
        val onDisk = opened.copy(sources = listOf(entry("UCx", setOf("k1"))))
        val out = stamp(onDisk, opened, opened.copy(
            profiles = listOf(mia),
            sources = listOf(entry("UCx", setOf("k2")))
        ))

        assertEquals(setOf("k2"), source(out, "UCx").profileIds)
        assertEquals("stamped, so it travels", T0, out.sync.at[ConfigStamp.src("UCx")])
    }

    @Test
    fun aKidWhoArrivedUnderTheOpenFormKeepsTheirChannels() {
        // The other half of "the kids this write ends with": a kid a co-parent
        // added while the form sat open is carried by the stamper, so the
        // channel restricted to them must not be reserved by this save.
        val opened = Whitelist(sources = emptyList(), blockedVideoIds = emptySet(), profiles = listOf(mia))
        val onDisk = opened.copy(profiles = listOf(mia, leo), sources = listOf(entry("UCy", setOf("k1"))))
        val out = stamp(onDisk, opened, opened.copy(autoplayNext = false))

        assertEquals(setOf("k1"), source(out, "UCy").profileIds)
        assertEquals(setOf("k1", "k2"), out.profiles.map { it.id }.toSet())
    }

    // --- the two traversals agree ---------------------------------------

    @Test
    fun theMergeAndTheStamperResolveADeletedKidAlike() {
        val w = Whitelist(
            sources = listOf(
                entry("UCa", setOf("k1")),
                entry("UCb", setOf("k1", "k2")),
                entry("UCc"),
                entry("UCd", setOf(KidRefs.PROFILE_NONE)),
                entry("UCe", setOf(KidRefs.PROFILE_NONE, "k2"))
            ),
            blockedVideoIds = emptySet(),
            profiles = listOf(mia),
            blockedFor = mapOf("v1" to setOf("k1"), "v2" to setOf("k1", "k2")),
            allowedFor = mapOf("v3" to setOf("k1"), "v4" to setOf("k2")),
            deviceProfiles = mapOf(PairingToken("t1") to "k1", PairingToken("t2") to "k2")
        )
        val root = JSONObject(ConfigJson.toJson(w))
        ConfigMerge.scrubReferences(root)
        val merged = ConfigJson.fromJson(root.toString())
        val stamped = w.withKidRefsTo(w.profiles.map { it.id }.toSet())

        assertEquals(merged.sources, stamped.sources)
        assertEquals(merged.blockedFor, stamped.blockedFor)
        assertEquals(merged.allowedFor, stamped.allowedFor)
        assertEquals(merged.deviceProfiles, stamped.deviceProfiles)
        // And what they agree on is the rule, not a shared mistake.
        assertEquals(setOf(KidRefs.PROFILE_NONE), stamped.sources.single { it.id == "UCa" }.profileIds)
        assertEquals(setOf("k2"), stamped.sources.single { it.id == "UCe" }.profileIds)
        assertTrue(stamped.sources.single { it.id == "UCc" }.profileIds.isEmpty())
    }

    @Test
    fun aDocumentWithNoStaleKidIsReturnedAsItIs() {
        val w = Whitelist(
            sources = listOf(entry("UCa", setOf("k2")), entry("UCb")),
            blockedVideoIds = emptySet(),
            profiles = listOf(mia),
            blockedFor = mapOf("v1" to setOf("k2"))
        )
        assertTrue(w.withKidRefsTo(setOf("k2")) === w)
    }

    @Test
    fun aFamilyWithNoKidsHasNothingReserved() {
        val w = Whitelist(sources = listOf(entry("UCx", setOf(KidRefs.PROFILE_NONE))), blockedVideoIds = emptySet())
        assertTrue(w.reservedSources().isEmpty())
        assertEquals(listOf("UCx"), w.copy(profiles = listOf(mia)).reservedSources().map { it.id })
    }
}

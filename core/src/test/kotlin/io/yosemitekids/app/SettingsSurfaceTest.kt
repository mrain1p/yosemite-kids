package io.yosemitekids.app

import io.yosemitekids.app.data.AiConfig
import io.yosemitekids.app.data.ConfigJson
import io.yosemitekids.app.data.ControlKind
import io.yosemitekids.app.data.Limits
import io.yosemitekids.app.data.SettingsControl
import io.yosemitekids.app.data.SettingsSurface
import io.yosemitekids.app.data.Where
import io.yosemitekids.app.data.Whitelist
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The settings manifest, held to the two things a browser and a Compose screen
 * both bet on: that a control id means one control, and that the path a
 * control claims to write is a real place in the config.
 *
 * Guard 26 checks the same shape by reading the source, which is what lets CI
 * run it with no Gradle. This checks it against the actual classes: a rename
 * that a regex would still match — `sessionMinutes` to `sessionMins` in a file
 * the guard scans differently — fails here.
 */
class SettingsSurfaceTest {

    private val controls = SettingsSurface.controls

    @Test
    fun everyControlIdIsUnique() {
        // An id is how the phone asks for a control's words and how the guard
        // finds the hub's card for it. Two controls sharing one means
        // whichever is declared first answers for both, and the second is
        // rendered nowhere while every check reports it present.
        val duplicates = controls.map { it.id }
            .groupingBy { it }.eachCount()
            .filterValues { it > 1 }
            .keys
        assertEquals("duplicate control ids", emptySet<String>(), duplicates)
    }

    @Test
    fun everyControlWritesARealProperty() {
        controls.filter { it.writes.isNotEmpty() }.forEach { c ->
            assertTrue(
                "${c.id} writes \"${c.writes}\", which is not a property of " +
                    "Whitelist/Limits/AiConfig",
                resolves(c.writes)
            )
        }
    }

    @Test
    fun everyExemptionNamesARealProperty() {
        // A stale exemption is worse than none: it silently absolves a field
        // that no longer exists while the field that replaced it goes
        // unclaimed.
        SettingsSurface.NOT_A_CONTROL.forEach { (path, why) ->
            assertTrue("NOT_A_CONTROL names \"$path\", which is not a property", resolves(path))
            assertTrue("NOT_A_CONTROL[\"$path\"] has no reason", why.isNotBlank())
        }
    }

    @Test
    fun everyConfigLeafIsClaimedExactlyOnce() {
        // The whole point of the manifest, stated as a value: a field with
        // nothing to set it is a field a parent cannot reach on either face,
        // and it fails here on the day it is added rather than in a support
        // message six months later.
        val claimed = controls.mapNotNull { it.writes.ifEmpty { null } }
        val twice = claimed.groupingBy { it }.eachCount().filterValues { it > 1 }.keys
        assertEquals("two controls write the same field", emptySet<String>(), twice)

        val covered = claimed.toSet() + SettingsSurface.NOT_A_CONTROL.keys
        val missing = leaves().filterNot { it in covered }
        assertEquals(
            "these config fields have no control and no recorded exemption",
            emptyList<String>(), missing
        )
    }

    @Test
    fun aControlOnOneFaceOnlySaysWhy() {
        controls.filter { it.where != Where.BOTH }.forEach {
            assertTrue("${it.id} is ${it.where} with no why", it.why.isNotBlank())
        }
    }

    @Test
    fun everyControlSaysWhichKidFacesObeyIt() {
        // honouredBy is required by the compiler; what it cannot hold is the
        // vocabulary, and that a gap carries its reason. A face spelled
        // "browser" would be a face no guard reads.
        controls.forEach { c ->
            assertTrue(
                "${c.id} names a face that is not a kid face: ${c.honouredBy}",
                SettingsSurface.KID_FACES.containsAll(c.honouredBy)
            )
            assertEquals("${c.id} names a face twice", c.honouredBy.distinct(), c.honouredBy)
            if (c.honouredBy.size < SettingsSurface.KID_FACES.size) {
                assertTrue(
                    "${c.id} is obeyed by ${c.honouredBy.ifEmpty { listOf("no kid face") }} and says nothing about why",
                    c.honourWhy.isNotBlank()
                )
            }
        }
    }

    @Test
    fun parentOnlyIsTheScreenersConnectionAndNothingElse() {
        // The cheap way out of "say which kid faces obey it" is to say none.
        // Pinned, so a kid-facing control filed as parent-only fails here as
        // well as at the gate. The fourth is which phone pays to screen the
        // hub's catalogue: a child meets only the verdicts, which ai-enabled
        // declares.
        assertEquals(
            setOf("ai-base-url", "ai-model", "ai-api-key", "ai-hub-catalogue"),
            controls.filter { it.honouredBy.isEmpty() }.map { it.id }.toSet()
        )
    }

    @Test
    fun aSharedRuleIsNamedForTheBrowser() {
        // honouredVia is how guard 69 finds the browser obeying a control
        // through the phone's own function, so it is a name the guard can
        // look for: one object, one function, and only on a control the
        // browser is said to obey.
        val shape = Regex("[A-Z][A-Za-z0-9]*[.][a-z][A-Za-z0-9]*")
        controls.filter { it.honouredVia.isNotEmpty() }.forEach { c ->
            c.honouredVia.forEach { via ->
                assertTrue("${c.id}: \"$via\" is not Object.function", shape.matches(via))
            }
            assertTrue(
                "${c.id} names a shared rule for the browser and does not say the browser obeys it",
                SettingsSurface.FACE_WEB in c.honouredBy
            )
        }
    }

    @Test
    fun aControlTheBrowserObeysWithoutAFieldNamesItsRule() {
        // With no field to find on the hub's kid path, the rule is the only
        // thing that can show the browser obeying it (kid-web-password: the
        // door's KidPassword.verify).
        controls.filter { SettingsSurface.FACE_WEB in it.honouredBy && it.writes.isEmpty() }.forEach {
            assertTrue("${it.id} writes no field and names no shared rule", it.honouredVia.isNotEmpty())
        }
    }

    @Test
    fun aGenericControlsJsonPathLandsInThePropertyItClaims() {
        // The contract the hub's renderControl() rests on. It patches the
        // control's `json` path and nothing else; if that key does not parse
        // into the property named by `writes`, the browser writes a value the
        // config drops and the page re-renders with the old one — an edit that
        // silently does nothing, which is the exact failure this whole step
        // exists to stop.
        controls.filter { it.kind != ControlKind.CUSTOM && it.writes.isNotEmpty() }.forEach { c ->
            trialValues(c).forEach { value ->
                val parsed = ConfigJson.fromJson(docWith(c.json, value))
                assertEquals(
                    "${c.id}: patching \"${c.json}\" with $value did not reach ${c.writes}",
                    value, read(parsed, c.writes)
                )
            }
        }
    }

    @Test
    fun anUnsetChipsControlLightsTheChipThePhoneLights() {
        // The wire omits a default, so the browser reads null for it. A chip
        // row with a null option lights that; any other must say what an
        // absent key parses to, or it lights nothing (the console's channel
        // layout and order, beside a phone showing "Newest first").
        controls.filter { it.kind == ControlKind.CHIPS && it.writes.isNotEmpty() }.forEach { c ->
            val absent = read(ConfigJson.fromJson(docWith(c.json, null)), c.writes)
            val browser = if (c.options.any { it.value == null }) null else c.unset
            assertEquals("${c.id}: an absent key reads as $absent", absent, browser)
        }
    }

    @Test
    fun everyControlHasWordsToRenderWith() {
        controls.forEach {
            assertTrue("${it.id} has no label", it.label.isNotBlank())
        }
        // A chip control with no chips renders an empty row on the hub and a
        // crash-free nothing on the phone.
        controls.filter { it.kind == ControlKind.CHIPS }.forEach {
            assertTrue("${it.id} is CHIPS with no options", it.options.isNotEmpty())
        }
    }

    @Test
    fun `the home zone is a control on both faces, not an exemption`() {
        // It sat in NOT_A_CONTROL for a season, "offered when the shared-budget
        // switch exists", and a console-only family that set a bedtime had no
        // way to give the hub a clock at all.
        val c = SettingsSurface.control("home-zone")
        assertEquals("homeZone", c.writes)
        assertEquals(ControlKind.CUSTOM, c.kind)
        assertEquals(Where.BOTH, c.where)
        assertEquals(SettingsSurface.KID_FACES, c.honouredBy)
        assertTrue("homeZone" !in SettingsSurface.NOT_A_CONTROL.keys)
        assertTrue("it is on the hub's list", SettingsSurface.hubControls().any { it.id == "home-zone" })
    }

    @Test
    fun `the parent's words name the kids`() {
        assertTrue(SettingsSurface.homeZoneNeeded(listOf("Leo", "Ada")).startsWith("Leo and Ada can't watch"))
        assertTrue(SettingsSurface.homeZoneNeeded(listOf("Leo", "Ada", "Mia")).startsWith("Leo, Ada and Mia can't watch"))
        assertTrue(SettingsSurface.homeZoneNeeded(listOf("Leo")).startsWith("Leo can't watch"))
        assertTrue(SettingsSurface.homeZoneNeeded(emptyList()).startsWith("Your kids can't watch"))
    }

    @Test
    fun `a channel's line tells waiting from held from blocked`() {
        val line = SettingsSurface.screeningLine(10, 2, 1, 0)
        assertTrue(line, "10 of 13" in line)
        assertTrue(line, "2 waiting for a verdict" in line)
        assertTrue(line, "1 held back by the AI" in line)
        assertTrue("nothing was blocked, so it does not say blocked: $line", "blocked" !in line)
        assertTrue("waiting clears itself, and says how: $line", line.endsWith("as a phone or television screens them."))
        assertEquals("Nothing listed from this channel yet.", SettingsSurface.screeningLine(0, 0, 0, 0))
        assertEquals("All 4 listed videos have cleared screening.", SettingsSurface.screeningLine(4, 0, 0, 0))
        assertTrue(SettingsSurface.screeningLine(3, 0, 0, 2).endsWith("2 blocked by you."))
    }

    @Test
    fun theHubIsOfferedExactlyTheControlsItsGroupsClaim() {
        // hubControls() is what /api/state ships. A control in a group that is
        // not hubReady must not reach the browser, or the page would render an
        // edit for a group the manifest says is not there yet.
        val notReady = SettingsSurface.sections.filter { it.where == Where.PHONE || !it.hubReady }
            .flatMap { it.controls }.map { it.id }.toSet()
        val shipped = SettingsSurface.hubControls().map { it.id }.toSet()
        assertEquals(emptySet<String>(), shipped intersect notReady)
        assertTrue(
            "a hub-eligible control is missing from hubControls()",
            shipped.containsAll(
                SettingsSurface.forHub().flatMap { s -> s.controls.filter { it.where != Where.PHONE } }
                    .map { it.id }
            )
        )
    }

    // --- plumbing ---------------------------------------------------------

    /** Every declared property of the three classes a control may write, as a path. */
    private fun leaves(): List<String> =
        fieldsOf(Whitelist::class.java) +
            fieldsOf(Limits::class.java).map { "limits.$it" } +
            fieldsOf(AiConfig::class.java).map { "ai.$it" }

    private fun fieldsOf(type: Class<*>): List<String> =
        type.declaredFields
            .filterNot { it.isSynthetic || java.lang.reflect.Modifier.isStatic(it.modifiers) }
            .map { it.name }

    private fun resolves(path: String): Boolean {
        val parts = path.split(".")
        val owner = when (parts.size) {
            1 -> Whitelist::class.java
            2 -> when (parts[0]) {
                "limits" -> Limits::class.java
                "ai" -> AiConfig::class.java
                else -> return false
            }
            else -> return false
        }
        return parts.last() in fieldsOf(owner)
    }

    /** Read a property path off a parsed config, by the same names [resolves] checks. */
    private fun read(config: Whitelist, path: String): Any? {
        var current: Any? = config
        path.split(".").forEach { name ->
            val holder = current ?: return null
            val f = holder.javaClass.getDeclaredField(name)
            f.isAccessible = true
            current = f.get(holder)
        }
        return current
    }

    /** Values worth trying for one control: enough to prove the key is read at all. */
    private fun trialValues(c: SettingsControl): List<Any?> = when (c.kind) {
        // Both, because half of these are omitted from the JSON at their
        // default — a test that only set the default would pass on a key
        // nothing reads.
        ControlKind.TOGGLE -> listOf(true, false)
        ControlKind.NUMBER -> listOf(c.min ?: 1)
        ControlKind.TEXT, ControlKind.TEXTAREA -> listOf("a value")
        ControlKind.CHIPS -> c.options.map { it.value }
        ControlKind.CUSTOM -> emptyList()
    }

    /**
     * An otherwise-empty config with one leaf set. A null value is written as
     * an *absent* key, which is what null means on the wire everywhere in this
     * codebase — `limitsFromJson` asks `has()` before `getInt`, so a literal
     * JSON null would throw rather than mean "no rule".
     */
    private fun docWith(path: String, value: Any?): String {
        val root = JSONObject(ConfigJson.toJson(Whitelist(emptyList(), emptySet())))
        val parts = path.split(".")
        if (parts.size == 1) {
            if (value == null) root.remove(parts[0]) else root.put(parts[0], value)
        } else {
            val parent = root.optJSONObject(parts[0]) ?: JSONObject().also { root.put(parts[0], it) }
            if (value == null) parent.remove(parts[1]) else parent.put(parts[1], value)
        }
        return root.toString()
    }
}

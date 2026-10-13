package io.yosemitekids.app

import io.yosemitekids.app.ui.KidGeometry
import io.yosemitekids.app.ui.KidWash
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.Modifier

/**
 * Every number both faces draw reaches the stylesheet, and the wash is the
 * phone's light at the phone's strength.
 *
 * A KidGeometry constant left out of [KidGeometry.roles] is a number only the
 * phone can read, which is how the browser came to state its own header, its
 * own picker and its own breakpoint. The three that stay out are named here,
 * each with the reason it is written some other way.
 */
class KidGeometryRolesTest {

    /** Emitted by KidTokensCss outside roles(), each for a reason the generator states. */
    private val writtenOtherwise = mapOf(
        // Unitless: it multiplies an opacity, and "0.48px" is nothing.
        "WATCHED_DIM_PERCENT" to "--yk-watched-dim",
        // A media query cannot read a custom property, so these two are a
        // generated rule (--yk-feed-columns) rather than properties.
        "FEED_ONE_UP_BELOW" to "@media",
        "FEED_MIN_WIDTH" to "minmax"
    )

    @Test
    fun `every number reaches the stylesheet`() {
        val constants = KidGeometry::class.java.declaredFields
            .filter { Modifier.isStatic(it.modifiers) && it.type == Int::class.javaPrimitiveType }
            .map { it.name }
            .toSet()
        val roles = KidGeometry.roles()
        val missing = constants - writtenOtherwise.keys - roles.map { it.first.uppercase().replace('-', '_') }.toSet()
        assertTrue("KidGeometry numbers no role carries to the browser: $missing", missing.isEmpty())
        assertEquals(constants.size - writtenOtherwise.size, roles.size)
        for ((name, _) in roles) {
            assertTrue("$name is not kebab-case", Regex("[a-z]+(-[a-z]+)*").matches(name))
        }
        assertEquals("a role named twice", roles.size, roles.map { it.first }.toSet().size)
    }

    @Test
    fun `the wash carries the kid's colour at the app's alphas`() {
        val tint = 0xFFE91E63.toInt()
        val layers = KidWash.layers(tint).toMap()
        assertEquals(setOf("wash-left", "wash-right", "wash-floor"), layers.keys)
        for ((role, percent) in listOf("wash-left" to 22, "wash-right" to 14, "wash-floor" to 10)) {
            val argb = layers.getValue(role)
            assertEquals("$role keeps the tint's colour", tint and 0x00FFFFFF, argb and 0x00FFFFFF)
            assertEquals("$role's alpha", Math.round(percent * 255 / 100.0).toInt(), argb ushr 24)
        }
    }
}

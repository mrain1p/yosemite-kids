package io.yosemitekids.app

import io.yosemitekids.app.ui.Argb
import io.yosemitekids.app.ui.PARENT_DARK
import io.yosemitekids.app.ui.PARENT_LIGHT
import io.yosemitekids.app.ui.parentTokensCss
import org.junit.Assert.assertTrue
import org.junit.Test

/** The console's palette, checked where it is written. */
class ParentTokensCssTest {

    private val css = parentTokensCss()

    @Test
    fun `both looks name every role, light first and dark under the media query`() {
        val (light, dark) = css.split("@media (prefers-color-scheme: dark)").also {
            assertTrue("one light block and one dark one", it.size == 2)
        }
        for ((name, argb) in PARENT_LIGHT.roles()) {
            assertTrue("light --$name", "--$name: ${Argb.css(argb)};" in light)
        }
        for ((name, argb) in PARENT_DARK.roles()) {
            assertTrue("dark --$name", "--$name: ${Argb.css(argb)};" in dark)
        }
    }

    /**
     * The dark console once inherited the light look's red, because its block
     * forgot to name one: 2.5:1 on its own card. Every tone that carries
     * words has to be readable on the card, in the look the app shares.
     */
    @Test
    fun `every tone that carries text reads on the dark card`() {
        with(PARENT_DARK) {
            for ((name, argb) in listOf("text" to text, "dim" to dim, "brand" to brand, "danger" to danger, "warn" to warn)) {
                assertTrue("$name on the card is ${Argb.ratio(argb, card)}", Argb.ratio(argb, card) >= 4.5)
            }
            assertTrue("ink on the accent", Argb.ratio(brandInk, brand) >= 4.5)
        }
    }
}

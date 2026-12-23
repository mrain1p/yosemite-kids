package io.yosemitekids.app

import io.yosemitekids.app.data.ChannelIndex
import io.yosemitekids.app.data.ChannelIndex.IndexedVideo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** What a typed word finds, through the one search both faces run. */
class SearchMatcherTest {

    private fun finds(query: String, title: String, channel: String = "Somebody"): Boolean =
        ChannelIndex.search(query, listOf(IndexedVideo("v1", title, channel, null, 600, "s"))).isNotEmpty()

    @Test fun `a short word never matches inside a longer one`() {
        assertFalse(finds("pi", "Peppa Pig at the Playground", "Peppa Pig - Official Channel"))
        assertFalse(finds("pi", "Spider-Man and the Pizza Party"))
        assertTrue(finds("pi", "What is Pi? | Maths for Kids"))
        assertTrue(finds("pi", "Happy π Day!"))
    }

    @Test fun `three letters find the start of a word and not its middle`() {
        assertTrue(finds("dino", "Dinosaur Songs"))
        assertFalse(finds("saur", "Dinosaur Songs"))
    }

    @Test fun `plurals, accents and apostrophes are not a child's problem`() {
        assertTrue(finds("dinosaurs", "The Biggest Dinosaur Ever"))
        assertTrue(finds("dinosaur", "Ten Dinosaurs"))
        assertTrue(finds("pokemon", "Pokémon Adventures"))
        assertTrue(finds("blippi", "Blippi’s Big Day"))
        assertTrue(finds("blippis", "Blippi's Big Day"))
        assertTrue(finds("bus", "Wheels on the Bus"))
    }

    @Test fun `every word has to be somewhere, in the title or the channel`() {
        assertFalse(finds("pi maths", "Pi Day Song"))
        assertTrue(finds("pi maths", "Pi Day Song", "Maths Antics"))
    }

    @Test fun `a script with no spaces is searched anywhere`() {
        assertTrue(finds("恐竜", "たのしい恐竜のうた"))
        assertFalse(finds("電車", "たのしい恐竜のうた"))
    }

    @Test fun `punctuation alone finds nothing, not everything`() {
        assertFalse(finds("?!", "What?!"))
        assertEquals(emptyList<IndexedVideo>(), ChannelIndex.search(" - ", emptyList()))
    }
}

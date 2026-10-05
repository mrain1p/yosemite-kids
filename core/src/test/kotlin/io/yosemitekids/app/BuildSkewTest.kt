package io.yosemitekids.app

import io.yosemitekids.app.data.BuildSkew
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Which of two builds is older, judged by name because the hub sends no
 * versionCode, and the sentence both faces show when it is the hub.
 *
 * In :core because the phone and the hub's console both decide it: a rule
 * two faces apply is tested once, where both of them read it.
 */
class BuildSkewTest {

    @Test
    fun versionsCompareAsNumbersNotText() {
        // As text, "1.10.0" sorts before "1.9.0", and the tenth minor release
        // would read as older than the ninth.
        assertTrue(BuildSkew.compare("1.9.0", "1.10.0")!! < 0)
        assertTrue(BuildSkew.compare("1.10.0", "1.9.0")!! > 0)
    }

    @Test
    fun aMissingPartReadsAsZero() {
        assertEquals(0, BuildSkew.compare("1.15", "1.15.0"))
    }

    @Test
    fun aTagAfterTheNumbersIsIgnored() {
        assertEquals(0, BuildSkew.compare("1.15.0-debug", "1.15.0"))
        assertTrue(BuildSkew.compare("0.12.2-fork", "0.12.1-fork")!! > 0)
    }

    @Test
    fun anythingUnreadableIsUnknownAndNeverOlder() {
        // An amber mark must mean something is known. A fork that names its
        // builds differently gets no warning rather than a false one.
        assertNull(BuildSkew.compare(null, "1.0"))
        assertNull(BuildSkew.compare("", "1.0"))
        assertNull(BuildSkew.compare("v1.0", "1.0"))
        assertNull(BuildSkew.compare("1..0", "1.0"))
        assertFalse(BuildSkew.older(null, "1.15.0"))
        assertFalse(BuildSkew.older("x", "1.15.0"))
        assertFalse(BuildSkew.older("1.14.0", null))
    }

    @Test
    fun olderIsStrict() {
        assertTrue(BuildSkew.older("1.14.0", "1.15.0"))
        assertFalse(BuildSkew.older("1.15.0", "1.15.0"))
        assertFalse(BuildSkew.older("1.16.0", "1.15.0"))
    }

    @Test
    fun theSentenceNamesBothBuildsAndBothDevices() {
        val say = BuildSkew.hubBehind("The hub", "1.14.0", "this phone", "1.15.0")
        assertTrue(say, say.startsWith("The hub runs 1.14.0 and this phone runs 1.15.0."))
        // Every path that rewrites the hub's document, not only a console
        // save: the heartbeat runs with no parent anywhere near it.
        assertTrue(say, say.contains("the hub's page"))
        assertTrue(say, say.contains("search index"))
        assertTrue(BuildSkew.UPDATE_HUB.contains("docker compose pull"))
        assertTrue(BuildSkew.UPDATE_HUB.contains("docker compose up -d"))
    }
}

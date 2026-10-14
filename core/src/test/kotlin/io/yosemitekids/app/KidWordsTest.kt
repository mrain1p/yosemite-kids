package io.yosemitekids.app

import io.yosemitekids.app.data.LimitKind
import io.yosemitekids.app.ui.KidWords
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The sentences a child reads about a window or a break, and the one clock
 * they are spelled in.
 *
 * `SessionGuard.windowMessage` used to build the bedtime sentence itself, in
 * a shape guard 51's pattern could not see, while the browser said "It is not
 * watching time right now." about the same bedtime. Both faces now pass
 * `KidWords.refusal` the same three arguments, so these pin the one sentence
 * — and the clock spelling the You tab's pills already used, which the
 * sentence now shares.
 */
class KidWordsTest {

    @Test
    fun `bedtime names itself and when it lifts`() {
        val said = KidWords.refusal("window", "Bedtime", "7:00am")
        assertEquals("It's bedtime — you can watch again at 7:00am 🌙", said)
        assertEquals(KidWords.windowBlocked("Bedtime", "7:00am"), said)
        assertEquals("It's school hours — you can watch again at 3:30pm ⏰", KidWords.windowBlocked("School hours", "3:30pm"))
    }

    @Test
    fun `a nameless window is quiet time, and an endless one says so`() {
        assertEquals("It's quiet time right now ⏰", KidWords.windowBlocked("  ", null))
        assertEquals("Quiet time", KidWords.windowLabel(" "))
        assertEquals("Bedtime", KidWords.windowLabel(" Bedtime "))
    }

    @Test
    fun `a break refusal carries its time, and has a fallback`() {
        assertEquals(KidWords.breakUntil("4:15pm"), KidWords.refusal("break", reopensAt = "4:15pm"))
        val bare = KidWords.refusal("break")
        assertTrue(bare.isNotBlank())
        assertFalse("a break with no known end must not invent one", bare.any { it.isDigit() })
    }

    @Test
    fun `an old caller of refusal still gets its sentence`() {
        assertEquals("It is not watching time right now.", KidWords.refusal("window"))
        assertEquals("A grown-up paused watching. Ask them about it 💛", KidWords.refusal("paused-open"))
        assertEquals("That will not play right now.", KidWords.refusal("a-code-from-a-newer-hub"))
    }

    @Test
    fun `clock spells the household's convention`() {
        assertEquals("20:00", KidWords.clock(20 * 60, h24 = true))
        assertEquals("8:00pm", KidWords.clock(20 * 60, h24 = false))
        assertEquals("8:30am", KidWords.clock(8 * 60 + 30, h24 = false))
        assertEquals("12:05am", KidWords.clock(5, h24 = false))
        assertEquals("0:05", KidWords.clock(5, h24 = true))
        assertEquals("12:00pm", KidWords.clock(12 * 60, h24 = false))
    }

    // --- time left: one vocabulary, named clocks -------------------------

    @Test
    fun `timeLeft names the day`() {
        val w = KidWords.timeLeft(45 * 60)
        assertEquals("45 min today", w.sentence)
        assertEquals("45", w.figure)
        assertEquals("min", w.unit)
        assertEquals("today", w.clock)
        assertEquals("45 min", w.amount)
        assertEquals("45 minutes left today", w.spoken)
    }

    @Test
    fun `timeLeft names the sitting`() {
        assertEquals("15 min this sitting", KidWords.timeLeft(15 * 60, LimitKind.SITTING).sentence)
    }

    @Test
    fun `a window names itself, and a nameless one is quiet time`() {
        assertEquals("20 min till bedtime", KidWords.timeLeft(20 * 60, LimitKind.WINDOW, "Bedtime").sentence)
        assertEquals("20 min till quiet time", KidWords.timeLeft(20 * 60, LimitKind.WINDOW, "  ").sentence)
        assertEquals("20 min till quiet time", KidWords.timeLeft(20 * 60, LimitKind.WINDOW).sentence)
    }

    @Test
    fun `the last minute counts seconds`() {
        assertEquals("45 sec today", KidWords.timeLeft(45).sentence)
        assertEquals("1 min this sitting", KidWords.timeLeft(90, LimitKind.SITTING).sentence)
        assertEquals("1 second left today", KidWords.timeLeft(1).spoken)
        assertEquals("30 seconds left today", KidWords.timeLeft(30).spoken)
        assertEquals("No time left", KidWords.timeLeft(0).sentence)
        assertEquals("No time left", KidWords.timeLeft(0, LimitKind.PAUSED).sentence)
    }

    @Test
    fun `minutes never become hours`() {
        // Finding 32: "1h 0m" on the pill beside "60 min" on the next screen.
        assertEquals("125 min today", KidWords.timeLeft(125 * 60).sentence)
        assertEquals("60 min today", KidWords.timeLeft(60 * 60).sentence)
    }

    @Test
    fun `notices carry the named clock`() {
        assertEquals("Watching is back on — 45 min today 🎉", KidWords.backOn(KidWords.timeLeft(45 * 60)))
        assertEquals("Watching is back on 🎉", KidWords.backOn(null))
        assertEquals("Your watching time changed — 30 min today ⏰", KidWords.rulesChanged(KidWords.timeLeft(30 * 60)))
        assertEquals("1 minute left this sitting ⏳", KidWords.lastMinute(LimitKind.SITTING))
        assertEquals("1 minute left till bedtime ⏳", KidWords.lastMinute(LimitKind.WINDOW, "Bedtime"))
    }

    @Test
    fun `an overnight window says both ends`() {
        // The You card is the schedule now, under a plain "Videos off": a
        // bedtime that named only its start was half the fact.
        assertEquals("7:30pm–7:00am", KidWords.windowSpan(19 * 60 + 30, 7 * 60, h24 = false))
        assertEquals("8:30am–3:30pm", KidWords.windowSpan(8 * 60 + 30, 15 * 60 + 30, h24 = false))
        assertEquals("8:30–15:30", KidWords.windowSpan(8 * 60 + 30, 15 * 60 + 30, h24 = true))
        assertEquals("a window that blocks nothing names its start", "10:00am", KidWords.windowSpan(600, 600, h24 = false))
    }

    @Test
    fun `usedToday counts minutes against the budget`() {
        assertEquals("2 of 60 min used today", KidWords.usedToday(2, 60))
    }

    @Test
    fun `how many channels, and how many still coming`() {
        assertEquals("1 channel", KidWords.channels(1))
        assertEquals("48 channels", KidWords.channels(48))
        assertEquals("3 more loading…", KidWords.moreLoading(3))
        assertEquals("48 channels · 6 with new videos", KidWords.channelsLine(48, 0, 6))
        // While any channel is still settling the line says only that: a
        // number beside it would be the one that moves.
        assertEquals("3 more loading…", KidWords.channelsLine(45, 3, 0))
        assertEquals("48 channels", KidWords.channelsLine(48, 0, 0))
    }

    @Test
    fun `a pinned card's hold menu leads with the way in`() {
        assertEquals("See all of SciShow Kids", KidWords.seeAllOf("SciShow Kids"))
    }

    @Test
    fun `pinPrompt knows the face`() {
        // A phone has no remote: the arrows are on the screen.
        assertEquals("Tap the secret arrows", KidWords.pinPrompt(onRemote = false))
        assertEquals("Press the secret buttons on the remote", KidWords.pinPrompt(onRemote = true))
    }

    @Test
    fun `the sign-in words name no machine`() {
        // "Ask a grown-up to show you the code on the hub" sent a child
        // looking for a box in a cupboard. HubBrowsers.Refusal's names, as
        // the hub sends them.
        val said = listOf(KidWords.letMeIn(true), KidWords.letMeIn(false)) +
            listOf("UNKNOWN_CODE", "TOO_MANY_TRIES", "TOO_MANY_BROWSERS", "WRONG_PASSWORD").map(KidWords::claimRefused)
        for (s in said) {
            for (word in listOf("hub", "server", "code on")) assertFalse("\"$s\" says $word", word in s.lowercase())
        }
        assertEquals("That password did not work. Try again.", KidWords.claimRefused("WRONG_PASSWORD"))
        assertEquals(KidWords.letMeIn(false), KidWords.claimRefused("TOO_MANY_BROWSERS"))
        assertEquals("Who's watching?", KidWords.WHO_IS_WATCHING)
    }

    @Test
    fun `the three looks are one list, and an unknown one is the dark ground`() {
        // The phone's chips, the browser's sheet and the hub's /kid/home all
        // read KidWords.THEMES; US spelling on screen, so "My color".
        assertEquals(listOf("dark", "light", "color"), KidWords.THEMES.map { it.first })
        assertEquals("My color", KidWords.themeLabel("color"))
        assertEquals("Dark", KidWords.themeLabel("colour"))
        assertEquals("Theme", KidWords.THEME_HEADING)
    }
}

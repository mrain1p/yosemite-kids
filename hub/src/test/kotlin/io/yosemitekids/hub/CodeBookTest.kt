package io.yosemitekids.hub

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The one short-code machine both stores mint and redeem through (guard 110),
 * on a bare document with no file: what HubTokensTest and HubBrowsersTest
 * prove through each store, proved once here for the machine itself.
 */
class CodeBookTest {

    private val T = 1_780_000_000_000L
    private val TTL = 10 * 60 * 1000L

    private fun book(length: Int = 6, maxPending: Int = 5) =
        CodeBook(length, TTL, maxPending, maxTries = 5, payloadKey = "kid", rng = java.util.Random(7))

    @Test
    fun aMintedCodeIsRedeemedOnceAndCarriesItsPayload() {
        val b = book()
        val root = JSONObject()
        val code = b.mint(root, "k1", T)!!
        assertEquals(CodeBook.Redeemed.Found("k1"), b.redeem(root, code.lowercase(), T + 1))
        assertTrue(b.redeem(root, code, T + 2) is CodeBook.Redeemed.Missed)
    }

    @Test
    fun aCodeLivesItsTtlAndNotOneMillisecondMore() {
        val b = book()
        val early = JSONObject()
        val c1 = b.mint(early, "k1", T)!!
        assertEquals(CodeBook.Redeemed.Found("k1"), b.redeem(early, c1, T + TTL - 1))

        val late = JSONObject()
        val c2 = b.mint(late, "k1", T)!!
        assertTrue(b.redeem(late, c2, T + TTL) is CodeBook.Redeemed.Missed)
        assertTrue(b.pending(late, T + TTL).isEmpty())
    }

    @Test
    fun aWrongGuessBurnsATryOnEveryLiveCodeAndTheFifthDropsThem() {
        val b = book()
        val root = JSONObject()
        b.mint(root, "k1", T)!!
        b.mint(root, "k2", T)!!
        repeat(4) { assertEquals(CodeBook.Redeemed.Missed(false), b.redeem(root, "ZZZZZZZZ", T + 1)) }
        assertEquals(listOf(4, 4), b.pending(root, T + 1).map { it.tries })
        assertEquals(CodeBook.Redeemed.Missed(true), b.redeem(root, "ZZZZZZZZ", T + 1))
        assertTrue(b.pending(root, T + 1).isEmpty())
    }

    @Test
    fun theCapRefusesAndLeavesTheDocumentUntouched() {
        val b = book(maxPending = 3)
        val root = JSONObject().put("browsers", org.json.JSONArray().put("kept"))
        repeat(3) { assertNotNull(b.mint(root, "k1", T)) }
        val before = root.toString()
        assertNull(b.mint(root, "k1", T + 1))
        assertEquals(before, root.toString())
    }

    @Test
    fun expiredCodesDoNotHoldTheQueueClosed() {
        val b = book(maxPending = 3)
        val root = JSONObject()
        repeat(3) { b.mint(root, "k1", T) }
        assertNotNull(b.mint(root, "k1", T + TTL))
        assertEquals(1, b.pending(root, T + TTL).size)
        assertEquals(1, root.getJSONArray("pending").length())
    }

    @Test
    fun codesAreTheirLengthFromTheAlphabet() {
        val b = book(length = 8, maxPending = 1000)
        val root = JSONObject()
        repeat(200) {
            val code = b.mint(root, "k1", T)!!
            assertEquals(8, code.length)
            code.forEach { c ->
                assertTrue("$c is not in the code alphabet", c in CodeBook.ALPHABET)
                assertFalse("$c is a look-alike", c in "O0I1L")
            }
        }
    }

    @Test
    fun aRowKeepsItsFourKeys() {
        val b = book()
        val root = JSONObject()
        b.mint(root, "k1", T)
        val row = root.getJSONArray("pending").getJSONObject(0)
        assertEquals(setOf("code", "kid", "createdAt", "tries"), row.keySet())
        assertEquals(0, row.getInt("tries"))
    }

    @Test
    fun spacesAndCaseStillMatch() {
        val b = book()
        val root = JSONObject()
        val row = JSONObject().put("code", "ABCDEF").put("kid", "k1").put("createdAt", T).put("tries", 0)
        root.put("pending", org.json.JSONArray().put(row))
        assertEquals(CodeBook.Redeemed.Found("k1"), b.redeem(root, " abcdef ", T + 1))
    }

    @Test
    fun aMatchLeavesTheOtherCodesTheirTries() {
        val b = book()
        val root = JSONObject()
        val c1 = b.mint(root, "k1", T)!!
        b.mint(root, "k2", T)
        b.redeem(root, "ZZZZZZ", T + 1)
        assertEquals(CodeBook.Redeemed.Found("k1"), b.redeem(root, c1, T + 2))
        assertEquals(listOf("k2" to 1), b.pending(root, T + 2).map { it.payload to it.tries })
    }
}

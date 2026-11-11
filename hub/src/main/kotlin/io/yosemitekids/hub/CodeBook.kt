package io.yosemitekids.hub

import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest

/**
 * The short-code machine: a device's enrolment code ([HubTokens]) and a
 * tablet's claim code ([HubBrowsers]) are minted and redeemed by it (guard
 * 110).
 *
 * For a season it was the same forty lines in both stores, kept in step by a
 * KDoc that said "exactly as HubTokens.approve does". Each store now says only
 * what its codes are for - the payload key, the length, the lifetime, the cap
 * and the try budget - and keeps its own refusal words.
 *
 * **Two halves.** [mint] sweeps the expired codes, refuses at the cap (after
 * the sweep: a queue full of expired codes is an empty queue) and appends one
 * row. [redeem] drops the expired codes and consumes a match, once.
 *
 * **A miss burns a try on every live code**, not on the one the guess
 * resembles: per-code tries would hand an attacker [maxTries] guesses per
 * outstanding code. A code reaching [maxTries] is dropped, and the caller is
 * told so ([Redeemed.Missed.burned]).
 *
 * **Stateless over the store's own document.** It reads and rewrites only the
 * `pending` list of the [JSONObject] it is handed, and leaves every other key
 * alone; a refused mint leaves the document untouched. The caller holds its
 * own lock and writes the file, so the check and the append stay under one
 * lock and a cap tested from outside is never a cap two worker threads walk
 * past together.
 */
internal class CodeBook(
    private val length: Int,
    private val ttlMs: Long,
    private val maxPending: Int,
    private val maxTries: Int,
    private val payloadKey: String,
    private val rng: java.util.Random
) {

    /** A code waiting to be redeemed, and what it was minted for. */
    data class Code(val code: String, val payload: String, val createdAt: Long, val tries: Int)

    /** What a typed code turned out to be. */
    sealed interface Redeemed {
        /** A live code, now consumed; [payload] is what it was minted for. */
        data class Found(val payload: String) : Redeemed

        /** No live code matched; [burned] when the miss used up some code's last try. */
        data class Missed(val burned: Boolean) : Redeemed
    }

    /** The live codes in [root], oldest first. */
    fun pending(root: JSONObject, now: Long): List<Code> {
        val arr = root.optJSONArray(PENDING) ?: return emptyList()
        return (0 until arr.length()).mapNotNull { i ->
            arr.optJSONObject(i)?.let {
                Code(it.optString(CODE), it.optString(payloadKey), it.optLong(CREATED_AT), it.optInt(TRIES))
            }
        }.filter { live(it.createdAt, now) }
    }

    /**
     * A fresh code for [payload], appended to [root]'s pending list with the
     * expired ones swept out; or null, with [root] untouched, when
     * [maxPending] live codes are already waiting.
     */
    fun mint(root: JSONObject, payload: String, now: Long): String? {
        val kept = liveRows(root, now)
        if (kept.length() >= maxPending) return null
        val code = (1..length).map { ALPHABET[rng.nextInt(ALPHABET.length)] }.joinToString("")
        kept.put(
            JSONObject().put(CODE, code).put(payloadKey, payload)
                .put(CREATED_AT, now).put(TRIES, 0)
        )
        root.put(PENDING, kept)
        return code
    }

    /**
     * Redeem [typed] (spaces and case ignored). [root] always comes back with
     * the swept list: the match consumed on [Redeemed.Found], every live code
     * one try down on [Redeemed.Missed].
     */
    fun redeem(root: JSONObject, typed: String, now: Long): Redeemed {
        val wanted = typed.trim().uppercase().toByteArray()
        var found: JSONObject? = null
        val kept = JSONArray()
        val arr = liveRows(root, now)
        for (i in 0 until arr.length()) {
            val p = arr.optJSONObject(i) ?: continue
            val code = p.optString(CODE).uppercase().toByteArray()
            if (found == null && MessageDigest.isEqual(code, wanted)) found = p else kept.put(p)
        }
        if (found != null) {
            root.put(PENDING, kept)
            return Redeemed.Found(found.optString(payloadKey))
        }
        val survivors = JSONArray()
        var burned = false
        for (i in 0 until kept.length()) {
            val p = kept.optJSONObject(i) ?: continue
            val tries = p.optInt(TRIES) + 1
            if (tries < maxTries) survivors.put(p.put(TRIES, tries)) else burned = true
        }
        root.put(PENDING, survivors)
        return Redeemed.Missed(burned)
    }

    private fun live(createdAt: Long, now: Long) = now - createdAt < ttlMs

    private fun liveRows(root: JSONObject, now: Long): JSONArray {
        val arr = root.optJSONArray(PENDING) ?: JSONArray()
        val kept = JSONArray()
        for (i in 0 until arr.length()) {
            val p = arr.optJSONObject(i) ?: continue
            if (live(p.optLong(CREATED_AT), now)) kept.put(p)
        }
        return kept
    }

    companion object {
        /**
         * No vowels and no look-alikes: someone is reading a code off a TV
         * across a room, or a child is typing one on a tablet. Removing O/0
         * and I/1/L costs four characters of alphabet and saves every
         * mistyped code. One string for both stores: a second one "with the
         * confusable ones taken out" would agree with this right up until
         * somebody added an O to it (guard 57 fails the build on a second
         * copy anywhere under `hub/src/main`).
         */
        const val ALPHABET = "ABCDEFGHJKMNPQRSTUVWXYZ23456789"

        private const val PENDING = "pending"
        private const val CODE = "code"
        private const val CREATED_AT = "createdAt"
        private const val TRIES = "tries"
    }
}

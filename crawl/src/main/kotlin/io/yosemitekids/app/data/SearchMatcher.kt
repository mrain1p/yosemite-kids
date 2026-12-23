package io.yosemitekids.app.data

import java.text.Normalizer

/**
 * What it means for a typed word to be in a title: whole words, not letters.
 *
 * The match used to be a bare substring, and short queries were useless: "pi"
 * hit "Peppa *Pi*g", "spider" and "pizza", and because the channel's name is
 * searched too, one such hit dragged in that channel's whole back catalogue.
 * So a term matches a whole word, or the start of one once it is long enough
 * to be meant ("dino" finds "dinosaur"; "pi" stays "pi").
 *
 * [ChannelIndex.search] filters by this and [SearchRank] orders by it, so the
 * phone, the television and the browser agree on both.
 */
object SearchMatcher {

    /** Below this length a term must be the whole word. */
    private const val MIN_PREFIX = 3

    /**
     * [text] as comparable words: lower case, accents off ("Pokémon" is
     * "pokemon"), apostrophes closed up ("Blippi's" is one word), a plural s
     * dropped, and π spelled out so either way of typing it finds the other.
     */
    fun words(text: String): List<String> {
        val lower = text.lowercase().replace("π", " pi ")
        // Most titles are plain ASCII, and this runs over a whole catalogue.
        val plain = if (lower.all { it.code < 128 }) lower else Normalizer.normalize(lower, Normalizer.Form.NFD)
        val out = ArrayList<String>()
        val word = StringBuilder()
        fun close() {
            if (word.isNotEmpty()) out += singular(word.toString())
            word.setLength(0)
        }
        var i = 0
        while (i < plain.length) {
            val c = plain.codePointAt(i)
            i += Character.charCount(c)
            when {
                Character.isLetterOrDigit(c) -> word.appendCodePoint(c)
                Character.getType(c) == Character.NON_SPACING_MARK.toInt() -> Unit
                c == '\''.code || c == '’'.code -> Unit
                else -> close()
            }
        }
        close()
        return out
    }

    /** Whether [term] finds [word], both from [words]. */
    fun hits(term: String, word: String): Boolean = when {
        term == word -> true
        // No spaces between words in these scripts, so a word is a whole
        // sentence and the only useful match is anywhere in it.
        term.any(::unspaced) -> term in word
        else -> term.length >= MIN_PREFIX && word.startsWith(term)
    }

    private fun unspaced(c: Char): Boolean = when (Character.UnicodeBlock.of(c)) {
        Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS,
        Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS_EXTENSION_A,
        Character.UnicodeBlock.HIRAGANA,
        Character.UnicodeBlock.KATAKANA,
        Character.UnicodeBlock.THAI -> true
        else -> false
    }

    /** Crude, and applied to both sides, so a wrong fold still matches itself. */
    private fun singular(w: String): String =
        if (w.length > 3 && w.endsWith('s') && !w.endsWith("ss")) w.dropLast(1) else w
}

package com.parakeet.voicekeyboard.text

/** Text rules with no Android dependencies. */
object TextLogic {

    /** Punctuation that gets a trailing space from the voice keyboard. */
    const val SPACED_MARKS = ",.?!"

    private const val ZWJ = 0x200D
    private const val KEYCAP = 0x20E3

    /**
     * Number of UTF-16 chars that one Backspace should remove from the end of [before], so that a
     * whole emoji (flag, family, skin tone, keycap) goes at once. Returns 0 for empty text.
     */
    fun lastClusterLength(before: CharSequence): Int {
        val end = before.length
        if (end == 0) return 0
        if (end >= 2 && before[end - 1] == '\n' && before[end - 2] == '\r') return 2

        var start = end - Character.charCount(Character.codePointBefore(before, end))
        var cp = Character.codePointAt(before, start)

        // Flags are pairs of regional indicators: pair them up from the start of the run.
        if (isRegionalIndicator(cp)) {
            var count = 0
            var pos = end
            while (pos > 0) {
                val c = Character.codePointBefore(before, pos)
                if (!isRegionalIndicator(c)) break
                pos -= Character.charCount(c)
                count++
            }
            return if (count % 2 == 0) end - start + 2 else end - start
        }

        while (start > 0) {
            val prev = Character.codePointBefore(before, start)
            val prevStart = start - Character.charCount(prev)
            if (isModifier(cp)) {
                // This code point only decorates the one before it.
                start = prevStart
                cp = prev
            } else if (prev == ZWJ && prevStart > 0) {
                // Joined sequence: take the joiner and the code point before it.
                val base = Character.codePointBefore(before, prevStart)
                start = prevStart - Character.charCount(base)
                cp = base
            } else {
                break
            }
        }
        return end - start
    }

    private fun isRegionalIndicator(cp: Int): Boolean = cp in 0x1F1E6..0x1F1FF

    private fun isModifier(cp: Int): Boolean =
        cp == 0xFE0E || cp == 0xFE0F || // variation selectors
            cp == KEYCAP ||
            cp in 0x1F3FB..0x1F3FF || // skin tones
            cp in 0xE0020..0xE007F // flag tag characters

    /** True when dictated text needs a space in front of it, given the text before the cursor. */
    fun needsLeadingSpace(before: CharSequence): Boolean {
        if (before.isEmpty()) return false
        val last = before[before.length - 1]
        if (last.isWhitespace()) return false
        if (last in "([{@#$/_") return false
        val previous = if (before.length >= 2) before[before.length - 2] else ' '
        // A hyphen glued to a word continues that word.
        if (last == '-' && !previous.isWhitespace()) return false
        // A quote that follows a space or bracket is an opening quote.
        if ((last == '"' || last == '\'') && (previous.isWhitespace() || previous in "([{")) return false
        return true
    }

    /** True when [before] ends with "mark + space" as typed by a punctuation key. */
    fun endsWithSpacedMark(before: CharSequence): Boolean =
        before.length >= 2 &&
            before[before.length - 1] == ' ' &&
            before[before.length - 2] in SPACED_MARKS
}

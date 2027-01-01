package io.silentink.ime.privacy

/**
 * Unicode Extended Grapheme Cluster deletion helper for IME Backspace / Delete-Forward.
 *
 * Android's InputConnection.deleteSurroundingText(1, 0) deletes only ONE UTF-16 code unit,
 * which splits surrogate-pair emojis (e.g. "😀"), Variation Selector emojis ("❤️", "✈️", "✌️"),
 * keycap emojis ("1️⃣"), skin-tone modifiers ("👍🏻"), regional flags ("🇨🇳"), and ZWJ sequences
 * ("👨‍👩‍👧", "👨‍💻", "❤️‍🔥") across 2–11 taps.
 *
 * This pure-Kotlin scanner computes the exact UTF-16 length of the trailing (or leading)
 * grapheme cluster so every emoji deletes cleanly in a single Backspace tap.
 */
object TextDeletionHelper {

    private const val ZWJ = 0x200D
    private const val VS15 = 0xFE0E
    private const val VS16 = 0xFE0F
    private const val KEYCAP = 0x20E3
    private const val CANCEL_TAG = 0xE007F

    /**
     * Returns the UTF-16 code-unit length of the last grapheme cluster in [textBeforeCursor].
     * Returns 0 when [textBeforeCursor] is empty.
     */
    fun trailingGraphemeLength(textBeforeCursor: CharSequence): Int {
        val len = textBeforeCursor.length
        if (len == 0) return 0

        // CRLF counts as a single newline cluster
        if (len >= 2 && textBeforeCursor[len - 1] == '\n' && textBeforeCursor[len - 2] == '\r') {
            return 2
        }

        val last = prevCodePoint(textBeforeCursor, len)

        // Regional Indicator Flag pairs (e.g., 🇨🇳, 🇺🇸🇨🇳 -> deletes only the trailing flag pair)
        if (isRegionalIndicator(last.codePoint)) {
            var count = 1
            var cursor = last.startIndex
            while (cursor > 0) {
                val prev = prevCodePoint(textBeforeCursor, cursor)
                if (isRegionalIndicator(prev.codePoint)) {
                    count++
                    cursor = prev.startIndex
                } else {
                    break
                }
            }
            return if (count >= 2 && count % 2 == 0) {
                // Delete the trailing pair of regional indicators (4 UTF-16 units)
                val secondLast = prevCodePoint(textBeforeCursor, last.startIndex)
                len - secondLast.startIndex
            } else {
                len - last.startIndex
            }
        }

        // Subdivision Flag Tag sequences (e.g., 🏴󠁧󠁢󠁥󠁮󠁧󠁿 = U+1F3F4 + tag chars + U+E007F)
        if (last.codePoint == CANCEL_TAG) {
            var cursor = last.startIndex
            while (cursor > 0) {
                val prev = prevCodePoint(textBeforeCursor, cursor)
                if (prev.codePoint in 0xE0020..0xE007E) {
                    cursor = prev.startIndex
                } else {
                    cursor = prev.startIndex
                    break
                }
            }
            return (len - cursor).coerceAtLeast(1)
        }

        // Standard cluster + Combining marks + Variation Selectors + Keycap + Skin Tone + ZWJ chains
        var cursor = len
        while (cursor > 0) {
            // 1. Consume all trailing modifiers / variation selectors / combining marks
            while (cursor > 0) {
                val prev = prevCodePoint(textBeforeCursor, cursor)
                if (isTrailingExtendOrModifier(prev.codePoint)) {
                    cursor = prev.startIndex
                } else {
                    break
                }
            }
            // 2. Consume the base code point
            if (cursor > 0) {
                val base = prevCodePoint(textBeforeCursor, cursor)
                cursor = base.startIndex
                // 3. If immediately preceded by a ZWJ (U+200D), consume it and continue into the joined base
                if (cursor > 0) {
                    val beforeBase = prevCodePoint(textBeforeCursor, cursor)
                    if (beforeBase.codePoint == ZWJ) {
                        cursor = beforeBase.startIndex
                        continue
                    }
                }
            }
            break
        }
        return (len - cursor).coerceAtLeast(1)
    }

    /**
     * Returns the UTF-16 code-unit length of the first grapheme cluster in [textAfterCursor].
     * Returns 0 when [textAfterCursor] is empty.
     */
    fun leadingGraphemeLength(textAfterCursor: CharSequence): Int {
        val len = textAfterCursor.length
        if (len == 0) return 0

        if (len >= 2 && textAfterCursor[0] == '\r' && textAfterCursor[1] == '\n') {
            return 2
        }

        val first = nextCodePoint(textAfterCursor, 0)

        // Regional Indicator Flag pair
        if (isRegionalIndicator(first.codePoint) && first.endIndex < len) {
            val second = nextCodePoint(textAfterCursor, first.endIndex)
            if (isRegionalIndicator(second.codePoint)) {
                return second.endIndex
            }
            return first.endIndex
        }

        var cursor = 0
        while (cursor < len) {
            val base = nextCodePoint(textAfterCursor, cursor)
            cursor = base.endIndex
            // Tag sequence (e.g., 🏴󠁧󠁢󠁥󠁮󠁧󠁿)
            while (cursor < len) {
                val next = nextCodePoint(textAfterCursor, cursor)
                if (next.codePoint in 0xE0020..0xE007F) {
                    cursor = next.endIndex
                } else {
                    break
                }
            }
            // Trailing modifiers / variation selectors / combining marks
            while (cursor < len) {
                val next = nextCodePoint(textAfterCursor, cursor)
                if (isTrailingExtendOrModifier(next.codePoint)) {
                    cursor = next.endIndex
                } else {
                    break
                }
            }
            // ZWJ continuation
            if (cursor < len) {
                val maybeZwj = nextCodePoint(textAfterCursor, cursor)
                if (maybeZwj.codePoint == ZWJ && maybeZwj.endIndex < len) {
                    cursor = maybeZwj.endIndex
                    continue
                }
            }
            break
        }
        return cursor.coerceAtLeast(1)
    }

    private data class CodePointBack(val codePoint: Int, val startIndex: Int)
    private data class CodePointFwd(val codePoint: Int, val endIndex: Int)

    private fun prevCodePoint(text: CharSequence, endExclusive: Int): CodePointBack {
        val lastChar = text[endExclusive - 1]
        if (endExclusive >= 2 && Character.isLowSurrogate(lastChar)) {
            val highChar = text[endExclusive - 2]
            if (Character.isHighSurrogate(highChar)) {
                return CodePointBack(Character.toCodePoint(highChar, lastChar), endExclusive - 2)
            }
        }
        return CodePointBack(lastChar.code, endExclusive - 1)
    }

    private fun nextCodePoint(text: CharSequence, startInclusive: Int): CodePointFwd {
        val firstChar = text[startInclusive]
        if (startInclusive + 1 < text.length && Character.isHighSurrogate(firstChar)) {
            val lowChar = text[startInclusive + 1]
            if (Character.isLowSurrogate(lowChar)) {
                return CodePointFwd(Character.toCodePoint(firstChar, lowChar), startInclusive + 2)
            }
        }
        return CodePointFwd(firstChar.code, startInclusive + 1)
    }

    private fun isRegionalIndicator(cp: Int): Boolean = cp in 0x1F1E6..0x1F1FF

    private fun isTrailingExtendOrModifier(cp: Int): Boolean {
        if (cp == VS15 || cp == VS16 || cp == KEYCAP) return true
        if (cp in 0x1F3FB..0x1F3FF) return true // Fitzpatrick skin-tone modifiers
        if (cp in 0xE0100..0xE01EF) return true // Variation Selectors Supplement
        val type = Character.getType(cp)
        return type == Character.NON_SPACING_MARK.toInt() ||
            type == Character.ENCLOSING_MARK.toInt()
    }
}

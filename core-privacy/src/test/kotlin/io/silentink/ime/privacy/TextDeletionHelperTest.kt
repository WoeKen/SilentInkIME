package io.silentink.ime.privacy

import org.junit.Assert.assertEquals
import org.junit.Test

class TextDeletionHelperTest {

    @Test
    fun deletesSurrogatePairEmojisInOneTap() {
        val emoji = "😀"
        assertEquals(2, emoji.length)
        assertEquals(2, TextDeletionHelper.trailingGraphemeLength("你好$emoji"))
        assertEquals(2, TextDeletionHelper.trailingGraphemeLength("😂😂"))
        assertEquals(2, TextDeletionHelper.trailingGraphemeLength("🥹"))
        assertEquals(2, TextDeletionHelper.trailingGraphemeLength("🫶"))
    }

    @Test
    fun deletesVariationSelectorAndKeycapEmojisInOneTap() {
        val heart = "❤️" // U+2764 + U+FE0F
        assertEquals(heart.length, TextDeletionHelper.trailingGraphemeLength("爱$heart"))

        val victory = "✌️"
        assertEquals(victory.length, TextDeletionHelper.trailingGraphemeLength(victory))

        val keycap = "1️⃣"
        assertEquals(keycap.length, TextDeletionHelper.trailingGraphemeLength("第$keycap"))
    }

    @Test
    fun deletesSkinToneAndZwjSequencesInOneTap() {
        val thumbsLight = "👍🏻"
        assertEquals(thumbsLight.length, TextDeletionHelper.trailingGraphemeLength("赞$thumbsLight"))

        val family = "👨‍👩‍👧"
        assertEquals(family.length, TextDeletionHelper.trailingGraphemeLength("家$family"))

        val dev = "👨‍💻"
        assertEquals(dev.length, TextDeletionHelper.trailingGraphemeLength(dev))

        val heartOnFire = "❤️‍🔥"
        assertEquals(heartOnFire.length, TextDeletionHelper.trailingGraphemeLength("燃$heartOnFire"))
    }

    @Test
    fun deletesRegionalFlagsOneFlagAtATime() {
        val cn = "🇨🇳"
        val us = "🇺🇸"
        assertEquals(cn.length, TextDeletionHelper.trailingGraphemeLength(cn))
        assertEquals(cn.length, TextDeletionHelper.trailingGraphemeLength("$us$cn"))
    }

    @Test
    fun preservesSingleCharDeletionForAsciiAndCjk() {
        assertEquals(0, TextDeletionHelper.trailingGraphemeLength(""))
        assertEquals(1, TextDeletionHelper.trailingGraphemeLength("hello"))
        assertEquals(1, TextDeletionHelper.trailingGraphemeLength("静墨输入法"))
        assertEquals(1, TextDeletionHelper.trailingGraphemeLength("😀a"))
        assertEquals(2, TextDeletionHelper.trailingGraphemeLength("line\r\n"))
        assertEquals(2, TextDeletionHelper.trailingGraphemeLength("cafe\u0301"))
    }

    @Test
    fun leadingGraphemeDeletesForwardInOneTap() {
        assertEquals(0, TextDeletionHelper.leadingGraphemeLength(""))
        assertEquals(2, TextDeletionHelper.leadingGraphemeLength("😀hello"))
        assertEquals("❤️".length, TextDeletionHelper.leadingGraphemeLength("❤️你好"))
        assertEquals("👨‍👩‍👧".length, TextDeletionHelper.leadingGraphemeLength("👨‍👩‍👧abc"))
        assertEquals("🇨🇳".length, TextDeletionHelper.leadingGraphemeLength("🇨🇳🇺🇸"))
        assertEquals(1, TextDeletionHelper.leadingGraphemeLength("中😀"))
    }
}

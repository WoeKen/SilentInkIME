package io.silentink.ime.rime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FallbackOfflineEngineTest {

    @Test
    fun decodesLongSentenceSingleLetterAssociationsInitialsFuzzyAndLearning() {
        val engine = FallbackOfflineEngine()
        engine.addCustomEntries(mapOf("zdy" to listOf("自定义零审查短语")))

        val (custom, _) = engine.decode("zdy", InputSchema.PINYIN_26)
        assertTrue(custom.any { it.text == "自定义零审查短语" })

        // Long sentence Beam Viterbi: "nihaoshijie" -> "你好世界" (beats fragmented single chars!)
        val (sentence, _) = engine.decode("nihaoshijie", InputSchema.PINYIN_26)
        assertEquals("你好世界", sentence.first().text)

        // Spaced preedit formatting
        assertEquals("ni hao shi jie", engine.formatSpacedPreedit("nihaoshijie", InputSchema.PINYIN_26))

        // Single-letter smart Pinyin prediction
        val (singleW, _) = engine.decode("w", InputSchema.PINYIN_26)
        assertTrue(singleW.any { it.text == "我" })
        assertTrue(singleW.any { it.text == "我们" })

        // Next-word offline association
        val nextAfterToday = engine.predictNextWords("今天")
        assertTrue(nextAfterToday.any { it.text == "天气" })

        // Initials / 简拼
        val (initials, _) = engine.decode("nh", InputSchema.PINYIN_26)
        assertTrue(initials.any { it.text == "你好" })

        // Fuzzy Pinyin / 模糊音
        engine.fuzzyConfig = FuzzyPinyinConfig(enabled = true, zhZ = true)
        val (fuzzy, _) = engine.decode("zongwen", InputSchema.PINYIN_26)
        assertTrue(fuzzy.any { it.text == "中文" })

        // Partial prefix consumption / 续打
        val (partial, _) = engine.decode("nihaoyinsi", InputSchema.PINYIN_26)
        val nihaoCand = partial.firstOrNull { it.text == "你好" }
        assertTrue(nihaoCand != null)
        assertEquals(5, nihaoCand!!.consumedLength)

        // Opt-in local frequency learning
        engine.recordLearnedWord("ni", "逆")
        engine.recordLearnedWord("ni", "逆")
        val (learnedCands, _) = engine.decode("ni", InputSchema.PINYIN_26, applyLearnedBoost = true)
        assertEquals("逆", learnedCands.first().text)

        // Strictly ignored when incognito
        val (incognitoCands, _) = engine.decode("ni", InputSchema.PINYIN_26, applyLearnedBoost = false)
        assertEquals("你", incognitoCands.first().text)
    }
}

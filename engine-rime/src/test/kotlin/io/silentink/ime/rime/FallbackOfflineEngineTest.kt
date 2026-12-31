package io.silentink.ime.rime

import org.junit.Assert.assertTrue
import org.junit.Test

class FallbackOfflineEngineTest {

    @Test
    fun decodesPinyinT9AndCustomPhrases() {
        val engine = FallbackOfflineEngine()
        engine.addCustomEntries(mapOf("zdy" to listOf("自定义零审查短语")))

        val (custom, _) = engine.decode("zdy", InputSchema.PINYIN_26)
        assertTrue(custom.any { it.text == "自定义零审查短语" })

        val (pinyin, _) = engine.decode("yinsi", InputSchema.PINYIN_26)
        assertTrue(pinyin.any { it.text == "隐私" })

        val (t9Cands, syllables) = engine.decode("64", InputSchema.PINYIN_T9)
        assertTrue(syllables.contains("ni"))
        assertTrue(t9Cands.isNotEmpty())
    }
}

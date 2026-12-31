package io.silentink.ime.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class OfflineVoiceEngineTest {

    @Test
    fun cleansSenseVoiceTagsCjkSpacesAndLeadingFillers() {
        assertEquals(
            "今天晚上去吃火锅",
            OfflineVoiceEngine.cleanSenseVoiceOutput("<|zh|><|NEUTRAL|><|Speech|> 嗯，今 天 晚上 去吃 火锅 "),
        )
        assertEquals(
            "我去 GitHub 看一下 hello world",
            OfflineVoiceEngine.cleanSenseVoiceOutput("<|zh|>我去 GitHub 看 一 下 hello   world"),
        )
        assertEquals(
            "明天七点见。",
            OfflineVoiceEngine.cleanSenseVoiceOutput("呃、 明天 七点 见 。"),
        )
    }

    @Test
    fun trimsLeadingAndTrailingSilenceWhilePreservingSpeech() {
        val sampleRate = 16_000
        // 1s silence + 0.5s speech + 1s silence = 2.5s total
        val audio = FloatArray(sampleRate * 5 / 2)
        for (i in sampleRate until (sampleRate * 3 / 2)) {
            audio[i] = if (i % 2 == 0) 0.35f else -0.35f
        }
        val trimmed = OfflineVoiceEngine.trimSilence(audio)
        assertTrue("Expected trimmed audio to be much shorter than raw 40000, got ${trimmed.size}", trimmed.size < 16_000)
        assertTrue("Expected trimmed audio to keep full 8000 speech samples + padding, got ${trimmed.size}", trimmed.size >= 8_000)

        // All-silence audio trims to empty
        val silent = FloatArray(sampleRate * 2)
        assertEquals(0, OfflineVoiceEngine.trimSilence(silent).size)
    }
}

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

    @Test
    fun normalizesQuietMicrophoneAudioAndEncodesValidWav() {
        val quiet = floatArrayOf(0.05f, -0.10f, 0.08f, -0.04f)
        val gained = OfflineVoiceEngine.normalizeAudioGain(quiet)
        val maxAbs = gained.maxOf { kotlin.math.abs(it) }
        assertTrue("Expected normalized peak near 0.78, got $maxAbs", maxAbs > 0.72f && maxAbs <= 0.80f)

        val pcm16 = OfflineVoiceEngine.floatsToPcm16(gained)
        val wav = CloudVoiceClient.encodePcm16ToWav(pcm16, 16_000)
        assertEquals(44 + pcm16.size * 2, wav.size)
        assertEquals("RIFF", String(wav, 0, 4, Charsets.US_ASCII))
        assertEquals("WAVE", String(wav, 8, 4, Charsets.US_ASCII))
        assertEquals("data", String(wav, 36, 4, Charsets.US_ASCII))

        assertEquals("今天晚上吃火锅！", CloudVoiceClient.parseTranscriptionJson("""{"text": "今天晚上吃火锅！"}"""))
        assertEquals("你好", CloudVoiceClient.parseTranscriptionJson("""{"text":"\u4f60\u597d"}"""))
    }

    @Test
    fun detectsStreamingTransducerVsLegacyOfflineModelLayout() {
        val streaming = OfflineVoiceEngine.detectModelLayout(
            arrayOf("encoder.int8.onnx", "decoder.onnx", "joiner.int8.onnx", "tokens.txt"),
        )
        assertTrue(streaming is OfflineVoiceEngine.ModelLayout.StreamingTransducer)
        streaming as OfflineVoiceEngine.ModelLayout.StreamingTransducer
        assertEquals("encoder.int8.onnx", streaming.encoder)
        assertEquals("decoder.onnx", streaming.decoder)
        assertEquals("joiner.int8.onnx", streaming.joiner)

        val legacy = OfflineVoiceEngine.detectModelLayout(arrayOf("model.int8.onnx", "tokens.txt"))
        assertTrue(legacy is OfflineVoiceEngine.ModelLayout.LegacyOffline)

        val missing = OfflineVoiceEngine.detectModelLayout(arrayOf("README.txt"))
        assertTrue(missing is OfflineVoiceEngine.ModelLayout.Missing)
    }
}

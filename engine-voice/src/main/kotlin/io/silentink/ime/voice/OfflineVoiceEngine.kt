package io.silentink.ime.voice

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import androidx.core.content.ContextCompat
import io.silentink.ime.privacy.DataShredder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import kotlin.math.sqrt

sealed interface VoiceUiState {
    data object Idle : VoiceUiState
    data class Listening(val rmsLevel: Float) : VoiceUiState
    data object Decoding : VoiceUiState
    data class Error(val message: String) : VoiceUiState
}

data class VoiceModelStatus(
    val isModelBundled: Boolean,
    val isSherpaRuntimePresent: Boolean,
    val modelName: String,
    val modelSizeBytes: Long,
)

/**
 * Strictly offline on-device voice-to-text engine backed by sherpa-onnx (SenseVoice / Paraformer int8).
 * - Audio PCM frames remain strictly in volatile RAM and are zero-wiped immediately after decoding.
 * - Zero audio files are ever written to flash storage.
 * - Zero network requests or cloud speech APIs.
 */
class OfflineVoiceEngine(private val context: Context) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val modelDir = File(context.noBackupFilesDir, "models/voice")

    private val _state = MutableStateFlow<VoiceUiState>(VoiceUiState.Idle)
    val state: StateFlow<VoiceUiState> = _state.asStateFlow()

    private var recordJob: Job? = null
    private val pcmChunks = ArrayList<ShortArray>()
    private var recognizerInstance: Any? = null

    fun inspectModelStatus(): VoiceModelStatus {
        ensureModelExtracted()
        val files = modelDir.walkTopDown().filter { it.isFile && it.name != ".gitkeep" }.toList()
        val onnxFile = files.firstOrNull { it.name.endsWith(".onnx") }
        val runtimePresent = runCatching {
            Class.forName("com.k2fsa.sherpa.onnx.OfflineRecognizer")
            true
        }.getOrDefault(false)
        return VoiceModelStatus(
            isModelBundled = onnxFile != null,
            isSherpaRuntimePresent = runtimePresent,
            modelName = onnxFile?.name ?: "SenseVoice / Paraformer 离线模型（未注入）",
            modelSizeBytes = files.sumOf { it.length() },
        )
    }

    fun hasRecordPermission(): Boolean {
        return ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.RECORD_AUDIO,
        ) == PackageManager.PERMISSION_GRANTED
    }

    fun startListening() {
        if (!hasRecordPermission()) {
            _state.value = VoiceUiState.Error("请在应用设置中授予麦克风权限（仅本机离线语音转文字）")
            return
        }
        if (recordJob?.isActive == true) return

        clearPcmBuffers()
        _state.value = VoiceUiState.Listening(0f)

        recordJob = scope.launch(Dispatchers.IO) {
            val minBuf = AudioRecord.getMinBufferSize(
                SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
            ).coerceAtLeast(3200)

            val recorder = runCatching {
                AudioRecord(
                    MediaRecorder.AudioSource.VOICE_RECOGNITION,
                    SAMPLE_RATE,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    minBuf * 2,
                )
            }.getOrNull()

            if (recorder == null || recorder.state != AudioRecord.STATE_INITIALIZED) {
                _state.value = VoiceUiState.Error("无法初始化本机麦克风")
                recorder?.release()
                return@launch
            }

            try {
                recorder.startRecording()
                val readBuf = ShortArray(1600) // 100 ms chunks at 16 kHz
                var totalSamples = 0
                while (isActive && totalSamples < MAX_SAMPLES) {
                    val read = recorder.read(readBuf, 0, readBuf.size)
                    if (read > 0) {
                        val copy = readBuf.copyOf(read)
                        synchronized(pcmChunks) { pcmChunks.add(copy) }
                        totalSamples += read
                        _state.value = VoiceUiState.Listening(computeNormalizedRms(copy))
                    }
                }
                DataShredder.wipeShorts(readBuf)
            } finally {
                runCatching { recorder.stop() }
                recorder.release()
            }
        }
    }

    suspend fun stopAndRecognize(): Result<String> = withContext(Dispatchers.Default) {
        recordJob?.cancel()
        recordJob?.join()
        recordJob = null
        _state.value = VoiceUiState.Decoding

        val samples: FloatArray = synchronized(pcmChunks) {
            val total = pcmChunks.sumOf { it.size }
            val out = FloatArray(total)
            var offset = 0
            for (chunk in pcmChunks) {
                for (i in chunk.indices) {
                    out[offset++] = chunk[i] / 32768.0f
                }
                DataShredder.wipeShorts(chunk)
            }
            pcmChunks.clear()
            out
        }

        try {
            if (samples.size < SAMPLE_RATE / 4) {
                _state.value = VoiceUiState.Idle
                return@withContext Result.failure(IllegalStateException("录音过短，请按住重新说话"))
            }
            val text = runOfflineSherpaInference(samples)
            _state.value = VoiceUiState.Idle
            if (text.isBlank()) {
                Result.failure(IllegalStateException("未识别到有效语音"))
            } else {
                Result.success(text.trim())
            }
        } catch (t: Throwable) {
            _state.value = VoiceUiState.Error(t.message ?: "离线语音识别未就绪")
            Result.failure(t)
        } finally {
            // Immediately wipe PCM audio buffer from RAM
            DataShredder.wipeFloats(samples)
        }
    }

    fun cancelAndShred() {
        recordJob?.cancel()
        recordJob = null
        clearPcmBuffers()
        _state.value = VoiceUiState.Idle
    }

    private fun clearPcmBuffers() {
        synchronized(pcmChunks) {
            pcmChunks.forEach { DataShredder.wipeShorts(it) }
            pcmChunks.clear()
        }
    }

    private fun computeNormalizedRms(samples: ShortArray): Float {
        if (samples.isEmpty()) return 0f
        var sumSq = 0.0
        for (s in samples) {
            val v = s / 32768.0
            sumSq += v * v
        }
        return (sqrt(sumSq / samples.size).toFloat() * 4f).coerceIn(0f, 1f)
    }

    private fun ensureModelExtracted() {
        val marker = File(modelDir, ".voice_model_ready")
        if (marker.exists()) return
        runCatching {
            val files = context.assets.list("models/voice").orEmpty()
            if (files.any { it.endsWith(".onnx") }) {
                modelDir.mkdirs()
                for (name in files) {
                    if (name == ".gitkeep") continue
                    context.assets.open("models/voice/$name").use { input ->
                        FileOutputStream(File(modelDir, name)).use { out -> input.copyTo(out) }
                    }
                }
                marker.writeText("ok")
            }
        }
    }

    /**
     * Dynamically invokes com.k2fsa.sherpa.onnx.OfflineRecognizer when bundled in All-in-One builds.
     * Supports SenseVoice int8 (model.int8.onnx + tokens.txt) completely offline.
     */
    private fun runOfflineSherpaInference(samples: FloatArray): String {
        ensureModelExtracted()
        val modelFile = File(modelDir, "model.int8.onnx").takeIf { it.exists() }
            ?: modelDir.listFiles()?.firstOrNull { it.name.endsWith(".onnx") }
            ?: error("离线语音模型未内置（请使用 All-in-One 发布包或运行 fetch_offline_assets.py）")
        val tokensFile = File(modelDir, "tokens.txt").takeIf { it.exists() }
            ?: error("缺少离线语音词表 tokens.txt")

        // Reflective binding to sherpa-onnx Android AAR (avoids compile break when AAR isn't downloaded yet)
        val recognizerClass = runCatching {
            Class.forName("com.k2fsa.sherpa.onnx.OfflineRecognizer")
        }.getOrElse {
            error("缺少 sherpa-onnx 原生运行时库（请运行 fetch_offline_assets.py 或使用 CI All-in-One 包）")
        }

        val recognizer = recognizerInstance ?: buildSherpaRecognizer(recognizerClass, modelFile, tokensFile).also {
            recognizerInstance = it
        }

        val createStream = recognizerClass.getMethod("createStream")
        val stream = createStream.invoke(recognizer)
        val streamClass = stream.javaClass
        streamClass.getMethod("acceptWaveform", FloatArray::class.java, Int::class.javaPrimitiveType)
            .invoke(stream, samples, SAMPLE_RATE)
        recognizerClass.getMethod("decode", streamClass).invoke(recognizer, stream)
        val resultObj = recognizerClass.getMethod("getResult", streamClass).invoke(recognizer, stream)
        val text = resultObj.javaClass.getMethod("getText").invoke(resultObj) as? String ?: ""
        runCatching { streamClass.getMethod("release").invoke(stream) }
        return text
    }

    private fun buildSherpaRecognizer(
        recognizerClass: Class<*>,
        modelFile: File,
        tokensFile: File,
    ): Any {
        val senseVoiceCfgClass = Class.forName("com.k2fsa.sherpa.onnx.OfflineSenseVoiceModelConfig")
        val senseVoiceCfg = senseVoiceCfgClass.getDeclaredConstructor().newInstance()
        senseVoiceCfgClass.getMethod("setModel", String::class.java).invoke(senseVoiceCfg, modelFile.absolutePath)
        senseVoiceCfgClass.getMethod("setUseInverseTextNormalization", Boolean::class.javaPrimitiveType)
            .invoke(senseVoiceCfg, true)

        val modelCfgClass = Class.forName("com.k2fsa.sherpa.onnx.OfflineModelConfig")
        val modelCfg = modelCfgClass.getDeclaredConstructor().newInstance()
        modelCfgClass.getMethod("setSenseVoice", senseVoiceCfgClass).invoke(modelCfg, senseVoiceCfg)
        modelCfgClass.getMethod("setTokens", String::class.java).invoke(modelCfg, tokensFile.absolutePath)
        modelCfgClass.getMethod("setNumThreads", Int::class.javaPrimitiveType).invoke(modelCfg, 2)
        modelCfgClass.getMethod("setDebug", Boolean::class.javaPrimitiveType).invoke(modelCfg, false)

        val recognizerCfgClass = Class.forName("com.k2fsa.sherpa.onnx.OfflineRecognizerConfig")
        val recognizerCfg = recognizerCfgClass.getDeclaredConstructor().newInstance()
        recognizerCfgClass.getMethod("setModelConfig", modelCfgClass).invoke(recognizerCfg, modelCfg)

        val ctor = recognizerClass.getConstructor(
            android.content.res.AssetManager::class.java,
            recognizerCfgClass,
        )
        return ctor.newInstance(null, recognizerCfg)
    }

    companion object {
        private const val SAMPLE_RATE = 16_000
        private const val MAX_SAMPLES = SAMPLE_RATE * 60 // 60 seconds max per utterance
    }
}

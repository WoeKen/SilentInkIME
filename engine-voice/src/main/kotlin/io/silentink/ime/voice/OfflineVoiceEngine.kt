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
 * Strictly offline on-device voice-to-text engine (v1.1.0) backed by sherpa-onnx (SenseVoice int8).
 * - Zero-copy loading directly via Android AssetManager (avoids duplicating 239 MB on device storage!).
 * - Cleans SenseVoice metadata tags (<|zh|><|NEUTRAL|><|Speech|>, etc.) before committing.
 * - Audio PCM frames remain strictly in volatile RAM and are zero-wiped immediately after decoding.
 * - Zero audio files written to flash storage; zero network access.
 */
class OfflineVoiceEngine(private val context: Context) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val _state = MutableStateFlow<VoiceUiState>(VoiceUiState.Idle)
    val state: StateFlow<VoiceUiState> = _state.asStateFlow()

    private var recordJob: Job? = null
    private val pcmChunks = ArrayList<ShortArray>()
    private var recognizerInstance: Any? = null

    init {
        // Reclaim any legacy v1.0.0 duplicated voice model files on disk
        runCatching {
            val legacyDir = File(context.noBackupFilesDir, "models/voice")
            if (legacyDir.exists()) legacyDir.deleteRecursively()
        }
    }

    fun inspectModelStatus(): VoiceModelStatus {
        val assetFiles = runCatching { context.assets.list(VOICE_ASSET_DIR).orEmpty() }.getOrDefault(emptyArray())
        val onnxName = assetFiles.firstOrNull { it.endsWith(".onnx") }
        val approxSize = if (onnxName != null) {
            runCatching {
                context.assets.openFd("$VOICE_ASSET_DIR/$onnxName").use { it.length }
            }.getOrDefault(239_233_841L)
        } else {
            0L
        }
        val runtimePresent = runCatching {
            Class.forName("com.k2fsa.sherpa.onnx.OfflineRecognizer")
            true
        }.getOrDefault(false)
        return VoiceModelStatus(
            isModelBundled = onnxName != null,
            isSherpaRuntimePresent = runtimePresent,
            modelName = onnxName ?: "SenseVoice 离线模型（未内置）",
            modelSizeBytes = approxSize,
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
                return@withContext Result.failure(IllegalStateException("录音过短，请点击麦克风重试"))
            }
            val rawText = runOfflineSherpaInference(samples)
            val cleaned = cleanSenseVoiceOutput(rawText)
            _state.value = VoiceUiState.Idle
            if (cleaned.isBlank()) {
                Result.failure(IllegalStateException("未识别到有效语音"))
            } else {
                Result.success(cleaned)
            }
        } catch (t: Throwable) {
            _state.value = VoiceUiState.Error(t.message ?: "离线语音识别未就绪")
            Result.failure(t)
        } finally {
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

    /**
     * Zero-copy inference directly from APK assets via AssetManager.
     */
    private fun runOfflineSherpaInference(samples: FloatArray): String {
        val assetFiles = context.assets.list(VOICE_ASSET_DIR).orEmpty()
        val onnxName = assetFiles.firstOrNull { it.endsWith(".onnx") }
            ?: error("离线语音模型未内置（请使用 All-in-One 全量包）")
        if ("tokens.txt" !in assetFiles) {
            error("缺少离线语音词表 tokens.txt")
        }

        val recognizerClass = runCatching {
            Class.forName("com.k2fsa.sherpa.onnx.OfflineRecognizer")
        }.getOrElse {
            error("缺少 sherpa-onnx 原生运行时库")
        }

        val recognizer = recognizerInstance ?: buildZeroCopySherpaRecognizer(
            recognizerClass = recognizerClass,
            assetModelPath = "$VOICE_ASSET_DIR/$onnxName",
            assetTokensPath = "$VOICE_ASSET_DIR/tokens.txt",
        ).also { recognizerInstance = it }

        val stream = recognizerClass.getMethod("createStream").invoke(recognizer)
        val streamClass = stream.javaClass
        streamClass.getMethod("acceptWaveform", FloatArray::class.java, Int::class.javaPrimitiveType)
            .invoke(stream, samples, SAMPLE_RATE)
        recognizerClass.getMethod("decode", streamClass).invoke(recognizer, stream)
        val resultObj = recognizerClass.getMethod("getResult", streamClass).invoke(recognizer, stream)
        val text = resultObj.javaClass.getMethod("getText").invoke(resultObj) as? String ?: ""
        runCatching { streamClass.getMethod("release").invoke(stream) }
        return text
    }

    private fun buildZeroCopySherpaRecognizer(
        recognizerClass: Class<*>,
        assetModelPath: String,
        assetTokensPath: String,
    ): Any {
        val senseVoiceCfgClass = Class.forName("com.k2fsa.sherpa.onnx.OfflineSenseVoiceModelConfig")
        val senseVoiceCfg = senseVoiceCfgClass.getDeclaredConstructor().newInstance()
        senseVoiceCfgClass.getMethod("setModel", String::class.java).invoke(senseVoiceCfg, assetModelPath)
        senseVoiceCfgClass.getMethod("setUseInverseTextNormalization", Boolean::class.javaPrimitiveType)
            .invoke(senseVoiceCfg, true)

        val modelCfgClass = Class.forName("com.k2fsa.sherpa.onnx.OfflineModelConfig")
        val modelCfg = modelCfgClass.getDeclaredConstructor().newInstance()
        modelCfgClass.getMethod("setSenseVoice", senseVoiceCfgClass).invoke(modelCfg, senseVoiceCfg)
        modelCfgClass.getMethod("setTokens", String::class.java).invoke(modelCfg, assetTokensPath)
        modelCfgClass.getMethod("setNumThreads", Int::class.javaPrimitiveType).invoke(modelCfg, 2)
        modelCfgClass.getMethod("setDebug", Boolean::class.javaPrimitiveType).invoke(modelCfg, false)

        val recognizerCfgClass = Class.forName("com.k2fsa.sherpa.onnx.OfflineRecognizerConfig")
        val recognizerCfg = recognizerCfgClass.getDeclaredConstructor().newInstance()
        recognizerCfgClass.getMethod("setModelConfig", modelCfgClass).invoke(recognizerCfg, modelCfg)

        val ctor = recognizerClass.getConstructor(
            android.content.res.AssetManager::class.java,
            recognizerCfgClass,
        )
        // Passing context.assets enables zero-copy streaming directly from APK without duplicating 239 MB on disk!
        return ctor.newInstance(context.assets, recognizerCfg)
    }

    companion object {
        private const val SAMPLE_RATE = 16_000
        private const val MAX_SAMPLES = SAMPLE_RATE * 60
        private const val VOICE_ASSET_DIR = "models/voice"
        private val SENSEVOICE_TAG_REGEX = Regex("<\\|[^|>]+\\|>")

        fun cleanSenseVoiceOutput(raw: String): String {
            return raw.replace(SENSEVOICE_TAG_REGEX, "")
                .replace(Regex("\\s+"), " ")
                .trim()
        }
    }
}

package io.silentink.ime.voice

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.core.content.ContextCompat
import io.silentink.ime.privacy.CloudVoiceConfig
import io.silentink.ime.privacy.DataShredder
import io.silentink.ime.privacy.VoiceMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.sqrt

sealed interface VoiceUiState {
    data object Idle : VoiceUiState
    data class Listening(
        val rmsLevel: Float,
        val waveformBars: List<Float> = emptyList(),
        val isModelReady: Boolean = true,
        val partialText: String = "",
        val engineBadge: String = "离线 SenseVoice",
    ) : VoiceUiState

    data class Decoding(val engineBadge: String = "端侧多核识别中") : VoiceUiState
    data class Error(val message: String) : VoiceUiState
}

data class VoiceModelStatus(
    val isModelBundled: Boolean,
    val isSherpaRuntimePresent: Boolean,
    val isSystemSpeechAvailable: Boolean,
    val modelName: String,
    val modelSizeBytes: Long,
)

/**
 * Dual-Track Smart Voice-to-Text Engine (v2.1.2):
 *
 * Track A (Everyday non-incognito & non-isolated apps):
 *   1. Custom Cloud ASR API (SiliconFlow free SenseVoiceSmall / Groq Whisper / OpenAI) if API Key configured
 *   2. Android System Real-Time Streaming SpeechRecognizer (word-by-word partial results, zero config!)
 *   3. Seamless automatic fallback to upgraded local Offline SenseVoice if network/system service is unavailable
 *
 * Track B (Incognito mode, password fields, and all 42+ isolated GFW/E2EE/vault apps):
 *   - 100% HARD-FENCED offline on-device SenseVoice int8 (language="zh" locked + MIC gain normalization + adaptive VAD).
 *   - Zero audio files written to flash storage; PCM buffers zero-wiped immediately after inference.
 */
class OfflineVoiceEngine(private val context: Context) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val mainScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val _state = MutableStateFlow<VoiceUiState>(VoiceUiState.Idle)
    val state: StateFlow<VoiceUiState> = _state.asStateFlow()

    private val modelLock = Any()
    @Volatile
    private var recognizerInstance: Any? = null
    private val isPreloading = AtomicBoolean(false)
    private val isDecoding = AtomicBoolean(false)

    private var recordJob: Job? = null
    private var systemWatchdogJob: Job? = null
    @Volatile
    private var activeAudioRecord: AudioRecord? = null
    @Volatile
    private var stopRequested: Boolean = false
    private val pcmChunks = ArrayList<ShortArray>()
    private val waveformHistory = FloatArray(WAVEFORM_BAR_COUNT)

    // Active runtime voice policy for the current listening session
    @Volatile
    private var activeAllowCloud: Boolean = false
    @Volatile
    private var activeVoiceConfig: CloudVoiceConfig = CloudVoiceConfig()
    @Volatile
    private var activeUsingSystemStreaming: Boolean = false
    @Volatile
    private var systemSpeechUnavailable: Boolean = false

    private var systemRecognizer: SpeechRecognizer? = null
    private var latestSystemPartial: String = ""

    init {
        runCatching {
            val legacyDir = File(context.noBackupFilesDir, "models/voice")
            if (legacyDir.exists()) legacyDir.deleteRecursively()
        }
    }

    fun isSystemSpeechAvailable(): Boolean {
        return runCatching { SpeechRecognizer.isRecognitionAvailable(context) }.getOrDefault(false)
    }

    fun preloadModelAsync() {
        if (recognizerInstance != null) return
        if (!isPreloading.compareAndSet(false, true)) return
        scope.launch(Dispatchers.IO) {
            try {
                ensureRecognizerLoaded()
            } catch (_: Throwable) {
                // Surfaced gracefully during offline decoding if assets are missing
            } finally {
                isPreloading.set(false)
            }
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
            isSystemSpeechAvailable = isSystemSpeechAvailable(),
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

    /**
     * Starts listening using the best permitted track for the current privacy posture.
     * - onDirectResult: invoked automatically when real-time System Streaming Speech delivers final text
     * - onAutoStop: invoked when PCM Auto-VAD detects the user finished speaking
     */
    fun startListening(
        allowCloudVoice: Boolean = false,
        voiceConfig: CloudVoiceConfig = CloudVoiceConfig(mode = VoiceMode.OFFLINE_ONLY),
        onDirectResult: ((String) -> Unit)? = null,
        onAutoStop: (() -> Unit)? = null,
    ) {
        if (!hasRecordPermission()) {
            _state.value = VoiceUiState.Error("请在应用设置中授予麦克风权限")
            return
        }
        if (recordJob?.isActive == true || activeUsingSystemStreaming) return

        activeAllowCloud = allowCloudVoice && voiceConfig.mode != VoiceMode.OFFLINE_ONLY
        activeVoiceConfig = voiceConfig

        val hasCustomCloudApi = activeAllowCloud && voiceConfig.apiKey.isNotBlank() &&
            voiceConfig.apiEndpoint.trim().startsWith("https://")

        val shouldTrySystemStreaming = activeAllowCloud &&
            !systemSpeechUnavailable &&
            isSystemSpeechAvailable() &&
            when (voiceConfig.mode) {
                VoiceMode.SYSTEM_ONLINE -> true
                VoiceMode.AUTO_SMART -> !hasCustomCloudApi // If user explicitly configured SiliconFlow/Groq API, prefer it!
                VoiceMode.CLOUD_API, VoiceMode.OFFLINE_ONLY -> false
            }

        if (shouldTrySystemStreaming && onDirectResult != null) {
            startSystemStreamingSpeech(
                onDirectResult = onDirectResult,
                onFallbackToPcm = {
                    startPcmRecording(
                        useCloudApi = hasCustomCloudApi,
                        onAutoStop = onAutoStop,
                    )
                },
            )
            return
        }

        startPcmRecording(
            useCloudApi = hasCustomCloudApi && (voiceConfig.mode == VoiceMode.CLOUD_API || voiceConfig.mode == VoiceMode.AUTO_SMART),
            onAutoStop = onAutoStop,
        )
    }

    private fun startSystemStreamingSpeech(
        onDirectResult: (String) -> Unit,
        onFallbackToPcm: () -> Unit,
    ) {
        mainScope.launch {
            destroySystemRecognizerOnMain()
            systemWatchdogJob?.cancel()
            latestSystemPartial = ""
            resetWaveformHistory()
            val sr = runCatching { SpeechRecognizer.createSpeechRecognizer(context) }.getOrNull()
            if (sr == null) {
                systemSpeechUnavailable = true
                onFallbackToPcm()
                return@launch
            }
            systemRecognizer = sr
            activeUsingSystemStreaming = true
            var systemReadyOrActive = false
            _state.value = VoiceUiState.Listening(
                rmsLevel = 0f,
                waveformBars = List(WAVEFORM_BAR_COUNT) { 0f },
                isModelReady = true,
                partialText = "",
                engineBadge = "☁ 系统实时语音",
            )

            // Fast startup watchdog: on devices where Google/OEM SpeechRecognizer hangs silently,
            // fall back immediately to PCM recording instead of stalling 3-5 seconds!
            systemWatchdogJob = scope.launch {
                delay(SYSTEM_READY_TIMEOUT_MS)
                if (activeUsingSystemStreaming && !systemReadyOrActive) {
                    activeUsingSystemStreaming = false
                    systemSpeechUnavailable = true
                    mainScope.launch { destroySystemRecognizerOnMain() }
                    onFallbackToPcm()
                }
            }

            sr.setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) {
                    systemReadyOrActive = true
                    systemWatchdogJob?.cancel()
                }
                override fun onBeginningOfSpeech() {
                    systemReadyOrActive = true
                    systemWatchdogJob?.cancel()
                }
                override fun onRmsChanged(rmsdB: Float) {
                    if (!activeUsingSystemStreaming) return
                    val norm = ((rmsdB + 2f) / 12f).coerceIn(0f, 1f)
                    if (norm > 0.02f) {
                        systemReadyOrActive = true
                        systemWatchdogJob?.cancel()
                    }
                    _state.value = VoiceUiState.Listening(
                        rmsLevel = norm,
                        waveformBars = pushWaveformSample(norm),
                        isModelReady = true,
                        partialText = latestSystemPartial,
                        engineBadge = "☁ 系统实时语音",
                    )
                }

                override fun onBufferReceived(buffer: ByteArray?) {}
                override fun onEndOfSpeech() {
                    systemWatchdogJob?.cancel()
                    if (activeUsingSystemStreaming) {
                        _state.value = VoiceUiState.Decoding("☁ 正在输出最终结果…")
                    }
                }

                override fun onPartialResults(partialResults: Bundle?) {
                    val partial = partialResults
                        ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                        ?.firstOrNull()
                        ?.trim()
                        .orEmpty()
                    if (partial.isNotEmpty() && activeUsingSystemStreaming) {
                        systemReadyOrActive = true
                        systemWatchdogJob?.cancel()
                        latestSystemPartial = partial
                        _state.value = VoiceUiState.Listening(
                            rmsLevel = 0.45f,
                            waveformBars = pushWaveformSample(0.45f),
                            isModelReady = true,
                            partialText = partial,
                            engineBadge = "☁ 系统实时语音",
                        )
                    }
                }

                override fun onResults(results: Bundle?) {
                    systemWatchdogJob?.cancel()
                    val finalText = results
                        ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                        ?.firstOrNull()
                        ?.trim()
                        .orEmpty()
                        .ifEmpty { latestSystemPartial }
                    val cleaned = cleanSenseVoiceOutput(finalText)
                    activeUsingSystemStreaming = false
                    latestSystemPartial = ""
                    destroySystemRecognizerOnMain()
                    _state.value = VoiceUiState.Idle
                    if (cleaned.isNotEmpty()) {
                        onDirectResult(cleaned)
                    } else {
                        _state.value = VoiceUiState.Error("未识别到语音，请重试")
                    }
                }

                override fun onError(error: Int) {
                    systemWatchdogJob?.cancel()
                    val partialBackup = cleanSenseVoiceOutput(latestSystemPartial)
                    activeUsingSystemStreaming = false
                    latestSystemPartial = ""
                    destroySystemRecognizerOnMain()

                    if (partialBackup.isNotEmpty()) {
                        _state.value = VoiceUiState.Idle
                        onDirectResult(partialBackup)
                        return
                    }

                    // If system speech service is unavailable, blocked, or errored -> seamlessly fall back to PCM track!
                    val isHardServiceFailure = error == SpeechRecognizer.ERROR_CLIENT ||
                        error == SpeechRecognizer.ERROR_NETWORK ||
                        error == SpeechRecognizer.ERROR_NETWORK_TIMEOUT ||
                        error == SpeechRecognizer.ERROR_SERVER ||
                        error == SpeechRecognizer.ERROR_RECOGNIZER_BUSY ||
                        error == SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS
                    if (isHardServiceFailure) {
                        systemSpeechUnavailable = true
                        onFallbackToPcm()
                    } else {
                        _state.value = VoiceUiState.Idle
                    }
                }

                override fun onEvent(eventType: Int, params: Bundle?) {}
            })

            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, "zh-CN")
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
                putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, false)
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 650L)
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 550L)
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS, 500L)
            }
            runCatching { sr.startListening(intent) }.onFailure {
                systemWatchdogJob?.cancel()
                activeUsingSystemStreaming = false
                systemSpeechUnavailable = true
                destroySystemRecognizerOnMain()
                onFallbackToPcm()
            }
        }
    }

    private fun startPcmRecording(
        useCloudApi: Boolean,
        onAutoStop: (() -> Unit)?,
    ) {
        if (recordJob?.isActive == true) return

        // Only pre-warm the 239 MB offline ONNX model when offline SenseVoice will be used (or as backup)
        if (!useCloudApi) {
            preloadModelAsync()
        }
        clearPcmBuffers()
        resetWaveformHistory()
        stopRequested = false

        val badge = if (useCloudApi) {
            "☁ 云端大模型语音"
        } else {
            "🔒 纯离线 SenseVoice"
        }
        _state.value = VoiceUiState.Listening(
            rmsLevel = 0f,
            waveformBars = List(WAVEFORM_BAR_COUNT) { 0f },
            isModelReady = useCloudApi || recognizerInstance != null,
            partialText = "",
            engineBadge = badge,
        )

        recordJob = scope.launch(Dispatchers.IO) {
            val minBuf = AudioRecord.getMinBufferSize(
                SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
            ).coerceAtLeast(1920)

            // Use AudioSource.MIC (hardware AGC enabled on Android) for clear dorm-room voice pickup
            val recorder = runCatching {
                AudioRecord(
                    MediaRecorder.AudioSource.MIC,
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

            activeAudioRecord = recorder
            try {
                recorder.startRecording()
                val readBuf = ShortArray(CHUNK_SAMPLES) // 30 ms chunks (33 Hz smooth voiceprint)
                var totalSamples = 0
                var frameIdx = 0
                var ambientNoiseAccum = 0f
                var ambientFloor = 0.022f
                var speechFrames = 0
                var silenceAfterSpeechMs = 0
                var autoStopTriggered = false

                while (isActive && !stopRequested && totalSamples < MAX_SAMPLES) {
                    val read = recorder.read(readBuf, 0, readBuf.size)
                    if (read > 0) {
                        val copy = readBuf.copyOf(read)
                        synchronized(pcmChunks) { pcmChunks.add(copy) }
                        totalSamples += read
                        val rms = computeNormalizedRms(copy)
                        frameIdx++

                        // Fast 90 ms (3-frame) ambient noise calibration capped so instant speech isn't treated as noise
                        if (frameIdx <= 3) {
                            ambientNoiseAccum += rms.coerceAtMost(0.08f)
                            ambientFloor = (ambientNoiseAccum / frameIdx).coerceIn(0.015f, 0.07f)
                        }

                        _state.value = VoiceUiState.Listening(
                            rmsLevel = rms,
                            waveformBars = pushWaveformSample(rms),
                            isModelReady = useCloudApi || recognizerInstance != null,
                            partialText = "",
                            engineBadge = badge,
                        )

                        // Adaptive noise-floor-aware fast Auto-VAD
                        if (onAutoStop != null && frameIdx > 3) {
                            val speechThresh = max(0.052f, ambientFloor * 2.1f)
                            val silenceThresh = max(0.032f, ambientFloor * 1.4f)
                            if (rms >= speechThresh) {
                                speechFrames++
                                silenceAfterSpeechMs = 0
                            } else if (speechFrames >= 3 && rms < silenceThresh) {
                                silenceAfterSpeechMs += CHUNK_MS
                                if (silenceAfterSpeechMs >= VAD_AUTO_STOP_SILENCE_MS) {
                                    autoStopTriggered = true
                                    break
                                }
                            }
                        }
                    } else if (read < 0) {
                        break
                    }
                }
                DataShredder.wipeShorts(readBuf)
                if (autoStopTriggered && !stopRequested) {
                    onAutoStop?.invoke()
                }
            } finally {
                if (activeAudioRecord === recorder) activeAudioRecord = null
                runCatching { recorder.stop() }
                recorder.release()
            }
        }
    }

    suspend fun stopAndRecognize(): Result<String> = withContext(Dispatchers.Default) {
        // If System Streaming Speech is active, ask it to finalize immediately!
        if (activeUsingSystemStreaming) {
            withContext(Dispatchers.Main.immediate) {
                runCatching { systemRecognizer?.stopListening() }
            }
            return@withContext Result.failure(IllegalStateException("SYSTEM_STREAMING_FINALIZING"))
        }

        if (!isDecoding.compareAndSet(false, true)) {
            return@withContext Result.failure(IllegalStateException("正在识别中"))
        }
        try {
            stopRequested = true
            runCatching { activeAudioRecord?.stop() }
            recordJob?.cancel()
            recordJob?.join()
            recordJob = null

            val useCloudApi = activeAllowCloud &&
                activeVoiceConfig.apiKey.isNotBlank() &&
                activeVoiceConfig.apiEndpoint.trim().startsWith("https://") &&
                (activeVoiceConfig.mode == VoiceMode.CLOUD_API || activeVoiceConfig.mode == VoiceMode.AUTO_SMART)

            _state.value = VoiceUiState.Decoding(
                if (useCloudApi) "☁ 云端大模型极速转写中…" else "🔒 端侧 SenseVoice 识别中…",
            )

            val rawFloats: FloatArray = synchronized(pcmChunks) {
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

            val trimmed = trimSilence(rawFloats)
            val gained = normalizeAudioGain(trimmed)
            try {
                if (gained.size < SAMPLE_RATE / 5) {
                    _state.value = VoiceUiState.Idle
                    return@withContext Result.failure(IllegalStateException("未检测到有效人声，请重试"))
                }

                // Track A: Try Cloud Whisper / SiliconFlow SenseVoice API first if permitted & configured
                if (useCloudApi) {
                    val pcm16 = floatsToPcm16(gained)
                    try {
                        val cloudRes = CloudVoiceClient.transcribe(pcm16, SAMPLE_RATE, activeVoiceConfig)
                        if (cloudRes.isSuccess) {
                            val cleaned = cleanSenseVoiceOutput(cloudRes.getOrThrow())
                            if (cleaned.isNotEmpty()) {
                                _state.value = VoiceUiState.Idle
                                return@withContext Result.success(cleaned)
                            }
                        }
                    } finally {
                        DataShredder.wipeShorts(pcm16)
                    }
                    // Cloud failed or timed out -> seamlessly fall back to local offline SenseVoice on the SAME audio!
                    _state.value = VoiceUiState.Decoding("云端不可用，自动切回端侧识别…")
                }

                // Track B: Upgraded Local Offline SenseVoice (zh locked + auto-gained audio)
                val rawText = runOfflineSherpaInference(gained)
                val cleaned = cleanSenseVoiceOutput(rawText)
                _state.value = VoiceUiState.Idle
                if (cleaned.isBlank()) {
                    Result.failure(IllegalStateException("未识别到有效语音"))
                } else {
                    Result.success(cleaned)
                }
            } catch (t: Throwable) {
                _state.value = VoiceUiState.Error(t.message ?: "语音识别失败")
                Result.failure(t)
            } finally {
                DataShredder.wipeFloats(rawFloats)
                if (trimmed !== rawFloats) DataShredder.wipeFloats(trimmed)
                if (gained !== trimmed && gained !== rawFloats) DataShredder.wipeFloats(gained)
            }
        } finally {
            isDecoding.set(false)
        }
    }

    fun cancelAndShred() {
        stopRequested = true
        systemWatchdogJob?.cancel()
        systemWatchdogJob = null
        runCatching { activeAudioRecord?.stop() }
        recordJob?.cancel()
        recordJob = null
        clearPcmBuffers()
        resetWaveformHistory()
        if (activeUsingSystemStreaming) {
            activeUsingSystemStreaming = false
            latestSystemPartial = ""
            mainScope.launch { destroySystemRecognizerOnMain() }
        }
        _state.value = VoiceUiState.Idle
    }

    private fun pushWaveformSample(rms: Float): List<Float> {
        val boosted = sqrt(rms.coerceIn(0f, 1f).toDouble()).toFloat().coerceIn(0f, 1f)
        synchronized(waveformHistory) {
            for (i in waveformHistory.lastIndex downTo 1) {
                waveformHistory[i] = waveformHistory[i - 1]
            }
            waveformHistory[0] = boosted
            return waveformHistory.toList()
        }
    }

    private fun resetWaveformHistory() {
        synchronized(waveformHistory) {
            waveformHistory.fill(0f)
        }
    }

    private fun destroySystemRecognizerOnMain() {
        runCatching { systemRecognizer?.cancel() }
        runCatching { systemRecognizer?.destroy() }
        systemRecognizer = null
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

    private fun ensureRecognizerLoaded(): Any {
        recognizerInstance?.let { return it }
        synchronized(modelLock) {
            recognizerInstance?.let { return it }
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
            return buildZeroCopySherpaRecognizer(
                recognizerClass = recognizerClass,
                assetModelPath = "$VOICE_ASSET_DIR/$onnxName",
                assetTokensPath = "$VOICE_ASSET_DIR/tokens.txt",
            ).also { recognizerInstance = it }
        }
    }

    private fun runOfflineSherpaInference(samples: FloatArray): String {
        val recognizer = ensureRecognizerLoaded()
        val recognizerClass = recognizer.javaClass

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
        // Lock primary language to Chinese ("zh") — drastically improves Mandarin accuracy & speed (still handles embedded English!)
        senseVoiceCfgClass.getMethod("setLanguage", String::class.java).invoke(senseVoiceCfg, "zh")
        senseVoiceCfgClass.getMethod("setUseInverseTextNormalization", Boolean::class.javaPrimitiveType)
            .invoke(senseVoiceCfg, true)

        val optimalThreads = Runtime.getRuntime().availableProcessors().coerceIn(2, 4)

        val modelCfgClass = Class.forName("com.k2fsa.sherpa.onnx.OfflineModelConfig")
        val modelCfg = modelCfgClass.getDeclaredConstructor().newInstance()
        modelCfgClass.getMethod("setSenseVoice", senseVoiceCfgClass).invoke(modelCfg, senseVoiceCfg)
        modelCfgClass.getMethod("setTokens", String::class.java).invoke(modelCfg, assetTokensPath)
        modelCfgClass.getMethod("setNumThreads", Int::class.javaPrimitiveType).invoke(modelCfg, optimalThreads)
        modelCfgClass.getMethod("setDebug", Boolean::class.javaPrimitiveType).invoke(modelCfg, false)

        val recognizerCfgClass = Class.forName("com.k2fsa.sherpa.onnx.OfflineRecognizerConfig")
        val recognizerCfg = recognizerCfgClass.getDeclaredConstructor().newInstance()
        recognizerCfgClass.getMethod("setModelConfig", modelCfgClass).invoke(recognizerCfg, modelCfg)

        val ctor = recognizerClass.getConstructor(
            android.content.res.AssetManager::class.java,
            recognizerCfgClass,
        )
        return ctor.newInstance(context.assets, recognizerCfg)
    }

    companion object {
        private const val SAMPLE_RATE = 16_000
        private const val CHUNK_SAMPLES = 480 // 30 ms (33 Hz voiceprint + snappy stop)
        private const val CHUNK_MS = 30
        private const val WAVEFORM_BAR_COUNT = 12
        private const val SYSTEM_READY_TIMEOUT_MS = 1_200L
        private const val MAX_SAMPLES = SAMPLE_RATE * 60
        private const val VOICE_ASSET_DIR = "models/voice"
        private const val VAD_AUTO_STOP_SILENCE_MS = 680
        private const val SILENCE_TRIM_THRESHOLD = 0.012f
        private const val SILENCE_TRIM_PAD_SAMPLES = SAMPLE_RATE / 10 // 100 ms tight padding

        private val SENSEVOICE_TAG_REGEX = Regex("<\\|[^|>]+\\|>")
        private val CJK_INTER_SPACE_REGEX = Regex("([\\u4E00-\\u9FFF，。？！、；：])\\s+([\\u4E00-\\u9FFF，。？！、；：])")
        private val LEADING_FILLER_REGEX = Regex("^(嗯|呃|额|啊)[，,、\\s]+")

        fun trimSilence(samples: FloatArray): FloatArray {
            if (samples.size <= SILENCE_TRIM_PAD_SAMPLES * 2) return samples
            var firstVoice = -1
            var lastVoice = -1
            val step = 160
            var i = 0
            while (i < samples.size) {
                var peak = 0f
                val end = minOf(i + step, samples.size)
                for (j in i until end) {
                    val a = abs(samples[j])
                    if (a > peak) peak = a
                }
                if (peak >= SILENCE_TRIM_THRESHOLD) {
                    if (firstVoice < 0) firstVoice = i
                    lastVoice = end
                }
                i = end
            }
            if (firstVoice < 0 || lastVoice <= firstVoice) return FloatArray(0)
            val start = (firstVoice - SILENCE_TRIM_PAD_SAMPLES).coerceAtLeast(0)
            val end = (lastVoice + SILENCE_TRIM_PAD_SAMPLES).coerceAtMost(samples.size)
            return if (start == 0 && end == samples.size) samples else samples.copyOfRange(start, end)
        }

        /** Normalizes quiet microphone audio cleanly toward 0.78 peak (max 8x gain) so ASR accuracy jumps dramatically. */
        fun normalizeAudioGain(samples: FloatArray): FloatArray {
            if (samples.isEmpty()) return samples
            var peak = 0f
            for (v in samples) {
                val a = abs(v)
                if (a > peak) peak = a
            }
            if (peak < 0.01f || peak >= 0.70f) return samples
            val gain = (0.78f / peak).coerceAtMost(8.0f)
            val out = FloatArray(samples.size)
            for (i in samples.indices) {
                out[i] = (samples[i] * gain).coerceIn(-0.99f, 0.99f)
            }
            return out
        }

        internal fun floatsToPcm16(samples: FloatArray): ShortArray {
            val out = ShortArray(samples.size)
            for (i in samples.indices) {
                out[i] = (samples[i].coerceIn(-1f, 1f) * 32767f).toInt().toShort()
            }
            return out
        }

        fun cleanSenseVoiceOutput(raw: String): String {
            var s = raw.replace(SENSEVOICE_TAG_REGEX, "")
                .replace(Regex("\\s+"), " ")
                .trim()
            var prev: String
            do {
                prev = s
                s = s.replace(CJK_INTER_SPACE_REGEX, "$1$2")
            } while (s != prev)
            s = s.replace(LEADING_FILLER_REGEX, "").trim()
            return s
        }
    }
}

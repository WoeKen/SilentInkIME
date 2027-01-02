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
import java.lang.reflect.Method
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
        val engineBadge: String = "🔒 纯离线流式",
        val isPushToTalk: Boolean = false,
    ) : VoiceUiState

    data class Decoding(
        val engineBadge: String = "☁ 云端大模型高精度校验中…",
        val previewText: String = "",
    ) : VoiceUiState

    data class Error(val message: String) : VoiceUiState
}

data class VoiceModelStatus(
    val isModelBundled: Boolean,
    val isStreamingModel: Boolean = false,
    val isSherpaRuntimePresent: Boolean,
    val isSystemSpeechAvailable: Boolean,
    val modelName: String,
    val modelSizeBytes: Long,
)

/**
 * Dual-Track Flagship Voice-to-Text Engine (v2.4.0):
 *
 * Track A (Everyday non-incognito & non-isolated apps with Cloud Voice API Key):
 *   - Cloud LLM ASR (SiliconFlow free FunAudioLLM/SenseVoiceSmall or Groq whisper-large-v3-turbo)
 *     for maximum accuracy & punctuation, paired with HTTP Keep-Alive connection reuse,
 *     SIMULTANEOUS on-device streaming live preview while speaking, and 0ms instant local fallback
 *     if the cloud endpoint ever times out!
 *
 * Track B (Incognito mode, password fields, all 42+ isolated GFW/E2EE/vault apps, or no Cloud Key):
 *   - 100% HARD-FENCED on-device TRUE STREAMING ASR (X-ASR 480ms Zipformer-Transducer zh-en + punct int8):
 *     word-by-word real-time text while speaking, <50ms finalization on release/pause,
 *     zero audio files written to flash storage, PCM buffers zero-wiped immediately after inference.
 *   - Automatically stays backward-compatible if a legacy single-file OfflineRecognizer (SenseVoice)
 *     is bundled locally.
 */
class OfflineVoiceEngine(private val context: Context) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val mainScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val _state = MutableStateFlow<VoiceUiState>(VoiceUiState.Idle)
    val state: StateFlow<VoiceUiState> = _state.asStateFlow()

    private val modelLock = Any()
    @Volatile
    private var onlineRecognizerInstance: Any? = null
    @Volatile
    private var onlineMethodCache: OnlineMethodCache? = null
    @Volatile
    private var offlineRecognizerInstance: Any? = null
    @Volatile
    private var offlineMethodCache: OfflineMethodCache? = null
    private val isPreloading = AtomicBoolean(false)
    private val isDecoding = AtomicBoolean(false)

    private var recordJob: Job? = null
    private var systemWatchdogJob: Job? = null
    private var idleUnloadJob: Job? = null
    @Volatile
    private var activeAudioRecord: AudioRecord? = null
    @Volatile
    private var stopRequested: Boolean = false
    @Volatile
    private var cancelRequested: Boolean = false
    @Volatile
    private var autoVadEnabled: Boolean = true
    @Volatile
    private var activeEngineBadge: String = "🔒 纯离线流式"
    @Volatile
    private var finalizedStreamingText: String = ""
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

    fun isLocalModelLoaded(): Boolean = onlineRecognizerInstance != null || offlineRecognizerInstance != null

    fun preloadModelAsync() {
        idleUnloadJob?.cancel()
        if (isLocalModelLoaded()) {
            scheduleIdleUnload()
            return
        }
        if (!isPreloading.compareAndSet(false, true)) return
        scope.launch(Dispatchers.IO) {
            try {
                ensureBestLocalRecognizerLoaded()
                scheduleIdleUnload()
            } catch (_: Throwable) {
                // Surfaced gracefully during offline decoding if assets are missing
            } finally {
                isPreloading.set(false)
            }
        }
    }

    /**
     * Releases the native ONNX voice recognizer (~140MB native RAM) when voice is completely idle.
     * Invoked automatically after 5 minutes of inactivity, on screen-off, or on Android onTrimMemory().
     * Reloads transparently on next voice session.
     */
    fun releaseLocalModelIfIdle() {
        if (recordJob?.isActive == true || isDecoding.get() || activeUsingSystemStreaming) return
        idleUnloadJob?.cancel()
        idleUnloadJob = null
        synchronized(modelLock) {
            if (recordJob?.isActive == true || isDecoding.get()) return
            onlineRecognizerInstance?.let { rec ->
                runCatching { onlineMethodCache?.releaseRec?.invoke(rec) }
            }
            offlineRecognizerInstance?.let { rec ->
                runCatching { offlineMethodCache?.releaseRec?.invoke(rec) }
            }
            onlineRecognizerInstance = null
            offlineRecognizerInstance = null
        }
    }

    private fun scheduleIdleUnload() {
        idleUnloadJob?.cancel()
        idleUnloadJob = scope.launch {
            delay(IDLE_UNLOAD_TIMEOUT_MS)
            releaseLocalModelIfIdle()
        }
    }

    fun inspectModelStatus(): VoiceModelStatus {
        val assetFiles = runCatching { context.assets.list(VOICE_ASSET_DIR).orEmpty() }.getOrDefault(emptyArray())
        val layout = detectModelLayout(assetFiles)
        val totalSize = when (layout) {
            is ModelLayout.StreamingTransducer -> listOf(layout.encoder, layout.decoder, layout.joiner, layout.tokens).sumOf { f ->
                runCatching { context.assets.openFd("$VOICE_ASSET_DIR/$f").use { it.length } }.getOrDefault(0L)
            }
            is ModelLayout.LegacyOffline -> runCatching {
                context.assets.openFd("$VOICE_ASSET_DIR/${layout.model}").use { it.length }
            }.getOrDefault(0L)
            ModelLayout.Missing -> 0L
        }
        val onlineRuntimePresent = runCatching {
            Class.forName("com.k2fsa.sherpa.onnx.OnlineRecognizer")
            true
        }.getOrDefault(false)
        val offlineRuntimePresent = runCatching {
            Class.forName("com.k2fsa.sherpa.onnx.OfflineRecognizer")
            true
        }.getOrDefault(false)

        return when (layout) {
            is ModelLayout.StreamingTransducer -> VoiceModelStatus(
                isModelBundled = true,
                isStreamingModel = true,
                isSherpaRuntimePresent = onlineRuntimePresent,
                isSystemSpeechAvailable = isSystemSpeechAvailable(),
                modelName = "X-ASR 流式双语+标点 (${layout.encoder})",
                modelSizeBytes = totalSize,
            )
            is ModelLayout.LegacyOffline -> VoiceModelStatus(
                isModelBundled = true,
                isStreamingModel = false,
                isSherpaRuntimePresent = offlineRuntimePresent,
                isSystemSpeechAvailable = isSystemSpeechAvailable(),
                modelName = layout.model,
                modelSizeBytes = totalSize,
            )
            ModelLayout.Missing -> VoiceModelStatus(
                isModelBundled = false,
                isStreamingModel = false,
                isSherpaRuntimePresent = onlineRuntimePresent || offlineRuntimePresent,
                isSystemSpeechAvailable = isSystemSpeechAvailable(),
                modelName = "离线语音模型（未内置）",
                modelSizeBytes = 0L,
            )
        }
    }

    fun hasRecordPermission(): Boolean {
        return ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.RECORD_AUDIO,
        ) == PackageManager.PERMISSION_GRANTED
    }

    /**
     * Switches a push-to-talk session that turned out to be a quick tap (<260ms)
     * seamlessly into hands-free Auto-VAD mode without interrupting recording.
     */
    fun enableAutoVadForActiveSession() {
        autoVadEnabled = true
        val cur = _state.value
        if (cur is VoiceUiState.Listening && cur.isPushToTalk) {
            _state.value = cur.copy(isPushToTalk = false)
        }
    }

    /**
     * Starts listening using the best permitted track for the current privacy posture.
     * - pushToTalk: when true, Auto-VAD stays suppressed until finger release (0ms release-to-commit!)
     * - onDirectResult: invoked automatically when System Streaming Speech delivers final text
     * - onAutoStop: invoked when PCM Auto-VAD / Streaming Endpoint detects speech completion
     */
    fun startListening(
        allowCloudVoice: Boolean = false,
        voiceConfig: CloudVoiceConfig = CloudVoiceConfig(mode = VoiceMode.OFFLINE_ONLY),
        pushToTalk: Boolean = false,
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
        autoVadEnabled = !pushToTalk

        val hasCustomCloudApi = activeAllowCloud && voiceConfig.apiKey.isNotBlank() &&
            voiceConfig.apiEndpoint.trim().startsWith("https://")

        // Only try Android System SpeechRecognizer when user explicitly selects SYSTEM_ONLINE;
        // in AUTO_SMART mode we prefer Cloud LLM API (if configured) or our zero-wait True Offline Streaming X-ASR,
        // avoiding the 1.2s broken-system-speech hang on mainland China ROMs!
        val shouldTrySystemStreaming = activeAllowCloud &&
            voiceConfig.mode == VoiceMode.SYSTEM_ONLINE &&
            !systemSpeechUnavailable &&
            isSystemSpeechAvailable()

        if (shouldTrySystemStreaming && onDirectResult != null) {
            startSystemStreamingSpeech(
                onDirectResult = onDirectResult,
                onFallbackToPcm = {
                    startPcmRecording(
                        useCloudApi = hasCustomCloudApi,
                        pushToTalk = pushToTalk,
                        onAutoStop = onAutoStop,
                    )
                },
            )
            return
        }

        val useCloudApi = hasCustomCloudApi &&
            (voiceConfig.mode == VoiceMode.CLOUD_API || voiceConfig.mode == VoiceMode.AUTO_SMART)

        startPcmRecording(
            useCloudApi = useCloudApi,
            pushToTalk = pushToTalk,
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
                isPushToTalk = !autoVadEnabled,
            )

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
                        isPushToTalk = !autoVadEnabled,
                    )
                }

                override fun onBufferReceived(buffer: ByteArray?) {}
                override fun onEndOfSpeech() {
                    systemWatchdogJob?.cancel()
                    if (activeUsingSystemStreaming) {
                        _state.value = VoiceUiState.Decoding(
                            engineBadge = "☁ 正在输出最终结果…",
                            previewText = latestSystemPartial,
                        )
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
                            isPushToTalk = !autoVadEnabled,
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
        pushToTalk: Boolean,
        onAutoStop: (() -> Unit)?,
    ) {
        if (recordJob?.isActive == true) return
        idleUnloadJob?.cancel()

        // Pre-warm local streaming model in parallel (gives real-time live preview even in Cloud mode
        // AND instant 0ms fallback if cloud ever times out!)
        preloadModelAsync()
        clearPcmBuffers()
        resetWaveformHistory()
        stopRequested = false
        cancelRequested = false
        finalizedStreamingText = ""

        val badge = if (useCloudApi) {
            "☁ 云端大模型 · 端侧实时预览"
        } else {
            "🔒 纯离线流式"
        }
        activeEngineBadge = badge

        _state.value = VoiceUiState.Listening(
            rmsLevel = 0f,
            waveformBars = List(WAVEFORM_BAR_COUNT) { 0f },
            isModelReady = useCloudApi || isLocalModelLoaded(),
            partialText = "",
            engineBadge = badge,
            isPushToTalk = pushToTalk,
        )

        recordJob = scope.launch(Dispatchers.IO) {
            val minBuf = AudioRecord.getMinBufferSize(
                SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
            ).coerceAtLeast(1920)

            val recBufBytes = maxOf(minBuf * 4, SAMPLE_RATE * 2) // 1s ring buffer prevents drops during streaming decode
            val recorder = runCatching {
                AudioRecord(
                    MediaRecorder.AudioSource.MIC,
                    SAMPLE_RATE,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    recBufBytes,
                )
            }.getOrNull()

            if (recorder == null || recorder.state != AudioRecord.STATE_INITIALIZED) {
                _state.value = VoiceUiState.Error("无法初始化本机麦克风")
                recorder?.release()
                return@launch
            }

            activeAudioRecord = recorder
            var activeOnlineStream: Any? = null
            var activeOnlineRec: Any? = null
            var fedChunkCount = 0
            var livePartial = ""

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

                        // Fast 90 ms ambient floor calibration capped so immediate speech isn't misclassified as noise
                        if (frameIdx <= 3) {
                            ambientNoiseAccum += rms.coerceAtMost(0.08f)
                            ambientFloor = (ambientNoiseAccum / frameIdx).coerceIn(0.015f, 0.07f)
                        }

                        // Live True-Streaming on-device decode (feeds 30ms frames as user speaks!)
                        val rec = activeOnlineRec ?: onlineRecognizerInstance
                        if (rec != null) {
                            if (activeOnlineStream == null) {
                                activeOnlineRec = rec
                                activeOnlineStream = runCatching { createOnlineStream(rec) }.getOrNull()
                                // Catch up any chunks recorded while model was finishing warm-up
                                if (activeOnlineStream != null) {
                                    val backlog = synchronized(pcmChunks) { pcmChunks.toList() }
                                    for (c in backlog) {
                                        feedOnlineChunk(rec, activeOnlineStream, c)
                                    }
                                    fedChunkCount = backlog.size
                                }
                            } else {
                                feedOnlineChunk(rec, activeOnlineStream, copy)
                                fedChunkCount++
                            }
                            if (activeOnlineStream != null) {
                                val textNow = cleanSenseVoiceOutput(readOnlineResultText(rec, activeOnlineStream))
                                if (textNow.isNotEmpty()) {
                                    livePartial = textNow
                                }
                            }
                        }

                        val bars = pushWaveformSample(rms)
                        _state.value = VoiceUiState.Listening(
                            rmsLevel = rms,
                            waveformBars = bars,
                            isModelReady = useCloudApi || isLocalModelLoaded(),
                            partialText = livePartial,
                            engineBadge = activeEngineBadge,
                            isPushToTalk = !autoVadEnabled,
                        )

                        // Fixed Auto-VAD (zero noise-floor dead zone!) + streaming endpoint detection.
                        // Completely bypassed while user holds Push-to-Talk so release triggers 0ms stop.
                        if (onAutoStop != null && autoVadEnabled && frameIdx > 3) {
                            val speechThresh = max(0.050f, ambientFloor * 2.0f)
                            if (rms >= speechThresh) {
                                speechFrames++
                                silenceAfterSpeechMs = 0
                            } else if (speechFrames >= 3) {
                                // Every sub-speech frame counts cleanly (eliminates the old dead-zone stall!)
                                silenceAfterSpeechMs += CHUNK_MS
                                val endpointHit = activeOnlineStream != null &&
                                    activeOnlineRec != null &&
                                    livePartial.isNotEmpty() &&
                                    silenceAfterSpeechMs >= 360 &&
                                    isOnlineEndpoint(activeOnlineRec, activeOnlineStream)
                                if (silenceAfterSpeechMs >= VAD_AUTO_STOP_SILENCE_MS || endpointHit) {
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

                // Flush remaining 320ms tail on the SAME thread before recordJob finishes (0 race conditions, <40ms!)
                if (!cancelRequested && activeOnlineStream != null && activeOnlineRec != null) {
                    val rec = activeOnlineRec
                    val stream = activeOnlineStream
                    val tailText = runCatching {
                        finishOnlineStreamAndGetText(rec, stream)
                    }.getOrDefault("")
                    finalizedStreamingText = cleanSenseVoiceOutput(tailText).ifEmpty { livePartial }
                } else if (!cancelRequested) {
                    finalizedStreamingText = livePartial
                }

                if (autoStopTriggered && !stopRequested && !cancelRequested) {
                    onAutoStop?.invoke()
                }
            } finally {
                if (activeOnlineStream != null) {
                    runCatching { releaseOnlineStream(activeOnlineStream) }
                }
                if (activeAudioRecord === recorder) activeAudioRecord = null
                runCatching { recorder.stop() }
                recorder.release()
            }
        }
    }

    suspend fun stopAndRecognize(): Result<String> = withContext(Dispatchers.Default) {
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
            recordJob?.join()
            recordJob = null

            val streamingFinal = finalizedStreamingText
            finalizedStreamingText = ""

            val useCloudApi = activeAllowCloud &&
                activeVoiceConfig.apiKey.isNotBlank() &&
                activeVoiceConfig.apiEndpoint.trim().startsWith("https://") &&
                (activeVoiceConfig.mode == VoiceMode.CLOUD_API || activeVoiceConfig.mode == VoiceMode.AUTO_SMART)

            // Fast-path for Pure Offline Streaming: already decoded live while speaking -> <50ms commit!
            if (!useCloudApi && streamingFinal.isNotEmpty()) {
                clearPcmBuffers()
                _state.value = VoiceUiState.Idle
                return@withContext Result.success(streamingFinal)
            }

            _state.value = VoiceUiState.Decoding(
                engineBadge = if (useCloudApi) "☁ 云端大模型高精度校验中…" else "🔒 端侧流式识别收尾中…",
                previewText = streamingFinal,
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
                if (gained.size < SAMPLE_RATE / 6) {
                    if (streamingFinal.isNotEmpty()) {
                        _state.value = VoiceUiState.Idle
                        return@withContext Result.success(streamingFinal)
                    }
                    _state.value = VoiceUiState.Idle
                    return@withContext Result.failure(IllegalStateException("未检测到有效人声，请重试"))
                }

                // Track A: High-Precision Cloud LLM ASR (SiliconFlow SenseVoiceSmall / Groq Whisper)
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
                    // Cloud failed or timed out -> INSTANT 0ms commit of already-decoded local streaming text!
                    if (streamingFinal.isNotEmpty()) {
                        _state.value = VoiceUiState.Idle
                        return@withContext Result.success(streamingFinal)
                    }
                    _state.value = VoiceUiState.Decoding(
                        engineBadge = "云端暂不可用，自动切端侧识别…",
                        previewText = streamingFinal,
                    )
                }

                // Track B: Local on-device inference (if model was still warming up during first utterance)
                val rawText = runLocalInferenceOnBuffer(gained)
                val cleaned = cleanSenseVoiceOutput(rawText).ifEmpty { streamingFinal }
                _state.value = VoiceUiState.Idle
                if (cleaned.isBlank()) {
                    Result.failure(IllegalStateException("未识别到有效语音"))
                } else {
                    Result.success(cleaned)
                }
            } catch (t: Throwable) {
                if (streamingFinal.isNotEmpty()) {
                    _state.value = VoiceUiState.Idle
                    return@withContext Result.success(streamingFinal)
                }
                _state.value = VoiceUiState.Error(t.message ?: "语音识别失败")
                Result.failure(t)
            } finally {
                DataShredder.wipeFloats(rawFloats)
                if (trimmed !== rawFloats) DataShredder.wipeFloats(trimmed)
                if (gained !== trimmed && gained !== rawFloats) DataShredder.wipeFloats(gained)
            }
        } finally {
            isDecoding.set(false)
            scheduleIdleUnload()
        }
    }

    fun cancelAndShred() {
        cancelRequested = true
        stopRequested = true
        finalizedStreamingText = ""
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
        scheduleIdleUnload()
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

    private fun ensureBestLocalRecognizerLoaded() {
        if (onlineRecognizerInstance != null || offlineRecognizerInstance != null) return
        synchronized(modelLock) {
            if (onlineRecognizerInstance != null || offlineRecognizerInstance != null) return
            val assetFiles = context.assets.list(VOICE_ASSET_DIR).orEmpty()
            when (val layout = detectModelLayout(assetFiles)) {
                is ModelLayout.StreamingTransducer -> {
                    val rec = buildZeroCopyOnlineRecognizer(
                        encoderAssetPath = "$VOICE_ASSET_DIR/${layout.encoder}",
                        decoderAssetPath = "$VOICE_ASSET_DIR/${layout.decoder}",
                        joinerAssetPath = "$VOICE_ASSET_DIR/${layout.joiner}",
                        tokensAssetPath = "$VOICE_ASSET_DIR/${layout.tokens}",
                    )
                    onlineMethodCache = OnlineMethodCache.from(rec.javaClass)
                    onlineRecognizerInstance = rec
                }
                is ModelLayout.LegacyOffline -> {
                    val rec = buildZeroCopyOfflineRecognizer(
                        assetModelPath = "$VOICE_ASSET_DIR/${layout.model}",
                        assetTokensPath = "$VOICE_ASSET_DIR/${layout.tokens}",
                    )
                    offlineMethodCache = OfflineMethodCache.from(rec.javaClass)
                    offlineRecognizerInstance = rec
                }
                ModelLayout.Missing -> error("离线语音模型未内置（请使用 All-in-One 全量包）")
            }
        }
    }

    private fun runLocalInferenceOnBuffer(samples: FloatArray): String {
        ensureBestLocalRecognizerLoaded()
        val online = onlineRecognizerInstance
        val onlineCache = onlineMethodCache
        if (online != null && onlineCache != null) {
            val stream = createOnlineStream(online)
            try {
                onlineCache.acceptWaveform.invoke(stream, samples, SAMPLE_RATE)
                decodeWhileReady(online, stream)
                return finishOnlineStreamAndGetText(online, stream)
            } finally {
                runCatching { releaseOnlineStream(stream) }
            }
        }
        val offline = offlineRecognizerInstance ?: error("离线语音引擎未就绪")
        val offlineCache = offlineMethodCache ?: OfflineMethodCache.from(offline.javaClass).also { offlineMethodCache = it }
        val stream = offlineCache.createStream.invoke(offline)
        offlineCache.acceptWaveform.invoke(stream, samples, SAMPLE_RATE)
        offlineCache.decode.invoke(offline, stream)
        val resultObj = offlineCache.getResult.invoke(offline, stream)
        val text = offlineCache.getText.invoke(resultObj) as? String ?: ""
        runCatching { offlineCache.releaseStream.invoke(stream) }
        return text
    }

    private fun createOnlineStream(recognizer: Any): Any {
        val cache = onlineMethodCache ?: OnlineMethodCache.from(recognizer.javaClass).also { onlineMethodCache = it }
        return cache.createStream.invoke(recognizer, "")
    }

    private fun feedOnlineChunk(recognizer: Any, stream: Any, pcm16: ShortArray) {
        val cache = onlineMethodCache ?: OnlineMethodCache.from(recognizer.javaClass).also { onlineMethodCache = it }
        val floats = FloatArray(pcm16.size)
        for (i in pcm16.indices) {
            // Mild 1.8x boost improves quiet dorm-room streaming pickup while preserving clean headroom
            floats[i] = ((pcm16[i] / 32768.0f) * 1.8f).coerceIn(-0.98f, 0.98f)
        }
        try {
            cache.acceptWaveform.invoke(stream, floats, SAMPLE_RATE)
            decodeWhileReady(recognizer, stream)
        } finally {
            DataShredder.wipeFloats(floats)
        }
    }

    private fun decodeWhileReady(recognizer: Any, stream: Any) {
        val cache = onlineMethodCache ?: OnlineMethodCache.from(recognizer.javaClass).also { onlineMethodCache = it }
        while ((cache.isReady.invoke(recognizer, stream) as? Boolean) == true) {
            cache.decode.invoke(recognizer, stream)
        }
    }

    private fun isOnlineEndpoint(recognizer: Any, stream: Any): Boolean {
        val cache = onlineMethodCache ?: return false
        return runCatching {
            (cache.isEndpoint.invoke(recognizer, stream) as? Boolean) == true
        }.getOrDefault(false)
    }

    private fun readOnlineResultText(recognizer: Any, stream: Any): String {
        val cache = onlineMethodCache ?: OnlineMethodCache.from(recognizer.javaClass).also { onlineMethodCache = it }
        val resultObj = cache.getResult.invoke(recognizer, stream)
        return cache.getText.invoke(resultObj) as? String ?: ""
    }

    private fun finishOnlineStreamAndGetText(recognizer: Any, stream: Any): String {
        val cache = onlineMethodCache ?: OnlineMethodCache.from(recognizer.javaClass).also { onlineMethodCache = it }
        val tailPadding = FloatArray(SAMPLE_RATE / 3) // 333ms zero-padding flushes final transducer frames
        cache.acceptWaveform.invoke(stream, tailPadding, SAMPLE_RATE)
        cache.inputFinished.invoke(stream)
        decodeWhileReady(recognizer, stream)
        return readOnlineResultText(recognizer, stream)
    }

    private fun releaseOnlineStream(stream: Any) {
        onlineMethodCache?.releaseStream?.invoke(stream)
            ?: stream.javaClass.getMethod("release").invoke(stream)
    }

    /** Cached reflection Method handles resolved once at model load time (zero per-30ms lookup overhead). */
    private class OnlineMethodCache(
        val createStream: Method,
        val isReady: Method,
        val decode: Method,
        val isEndpoint: Method,
        val getResult: Method,
        val releaseRec: Method,
        val acceptWaveform: Method,
        val inputFinished: Method,
        val releaseStream: Method,
        val getText: Method,
    ) {
        companion object {
            fun from(recClass: Class<*>): OnlineMethodCache {
                val streamClass = Class.forName("com.k2fsa.sherpa.onnx.OnlineStream")
                val resultClass = Class.forName("com.k2fsa.sherpa.onnx.OnlineRecognizerResult")
                return OnlineMethodCache(
                    createStream = recClass.getMethod("createStream", String::class.java),
                    isReady = recClass.getMethod("isReady", streamClass),
                    decode = recClass.getMethod("decode", streamClass),
                    isEndpoint = recClass.getMethod("isEndpoint", streamClass),
                    getResult = recClass.getMethod("getResult", streamClass),
                    releaseRec = recClass.getMethod("release"),
                    acceptWaveform = streamClass.getMethod("acceptWaveform", FloatArray::class.java, Int::class.javaPrimitiveType),
                    inputFinished = streamClass.getMethod("inputFinished"),
                    releaseStream = streamClass.getMethod("release"),
                    getText = resultClass.getMethod("getText"),
                )
            }
        }
    }

    private class OfflineMethodCache(
        val createStream: Method,
        val decode: Method,
        val getResult: Method,
        val releaseRec: Method,
        val acceptWaveform: Method,
        val releaseStream: Method,
        val getText: Method,
    ) {
        companion object {
            fun from(recClass: Class<*>): OfflineMethodCache {
                val streamClass = Class.forName("com.k2fsa.sherpa.onnx.OfflineStream")
                val resultClass = Class.forName("com.k2fsa.sherpa.onnx.OfflineRecognizerResult")
                return OfflineMethodCache(
                    createStream = recClass.getMethod("createStream"),
                    decode = recClass.getMethod("decode", streamClass),
                    getResult = recClass.getMethod("getResult", streamClass),
                    releaseRec = recClass.getMethod("release"),
                    acceptWaveform = streamClass.getMethod("acceptWaveform", FloatArray::class.java, Int::class.javaPrimitiveType),
                    releaseStream = streamClass.getMethod("release"),
                    getText = resultClass.getMethod("getText"),
                )
            }
        }
    }

    private fun buildZeroCopyOnlineRecognizer(
        encoderAssetPath: String,
        decoderAssetPath: String,
        joinerAssetPath: String,
        tokensAssetPath: String,
    ): Any {
        val onlineRecognizerClass = Class.forName("com.k2fsa.sherpa.onnx.OnlineRecognizer")
        val transducerCfgClass = Class.forName("com.k2fsa.sherpa.onnx.OnlineTransducerModelConfig")
        val transducerCfg = transducerCfgClass.getDeclaredConstructor().newInstance()
        transducerCfgClass.getMethod("setEncoder", String::class.java).invoke(transducerCfg, encoderAssetPath)
        transducerCfgClass.getMethod("setDecoder", String::class.java).invoke(transducerCfg, decoderAssetPath)
        transducerCfgClass.getMethod("setJoiner", String::class.java).invoke(transducerCfg, joinerAssetPath)

        val optimalThreads = Runtime.getRuntime().availableProcessors().coerceIn(2, 4)

        val modelCfgClass = Class.forName("com.k2fsa.sherpa.onnx.OnlineModelConfig")
        val modelCfg = modelCfgClass.getDeclaredConstructor().newInstance()
        modelCfgClass.getMethod("setTransducer", transducerCfgClass).invoke(modelCfg, transducerCfg)
        modelCfgClass.getMethod("setTokens", String::class.java).invoke(modelCfg, tokensAssetPath)
        modelCfgClass.getMethod("setNumThreads", Int::class.javaPrimitiveType).invoke(modelCfg, optimalThreads)
        modelCfgClass.getMethod("setDebug", Boolean::class.javaPrimitiveType).invoke(modelCfg, false)
        // Leave modelType empty ("") so sherpa-onnx auto-detects zipformer / zipformer2 from ONNX metadata.

        val ruleClass = Class.forName("com.k2fsa.sherpa.onnx.EndpointRule")
        val ruleCtor = ruleClass.getConstructor(
            Boolean::class.javaPrimitiveType,
            Float::class.javaPrimitiveType,
            Float::class.javaPrimitiveType,
        )
        val rule1 = ruleCtor.newInstance(false, 2.4f, 0.0f)
        val rule2 = ruleCtor.newInstance(true, 0.72f, 0.0f)
        val rule3 = ruleCtor.newInstance(false, 0.0f, 30.0f)

        val endpointCfgClass = Class.forName("com.k2fsa.sherpa.onnx.EndpointConfig")
        val endpointCfg = endpointCfgClass.getDeclaredConstructor().newInstance()
        endpointCfgClass.getMethod("setRule1", ruleClass).invoke(endpointCfg, rule1)
        endpointCfgClass.getMethod("setRule2", ruleClass).invoke(endpointCfg, rule2)
        endpointCfgClass.getMethod("setRule3", ruleClass).invoke(endpointCfg, rule3)

        val recognizerCfgClass = Class.forName("com.k2fsa.sherpa.onnx.OnlineRecognizerConfig")
        val recognizerCfg = recognizerCfgClass.getDeclaredConstructor().newInstance()
        recognizerCfgClass.getMethod("setModelConfig", modelCfgClass).invoke(recognizerCfg, modelCfg)
        recognizerCfgClass.getMethod("setEndpointConfig", endpointCfgClass).invoke(recognizerCfg, endpointCfg)
        recognizerCfgClass.getMethod("setEnableEndpoint", Boolean::class.javaPrimitiveType).invoke(recognizerCfg, true)
        recognizerCfgClass.getMethod("setDecodingMethod", String::class.java).invoke(recognizerCfg, "greedy_search")

        val ctor = onlineRecognizerClass.getConstructor(
            android.content.res.AssetManager::class.java,
            recognizerCfgClass,
        )
        return ctor.newInstance(context.assets, recognizerCfg)
    }

    private fun buildZeroCopyOfflineRecognizer(
        assetModelPath: String,
        assetTokensPath: String,
    ): Any {
        val recognizerClass = Class.forName("com.k2fsa.sherpa.onnx.OfflineRecognizer")
        val senseVoiceCfgClass = Class.forName("com.k2fsa.sherpa.onnx.OfflineSenseVoiceModelConfig")
        val senseVoiceCfg = senseVoiceCfgClass.getDeclaredConstructor().newInstance()
        senseVoiceCfgClass.getMethod("setModel", String::class.java).invoke(senseVoiceCfg, assetModelPath)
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

    sealed interface ModelLayout {
        data class StreamingTransducer(
            val encoder: String,
            val decoder: String,
            val joiner: String,
            val tokens: String,
        ) : ModelLayout

        data class LegacyOffline(val model: String, val tokens: String) : ModelLayout
        data object Missing : ModelLayout
    }

    companion object {
        private const val SAMPLE_RATE = 16_000
        private const val CHUNK_SAMPLES = 480 // 30 ms (33 Hz voiceprint + snappy stop)
        private const val CHUNK_MS = 30
        private const val WAVEFORM_BAR_COUNT = 12
        private const val SYSTEM_READY_TIMEOUT_MS = 1_200L
        private const val IDLE_UNLOAD_TIMEOUT_MS = 300_000L // 5 min idle -> free ~140MB native ONNX RAM
        private const val MAX_SAMPLES = SAMPLE_RATE * 60
        private const val VOICE_ASSET_DIR = "models/voice"
        private const val VAD_AUTO_STOP_SILENCE_MS = 650
        private const val SILENCE_TRIM_THRESHOLD = 0.012f
        private const val SILENCE_TRIM_PAD_SAMPLES = SAMPLE_RATE / 10 // 100 ms tight padding

        private val SENSEVOICE_TAG_REGEX = Regex("<\\|[^|>]+\\|>")
        private val CJK_INTER_SPACE_REGEX = Regex("([\\u4E00-\\u9FFF，。？！、；：])\\s+([\\u4E00-\\u9FFF，。？！、；：])")
        private val LEADING_FILLER_REGEX = Regex("^(嗯|呃|额|啊)[，,、\\s]+")

        fun detectModelLayout(assetFiles: Array<out String>): ModelLayout {
            val tokens = assetFiles.firstOrNull { it == "tokens.txt" } ?: return ModelLayout.Missing
            fun pickPreferred(prefix: String): String? {
                val matches = assetFiles.filter { it.startsWith(prefix) && it.endsWith(".onnx") }
                return matches.firstOrNull { it.contains("int8") } ?: matches.firstOrNull()
            }
            val encoder = pickPreferred("encoder")
            val decoder = pickPreferred("decoder")
            val joiner = pickPreferred("joiner")
            if (encoder != null && decoder != null && joiner != null) {
                return ModelLayout.StreamingTransducer(
                    encoder = encoder,
                    decoder = decoder,
                    joiner = joiner,
                    tokens = tokens,
                )
            }
            val legacy = assetFiles.firstOrNull { it.endsWith(".onnx") }
            return if (legacy != null) ModelLayout.LegacyOffline(legacy, tokens) else ModelLayout.Missing
        }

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

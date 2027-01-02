package io.silentink.ime

import android.app.ActivityManager
import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.Configuration
import android.inputmethodservice.InputMethodService
import android.os.Build
import android.os.SystemClock
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.ExtractedTextRequest
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.lifecycle.setViewTreeViewModelStoreOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import io.silentink.ime.privacy.FieldPrivacyClassifier
import io.silentink.ime.privacy.FieldPrivacyPolicy
import io.silentink.ime.privacy.OtpCodeExtractor
import io.silentink.ime.privacy.OtpSuggestion
import io.silentink.ime.privacy.SensitiveReason
import io.silentink.ime.privacy.ZeroLogClipboardManager
import io.silentink.ime.rime.InlineMathEvaluator
import io.silentink.ime.rime.InputSchema
import io.silentink.ime.rime.MathSuggestion
import io.silentink.ime.ui.AssistantTask
import io.silentink.ime.ui.AssistantUiState
import io.silentink.ime.ui.EditCommand
import io.silentink.ime.ui.KeyboardAction
import io.silentink.ime.ui.KeyboardPanel
import io.silentink.ime.ui.QuickPasteSuggestion
import io.silentink.ime.ui.ShiftState
import io.silentink.ime.ui.SilentInkKeyboardRoot
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * SilentInk IME Android InputMethodService (v1.2.0).
 * - Non-blocking async dictionary startup (0ms first-key responsiveness).
 * - Full IME_ACTION compatibility (performEditorAction for GO/SEARCH/SEND/NEXT/DONE).
 * - Auto-commits top Chinese candidate on punctuation (e.g. "nihao" + "，" -> "你好，").
 * - Uses canonical finishComposingText() for WeChat/WebView/Flutter/Termux stability.
 * - On-demand clipboard reading by default (eliminates Android 12+ toast spam).
 * - Seamless navigationBarColor matching with active keyboard theme.
 */
class SilentInkImeService :
    InputMethodService(),
    LifecycleOwner,
    ViewModelStoreOwner,
    SavedStateRegistryOwner {

    private val lifecycleRegistry = LifecycleRegistry(this)
    override val lifecycle: Lifecycle get() = lifecycleRegistry

    private val store = ViewModelStore()
    override val viewModelStore: ViewModelStore get() = store

    private val savedStateRegistryController = SavedStateRegistryController.create(this)
    override val savedStateRegistry: SavedStateRegistry
        get() = savedStateRegistryController.savedStateRegistry

    private val serviceScope = CoroutineScope(
        SupervisorJob() +
            Dispatchers.Main.immediate +
            CoroutineExceptionHandler { _, _ -> },
    )

    private lateinit var app: SilentInkApplication
    private lateinit var systemClipboard: ClipboardManager

    private val activePanel = MutableStateFlow(KeyboardPanel.KEYBOARD)
    private val shiftState = MutableStateFlow(ShiftState.LOWER)
    private val fieldPolicy = MutableStateFlow(FieldPrivacyPolicy())
    private val selectingMode = MutableStateFlow(false)
    private val handwritingCandidates = MutableStateFlow<List<String>>(emptyList())
    private val handwritingCloudFetching = MutableStateFlow(false)
    private val assistantState = MutableStateFlow(AssistantUiState())
    private val toolbarNotice = MutableStateFlow<String?>(null)
    private val undoDeleteBuffer = MutableStateFlow<String?>(null)
    private val otpSuggestion = MutableStateFlow<OtpSuggestion?>(null)
    private val quickPasteSuggestion = MutableStateFlow<QuickPasteSuggestion?>(null)
    private val mathSuggestion = MutableStateFlow<MathSuggestion?>(null)
    private var lastChineseSchema: InputSchema = InputSchema.PINYIN_26
    private var assistantSourceCharCount: Int = 0
    private var assistantSourceWasSelection: Boolean = false
    // Ephemeral RAM-only per-session unlock for Translate/AI inside sensitive/GFW apps (NEVER persisted!)
    private var assistantUnlockedOnceInSession: Boolean = false
    private var lastBurnedOtpCode: String? = null
    private var lastHandledQuickPasteHash: Int = 0
    private var lastEmptySpaceTimestampMs: Long = 0L
    private var lastSelfEditUptimeMs: Long = 0L
    private var backConsumedOnDown: Boolean = false
    private var noticeJob: Job? = null
    private var handwritingJob: Job? = null
    private var assistantJob: Job? = null
    private var currentComposeView: ComposeView? = null
    private val actionQueue = Channel<KeyboardAction>(Channel.UNLIMITED)

    private val clipListener = ClipboardManager.OnPrimaryClipChangedListener {
        val settings = app.settingsStore.settings.value
        val privacy = settings.privacy
        if (privacy.clipboardBackgroundListen || isInputViewShown) {
            captureCurrentSystemClipboard()
        }
        if (isInputViewShown) {
            inspectClipboardForTopBar(settings, fieldPolicy.value, isLiveClipEvent = true)
        }
    }

    private val screenOffReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == Intent.ACTION_SCREEN_OFF) {
                val privacyCfg = app.settingsStore.settings.value.privacy
                app.clipboardManager.onScreenOff(privacyCfg)
                app.voiceEngine.cancelAndShred()
                app.rimeEngine.clearCloudMemoryCache()
                app.handwritingEngine.clearCloudMemoryCache()
                handwritingJob?.cancel()
                assistantJob?.cancel()
                assistantUnlockedOnceInSession = false
                assistantState.value = AssistantUiState()
                quickPasteSuggestion.value = null
                otpSuggestion.value = null
                handwritingCloudFetching.value = false
                handwritingCandidates.value = emptyList()
                undoDeleteBuffer.value = null
                otpSuggestion.value = null
                quickPasteSuggestion.value = null
                mathSuggestion.value = null
                serviceScope.launch { app.rimeEngine.clearComposition() }
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        savedStateRegistryController.performAttach()
        savedStateRegistryController.performRestore(null)
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_CREATE)

        app = application as SilentInkApplication
        systemClipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        systemClipboard.addPrimaryClipChangedListener(clipListener)
        ContextCompat.registerReceiver(
            this,
            screenOffReceiver,
            IntentFilter(Intent.ACTION_SCREEN_OFF),
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )

        val initial = app.settingsStore.settings.value
        if (initial.activeSchema != InputSchema.ENGLISH_CODING) {
            lastChineseSchema = initial.activeSchema
        }
        app.rimeEngine.initializeAsync(
            incognito = initial.privacy.incognitoMode,
            allowLearningWrite = initial.privacy.encryptedLearningEnabled,
        )
        serviceScope.launch {
            app.rimeEngine.switchSchema(initial.activeSchema)
            app.rimeEngine.setCustomPhrases(initial.ui.customPhrases)
            app.rimeEngine.setFuzzyPinyin(initial.fuzzyPinyin)
            app.rimeEngine.setEnglishBilingualGloss(initial.ui.showEnglishBilingualGloss)
        }
        // Strictly serialize all key/input actions in FIFO order to eliminate InputConnection races
        serviceScope.launch {
            for (action in actionQueue) {
                processActionOrdered(action)
            }
        }
        // Gently pre-warm the ~134MB offline streaming voice model on 6GB+ RAM devices once mic is granted,
        // eliminating first-tap cold-start delay without risking OOM on low-memory devices.
        serviceScope.launch {
            delay(2_200L)
            if (app.voiceEngine.hasRecordPermission()) {
                val am = getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
                val memInfo = ActivityManager.MemoryInfo()
                am?.getMemoryInfo(memInfo)
                if (memInfo.totalMem >= 6L * 1024L * 1024L * 1024L) {
                    app.voiceEngine.preloadModelAsync()
                }
            }
        }
    }

    private fun ensureWindowViewTreeOwners() {
        val decor = window?.window?.decorView ?: return
        decor.setViewTreeLifecycleOwner(this)
        decor.setViewTreeViewModelStoreOwner(this)
        decor.setViewTreeSavedStateRegistryOwner(this)
    }

    private fun moveLifecycleToResumed() {
        val state = lifecycleRegistry.currentState
        if (state == Lifecycle.State.DESTROYED) return
        if (state < Lifecycle.State.CREATED) {
            lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_CREATE)
        }
        if (lifecycleRegistry.currentState < Lifecycle.State.STARTED) {
            lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_START)
        }
        if (lifecycleRegistry.currentState < Lifecycle.State.RESUMED) {
            lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
        }
    }

    /** Modern Sogou/Gboard behavior: never switch into legacy white fullscreen extract mode in landscape. */
    override fun onEvaluateFullscreenMode(): Boolean = false

    override fun onConfigurationChanged(newConfig: Configuration) {
        // Dispose stale ComposeView cleanly before InputMethodService re-inflates views on rotation
        runCatching { currentComposeView?.disposeComposition() }
        currentComposeView = null
        ensureWindowViewTreeOwners()
        super.onConfigurationChanged(newConfig)
        ensureWindowViewTreeOwners()
        moveLifecycleToResumed()
    }

    override fun onCreateInputView(): View {
        runCatching { currentComposeView?.disposeComposition() }
        ensureWindowViewTreeOwners()
        moveLifecycleToResumed()

        val view = ComposeView(this).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindow)
            setViewTreeLifecycleOwner(this@SilentInkImeService)
            setViewTreeViewModelStoreOwner(this@SilentInkImeService)
            setViewTreeSavedStateRegistryOwner(this@SilentInkImeService)

            setContent {
                val settings by app.settingsStore.settings.collectAsState()
                val snapshot by app.rimeEngine.snapshot.collectAsState()
                val panel by activePanel.collectAsState()
                val shift by shiftState.collectAsState()
                val policy by fieldPolicy.collectAsState()
                val selecting by selectingMode.collectAsState()
                val clipEntries by app.clipboardManager.entries.collectAsState()
                val voiceState by app.voiceEngine.state.collectAsState()
                val hwCandidates by handwritingCandidates.collectAsState()
                val hwCloudFetching by handwritingCloudFetching.collectAsState()
                val activeAssistant by assistantState.collectAsState()
                val notice by toolbarNotice.collectAsState()
                val undoPreview by undoDeleteBuffer.collectAsState()
                val activeOtp by otpSuggestion.collectAsState()
                val activeQuickPaste by quickPasteSuggestion.collectAsState()
                val activeMath by mathSuggestion.collectAsState()

                SilentInkKeyboardRoot(
                    snapshot = snapshot,
                    uiConfig = settings.ui,
                    fieldPolicy = policy,
                    activePanel = panel,
                    shiftState = shift,
                    incognitoActive = settings.privacy.incognitoMode || policy.forceIncognito,
                    useRandomizedPasswordNumpad = settings.privacy.randomizePasswordNumpad && policy.isNumericPasswordField,
                    clipboardBurnAfterPaste = settings.privacy.clipboardBurnAfterPaste,
                    selectingMode = selecting,
                    clipboardEntries = clipEntries,
                    voiceState = voiceState,
                    handwritingCandidates = hwCandidates,
                    handwritingCloudActive = settings.privacy.canUseCloudHandwriting(policy),
                    handwritingCloudFetching = hwCloudFetching,
                    assistantState = activeAssistant,
                    statusNotice = notice,
                    undoDeletePreview = undoPreview,
                    otpSuggestion = activeOtp,
                    quickPasteSuggestion = activeQuickPaste,
                    mathSuggestion = activeMath,
                    onNavBarColorSync = ::syncNavigationBarColor,
                    onAction = ::handleAction,
                )
            }
        }
        currentComposeView = view
        return view
    }

    override fun onStartInputView(info: EditorInfo?, restarting: Boolean) {
        super.onStartInputView(info, restarting)
        ensureWindowViewTreeOwners()
        moveLifecycleToResumed()
        val settings = app.settingsStore.settings.value
        val policy = FieldPrivacyClassifier.classify(info, settings.privacy)
        fieldPolicy.value = policy
        activePanel.value = KeyboardPanel.KEYBOARD
        selectingMode.value = false
        assistantUnlockedOnceInSession = false
        assistantJob?.cancel()
        assistantState.value = AssistantUiState()
        app.clipboardManager.purgeExpired()

        applyFlagSecurePolicy(settings.privacy.shouldApplyFlagSecure(policy))
        mathSuggestion.value = null
        lastEmptySpaceTimestampMs = 0L
        inspectClipboardForTopBar(settings, policy, isLiveClipEvent = false)
        refreshEnglishAutoCap()

        serviceScope.launch {
            val allowWrite = settings.privacy.canPersistLearning(policy)
            val allowCloud = settings.privacy.canUseCloudCandidate(policy)
            app.rimeEngine.setLearningPolicy(
                incognito = !allowWrite && (settings.privacy.incognitoMode || policy.forceIncognito),
                allowLearningWrite = allowWrite,
                allowCloudCandidate = allowCloud,
                cloudProvider = settings.privacy.cloudProvider,
            )
            if (!restarting) {
                undoDeleteBuffer.value = null
                currentInputConnection?.finishComposingText()
                app.rimeEngine.clearComposition()
            }
            app.rimeEngine.setCustomPhrases(settings.ui.customPhrases)
            app.rimeEngine.setFuzzyPinyin(settings.fuzzyPinyin)
            app.rimeEngine.setEnglishBilingualGloss(settings.ui.showEnglishBilingualGloss)
        }
    }

    override fun onFinishInputView(finishingInput: Boolean) {
        super.onFinishInputView(finishingInput)
        backConsumedOnDown = false
        assistantUnlockedOnceInSession = false
        assistantJob?.cancel()
        assistantState.value = AssistantUiState()
        app.voiceEngine.cancelAndShred()
        handwritingCandidates.value = emptyList()
        serviceScope.launch {
            app.rimeEngine.clearComposition()
        }
    }

    /**
     * Sogou / Gboard standard Back navigation: when inside any sub-panel (More Tools, Emoji, Symbols,
     * Clipboard, Voice, Handwriting, Schema Picker, Text Edit, Number Pad, Expanded Candidates),
     * system Back gesture/key returns to the main keyboard first instead of closing the IME.
     */
    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (keyCode == KeyEvent.KEYCODE_BACK && event.repeatCount == 0 && isInputViewShown) {
            if (activePanel.value != KeyboardPanel.KEYBOARD) {
                backConsumedOnDown = true
                app.voiceEngine.cancelAndShred()
                handwritingCandidates.value = emptyList()
                assistantUnlockedOnceInSession = false
                assistantJob?.cancel()
                activePanel.value = KeyboardPanel.KEYBOARD
                return true
            }
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean {
        if (keyCode == KeyEvent.KEYCODE_BACK && backConsumedOnDown) {
            backConsumedOnDown = false
            return true
        }
        return super.onKeyUp(keyCode, event)
    }

    /**
     * Real-world Android app compatibility (Chrome Omnibox, WeChat/Taobao search clear '×', cursor taps):
     * When the host app clears the input box or the user taps elsewhere outside the composing span,
     * immediately clear our internal composing buffer so ghost pinyin never leaks into the next keystroke.
     */
    override fun onUpdateSelection(
        oldSelStart: Int,
        oldSelEnd: Int,
        newSelStart: Int,
        newSelEnd: Int,
        candidatesStart: Int,
        candidatesEnd: Int,
    ) {
        super.onUpdateSelection(oldSelStart, oldSelEnd, newSelStart, newSelEnd, candidatesStart, candidatesEnd)
        // Ignore selection callbacks generated by our own batched commit/composing edits
        if (SystemClock.uptimeMillis() - lastSelfEditUptimeMs < 140L) return
        val snap = app.rimeEngine.snapshot.value
        if (snap.preedit.isNotEmpty()) {
            val hostClearedComposing = candidatesStart == -1 && candidatesEnd == -1 &&
                (newSelStart != oldSelStart || newSelEnd != oldSelEnd || newSelStart == 0)
            val cursorLeftSpan = candidatesStart >= 0 && candidatesEnd >= 0 &&
                (newSelStart < candidatesStart || newSelEnd > candidatesEnd)
            if (hostClearedComposing || cursorLeftSpan) {
                serviceScope.launch {
                    app.rimeEngine.clearComposition()
                }
            }
        }
    }

    override fun onDestroy() {
        runCatching { currentComposeView?.disposeComposition() }
        currentComposeView = null
        runCatching { systemClipboard.removePrimaryClipChangedListener(clipListener) }
        runCatching { unregisterReceiver(screenOffReceiver) }
        app.voiceEngine.cancelAndShred()
        actionQueue.close()
        serviceScope.cancel()
        if (lifecycleRegistry.currentState != Lifecycle.State.DESTROYED) {
            lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_DESTROY)
        }
        store.clear()
        super.onDestroy()
    }

    private fun applyFlagSecurePolicy(enableSecure: Boolean) {
        val imeWindow = window?.window ?: return
        if (enableSecure) {
            imeWindow.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        } else {
            imeWindow.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }
    }

    @Suppress("DEPRECATION")
    private fun syncNavigationBarColor(colorArgb: Int, isLightBackground: Boolean) {
        val imeWindow = window?.window ?: return
        runCatching {
            imeWindow.navigationBarColor = colorArgb
            WindowCompat.getInsetsController(imeWindow, imeWindow.decorView)
                .isAppearanceLightNavigationBars = isLightBackground
        }
    }

    private fun inspectClipboardForTopBar(
        settings: AppSettings,
        policy: FieldPrivacyPolicy,
        isLiveClipEvent: Boolean,
    ) {
        if (policy.isPasswordField) {
            otpSuggestion.value = null
            quickPasteSuggestion.value = null
            return
        }
        val clip = runCatching { systemClipboard.primaryClip }.getOrNull()
        val rawText = if (clip != null && clip.itemCount > 0) {
            runCatching { clip.getItemAt(0).coerceToText(this)?.toString() }.getOrNull()
        } else {
            null
        }
        val trimmed = rawText?.trim().orEmpty()
        if (trimmed.isEmpty()) {
            otpSuggestion.value = null
            quickPasteSuggestion.value = null
            return
        }

        // 1. Dedicated OTP banner takes priority in non-isolated everyday apps
        if (settings.ui.smartOtpBannerEnabled && !policy.isHighSensitivityApp) {
            val extracted = OtpCodeExtractor.extract(trimmed)
            if (extracted != null && extracted.code != lastBurnedOtpCode) {
                otpSuggestion.value = extracted
                quickPasteSuggestion.value = null
                return
            }
        }
        otpSuggestion.value = null

        // 2. Live 1-tap quick-paste suggestion chip (fresh within 3 min or live copy event, not already pasted/dismissed)
        val clipHash = rawText!!.hashCode()
        if (!isLiveClipEvent && clipHash == lastHandledQuickPasteHash) {
            quickPasteSuggestion.value = null
            return
        }
        if (!isLiveClipEvent) {
            val clipTime = runCatching { clip!!.description.timestamp }.getOrDefault(0L)
            val ageMs = System.currentTimeMillis() - clipTime
            if (clipTime > 0L && ageMs > QUICK_PASTE_FRESHNESS_MS) {
                quickPasteSuggestion.value = null
                return
            }
        }

        val isSystemSensitive = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            clip?.description?.extras?.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE, false) == true
        } else {
            false
        }
        val sensitiveReason = ZeroLogClipboardManager.detectSensitiveContent(trimmed)
        val shouldMask = isSystemSensitive ||
            (settings.privacy.clipboardFilterSensitive && sensitiveReason != SensitiveReason.NONE)

        val singleLinePreview = if (shouldMask) {
            "••••••（已遮蔽敏感内容）"
        } else {
            trimmed.replace(Regex("""\s+"""), " ").take(42)
        }
        quickPasteSuggestion.value = QuickPasteSuggestion(
            text = rawText,
            previewText = singleLinePreview,
            isMaskedSensitive = shouldMask,
        )
    }

    private fun refreshMathSuggestion() {
        val settings = app.settingsStore.settings.value
        val policy = fieldPolicy.value
        if (!settings.ui.inlineCalculatorEnabled || policy.isPasswordField || policy.suppressSuggestions) {
            mathSuggestion.value = null
            return
        }
        val before = currentInputConnection?.getTextBeforeCursor(36, 0)?.toString().orEmpty()
        mathSuggestion.value = InlineMathEvaluator.evaluateTrailing(before)
    }

    private fun captureCurrentSystemClipboard() {
        val clip = runCatching { systemClipboard.primaryClip }.getOrNull() ?: return
        if (clip.itemCount == 0) return
        val text = clip.getItemAt(0).coerceToText(this)
        val isSensitiveExtra = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            clip.description.extras?.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE, false) == true
        } else {
            false
        }
        app.clipboardManager.onSystemClipboardText(
            rawText = text,
            config = app.settingsStore.settings.value.privacy,
            fieldPolicy = fieldPolicy.value,
            isSystemSensitiveExtra = isSensitiveExtra,
        )
    }

    private fun wipeSystemClipboard() {
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                systemClipboard.clearPrimaryClip()
            } else {
                systemClipboard.setPrimaryClip(ClipData.newPlainText("", ""))
            }
        }
    }

    private fun updateComposingDisplay(preedit: String) {
        val ic = currentInputConnection ?: return
        lastSelfEditUptimeMs = SystemClock.uptimeMillis()
        if (preedit.isEmpty()) {
            ic.finishComposingText()
        } else {
            ic.setComposingText(preedit, 1)
        }
    }

    /**
     * Atomically commits chosen text and updates/clears remaining composing span in a single
     * InputConnection batch edit (eliminates intermediate frame flicker in EditText/WebView!).
     */
    private fun commitAndSyncComposing(committed: String?, remainingPreedit: String, extraText: String? = null) {
        val ic = currentInputConnection ?: return
        lastSelfEditUptimeMs = SystemClock.uptimeMillis()
        ic.beginBatchEdit()
        try {
            if (!committed.isNullOrEmpty()) {
                // commitText() atomically replaces and finishes the composing span in one transaction
                ic.commitText(committed, 1)
            }
            if (!extraText.isNullOrEmpty()) {
                ic.commitText(extraText, 1)
            }
            if (remainingPreedit.isNotEmpty()) {
                ic.setComposingText(remainingPreedit, 1)
            }
        } finally {
            ic.endBatchEdit()
        }
    }

    /**
     * Erases the active composing span without committing it (used by Backspace / DeleteWholeWord
     * when composition reaches empty; calling finishComposingText() alone would commit the last char!).
     */
    private fun eraseComposingDisplay() {
        val ic = currentInputConnection ?: return
        lastSelfEditUptimeMs = SystemClock.uptimeMillis()
        ic.beginBatchEdit()
        try {
            ic.setComposingText("", 1)
            ic.finishComposingText()
        } finally {
            ic.endBatchEdit()
        }
    }

    private fun handleAction(action: KeyboardAction) {
        actionQueue.trySend(action)
    }

    private suspend fun processActionOrdered(action: KeyboardAction) {
        val ic = currentInputConnection
        when (action) {
            is KeyboardAction.KeyChar -> {
                dismissToolbarNotice()
                quickPasteSuggestion.value = null
                undoDeleteBuffer.value = null
                mathSuggestion.value = null
                lastEmptySpaceTimestampMs = 0L
                val suppress = fieldPolicy.value.isPasswordField || fieldPolicy.value.suppressSuggestions
                val result = app.rimeEngine.processChar(
                    ch = action.ch,
                    suppressSuggestions = suppress,
                    altChar = action.altChar,
                )
                if (result.committedText != null) {
                    currentInputConnection?.commitText(result.committedText, 1)
                    refreshMathSuggestion()
                } else {
                    updateComposingDisplay(result.preedit)
                }
                if (shiftState.value == ShiftState.UPPER_ONCE) {
                    shiftState.value = ShiftState.LOWER
                }
            }

            is KeyboardAction.InsertSyllableSeparator -> {
                dismissToolbarNotice()
                quickPasteSuggestion.value = null
                val result = app.rimeEngine.insertSyllableSeparator()
                if (result.preedit.isNotEmpty()) {
                    updateComposingDisplay(result.preedit)
                }
            }

            is KeyboardAction.CommitDirect -> {
                lastEmptySpaceTimestampMs = 0L
                val snap = app.rimeEngine.snapshot.value
                if (action.text == "'" && snap.preedit.isNotEmpty() && snap.schema != InputSchema.ENGLISH_CODING) {
                    val result = app.rimeEngine.insertSyllableSeparator()
                    if (result.preedit.isNotEmpty()) {
                        updateComposingDisplay(result.preedit)
                    }
                    return
                }
                if (snap.preedit.isNotEmpty()) {
                    val isAsciiUrlOrEmailSep = (fieldPolicy.value.isUriField || fieldPolicy.value.isEmailField) &&
                        (action.text == "." || action.text == "/" || action.text == "@" || action.text == ".com")
                    // Chinese punctuation auto-commits top candidate first (e.g., "nihao" + "，" -> "你好，")
                    // EXCEPT in URL/email fields where typing "baidu" + "." MUST commit raw "baidu." instead of "百度."!
                    val shouldCommitCandidate = !isAsciiUrlOrEmailSep &&
                        action.text.length == 1 &&
                        action.text[0] in AUTO_COMMIT_PUNCTUATION
                    val committed = if (shouldCommitCandidate && snap.candidates.isNotEmpty()) {
                        app.rimeEngine.selectCandidate(0)
                    } else {
                        app.rimeEngine.commitRawComposition()
                    }
                    commitAndSyncComposing(
                        committed = committed,
                        remainingPreedit = app.rimeEngine.snapshot.value.preedit,
                        extraText = action.text,
                    )
                } else {
                    lastSelfEditUptimeMs = SystemClock.uptimeMillis()
                    currentInputConnection?.commitText(action.text, 1)
                }
                if (app.settingsStore.settings.value.ui.pairedPunctuationAutoCenter && action.text in PAIRED_PUNCTUATION) {
                    sendDownUpKeyEvents(KeyEvent.KEYCODE_DPAD_LEFT)
                }
                refreshMathSuggestion()
                refreshEnglishAutoCap()
            }

            is KeyboardAction.ApplyOtpCode -> {
                lastBurnedOtpCode = action.code
                otpSuggestion.value = null
                currentInputConnection?.commitText(action.code, 1)
                wipeSystemClipboard()
                showToolbarNotice("已填入验证码并即刻焚毁剪贴板")
            }

            is KeyboardAction.DismissOtpCode -> {
                otpSuggestion.value = null
            }

            is KeyboardAction.ApplyQuickPaste -> {
                lastHandledQuickPasteHash = action.text.hashCode()
                quickPasteSuggestion.value = null
                lastSelfEditUptimeMs = SystemClock.uptimeMillis()
                currentInputConnection?.commitText(action.text, 1)
                if (app.settingsStore.settings.value.privacy.clipboardBurnAfterPaste) {
                    wipeSystemClipboard()
                    showToolbarNotice("已粘贴并即刻焚毁剪贴板")
                }
                refreshMathSuggestion()
            }

            is KeyboardAction.DismissQuickPaste -> {
                quickPasteSuggestion.value?.let { lastHandledQuickPasteHash = it.text.hashCode() }
                quickPasteSuggestion.value = null
            }

            is KeyboardAction.ApplyMathResult -> {
                mathSuggestion.value = null
                lastSelfEditUptimeMs = SystemClock.uptimeMillis()
                currentInputConnection?.commitText(action.insertText, 1)
            }

            is KeyboardAction.ReplaceMathResult -> {
                mathSuggestion.value = null
                val curIc = currentInputConnection
                if (curIc != null) {
                    lastSelfEditUptimeMs = SystemClock.uptimeMillis()
                    curIc.beginBatchEdit()
                    try {
                        if (action.deleteCount > 0) {
                            curIc.deleteSurroundingText(action.deleteCount, 0)
                        }
                        curIc.commitText(action.resultText, 1)
                    } finally {
                        curIc.endBatchEdit()
                    }
                }
            }

            is KeyboardAction.GlidePath -> {
                val best = withContext(Dispatchers.Default) {
                    app.glideDecoder.decode(action.normalizedPoints, maxResults = 3).firstOrNull()?.word
                } ?: return
                val schema = app.rimeEngine.snapshot.value.schema
                if (schema == io.silentink.ime.rime.InputSchema.ENGLISH_CODING) {
                    currentInputConnection?.commitText("$best ", 1)
                } else {
                    app.rimeEngine.clearComposition()
                    for (c in best) {
                        app.rimeEngine.processChar(c, suppressSuggestions = false)
                    }
                    val snap = app.rimeEngine.snapshot.value
                    if (snap.candidates.isNotEmpty()) {
                        val committed = app.rimeEngine.selectCandidate(0)
                        if (committed != null) currentInputConnection?.commitText(committed, 1)
                    } else {
                        currentInputConnection?.commitText(best, 1)
                    }
                    updateComposingDisplay(app.rimeEngine.snapshot.value.preedit)
                }
            }

            is KeyboardAction.Backspace -> {
                val consumed = app.rimeEngine.processBackspace()
                if (consumed) {
                    val preedit = app.rimeEngine.snapshot.value.preedit
                    if (preedit.isEmpty()) {
                        eraseComposingDisplay()
                        if (activePanel.value == KeyboardPanel.CANDIDATES_EXPANDED) {
                            activePanel.value = KeyboardPanel.KEYBOARD
                        }
                    } else {
                        updateComposingDisplay(preedit)
                    }
                } else {
                    app.rimeEngine.clearAssociations()
                    val curIc = currentInputConnection
                    val selected = curIc?.getSelectedText(0)
                    if (!selected.isNullOrEmpty()) {
                        // Properly delete highlighted selection in Chrome, WebViews, WeChat, and editors
                        curIc.commitText("", 1)
                    } else {
                        val before = curIc?.getTextBeforeCursor(32, 0)
                        val delLen = if (!before.isNullOrEmpty()) {
                            io.silentink.ime.privacy.TextDeletionHelper.trailingGraphemeLength(before)
                        } else {
                            1
                        }
                        curIc?.deleteSurroundingText(delLen, 0)
                    }
                    refreshMathSuggestion()
                }
            }

            is KeyboardAction.DeleteWholeWord -> {
                if (app.rimeEngine.snapshot.value.preedit.isNotEmpty()) {
                    app.rimeEngine.clearComposition()
                    eraseComposingDisplay()
                } else {
                    val curIc = currentInputConnection
                    val before = curIc?.getTextBeforeCursor(48, 0)?.toString().orEmpty()
                    if (before.isNotEmpty()) {
                        var delCount = 0
                        var i = before.length - 1
                        while (i >= 0 && before[i].isWhitespace()) {
                            delCount++
                            i--
                        }
                        while (i >= 0 && !before[i].isWhitespace()) {
                            delCount++
                            i--
                        }
                        val actualDel = delCount.coerceAtLeast(1)
                        val deleted = before.takeLast(actualDel)
                        curIc?.deleteSurroundingText(actualDel, 0)
                        if (deleted.isNotBlank() && !fieldPolicy.value.isPasswordField) {
                            undoDeleteBuffer.value = deleted
                        }
                    }
                }
            }

            is KeyboardAction.UndoLastDelete -> {
                val restore = undoDeleteBuffer.value
                undoDeleteBuffer.value = null
                if (!restore.isNullOrEmpty()) {
                    currentInputConnection?.commitText(restore, 1)
                }
            }

            is KeyboardAction.Space -> {
                val snap = app.rimeEngine.snapshot.value
                val policy = fieldPolicy.value
                val inEnglish = snap.schema == InputSchema.ENGLISH_CODING
                val appendEnSpace = inEnglish && !policy.isUriField && !policy.isEmailField && !policy.isPasswordField
                if (snap.candidates.isNotEmpty()) {
                    lastEmptySpaceTimestampMs = 0L
                    val committed = app.rimeEngine.selectCandidate(0)
                    val remaining = app.rimeEngine.snapshot.value.preedit
                    val extra = if (appendEnSpace && remaining.isEmpty() && !committed.isNullOrEmpty()) " " else null
                    commitAndSyncComposing(committed, remaining, extraText = extra)
                    refreshEnglishAutoCap()
                } else if (snap.preedit.isNotEmpty()) {
                    lastEmptySpaceTimestampMs = 0L
                    val raw = app.rimeEngine.commitRawComposition()
                    val extra = if (appendEnSpace && !raw.isNullOrEmpty()) " " else null
                    commitAndSyncComposing(raw, "", extraText = extra)
                    refreshEnglishAutoCap()
                } else {
                    app.rimeEngine.clearAssociations()
                    val now = System.currentTimeMillis()
                    val uiCfg = app.settingsStore.settings.value.ui
                    val policy = fieldPolicy.value
                    val canDoubleSpace = uiCfg.doubleSpacePeriodEnabled &&
                        !policy.isPasswordField &&
                        !policy.isUriField &&
                        !policy.isEmailField &&
                        (now - lastEmptySpaceTimestampMs) in 40L..380L

                    if (canDoubleSpace) {
                        val before = currentInputConnection?.getTextBeforeCursor(2, 0)?.toString().orEmpty()
                        if (before.length == 2 && before[1] == ' ' && !before[0].isWhitespace() && before[0] !in AUTO_COMMIT_PUNCTUATION) {
                            currentInputConnection?.deleteSurroundingText(1, 0)
                            val period = if (snap.schema == InputSchema.ENGLISH_CODING) ". " else "。"
                            currentInputConnection?.commitText(period, 1)
                            lastEmptySpaceTimestampMs = 0L
                        } else {
                            currentInputConnection?.commitText(" ", 1)
                            lastEmptySpaceTimestampMs = now
                        }
                    } else {
                        currentInputConnection?.commitText(" ", 1)
                        lastEmptySpaceTimestampMs = now
                    }
                }
            }

            is KeyboardAction.Enter -> {
                val raw = app.rimeEngine.commitRawComposition()
                if (raw != null) {
                    currentInputConnection?.commitText(raw, 1)
                    currentInputConnection?.finishComposingText()
                } else {
                    val policy = fieldPolicy.value
                    if (policy.hasExplicitEditorAction && ic != null) {
                        val handled = ic.performEditorAction(policy.rawImeActionId)
                        if (!handled) {
                            sendDownUpKeyEvents(KeyEvent.KEYCODE_ENTER)
                        }
                    } else {
                        sendDownUpKeyEvents(KeyEvent.KEYCODE_ENTER)
                    }
                }
            }

            is KeyboardAction.ToggleShift -> {
                shiftState.value = when (shiftState.value) {
                    ShiftState.LOWER -> ShiftState.UPPER_ONCE
                    ShiftState.UPPER_ONCE -> ShiftState.CAPS_LOCK
                    ShiftState.CAPS_LOCK -> ShiftState.LOWER
                }
            }

            is KeyboardAction.MoveCursor -> {
                val extracted = ic?.getExtractedText(ExtractedTextRequest(), 0)
                if (extracted != null) {
                    val newPos = (extracted.selectionEnd + action.delta).coerceIn(0, extracted.text.length)
                    ic.setSelection(newPos, newPos)
                } else {
                    val code = if (action.delta > 0) KeyEvent.KEYCODE_DPAD_RIGHT else KeyEvent.KEYCODE_DPAD_LEFT
                    sendDownUpKeyEvents(code)
                }
            }

            is KeyboardAction.SelectCandidate -> {
                val activeSchema = app.rimeEngine.snapshot.value.schema
                val committed = app.rimeEngine.selectCandidate(action.index)
                val remaining = app.rimeEngine.snapshot.value.preedit
                val policy = fieldPolicy.value
                val autoSpace = if (
                    activeSchema == InputSchema.ENGLISH_CODING &&
                    remaining.isEmpty() &&
                    !committed.isNullOrEmpty() &&
                    !policy.isUriField &&
                    !policy.isEmailField &&
                    !policy.isPasswordField
                ) {
                    " "
                } else {
                    null
                }
                commitAndSyncComposing(committed, remaining, extraText = autoSpace)
                if (remaining.isEmpty() && activePanel.value == KeyboardPanel.CANDIDATES_EXPANDED) {
                    activePanel.value = KeyboardPanel.KEYBOARD
                }
                refreshEnglishAutoCap()
            }

            is KeyboardAction.ForgetCandidate -> {
                val removed = app.rimeEngine.forgetLearnedCandidate(action.index)
                if (removed != null) {
                    showToolbarNotice("已移除错词「$removed」")
                }
            }

            is KeyboardAction.ClearComposition -> {
                app.rimeEngine.clearComposition()
                eraseComposingDisplay()
                if (activePanel.value == KeyboardPanel.CANDIDATES_EXPANDED) {
                    activePanel.value = KeyboardPanel.KEYBOARD
                }
            }

            is KeyboardAction.DismissNotice -> {
                dismissToolbarNotice()
            }

            is KeyboardAction.SelectAssociation -> {
                val inEnglish = app.rimeEngine.snapshot.value.schema == InputSchema.ENGLISH_CODING
                val committed = app.rimeEngine.selectAssociation(action.index)
                if (committed != null) {
                    val policy = fieldPolicy.value
                    val suffix = if (inEnglish && !policy.isUriField && !policy.isEmailField && !policy.isPasswordField) " " else ""
                    lastSelfEditUptimeMs = SystemClock.uptimeMillis()
                    currentInputConnection?.commitText(committed + suffix, 1)
                    refreshEnglishAutoCap()
                }
            }

            is KeyboardAction.DismissAssociations -> {
                undoDeleteBuffer.value = null
                mathSuggestion.value = null
                app.rimeEngine.clearAssociations()
            }

            is KeyboardAction.SelectT9Syllable -> {
                app.rimeEngine.selectT9Syllable(action.syllable)
            }

            is KeyboardAction.SwitchSchema -> {
                if (action.schema != InputSchema.ENGLISH_CODING) {
                    lastChineseSchema = action.schema
                }
                app.settingsStore.update { it.copy(activeSchema = action.schema) }
                app.rimeEngine.switchSchema(action.schema)
                refreshEnglishAutoCap()
            }

            is KeyboardAction.ToggleChineseEnglish -> {
                val current = app.rimeEngine.snapshot.value.schema
                val next = if (current == InputSchema.ENGLISH_CODING) {
                    lastChineseSchema
                } else {
                    lastChineseSchema = current
                    InputSchema.ENGLISH_CODING
                }
                app.settingsStore.update { it.copy(activeSchema = next) }
                app.rimeEngine.switchSchema(next)
                refreshEnglishAutoCap()
            }

            is KeyboardAction.SwitchDisplayMode -> {
                app.settingsStore.update { it.copy(ui = it.ui.copy(displayMode = action.mode)) }
            }

            is KeyboardAction.UpdateFloatingOffset -> {
                app.settingsStore.update {
                    it.copy(
                        ui = it.ui.copy(
                            floatingOffsetXDp = action.dxDp.coerceIn(-28f, 28f),
                            floatingOffsetYDp = action.dyDp.coerceIn(-120f, 0f),
                        ),
                    )
                }
            }

            is KeyboardAction.ResetFloatingPosition -> {
                app.settingsStore.update {
                    it.copy(ui = it.ui.copy(floatingOffsetXDp = 0f, floatingOffsetYDp = 0f))
                }
            }

            is KeyboardAction.EmojiSelected -> {
                lastSelfEditUptimeMs = SystemClock.uptimeMillis()
                currentInputConnection?.commitText(action.emoji, 1)
                val privacy = app.settingsStore.settings.value.privacy
                val policy = fieldPolicy.value
                if (!privacy.incognitoMode && !policy.forceIncognito && !policy.isHighSensitivityApp && !policy.isPasswordField) {
                    app.settingsStore.update { s ->
                        val updated = (listOf(action.emoji) + s.ui.recentEmojis).distinct().take(24)
                        s.copy(ui = s.ui.copy(recentEmojis = updated))
                    }
                }
            }

            is KeyboardAction.AssistantUnlockOnce -> {
                if (!fieldPolicy.value.isPasswordField) {
                    assistantUnlockedOnceInSession = true
                    loadAssistantSourceFromEditor()
                }
            }

            is KeyboardAction.AssistantLoadFromEditor -> {
                loadAssistantSourceFromEditor()
            }

            is KeyboardAction.AssistantClear -> {
                assistantJob?.cancel()
                assistantState.value = AssistantUiState(
                    hasAiKey = app.settingsStore.settings.value.privacy.aiConfig.apiKey.isNotBlank(),
                )
            }

            is KeyboardAction.RunAssistant -> {
                runAssistantTask(action.task, action.sourceText)
            }

            is KeyboardAction.AssistantApplyResult -> {
                applyAssistantResult(action.text, action.replaceSource)
            }

            is KeyboardAction.OpenPanel -> {
                dismissToolbarNotice()
                if (action.panel != KeyboardPanel.VOICE) {
                    app.voiceEngine.cancelAndShred()
                }
                if (action.panel != KeyboardPanel.HANDWRITING) {
                    handwritingJob?.cancel()
                    handwritingCloudFetching.value = false
                    handwritingCandidates.value = emptyList()
                }
                if (action.panel == KeyboardPanel.CLIPBOARD) {
                    app.clipboardManager.purgeExpired()
                    captureCurrentSystemClipboard()
                }
                if (action.panel == KeyboardPanel.HANDWRITING) {
                    serviceScope.launch { app.handwritingEngine.ensureLoadedAsync() }
                }
                if (action.panel == KeyboardPanel.NUMBER_PAD) {
                    refreshMathSuggestion()
                }
                if (action.panel == KeyboardPanel.TRANSLATE_AI) {
                    // Always start locked in sensitive/GFW/incognito sessions so the user must re-confirm every time
                    assistantUnlockedOnceInSession = false
                    loadAssistantSourceFromEditor()
                } else {
                    assistantUnlockedOnceInSession = false
                    assistantJob?.cancel()
                }
                activePanel.value = action.panel
                if (action.panel == KeyboardPanel.VOICE) {
                    if (app.voiceEngine.hasRecordPermission()) {
                        startVoiceListeningWithPolicy()
                    }
                }
            }

            is KeyboardAction.ToggleIncognito -> {
                val policy = fieldPolicy.value
                if (policy.forceIncognito) {
                    val reason = when {
                        policy.isPasswordField -> "当前为密码输入框，已自动锁定纯离线无痕"
                        policy.isHighSensitivityApp -> "敏感/翻墙应用隔离中，已强制断网锁定无痕"
                        else -> "当前输入框已由系统锁定纯离线无痕"
                    }
                    showToolbarNotice(reason)
                } else {
                    val nextIncognito = !app.settingsStore.settings.value.privacy.incognitoMode
                    app.settingsStore.update { s ->
                        s.copy(
                            privacy = s.privacy.copy(
                                incognitoMode = nextIncognito,
                                // Turning off incognito automatically enables local encrypted learning
                                encryptedLearningEnabled = if (!nextIncognito) true else s.privacy.encryptedLearningEnabled,
                            ),
                        )
                    }
                    val newPrivacy = app.settingsStore.settings.value.privacy
                    if (nextIncognito) {
                        app.handwritingEngine.clearCloudMemoryCache()
                    }
                    applyFlagSecurePolicy(newPrivacy.shouldApplyFlagSecure(policy))
                    val allowCloud = newPrivacy.canUseCloudCandidate(policy)
                    serviceScope.launch {
                        val allowWrite = newPrivacy.canPersistLearning(policy)
                        app.rimeEngine.setLearningPolicy(
                            incognito = nextIncognito || policy.forceIncognito,
                            allowLearningWrite = allowWrite,
                            allowCloudCandidate = allowCloud,
                            cloudProvider = newPrivacy.cloudProvider,
                        )
                    }
                    showToolbarNotice(
                        when {
                            nextIncognito -> "已切为无痕模式（100% 离线·零落盘）"
                            allowCloud -> "已切为学习 + ☁云增强（敏感 App 自动断网）"
                            else -> "已切为本地加密学习模式（纯离线）"
                        },
                    )
                }
            }

            is KeyboardAction.PanicShred -> {
                app.clipboardManager.shredAll()
                wipeSystemClipboard()
                app.voiceEngine.cancelAndShred()
                app.handwritingEngine.clearCloudMemoryCache()
                handwritingJob?.cancel()
                assistantJob?.cancel()
                assistantUnlockedOnceInSession = false
                assistantState.value = AssistantUiState()
                quickPasteSuggestion.value = null
                otpSuggestion.value = null
                handwritingCloudFetching.value = false
                handwritingCandidates.value = emptyList()
                undoDeleteBuffer.value = null
                serviceScope.launch {
                    app.rimeEngine.shredAllLearnedData()
                    ic?.finishComposingText()
                }
            }

            is KeyboardAction.ClipboardPaste -> {
                ic?.commitText(action.text, 1)
                val burned = app.clipboardManager.onEntryPasted(
                    id = action.id,
                    config = app.settingsStore.settings.value.privacy,
                )
                if (burned) {
                    wipeSystemClipboard()
                }
                activePanel.value = KeyboardPanel.KEYBOARD
            }

            is KeyboardAction.ClipboardTogglePin -> app.clipboardManager.togglePin(action.id)
            is KeyboardAction.ClipboardDelete -> app.clipboardManager.remove(action.id)
            is KeyboardAction.ClipboardShredAll -> {
                app.clipboardManager.shredAll()
                wipeSystemClipboard()
            }

            is KeyboardAction.TextEdit -> handleTextEdit(action.command)
            is KeyboardAction.VoiceStart -> startVoiceListeningWithPolicy(pushToTalk = action.pushToTalk)
            is KeyboardAction.VoiceEnableAutoVad -> app.voiceEngine.enableAutoVadForActiveSession()

            is KeyboardAction.VoiceStopAndRecognize -> {
                serviceScope.launch {
                    val result = app.voiceEngine.stopAndRecognize()
                    result.onSuccess { text ->
                        currentInputConnection?.commitText(text, 1)
                        activePanel.value = KeyboardPanel.KEYBOARD
                    }
                }
            }

            is KeyboardAction.VoiceCancel -> app.voiceEngine.cancelAndShred()

            is KeyboardAction.HandwritingRecognize -> {
                handwritingJob?.cancel()
                val strokes = action.strokes
                if (strokes.isEmpty()) {
                    handwritingCloudFetching.value = false
                    handwritingCandidates.value = emptyList()
                } else {
                    val privacy = app.settingsStore.settings.value.privacy
                    val allowCloud = privacy.canUseCloudHandwriting(fieldPolicy.value)
                    val provider = privacy.cloudProvider
                    handwritingJob = serviceScope.launch {
                        // Stage 1: Instant 0ms offline preview (works 100% offline & in isolated/incognito apps)
                        val offline = withContext(Dispatchers.Default) {
                            app.handwritingEngine.recognize(strokes)
                        }
                        if (offline.isNotEmpty() || !allowCloud) {
                            handwritingCandidates.value = offline
                        }
                        // Stage 2: Debounced (160ms) HTTPS neural cloud handwriting when privacy fence allows
                        if (allowCloud) {
                            handwritingCloudFetching.value = true
                            try {
                                delay(160L)
                                val merged = app.handwritingEngine.recognizeWithCloud(
                                    strokes = strokes,
                                    canvasWidth = action.canvasWidth,
                                    canvasHeight = action.canvasHeight,
                                    provider = provider,
                                    offlineFallback = offline,
                                )
                                handwritingCandidates.value = merged
                            } finally {
                                handwritingCloudFetching.value = false
                            }
                        } else {
                            handwritingCloudFetching.value = false
                        }
                    }
                }
            }

            is KeyboardAction.HandwritingClear -> {
                handwritingJob?.cancel()
                handwritingCloudFetching.value = false
                handwritingCandidates.value = emptyList()
            }

            is KeyboardAction.OpenSettingsApp -> {
                val intent = Intent(this, MainActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                startActivity(intent)
            }

            is KeyboardAction.HideKeyboard -> requestHideSelf(0)
        }
    }

    private fun startVoiceListeningWithPolicy(pushToTalk: Boolean = false) {
        val privacy = app.settingsStore.settings.value.privacy
        val allowCloud = privacy.canUseCloudVoice(fieldPolicy.value)
        val rawVoiceCfg = privacy.voiceConfig
        val aiCfg = privacy.aiConfig
        // Convenience: if user already configured SiliconFlow API Key in AI Assistant and left Voice Key blank,
        // seamlessly reuse it for SiliconFlow SenseVoiceSmall (still strictly gated by allowCloud privacy fence!).
        val effectiveVoiceCfg = if (
            rawVoiceCfg.apiKey.isBlank() &&
            aiCfg.apiKey.isNotBlank() &&
            aiCfg.apiEndpoint.contains("siliconflow.cn", ignoreCase = true) &&
            rawVoiceCfg.apiEndpoint.contains("siliconflow.cn", ignoreCase = true)
        ) {
            rawVoiceCfg.copy(apiKey = aiCfg.apiKey)
        } else {
            rawVoiceCfg
        }
        app.voiceEngine.startListening(
            allowCloudVoice = allowCloud,
            voiceConfig = effectiveVoiceCfg,
            pushToTalk = pushToTalk,
            onDirectResult = { text ->
                serviceScope.launch {
                    currentInputConnection?.commitText(text, 1)
                    activePanel.value = KeyboardPanel.KEYBOARD
                }
            },
            onAutoStop = { handleAction(KeyboardAction.VoiceStopAndRecognize) },
        )
    }

    private fun handleTextEdit(command: EditCommand) {
        val ic = currentInputConnection ?: return
        val meta = if (selectingMode.value) KeyEvent.META_SHIFT_ON else 0
        when (command) {
            EditCommand.LEFT -> sendKeyWithMeta(KeyEvent.KEYCODE_DPAD_LEFT, meta)
            EditCommand.RIGHT -> sendKeyWithMeta(KeyEvent.KEYCODE_DPAD_RIGHT, meta)
            EditCommand.UP -> sendKeyWithMeta(KeyEvent.KEYCODE_DPAD_UP, meta)
            EditCommand.DOWN -> sendKeyWithMeta(KeyEvent.KEYCODE_DPAD_DOWN, meta)
            EditCommand.HOME -> sendKeyWithMeta(KeyEvent.KEYCODE_MOVE_HOME, meta)
            EditCommand.END -> sendKeyWithMeta(KeyEvent.KEYCODE_MOVE_END, meta)
            EditCommand.SELECT_ALL -> ic.performContextMenuAction(android.R.id.selectAll)
            EditCommand.CUT -> ic.performContextMenuAction(android.R.id.cut)
            EditCommand.COPY -> ic.performContextMenuAction(android.R.id.copy)
            EditCommand.PASTE -> ic.performContextMenuAction(android.R.id.paste)
            EditCommand.DELETE_FORWARD -> {
                val after = ic.getTextAfterCursor(32, 0)
                val delLen = if (!after.isNullOrEmpty()) {
                    io.silentink.ime.privacy.TextDeletionHelper.leadingGraphemeLength(after)
                } else {
                    1
                }
                ic.deleteSurroundingText(0, delLen)
            }
            EditCommand.TOGGLE_SELECT -> selectingMode.value = !selectingMode.value
        }
    }

    private fun sendKeyWithMeta(keyCode: Int, metaState: Int) {
        val ic = currentInputConnection ?: return
        ic.sendKeyEvent(KeyEvent(0, 0, KeyEvent.ACTION_DOWN, keyCode, 0, metaState))
        ic.sendKeyEvent(KeyEvent(0, 0, KeyEvent.ACTION_UP, keyCode, 0, metaState))
    }

    private fun refreshEnglishAutoCap() {
        val settings = app.settingsStore.settings.value
        val policy = fieldPolicy.value
        if (!settings.ui.autoCapitalizeEnglish ||
            app.rimeEngine.snapshot.value.schema != InputSchema.ENGLISH_CODING ||
            policy.isPasswordField ||
            policy.isUriField ||
            policy.isEmailField
        ) {
            return
        }
        if (shiftState.value == ShiftState.CAPS_LOCK) return
        val before = currentInputConnection?.getTextBeforeCursor(4, 0)?.toString().orEmpty()
        val atSentenceStart = before.isEmpty() ||
            before.endsWith("\n") ||
            before.endsWith(". ") ||
            before.endsWith("? ") ||
            before.endsWith("! ")
        shiftState.value = if (atSentenceStart) ShiftState.UPPER_ONCE else ShiftState.LOWER
    }

    private fun isDomesticAiEndpoint(endpoint: String): Boolean {
        val lower = endpoint.lowercase()
        return lower.contains("siliconflow.cn") ||
            lower.contains("bigmodel.cn") ||
            lower.contains("deepseek.com") ||
            lower.contains("dashscope.aliyuncs.com") ||
            lower.contains("moonshot.cn") ||
            lower.contains("baidubce.com")
    }

    private fun loadAssistantSourceFromEditor() {
        val settings = app.settingsStore.settings.value
        val policy = fieldPolicy.value
        val hasKey = settings.privacy.aiConfig.apiKey.isNotBlank()
        val isDomestic = isDomesticAiEndpoint(settings.privacy.aiConfig.apiEndpoint)
        if (policy.isPasswordField) {
            assistantSourceCharCount = 0
            assistantSourceWasSelection = false
            assistantState.value = AssistantUiState(blockedByPassword = true, hasAiKey = hasKey)
            return
        }
        val needsWarning = settings.privacy.requiresSensitiveAssistantWarning(policy)
        if (needsWarning && !assistantUnlockedOnceInSession) {
            // Do NOT read editor text while locked in sensitive/GFW/incognito sessions
            assistantSourceCharCount = 0
            assistantSourceWasSelection = false
            assistantState.value = AssistantUiState(
                requiresSensitiveUnlock = true,
                isDomesticAiEndpoint = isDomestic,
                hasAiKey = hasKey,
            )
            return
        }
        val ic = currentInputConnection
        val selected = ic?.getSelectedText(0)?.toString()?.trim().orEmpty()
        val source: String
        if (selected.isNotEmpty()) {
            source = selected.take(600)
            assistantSourceCharCount = selected.length
            assistantSourceWasSelection = true
        } else {
            val before = ic?.getTextBeforeCursor(240, 0)?.toString().orEmpty()
            val lastLine = before.substringAfterLast('\n')
            source = lastLine.trim().take(600)
            assistantSourceCharCount = lastLine.length
            assistantSourceWasSelection = false
        }
        val hasCjk = source.any { it.code in 0x4E00..0x9FFF }
        val defaultTask = if (hasCjk || source.isEmpty()) AssistantTask.ZH_TO_EN else AssistantTask.EN_TO_ZH
        assistantState.value = AssistantUiState(
            sourceText = source,
            activeTask = defaultTask,
            sensitiveSessionActive = needsWarning && assistantUnlockedOnceInSession,
            isDomesticAiEndpoint = isDomestic,
            hasAiKey = hasKey,
        )
    }

    private fun runAssistantTask(task: AssistantTask, providedSource: String) {
        val settings = app.settingsStore.settings.value
        val policy = fieldPolicy.value
        if (!settings.privacy.canUseExplicitAssistant(policy, unlockedOnceInSensitiveSession = assistantUnlockedOnceInSession)) {
            loadAssistantSourceFromEditor()
            return
        }
        val source = providedSource.trim()
        if (source.isEmpty()) {
            loadAssistantSourceFromEditor()
            val refreshed = assistantState.value.sourceText.trim()
            if (refreshed.isEmpty()) {
                assistantState.value = assistantState.value.copy(
                    activeTask = task,
                    errorMessage = "输入框暂无可处理文字，请先输入或选中内容",
                )
                return
            }
        }
        val effectiveSource = assistantState.value.sourceText.ifBlank { source }
        assistantJob?.cancel()
        assistantState.value = assistantState.value.copy(
            sourceText = effectiveSource,
            activeTask = task,
            isLoading = true,
            errorMessage = null,
        )
        assistantJob = serviceScope.launch {
            val result = app.assistantClient.execute(
                task = task,
                rawText = effectiveSource,
                aiConfig = settings.privacy.aiConfig,
            )
            result.onSuccess { res ->
                assistantState.value = assistantState.value.copy(
                    isLoading = false,
                    resultText = res.output,
                    statusNote = res.engineLabel,
                    errorMessage = null,
                )
            }.onFailure { err ->
                assistantState.value = assistantState.value.copy(
                    isLoading = false,
                    errorMessage = err.message ?: "处理失败，请重试",
                )
            }
        }
    }

    private fun applyAssistantResult(text: String, replaceSource: Boolean) {
        val ic = currentInputConnection ?: return
        lastSelfEditUptimeMs = SystemClock.uptimeMillis()
        ic.beginBatchEdit()
        try {
            if (replaceSource) {
                if (assistantSourceWasSelection) {
                    ic.commitText(text, 1)
                } else {
                    if (assistantSourceCharCount > 0) {
                        ic.deleteSurroundingText(assistantSourceCharCount, 0)
                    }
                    ic.commitText(text, 1)
                }
            } else {
                ic.commitText(" $text", 1)
            }
        } finally {
            ic.endBatchEdit()
        }
        assistantSourceCharCount = 0
        assistantSourceWasSelection = false
        // Immediately re-lock after applying result in sensitive/GFW/incognito sessions
        assistantUnlockedOnceInSession = false
        assistantState.value = AssistantUiState(
            hasAiKey = app.settingsStore.settings.value.privacy.aiConfig.apiKey.isNotBlank(),
        )
        activePanel.value = KeyboardPanel.KEYBOARD
    }

    private fun dismissToolbarNotice() {
        noticeJob?.cancel()
        toolbarNotice.value = null
    }

    private fun showToolbarNotice(message: String) {
        noticeJob?.cancel()
        toolbarNotice.value = message
        noticeJob = serviceScope.launch {
            delay(1_400L)
            toolbarNotice.value = null
        }
    }

    companion object {
        private const val QUICK_PASTE_FRESHNESS_MS = 180_000L
        private val AUTO_COMMIT_PUNCTUATION = setOf('，', '。', '？', '！', '；', '：', '、', ',', '.', '?', '!', ';')
        private val PAIRED_PUNCTUATION = setOf("（）", "“”", "《》", "【】", "「」", "『』", "‘’", "()", "[]", "{}")
    }
}

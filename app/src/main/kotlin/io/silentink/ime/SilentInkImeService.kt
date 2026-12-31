package io.silentink.ime

import android.content.BroadcastReceiver
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.inputmethodservice.InputMethodService
import android.os.Build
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
import io.silentink.ime.ui.EditCommand
import io.silentink.ime.ui.KeyboardAction
import io.silentink.ime.ui.KeyboardPanel
import io.silentink.ime.ui.ShiftState
import io.silentink.ime.ui.SilentInkKeyboardRoot
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

/**
 * SilentInk IME Android InputMethodService.
 * - Strictly offline & zero-log: never emits system logs or network traffic.
 * - Automatically detects password/incognito fields and enforces mute + FLAG_SECURE.
 * - Supports all 9 offline schemas, glide typing, offline voice ASR, offline handwriting,
 *   RAM-only clipboard with sensitive filtering & screen-off wipe, and one-tap panic shred.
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

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private lateinit var app: SilentInkApplication
    private lateinit var systemClipboard: ClipboardManager

    private val activePanel = MutableStateFlow(KeyboardPanel.KEYBOARD)
    private val shiftState = MutableStateFlow(ShiftState.LOWER)
    private val fieldPolicy = MutableStateFlow(FieldPrivacyPolicy())
    private val selectingMode = MutableStateFlow(false)
    private val handwritingCandidates = MutableStateFlow<List<String>>(emptyList())

    private val clipListener = ClipboardManager.OnPrimaryClipChangedListener {
        val clip = runCatching { systemClipboard.primaryClip }.getOrNull() ?: return@OnPrimaryClipChangedListener
        if (clip.itemCount == 0) return@OnPrimaryClipChangedListener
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

    private val screenOffReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == Intent.ACTION_SCREEN_OFF) {
                val privacyCfg = app.settingsStore.settings.value.privacy
                app.clipboardManager.onScreenOff(privacyCfg)
                app.voiceEngine.cancelAndShred()
                handwritingCandidates.value = emptyList()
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
        serviceScope.launch {
            app.rimeEngine.initialize(incognito = initial.privacy.incognitoMode)
            app.rimeEngine.switchSchema(initial.activeSchema)
            app.rimeEngine.setCustomPhrases(initial.ui.customPhrases)
        }
    }

    override fun onCreateInputView(): View {
        val decor = window?.window?.decorView
        decor?.setViewTreeLifecycleOwner(this)
        decor?.setViewTreeViewModelStoreOwner(this)
        decor?.setViewTreeSavedStateRegistryOwner(this)

        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_START)
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)

        return ComposeView(this).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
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

                SilentInkKeyboardRoot(
                    snapshot = snapshot,
                    uiConfig = settings.ui,
                    activePanel = panel,
                    shiftState = shift,
                    incognitoActive = settings.privacy.incognitoMode || policy.forceIncognito,
                    isPasswordMuted = policy.isPasswordField || policy.suppressSuggestions,
                    selectingMode = selecting,
                    clipboardEntries = clipEntries,
                    voiceState = voiceState,
                    handwritingCandidates = hwCandidates,
                    onAction = ::handleAction,
                )
            }
        }
    }

    override fun onStartInputView(info: EditorInfo?, restarting: Boolean) {
        super.onStartInputView(info, restarting)
        val settings = app.settingsStore.settings.value
        val policy = FieldPrivacyClassifier.classify(info, settings.privacy)
        fieldPolicy.value = policy
        activePanel.value = KeyboardPanel.KEYBOARD
        selectingMode.value = false
        app.clipboardManager.purgeExpired()

        applyFlagSecurePolicy(settings.privacy.shouldApplyFlagSecure(policy))

        serviceScope.launch {
            val effectiveIncognito = !settings.privacy.canPersistLearning(policy)
            app.rimeEngine.setIncognitoMode(effectiveIncognito)
            app.rimeEngine.clearComposition()
            app.rimeEngine.setCustomPhrases(settings.ui.customPhrases)
        }
    }

    override fun onFinishInputView(finishingInput: Boolean) {
        super.onFinishInputView(finishingInput)
        app.voiceEngine.cancelAndShred()
        handwritingCandidates.value = emptyList()
        serviceScope.launch {
            app.rimeEngine.clearComposition()
        }
    }

    override fun onDestroy() {
        runCatching { systemClipboard.removePrimaryClipChangedListener(clipListener) }
        runCatching { unregisterReceiver(screenOffReceiver) }
        app.voiceEngine.cancelAndShred()
        serviceScope.cancel()
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_DESTROY)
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

    private fun handleAction(action: KeyboardAction) {
        val ic = currentInputConnection
        when (action) {
            is KeyboardAction.KeyChar -> {
                val suppress = fieldPolicy.value.suppressSuggestions || fieldPolicy.value.forceAscii
                serviceScope.launch {
                    val result = app.rimeEngine.processChar(action.ch, suppressSuggestions = suppress)
                    if (result.committedText != null) {
                        ic?.commitText(result.committedText, 1)
                    } else {
                        val preedit = app.rimeEngine.snapshot.value.preedit
                        if (preedit.isNotEmpty()) {
                            ic?.setComposingText(preedit, 1)
                        }
                    }
                    if (shiftState.value == ShiftState.UPPER_ONCE) {
                        shiftState.value = ShiftState.LOWER
                    }
                }
            }

            is KeyboardAction.CommitDirect -> {
                serviceScope.launch {
                    val preedit = app.rimeEngine.commitRawComposition()
                    if (!preedit.isNullOrEmpty()) {
                        ic?.commitText(preedit, 1)
                    }
                    ic?.commitText(action.text, 1)
                }
            }

            is KeyboardAction.GlidePath -> {
                val decoded = app.glideDecoder.decode(action.normalizedPoints, maxResults = 3)
                val best = decoded.firstOrNull()?.word ?: return
                serviceScope.launch {
                    val schema = app.rimeEngine.snapshot.value.schema
                    if (schema == io.silentink.ime.rime.InputSchema.ENGLISH_CODING) {
                        ic?.commitText("$best ", 1)
                    } else {
                        app.rimeEngine.clearComposition()
                        for (c in best) {
                            app.rimeEngine.processChar(c, suppressSuggestions = false)
                        }
                        val snap = app.rimeEngine.snapshot.value
                        if (snap.candidates.isNotEmpty()) {
                            val committed = app.rimeEngine.selectCandidate(0)
                            if (committed != null) ic?.commitText(committed, 1)
                        } else {
                            ic?.commitText(best, 1)
                        }
                    }
                }
            }

            is KeyboardAction.Backspace -> {
                serviceScope.launch {
                    val consumed = app.rimeEngine.processBackspace()
                    if (consumed) {
                        val preedit = app.rimeEngine.snapshot.value.preedit
                        if (preedit.isEmpty()) {
                            ic?.setComposingText("", 1)
                        } else {
                            ic?.setComposingText(preedit, 1)
                        }
                    } else {
                        ic?.deleteSurroundingText(1, 0)
                    }
                }
            }

            is KeyboardAction.DeleteWholeWord -> {
                serviceScope.launch {
                    if (app.rimeEngine.snapshot.value.preedit.isNotEmpty()) {
                        app.rimeEngine.clearComposition()
                        ic?.setComposingText("", 1)
                    } else {
                        val before = ic?.getTextBeforeCursor(48, 0)?.toString().orEmpty()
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
                            ic?.deleteSurroundingText(delCount.coerceAtLeast(1), 0)
                        }
                    }
                }
            }

            is KeyboardAction.Space -> {
                serviceScope.launch {
                    val snap = app.rimeEngine.snapshot.value
                    if (snap.candidates.isNotEmpty()) {
                        val committed = app.rimeEngine.selectCandidate(0)
                        if (committed != null) ic?.commitText(committed, 1)
                    } else if (snap.preedit.isNotEmpty()) {
                        val raw = app.rimeEngine.commitRawComposition()
                        if (raw != null) ic?.commitText(raw, 1)
                    } else {
                        ic?.commitText(" ", 1)
                    }
                }
            }

            is KeyboardAction.Enter -> {
                serviceScope.launch {
                    val raw = app.rimeEngine.commitRawComposition()
                    if (raw != null) {
                        ic?.commitText(raw, 1)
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
                serviceScope.launch {
                    val committed = app.rimeEngine.selectCandidate(action.index)
                    if (committed != null) {
                        ic?.commitText(committed, 1)
                    }
                    val preedit = app.rimeEngine.snapshot.value.preedit
                    ic?.setComposingText(preedit, 1)
                }
            }

            is KeyboardAction.SelectT9Syllable -> {
                serviceScope.launch { app.rimeEngine.selectT9Syllable(action.syllable) }
            }

            is KeyboardAction.SwitchSchema -> {
                app.settingsStore.update { it.copy(activeSchema = action.schema) }
                serviceScope.launch { app.rimeEngine.switchSchema(action.schema) }
            }

            is KeyboardAction.SwitchDisplayMode -> {
                app.settingsStore.update { it.copy(ui = it.ui.copy(displayMode = action.mode)) }
            }

            is KeyboardAction.OpenPanel -> {
                if (action.panel != KeyboardPanel.VOICE) {
                    app.voiceEngine.cancelAndShred()
                }
                activePanel.value = action.panel
            }

            is KeyboardAction.ToggleIncognito -> {
                app.settingsStore.update { s ->
                    s.copy(privacy = s.privacy.copy(incognitoMode = !s.privacy.incognitoMode))
                }
                val newPrivacy = app.settingsStore.settings.value.privacy
                applyFlagSecurePolicy(newPrivacy.shouldApplyFlagSecure(fieldPolicy.value))
                serviceScope.launch {
                    app.rimeEngine.setIncognitoMode(!newPrivacy.canPersistLearning(fieldPolicy.value))
                }
            }

            is KeyboardAction.PanicShred -> {
                app.clipboardManager.shredAll()
                app.voiceEngine.cancelAndShred()
                handwritingCandidates.value = emptyList()
                serviceScope.launch {
                    app.rimeEngine.shredAllLearnedData()
                    ic?.setComposingText("", 1)
                }
            }

            is KeyboardAction.ClipboardPaste -> {
                ic?.commitText(action.text, 1)
                activePanel.value = KeyboardPanel.KEYBOARD
            }

            is KeyboardAction.ClipboardTogglePin -> app.clipboardManager.togglePin(action.id)
            is KeyboardAction.ClipboardDelete -> app.clipboardManager.remove(action.id)
            is KeyboardAction.ClipboardShredAll -> app.clipboardManager.shredAll()

            is KeyboardAction.TextEdit -> handleTextEdit(action.command)

            is KeyboardAction.VoiceStart -> app.voiceEngine.startListening()

            is KeyboardAction.VoiceStopAndRecognize -> {
                serviceScope.launch {
                    val result = app.voiceEngine.stopAndRecognize()
                    result.onSuccess { text ->
                        ic?.commitText(text, 1)
                        activePanel.value = KeyboardPanel.KEYBOARD
                    }
                }
            }

            is KeyboardAction.VoiceCancel -> app.voiceEngine.cancelAndShred()

            is KeyboardAction.HandwritingRecognize -> {
                handwritingCandidates.value = app.handwritingEngine.recognize(action.strokes)
            }

            is KeyboardAction.HandwritingClear -> {
                handwritingCandidates.value = emptyList()
            }

            is KeyboardAction.OpenSettingsApp -> {
                val intent = Intent(this, MainActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                startActivity(intent)
            }

            is KeyboardAction.HideKeyboard -> {
                requestHideSelf(0)
            }
        }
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
            EditCommand.DELETE_FORWARD -> ic.deleteSurroundingText(0, 1)
            EditCommand.TOGGLE_SELECT -> selectingMode.value = !selectingMode.value
        }
    }

    private fun sendKeyWithMeta(keyCode: Int, metaState: Int) {
        val ic = currentInputConnection ?: return
        ic.sendKeyEvent(KeyEvent(0, 0, KeyEvent.ACTION_DOWN, keyCode, 0, metaState))
        ic.sendKeyEvent(KeyEvent(0, 0, KeyEvent.ACTION_UP, keyCode, 0, metaState))
    }
}

package io.silentink.ime.ui

import androidx.compose.runtime.Immutable
import io.silentink.ime.glide.TouchPoint
import io.silentink.ime.handwriting.InkStroke
import io.silentink.ime.rime.InputSchema

enum class KeyboardPanel {
    KEYBOARD,
    NUMBER_PAD,
    SYMBOLS,
    EMOJI,
    CLIPBOARD,
    TEXT_EDIT,
    VOICE,
    HANDWRITING,
    TRANSLATE_AI,
    SCHEMA_PICKER,
    MORE_TOOLS,
    CANDIDATES_EXPANDED,
}

enum class ShiftState {
    LOWER,
    UPPER_ONCE,
    CAPS_LOCK,
}

enum class EditCommand {
    LEFT,
    RIGHT,
    UP,
    DOWN,
    HOME,
    END,
    SELECT_ALL,
    CUT,
    COPY,
    PASTE,
    DELETE_FORWARD,
    TOGGLE_SELECT,
}

enum class AssistantTask(val label: String) {
    ZH_TO_EN("中 → 英"),
    EN_TO_ZH("英 → 中"),
    AI_POLISH("AI 润色"),
    AI_CONCISE("AI 精简"),
    AI_FORMAL("正式书面"),
}

@Immutable
data class AssistantUiState(
    val sourceText: String = "",
    val resultText: String = "",
    val activeTask: AssistantTask = AssistantTask.ZH_TO_EN,
    val isLoading: Boolean = false,
    val statusNote: String = "",
    val errorMessage: String? = null,
    val blockedByPassword: Boolean = false,
    val requiresSensitiveUnlock: Boolean = false,
    val sensitiveSessionActive: Boolean = false,
    val isDomesticAiEndpoint: Boolean = false,
    val hasAiKey: Boolean = false,
)

@Immutable
data class QuickPasteSuggestion(
    val text: String,
    val previewText: String,
    val isMaskedSensitive: Boolean = false,
)

sealed interface KeyboardAction {
    data class KeyChar(val ch: Char, val altChar: Char? = null) : KeyboardAction
    data object InsertSyllableSeparator : KeyboardAction
    data class CommitDirect(val text: String) : KeyboardAction
    data class ApplyOtpCode(val code: String) : KeyboardAction
    data object DismissOtpCode : KeyboardAction
    data class ApplyQuickPaste(val text: String) : KeyboardAction
    data object DismissQuickPaste : KeyboardAction
    data class ApplyMathResult(val insertText: String) : KeyboardAction
    data class ReplaceMathResult(val deleteCount: Int, val resultText: String) : KeyboardAction
    data class GlidePath(val normalizedPoints: List<TouchPoint>) : KeyboardAction
    data object Backspace : KeyboardAction
    data object DeleteWholeWord : KeyboardAction
    data object UndoLastDelete : KeyboardAction
    data object Space : KeyboardAction
    data object Enter : KeyboardAction
    data object ToggleShift : KeyboardAction
    data class MoveCursor(val delta: Int) : KeyboardAction
    data class SelectCandidate(val index: Int) : KeyboardAction
    data class ForgetCandidate(val index: Int) : KeyboardAction
    data object ClearComposition : KeyboardAction
    data object DismissNotice : KeyboardAction
    data class SelectAssociation(val index: Int) : KeyboardAction
    data object DismissAssociations : KeyboardAction
    data class SelectT9Syllable(val syllable: String) : KeyboardAction
    data class SwitchSchema(val schema: InputSchema) : KeyboardAction
    data object ToggleChineseEnglish : KeyboardAction
    data class SwitchDisplayMode(val mode: KeyboardDisplayMode) : KeyboardAction
    data class UpdateFloatingOffset(val dxDp: Float, val dyDp: Float) : KeyboardAction
    data object ResetFloatingPosition : KeyboardAction
    data class EmojiSelected(val emoji: String) : KeyboardAction
    data class RunAssistant(val task: AssistantTask, val sourceText: String) : KeyboardAction
    data class AssistantApplyResult(val text: String, val replaceSource: Boolean) : KeyboardAction
    data object AssistantUnlockOnce : KeyboardAction
    data object AssistantLoadFromEditor : KeyboardAction
    data object AssistantClear : KeyboardAction
    data class OpenPanel(val panel: KeyboardPanel) : KeyboardAction
    data object ToggleIncognito : KeyboardAction
    data object PanicShred : KeyboardAction
    data class ClipboardPaste(val id: String, val text: String) : KeyboardAction
    data class ClipboardTogglePin(val id: String) : KeyboardAction
    data class ClipboardDelete(val id: String) : KeyboardAction
    data object ClipboardShredAll : KeyboardAction
    data class TextEdit(val command: EditCommand) : KeyboardAction
    data class VoiceStart(val pushToTalk: Boolean = false) : KeyboardAction
    data object VoiceEnableAutoVad : KeyboardAction
    data object VoiceStopAndRecognize : KeyboardAction
    data object VoiceCancel : KeyboardAction
    data class HandwritingRecognize(
        val strokes: List<InkStroke>,
        val canvasWidth: Float = 400f,
        val canvasHeight: Float = 200f,
    ) : KeyboardAction
    data object HandwritingClear : KeyboardAction
    data object OpenSettingsApp : KeyboardAction
    data object HideKeyboard : KeyboardAction
}

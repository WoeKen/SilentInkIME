package io.silentink.ime.ui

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

sealed interface KeyboardAction {
    data class KeyChar(val ch: Char, val altChar: Char? = null) : KeyboardAction
    data class CommitDirect(val text: String) : KeyboardAction
    data class ApplyOtpCode(val code: String) : KeyboardAction
    data object DismissOtpCode : KeyboardAction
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
    data class SwitchDisplayMode(val mode: KeyboardDisplayMode) : KeyboardAction
    data class OpenPanel(val panel: KeyboardPanel) : KeyboardAction
    data object ToggleIncognito : KeyboardAction
    data object PanicShred : KeyboardAction
    data class ClipboardPaste(val id: String, val text: String) : KeyboardAction
    data class ClipboardTogglePin(val id: String) : KeyboardAction
    data class ClipboardDelete(val id: String) : KeyboardAction
    data object ClipboardShredAll : KeyboardAction
    data class TextEdit(val command: EditCommand) : KeyboardAction
    data object VoiceStart : KeyboardAction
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

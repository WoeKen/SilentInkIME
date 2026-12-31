package io.silentink.ime.privacy

import android.text.InputType
import android.view.inputmethod.EditorInfo

/**
 * Per-field privacy posture derived from Android EditorInfo.
 */
data class FieldPrivacyPolicy(
    val isPasswordField: Boolean = false,
    val forceIncognito: Boolean = false,
    val forceAscii: Boolean = false,
    val isNumericOnly: Boolean = false,
    val suppressSuggestions: Boolean = false,
    val suppressClipboardCapture: Boolean = false,
)

/**
 * Inspects Android EditorInfo to automatically mute prediction, learning, and clipboard
 * listening whenever the user focuses a password, OTP, or browser incognito field.
 */
object FieldPrivacyClassifier {

    fun classify(editorInfo: EditorInfo?, config: PrivacyConfig): FieldPrivacyPolicy {
        if (editorInfo == null) {
            return FieldPrivacyPolicy(forceIncognito = config.incognitoMode)
        }

        val inputType = editorInfo.inputType
        val inputClass = inputType and InputType.TYPE_MASK_CLASS
        val variation = inputType and InputType.TYPE_MASK_VARIATION
        val flags = inputType and InputType.TYPE_MASK_FLAGS

        val isTextPassword = inputClass == InputType.TYPE_CLASS_TEXT && (
            variation == InputType.TYPE_TEXT_VARIATION_PASSWORD ||
                variation == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD ||
                variation == InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
            )
        val isNumberPassword = inputClass == InputType.TYPE_CLASS_NUMBER &&
            variation == InputType.TYPE_NUMBER_VARIATION_PASSWORD
        val isPassword = isTextPassword || isNumberPassword

        val noPersonalized = (editorInfo.imeOptions and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING) != 0
        val forceAscii = (editorInfo.imeOptions and EditorInfo.IME_FLAG_FORCE_ASCII) != 0 ||
            (inputClass == InputType.TYPE_CLASS_TEXT && (
                variation == InputType.TYPE_TEXT_VARIATION_URI ||
                    variation == InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS ||
                    variation == InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS
                ))

        val isNumericOnly = inputClass == InputType.TYPE_CLASS_NUMBER ||
            inputClass == InputType.TYPE_CLASS_PHONE

        val noSuggestionsFlag = (flags and InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS) != 0

        val muteSensitive = config.autoMuteSensitiveFields && (isPassword || noPersonalized)

        return FieldPrivacyPolicy(
            isPasswordField = isPassword,
            forceIncognito = config.incognitoMode || noPersonalized || isPassword,
            forceAscii = forceAscii || isPassword,
            isNumericOnly = isNumericOnly,
            suppressSuggestions = muteSensitive || noSuggestionsFlag,
            suppressClipboardCapture = muteSensitive,
        )
    }
}

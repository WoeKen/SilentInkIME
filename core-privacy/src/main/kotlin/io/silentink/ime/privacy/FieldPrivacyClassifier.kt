package io.silentink.ime.privacy

import android.text.InputType
import android.view.inputmethod.EditorInfo

enum class EditorAction(val label: String) {
    ENTER("换行"),
    GO("前往"),
    SEARCH("搜索"),
    SEND("发送"),
    NEXT("下一项"),
    DONE("完成"),
}

/**
 * Per-field & per-app privacy and compatibility posture derived from Android EditorInfo.
 */
data class FieldPrivacyPolicy(
    val packageName: String = "",
    val isPasswordField: Boolean = false,
    val isNumericPasswordField: Boolean = false,
    val isHighSensitivityApp: Boolean = false,
    val forceIncognito: Boolean = false,
    val forceAscii: Boolean = false,
    val preferAsciiInitially: Boolean = false,
    val isNumericOnly: Boolean = false,
    val isUriField: Boolean = false,
    val isEmailField: Boolean = false,
    val isMultilineText: Boolean = false,
    val suppressSuggestions: Boolean = false,
    val suppressClipboardCapture: Boolean = false,
    val editorAction: EditorAction = EditorAction.ENTER,
    val rawImeActionId: Int = EditorInfo.IME_ACTION_NONE,
    val hasExplicitEditorAction: Boolean = false,
)

/**
 * Inspects Android EditorInfo for privacy posture (password, incognito, SHA-256 isolated apps)
 * AND full real-world Android app compatibility (Chrome Omnibox, Chrome Incognito, search bars,
 * WebViews, chat boxes, numeric/phone keypads).
 *
 * Critical Android IME compatibility rules:
 * 1. ONLY true password fields suppress Chinese Pinyin composition & show "密码静音".
 * 2. TYPE_TEXT_FLAG_NO_SUGGESTIONS (set by Chrome Omnibox, search bars, WebViews, editors) ONLY
 *    disables English spell-check underlines — it MUST NEVER disable Chinese Pinyin input!
 * 3. TYPE_TEXT_VARIATION_URI (Chrome/Edge/Firefox address+search Omnibox) MUST allow full Chinese
 *    Pinyin search input, NOT lock the keyboard to ASCII!
 * 4. IME_FLAG_NO_PERSONALIZED_LEARNING (Chrome Incognito, Signal, private tabs) enforces strict
 *    zero-disk/zero-cloud incognito WITHOUT disabling Chinese Pinyin input!
 */
object FieldPrivacyClassifier {

    fun classify(editorInfo: EditorInfo?, config: PrivacyConfig): FieldPrivacyPolicy {
        if (editorInfo == null) {
            return FieldPrivacyPolicy(forceIncognito = false)
        }
        return classifyRaw(
            packageName = editorInfo.packageName.orEmpty(),
            inputType = editorInfo.inputType,
            imeOptions = editorInfo.imeOptions,
            config = config,
        )
    }

    internal fun classifyRaw(
        packageName: String,
        inputType: Int,
        imeOptions: Int,
        config: PrivacyConfig,
    ): FieldPrivacyPolicy {
        val isHighSensitivity = config.isAppIsolated(packageName)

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

        val isUri = inputClass == InputType.TYPE_CLASS_TEXT &&
            variation == InputType.TYPE_TEXT_VARIATION_URI
        val isEmail = inputClass == InputType.TYPE_CLASS_TEXT && (
            variation == InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS ||
                variation == InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS
            )
        val isMultiline = inputClass == InputType.TYPE_CLASS_TEXT &&
            (flags and InputType.TYPE_TEXT_FLAG_MULTI_LINE) != 0

        val noPersonalized = (imeOptions and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING) != 0
        val imeForceAsciiFlag = (imeOptions and EditorInfo.IME_FLAG_FORCE_ASCII) != 0

        // ONLY true password fields hard-lock ASCII and mute IME composition!
        // Chrome Omnibox (URI + NO_SUGGESTIONS) and Chrome Incognito (NO_PERSONALIZED_LEARNING)
        // MUST keep full Chinese Pinyin composition working seamlessly.
        val hardForceAscii = isPassword
        val preferAscii = !isPassword && (isEmail || imeForceAsciiFlag)
        val suppressComposition = isPassword

        val isNumericOnly = inputClass == InputType.TYPE_CLASS_NUMBER ||
            inputClass == InputType.TYPE_CLASS_PHONE

        val muteClipboard = (config.autoMuteSensitiveFields && (isPassword || noPersonalized)) || isHighSensitivity

        val noEnterAction = (imeOptions and EditorInfo.IME_FLAG_NO_ENTER_ACTION) != 0
        val actionId = imeOptions and EditorInfo.IME_MASK_ACTION
        val (editorAction, hasAction) = if (noEnterAction || (isMultiline && actionId == EditorInfo.IME_ACTION_NONE)) {
            EditorAction.ENTER to false
        } else {
            when (actionId) {
                EditorInfo.IME_ACTION_GO -> EditorAction.GO to true
                EditorInfo.IME_ACTION_SEARCH -> EditorAction.SEARCH to true
                EditorInfo.IME_ACTION_SEND -> EditorAction.SEND to true
                EditorInfo.IME_ACTION_NEXT -> EditorAction.NEXT to true
                EditorInfo.IME_ACTION_DONE -> EditorAction.DONE to true
                else -> EditorAction.ENTER to false
            }
        }

        return FieldPrivacyPolicy(
            packageName = packageName,
            isPasswordField = isPassword,
            isNumericPasswordField = isNumberPassword,
            isHighSensitivityApp = isHighSensitivity,
            // Strictly field/app-mandated incognito (never polluted by user's toggleable config.incognitoMode!)
            forceIncognito = noPersonalized || isPassword || isHighSensitivity,
            forceAscii = hardForceAscii,
            preferAsciiInitially = preferAscii,
            isNumericOnly = isNumericOnly,
            isUriField = isUri,
            isEmailField = isEmail,
            isMultilineText = isMultiline,
            suppressSuggestions = suppressComposition,
            suppressClipboardCapture = muteClipboard,
            editorAction = editorAction,
            rawImeActionId = actionId,
            hasExplicitEditorAction = hasAction,
        )
    }
}

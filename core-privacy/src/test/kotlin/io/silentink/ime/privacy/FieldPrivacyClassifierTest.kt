package io.silentink.ime.privacy

import android.text.InputType
import android.view.inputmethod.EditorInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Real-world Android app compatibility tests for FieldPrivacyClassifier (v2.1.3).
 * Ensures Chrome Omnibox, Chrome Incognito, and NO_SUGGESTIONS search bars NEVER get misclassified
 * as password fields or locked out of Chinese Pinyin input!
 */
class FieldPrivacyClassifierTest {

    private val defaultDailyConfig = PrivacyConfig(
        incognitoMode = false,
        encryptedLearningEnabled = true,
        cloudCandidateEnabled = true,
        cloudProvider = CloudProvider.AUTO,
        perAppIsolationEnabled = true,
    )

    @Test
    fun chromeNormalOmniboxAllowsChineseSearchAndNeverShowsPasswordMode() {
        val chromeOmniboxInputType = InputType.TYPE_CLASS_TEXT or
            InputType.TYPE_TEXT_VARIATION_URI or
            InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        val chromeImeOptions = EditorInfo.IME_ACTION_GO

        val policy = FieldPrivacyClassifier.classifyRaw(
            packageName = "com.android.chrome",
            inputType = chromeOmniboxInputType,
            imeOptions = chromeImeOptions,
            config = defaultDailyConfig,
        )

        assertFalse("Chrome Omnibox MUST NOT be treated as password field", policy.isPasswordField)
        assertFalse("Chrome Omnibox MUST NOT suppress Chinese Pinyin composition", policy.suppressSuggestions)
        assertFalse("Chrome Omnibox MUST NOT hard-lock ASCII", policy.forceAscii)
        assertTrue(policy.isUriField)
        assertEquals(EditorAction.GO, policy.editorAction)
        assertTrue("Chrome normal search can use cloud pinyin when daily mode is ON", defaultDailyConfig.canUseCloudCandidate(policy))
    }

    @Test
    fun chromeIncognitoAllowsChineseTypingWhileEnforcingZeroDiskZeroCloud() {
        val inputType = InputType.TYPE_CLASS_TEXT or
            InputType.TYPE_TEXT_VARIATION_URI or
            InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        val imeOptions = EditorInfo.IME_ACTION_SEARCH or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING

        val policy = FieldPrivacyClassifier.classifyRaw(
            packageName = "com.android.chrome",
            inputType = inputType,
            imeOptions = imeOptions,
            config = defaultDailyConfig,
        )

        assertFalse("Chrome Incognito MUST NOT show password mode", policy.isPasswordField)
        assertFalse("Chrome Incognito MUST STILL allow Chinese Pinyin input!", policy.suppressSuggestions)
        assertFalse("Chrome Incognito MUST NOT lock to ASCII!", policy.forceAscii)
        assertTrue("Chrome Incognito MUST enforce incognito", policy.forceIncognito)
        assertFalse("Chrome Incognito MUST block disk learning", defaultDailyConfig.canPersistLearning(policy))
        assertFalse("Chrome Incognito MUST block cloud pinyin", defaultDailyConfig.canUseCloudCandidate(policy))
        assertFalse("Chrome Incognito MUST block cloud voice", defaultDailyConfig.canUseCloudVoice(policy))
    }

    @Test
    fun searchBarsWithNoSuggestionsFlagAllowFullChineseInput() {
        val inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        val policy = FieldPrivacyClassifier.classifyRaw(
            packageName = "com.tencent.mm",
            inputType = inputType,
            imeOptions = EditorInfo.IME_ACTION_SEARCH,
            config = defaultDailyConfig,
        )

        assertFalse(policy.isPasswordField)
        assertFalse(policy.suppressSuggestions)
        assertFalse(policy.forceAscii)
        assertEquals(EditorAction.SEARCH, policy.editorAction)
    }

    @Test
    fun realPasswordAndPinFieldsStillEnforceStrictPasswordProtection() {
        val textPwd = FieldPrivacyClassifier.classifyRaw(
            packageName = "com.example.bank",
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD,
            imeOptions = EditorInfo.IME_ACTION_DONE,
            config = defaultDailyConfig,
        )
        assertTrue(textPwd.isPasswordField)
        assertTrue(textPwd.suppressSuggestions)
        assertTrue(textPwd.forceAscii)
        assertTrue(textPwd.forceIncognito)
        assertFalse(defaultDailyConfig.canUseCloudCandidate(textPwd))
        assertFalse(defaultDailyConfig.canPersistLearning(textPwd))

        val pinPwd = FieldPrivacyClassifier.classifyRaw(
            packageName = "com.example.bank",
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD,
            imeOptions = EditorInfo.IME_ACTION_DONE,
            config = defaultDailyConfig,
        )
        assertTrue(pinPwd.isPasswordField)
        assertTrue(pinPwd.isNumericPasswordField)
        assertTrue(pinPwd.suppressSuggestions)
    }

    @Test
    fun emailFieldPrefersAsciiWithoutHardLockingPasswordMode() {
        val emailPolicy = FieldPrivacyClassifier.classifyRaw(
            packageName = "com.google.android.gm",
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS,
            imeOptions = EditorInfo.IME_ACTION_NEXT,
            config = defaultDailyConfig,
        )
        assertFalse(emailPolicy.isPasswordField)
        assertFalse(emailPolicy.suppressSuggestions)
        assertTrue(emailPolicy.isEmailField)
        assertTrue(emailPolicy.preferAsciiInitially)
        assertFalse(defaultDailyConfig.canUseCloudCandidate(emailPolicy))
    }
}

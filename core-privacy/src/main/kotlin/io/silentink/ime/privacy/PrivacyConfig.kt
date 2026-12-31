package io.silentink.ime.privacy

import kotlinx.serialization.Serializable

/**
 * Immutable privacy policy configuration for SilentInk IME.
 * Defaults enforce strict zero-log, zero-disk-persistence incognito behavior.
 */
@Serializable
data class PrivacyConfig(
    /** Default to strict incognito mode: zero keystrokes or word frequencies written to disk. */
    val incognitoMode: Boolean = true,
    /** Opt-in local encrypted word-frequency learning (requires incognitoMode = false to write). */
    val encryptedLearningEnabled: Boolean = false,
    /** Globally apply WindowManager.LayoutParams.FLAG_SECURE to the IME window. */
    val flagSecureAlways: Boolean = false,
    /** Automatically apply FLAG_SECURE while in incognito mode or password fields. */
    val flagSecureInIncognito: Boolean = true,
    /** Automatically mute suggestions, learning, and clipboard capture in password/private fields. */
    val autoMuteSensitiveFields: Boolean = true,
    /** Keep clipboard entries strictly in volatile RAM (never persisted to flash storage). */
    val clipboardMemoryOnly: Boolean = true,
    /** Automatically expire clipboard entries after N seconds (0 = disabled). Default 5 minutes. */
    val clipboardAutoExpireSeconds: Int = 300,
    /** Wipe non-pinned (or all) RAM clipboard items when the screen turns off. */
    val clipboardWipeOnScreenOff: Boolean = true,
    /** Detect and auto-redact/skip sensitive clipboard payloads (OTPs, keys, proxy URLs, tokens). */
    val clipboardFilterSensitive: Boolean = true,
    /** Maximum number of RAM clipboard entries retained. */
    val clipboardMaxItems: Int = 30,
) {
    /** Effective write permission for any local learning database. */
    fun canPersistLearning(fieldPolicy: FieldPrivacyPolicy): Boolean {
        return !incognitoMode &&
            encryptedLearningEnabled &&
            !fieldPolicy.forceIncognito &&
            !fieldPolicy.isPasswordField
    }

    /** Effective FLAG_SECURE decision for the current input window. */
    fun shouldApplyFlagSecure(fieldPolicy: FieldPrivacyPolicy): Boolean {
        if (flagSecureAlways) return true
        if (fieldPolicy.isPasswordField) return true
        return flagSecureInIncognito && (incognitoMode || fieldPolicy.forceIncognito)
    }
}

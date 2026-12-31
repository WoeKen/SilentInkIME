package io.silentink.ime.privacy

import kotlinx.serialization.Serializable
import java.security.MessageDigest

/**
 * Immutable privacy policy configuration for SilentInk IME (v1.2.0).
 * Uses SHA-256 hash matching for built-in enhanced-isolation apps so no sensitive
 * third-party package names appear in plaintext inside the APK or UI.
 */
@Serializable
data class PrivacyConfig(
    /** Default to strict incognito mode: zero keystrokes or word frequencies written to disk. */
    val incognitoMode: Boolean = true,
    /** Opt-in local encrypted word-frequency learning (requires incognitoMode = false to write). */
    val encryptedLearningEnabled: Boolean = false,
    /** Globally apply WindowManager.LayoutParams.FLAG_SECURE to the IME window. */
    val flagSecureAlways: Boolean = false,
    /** Automatically apply FLAG_SECURE while in incognito mode, password fields, or isolated apps. */
    val flagSecureInIncognito: Boolean = true,
    /** Automatically mute suggestions, learning, and clipboard capture in password/private fields. */
    val autoMuteSensitiveFields: Boolean = true,
    /** Automatically enforce strict incognito + FLAG_SECURE + no clipboard capture inside isolated apps. */
    val perAppIsolationEnabled: Boolean = true,
    /** User-added extra package names for enhanced isolation (stored encrypted in EncryptedVault). */
    val customIsolatedApps: Set<String> = emptySet(),
    /** Keep clipboard entries strictly in volatile RAM (never persisted to flash storage). */
    val clipboardMemoryOnly: Boolean = true,
    /**
     * Background clipboard listening is OFF by default to prevent Android 12+ system
     * "pasted from clipboard" toasts on every copy; clipboard is read on-demand when panel opens.
     */
    val clipboardBackgroundListen: Boolean = false,
    /** Burn-after-reading: immediately shred a clipboard entry (and clear system clipboard) once pasted. */
    val clipboardBurnAfterPaste: Boolean = false,
    /** Automatically expire clipboard entries after N seconds (0 = disabled). Default 5 minutes. */
    val clipboardAutoExpireSeconds: Int = 300,
    /** Wipe non-pinned RAM clipboard items when the screen turns off. */
    val clipboardWipeOnScreenOff: Boolean = true,
    /** Detect and auto-skip sensitive clipboard payloads (OTPs, keys, tokens, sensitive URIs). */
    val clipboardFilterSensitive: Boolean = true,
    /** Maximum number of RAM clipboard entries retained. */
    val clipboardMaxItems: Int = 30,
    /** Use randomized anti-shoulder-surfing 0-9 numpad in numeric password/PIN fields. */
    val randomizePasswordNumpad: Boolean = true,
) {
    fun isAppIsolated(packageName: String): Boolean {
        if (!perAppIsolationEnabled || packageName.isBlank()) return false
        if (packageName in customIsolatedApps) return true
        return sha256Hex(packageName) in BUILTIN_ISOLATED_APP_HASHES
    }

    /** Effective write permission for any local learning database. */
    fun canPersistLearning(fieldPolicy: FieldPrivacyPolicy): Boolean {
        return !incognitoMode &&
            encryptedLearningEnabled &&
            !fieldPolicy.forceIncognito &&
            !fieldPolicy.isPasswordField &&
            !fieldPolicy.isHighSensitivityApp
    }

    /** Effective FLAG_SECURE decision for the current input window. */
    fun shouldApplyFlagSecure(fieldPolicy: FieldPrivacyPolicy): Boolean {
        if (flagSecureAlways) return true
        if (fieldPolicy.isPasswordField || fieldPolicy.isHighSensitivityApp) return true
        return flagSecureInIncognito && (incognitoMode || fieldPolicy.forceIncognito)
    }

    companion object {
        /**
         * SHA-256 digests of built-in enhanced-isolation packages (browsers, E2EE messengers,
         * password vaults, and network-privacy tools) stored strictly as hashes for OPSEC neutrality.
         */
        val BUILTIN_ISOLATED_APP_HASHES: Set<String> = setOf(
            "c9d1614367038910661973fc6db7294545302ed0bf4bcdaeb83da98960cdece5",
            "7c1945567d38b3934a67aeb0c555d3854694911260366bbba847e7978c948aee",
            "c918420b09e24a162003b0dd12c8f2719ec992442ca3fef2d15c688f4b862e41",
            "82b0a4e31030851dd88fba45715bbf558ba73e44140439c0f42113904806bdea",
            "e2e7f0db7f83fdf6e77307c76c52171d99ca13fd8078a04423f7197440310808",
            "41bade45ee0e408a123b83a8246094015e525184abab132f99ca30f03ccf27a3",
            "04a1f5ddc4e1c6d0f4b29c1a47e8f0dbf56d3303995bdce4d6e0311afeb4d001",
            "f65b678b2fc7313e01b9a4d6ee52d821402941bb1f6f319c7870e65cdc09b2eb",
            "c703bbcc3a172934d6ed1d219b38d1a565abd2f949fe975435670fbfbb42f144",
            "547b361bd29ad91237a16977fb9df71d8a9bf9d88c4be9f5073d7f31f0a3bc31",
            "357a8900742acdcbda1a7a105e6399a7d4da49bc0c332b3f232939dca9771346",
            "81fba7a992ef53a6a9e3ba788f8f708c0ea0e782c3f3735850fe18fed108b672",
            "75a23f5c0b66f8293113284b88ba41a96e26c7d52f2f35030b6ccb0cdcf03d2c",
            "1802007be2bc63bdce8e8891aca0b57f65c201e802393f1f5d7d8d1f2efd6e70",
            "3966e13ad3d5eb0c6f6a9df6a4b052e3f4b53c3a2244081d7d8cb6e9b37ae15",
            "7d0c67a410c57b10071996771acd949876caa4dc1acd27f26dca96e026c753f6",
            "218302009174312fbd0f363c988ef9d4521d3a1b83b91d37bd184ea8235fb426",
            "985560b67ab78b17536af06e6335e55042afe97686e3516ffd912224840716e3",
            "79d818be9e42a70a3a584dc190c12d71a3165f24db6178488d0659aaa558fb06",
            "1914ff4ca6000874afb9fa9ea5ada023fc846cf3494a5d557f6183eeb54c06f4",
            "b96c4a449ccef58e158f33cdd632c516b207f9cdda868f8f1385721486965adb",
            "bbeebb4604d12cfa2d3cd3adb793a3895777fe48ad31e317c32f6812beefd57f",
        )

        fun sha256Hex(input: String): String {
            val digest = MessageDigest.getInstance("SHA-256").digest(input.toByteArray(Charsets.UTF_8))
            val sb = StringBuilder(digest.size * 2)
            for (b in digest) {
                val v = b.toInt() and 0xFF
                if (v < 16) sb.append('0')
                sb.append(v.toString(16))
            }
            return sb.toString()
        }
    }
}

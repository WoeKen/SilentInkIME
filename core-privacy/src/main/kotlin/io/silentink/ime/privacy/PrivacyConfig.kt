package io.silentink.ime.privacy

import kotlinx.serialization.Serializable
import java.security.MessageDigest

@Serializable
enum class VoiceMode(val displayName: String, val description: String) {
    AUTO_SMART("智能双轨", "日常优先 ☁云端大模型高精度 + 端侧流式实时预览；无痕、敏感 App 或无 Key 自动退守 🔒纯离线流式（边说边出字）"),
    CLOUD_API("云端大模型", "使用 SiliconFlow(免费)/Groq 语音大模型高精度转写 + 端侧流式实时预览，断网瞬间 0ms 回落本地"),
    OFFLINE_ONLY("纯离线流式", "100% 本机端侧 X-ASR 流式识别（中英双语+自带标点、边说边出字），永不上传任何音频"),
    SYSTEM_ONLINE("系统流式", "调用手机内置系统在线语音服务（需本机支持），不可用时自动退回本地流式"),
}

@Serializable
data class CloudVoiceConfig(
    val mode: VoiceMode = VoiceMode.AUTO_SMART,
    val apiEndpoint: String = "https://api.siliconflow.cn/v1/audio/transcriptions",
    val apiKey: String = "",
    val modelName: String = "FunAudioLLM/SenseVoiceSmall",
)

@Serializable
data class CloudAiConfig(
    val apiEndpoint: String = "https://api.siliconflow.cn/v1/chat/completions",
    val apiKey: String = "",
    val modelName: String = "Qwen/Qwen2.5-7B-Instruct",
)

@Serializable
enum class CloudProvider(val displayName: String, val description: String) {
    AUTO("智能优选", "国内直连优先 google.cn，代理环境自动切换 google.com，零审查"),
    GOOGLE_CN("直连极速 (google.cn)", "无需翻墙 ~150ms 直连，零审查"),
    GOOGLE_GLOBAL("海外节点 (google.com)", "走代理或海外直连，零审查"),
    OFF("关闭云候选", "键盘 100% 纯离线"),
}

/**
 * Immutable privacy policy configuration for SilentInk IME (v2.0.0).
 * Uses SHA-256 hash matching for built-in enhanced-isolation apps so no sensitive
 * third-party package names appear in plaintext inside the APK or UI.
 *
 * Dual-track privacy fence:
 * - Daily non-incognito apps may optionally use anonymous HTTPS cloud pinyin completion.
 * - Incognito mode, password fields, browser private boxes, and all 40+ isolated GFW/E2EE/vault apps
 *   strictly hard-block ALL cloud requests (100% offline fallback with local Bigram LM).
 */
@Serializable
data class PrivacyConfig(
    /** Default to strict incognito mode: zero keystrokes or word frequencies written to disk. */
    val incognitoMode: Boolean = true,
    /** Opt-in local encrypted word-frequency learning (requires incognitoMode = false to write). */
    val encryptedLearningEnabled: Boolean = false,
    /** Opt-in daily cloud pinyin enhancement (HARD-BLOCKED in incognito, password, and isolated apps). */
    val cloudCandidateEnabled: Boolean = true,
    /** Zero-censorship HTTPS cloud pinyin endpoint strategy. */
    val cloudProvider: CloudProvider = CloudProvider.AUTO,
    /** Dual-track voice recognition policy (auto-fenced to 100% offline in incognito & 42 isolated apps). */
    val voiceConfig: CloudVoiceConfig = CloudVoiceConfig(),
    /** Optional BYOK AI assistant config (explicit user tap only; password fields strictly hard-blocked). */
    val aiConfig: CloudAiConfig = CloudAiConfig(),
    /** Globally apply WindowManager.LayoutParams.FLAG_SECURE to the IME window. */
    val flagSecureAlways: Boolean = false,
    /** Automatically apply FLAG_SECURE while in incognito mode, password fields, or isolated apps. */
    val flagSecureInIncognito: Boolean = true,
    /** Automatically mute suggestions, learning, and clipboard capture in password/private fields. */
    val autoMuteSensitiveFields: Boolean = true,
    /** Automatically enforce strict incognito + FLAG_SECURE + offline fence inside isolated apps. */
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

    /**
     * Hard privacy fence for cloud pinyin candidates:
     * NEVER allows network queries in incognito mode, password fields, URI/email fields,
     * browser private inputs, or any built-in/custom isolated app (Telegram/X/VPN/vaults/browsers).
     */
    fun canUseCloudCandidate(fieldPolicy: FieldPrivacyPolicy): Boolean {
        if (!cloudCandidateEnabled || cloudProvider == CloudProvider.OFF) return false
        if (incognitoMode) return false
        if (fieldPolicy.forceIncognito || fieldPolicy.isHighSensitivityApp || fieldPolicy.isPasswordField) return false
        if (fieldPolicy.forceAscii || fieldPolicy.isEmailField || fieldPolicy.suppressSuggestions) {
            return false
        }
        return true
    }

    /**
     * Hard privacy fence for online/cloud neural handwriting recognition:
     * Uses the exact same strict fence as cloud pinyin — NEVER transmits ink traces in incognito mode,
     * password fields, email/ASCII fields, browser private boxes, or any of the 42+ isolated apps.
     */
    fun canUseCloudHandwriting(fieldPolicy: FieldPrivacyPolicy): Boolean {
        return canUseCloudCandidate(fieldPolicy)
    }

    /**
     * Hard privacy fence for online/cloud voice recognition:
     * NEVER transmits audio in incognito mode, password fields, browser private boxes,
     * or any of the 42+ isolated GFW/E2EE/vault apps — forces 100% on-device offline SenseVoice!
     */
    fun canUseCloudVoice(fieldPolicy: FieldPrivacyPolicy): Boolean {
        if (voiceConfig.mode == VoiceMode.OFFLINE_ONLY) return false
        if (incognitoMode) return false
        if (fieldPolicy.forceIncognito || fieldPolicy.isHighSensitivityApp || fieldPolicy.isPasswordField) return false
        return true
    }

    /**
     * Whether opening the Translate / AI panel requires an explicit per-session security warning
     * and one-time unlock confirmation (never persisted to disk).
     */
    fun requiresSensitiveAssistantWarning(fieldPolicy: FieldPrivacyPolicy): Boolean {
        if (fieldPolicy.isPasswordField) return false
        return incognitoMode || fieldPolicy.forceIncognito || fieldPolicy.isHighSensitivityApp
    }

    /**
     * Explicit user-initiated Translate / AI Rewrite policy (v2.3.2):
     * - ALWAYS strictly hard-blocked inside password fields (no override possible).
     * - In incognito mode or 42+ sensitive/GFW isolated apps: DISABLED by default; ONLY permitted
     *   after the user explicitly reads the security warning and unlocks for the current single session.
     * - In everyday non-incognito apps: allowed on explicit user tap.
     */
    fun canUseExplicitAssistant(
        fieldPolicy: FieldPrivacyPolicy,
        unlockedOnceInSensitiveSession: Boolean = false,
    ): Boolean {
        if (fieldPolicy.isPasswordField) return false
        if (requiresSensitiveAssistantWarning(fieldPolicy)) {
            return unlockedOnceInSensitiveSession
        }
        return true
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
         * foreign social apps, password vaults, and network-privacy/VPN tools) stored strictly
         * as hashes for OPSEC neutrality.
         */
        val BUILTIN_ISOLATED_APP_HASHES: Set<String> = setOf(
            "c9d1614367038910661973fc6db7294545302ed0bf4bcdaeb83da98960cdece5",
            "7c1945567d38b3934a67aeb0c555d3854694911260366bbba847e7978c948aee",
            "c918420b09e24a162003b0dd12c8f2719ec992442ca3fef2d15c688f4b862e41",
            "2333db1339d033c007b97fbe058f841fa97708445c5c8e380683912e158c1ec1",
            "eaad76adb6ed116152ed1ddf048feabdfde1a66614c65aacf45ce4f59ce7b93a",
            "82b0a4e31030851dd88fba45715bbf558ba73e44140439c0f42113904806bdea",
            "e2e7f0db7f83fdf6e77307c76c52171d99ca13fd8078a04423f7197440310808",
            "41bade45ee0e408a123b83a8246094015e525184abab132f99ca30f03ccf27a3",
            "04a1f5ddc4e1c6d0f4b29c1a47e8f0dbf56d3303995bdce4d6e0311afeb4d001",
            "f66ef52c2021d03be5b10bf7d5adc692c67cf31f6b07be15d4e0fcde7f514d5f",
            "1b707952995acc2fa233c12791f7f15b9add64d7b787d89aa78aac435ba25f32",
            "8ceb6fa4b77ef06992bfa23433204e44802335132378b16c7416471b3eea879a",
            "f65b678b2fc7313e01b9a4d6ee52d821402941bb1f6f319c7870e65cdc09b2eb",
            "c703bbcc3a172934d6ed1d219b38d1a565abd2f949fe975435670fbfbb42f144",
            "547b361bd29ad91237a16977fb9df71d8a9bf9d88c4be9f5073d7f31f0a3bc31",
            "357a8900742acdcbda1a7a105e6399a7d4da49bc0c332b3f232939dca9771346",
            "81fba7a992ef53a6a9e3ba788f8f708c0ea0e782c3f3735850fe18fed108b672",
            "75a23f5c0b66f8293113284b88ba41a96e26c7d52f2f35030b6ccb0cdcf03d2c",
            "4c69b42d1a700493f932cee4aaa2e2b746e9dcf0df82be6c9aef5b5718fc29fa",
            "3f95008c15fbf9bf5b431691ad67faf9bc290d12cdcb130c193c3ce11882e5d0",
            "a8aaa1df655ccc302093911c71262b9402b9f71f3840e8db933cd46dd9f0940d",
            "357cdb2af895a840a62459e38211e7394c117465bb8591dc3a5db3da1da5bffb",
            "1802007be2bc63bdce8e8891aca0b57f65c201e802393f1f5d7d8d1f2efd6e70",
            "3966e13ad3d5eb0c6f6a9df6a4b052e3f4b53c3a2244081d7d8cb6e9b37ae15",
            "7d0c67a410c57b10071996771acd949876caa4dc1acd27f26dca96e026c753f6",
            "218302009174312fbd0f363c988ef9d4521d3a1b83b91d37bd184ea8235fb426",
            "985560b67ab78b17536af06e6335e55042afe97686e3516ffd912224840716e3",
            "703baa570d0525deddb87f532fdbacceae9261c8ecdb911fe3c8a7ecda168b71",
            "884c6000dd39c9f2bec0cfe9f32f1cc60c5aef855c4c5695221a78726f640341",
            "79d818be9e42a70a3a584dc190c12d71a3165f24db6178488d0659aaa558fb06",
            "9d790cd9087631e75fe7eba9f4a12a08358925e50128a5bd89a8aefe5ff68b03",
            "d27cdcb60604bc2b2a4bd886c5f4a84c8b141b120479257e8efd97b15dc513ab",
            "177b132a71b33fad9a7cb3854b3069b8a931fd7ef3f47792861ae888f5deb4a2",
            "1914ff4ca6000874afb9fa9ea5ada023fc846cf3494a5d557f6183eeb54c06f4",
            "ca5ed55213e1dcbbd3b66c8a7412513d3ec281d994fd20671da683d45484aa2d",
            "b96c4a449ccef58e158f33cdd632c516b207f9cdda868f8f1385721486965adb",
            "bbeebb4604d12cfa2d3cd3adb793a3895777fe48ad31e317c32f6812beefd57f",
            "272ca7fdceeba7451cd6009a39668b57f648c6218ad4c64543c09810b11e8b63",
            "29536d56a68675e046375c39c37818433635a9d3e08caf17916568189ca950ae",
            "bcb3e34512b94d2c91d1824b1db17b5ea37f38d2511413aa4f785c8802c77c41",
            "ad080686aa2afe646c158676108db03a26f1de6aca61aa923cb2dc9ed80c1b66",
            "8b84e98d69d71fa3c02733fff4c5d1e2226f51b878334849e61b18b753b208cc",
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

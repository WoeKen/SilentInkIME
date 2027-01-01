package io.silentink.ime.privacy

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PrivacyFenceTest {

    @Test
    fun cloudHardBlockedInIncognitoPasswordAndIsolatedApps() {
        val dailyCloudConfig = PrivacyConfig(
            incognitoMode = false,
            encryptedLearningEnabled = true,
            cloudCandidateEnabled = true,
            cloudProvider = CloudProvider.AUTO,
            perAppIsolationEnabled = true,
        )

        // Everyday app with normal text box -> allowed
        val everydayField = FieldPrivacyPolicy(packageName = "com.tencent.mm")
        assertTrue(dailyCloudConfig.canUseCloudCandidate(everydayField))

        // Global incognito ON -> HARD BLOCKED even in everyday app
        assertFalse(dailyCloudConfig.copy(incognitoMode = true).canUseCloudCandidate(everydayField))

        // Cloud toggle OFF or provider OFF -> HARD BLOCKED
        assertFalse(dailyCloudConfig.copy(cloudCandidateEnabled = false).canUseCloudCandidate(everydayField))
        assertFalse(dailyCloudConfig.copy(cloudProvider = CloudProvider.OFF).canUseCloudCandidate(everydayField))

        // Password / Email / Browser private -> HARD BLOCKED (normal Chrome Omnibox URI search allowed when non-incognito!)
        assertFalse(dailyCloudConfig.canUseCloudCandidate(everydayField.copy(isPasswordField = true)))
        assertFalse(dailyCloudConfig.canUseCloudCandidate(everydayField.copy(forceIncognito = true)))
        assertTrue(dailyCloudConfig.canUseCloudCandidate(everydayField.copy(isUriField = true)))
        assertFalse(dailyCloudConfig.canUseCloudCandidate(everydayField.copy(isUriField = true, forceIncognito = true)))
        assertFalse(dailyCloudConfig.canUseCloudCandidate(everydayField.copy(isEmailField = true)))
        assertFalse(dailyCloudConfig.canUseCloudCandidate(everydayField.copy(forceAscii = true)))

        // Built-in GFW-bypass / E2EE / foreign social / privacy browser / vault apps -> ALL isolated & HARD BLOCKED
        val sensitivePackages = listOf(
            "org.telegram.messenger",
            "org.thoughtcrime.securesms",
            "com.twitter.android",
            "com.discord",
            "com.github.metacubex.clash.meta",
            "com.follow.clash",
            "com.v2ray.ang",
            "org.torproject.torbrowser",
            "com.brave.browser",
            "com.x8bit.bitwarden",
            "ch.protonmail.android",
        )
        for (pkg in sensitivePackages) {
            assertTrue("Expected $pkg to be isolated via SHA-256 hash", dailyCloudConfig.isAppIsolated(pkg))
            val isolatedPolicy = FieldPrivacyPolicy(
                packageName = pkg,
                isHighSensitivityApp = dailyCloudConfig.isAppIsolated(pkg),
                forceIncognito = true,
            )
            assertFalse("Cloud MUST be blocked in $pkg", dailyCloudConfig.canUseCloudCandidate(isolatedPolicy))
            assertFalse("Learning write MUST be blocked in $pkg", dailyCloudConfig.canPersistLearning(isolatedPolicy))
            assertTrue("FLAG_SECURE MUST be active in $pkg", dailyCloudConfig.shouldApplyFlagSecure(isolatedPolicy))
        }

        // User-added custom isolated app -> HARD BLOCKED
        val customCfg = dailyCloudConfig.copy(customIsolatedApps = setOf("com.my.secret.notes"))
        assertTrue(customCfg.isAppIsolated("com.my.secret.notes"))
        val customPolicy = FieldPrivacyPolicy(
            packageName = "com.my.secret.notes",
            isHighSensitivityApp = true,
            forceIncognito = true,
        )
        assertFalse(customCfg.canUseCloudCandidate(customPolicy))
        assertFalse("Cloud voice MUST be blocked in custom isolated app", customCfg.canUseCloudVoice(customPolicy))

        // Cloud voice fence verification
        assertTrue("Cloud voice allowed in everyday non-incognito app", dailyCloudConfig.canUseCloudVoice(everydayField))
        assertFalse("Cloud voice blocked in incognito", dailyCloudConfig.copy(incognitoMode = true).canUseCloudVoice(everydayField))
        assertFalse(
            "Cloud voice blocked when OFFLINE_ONLY",
            dailyCloudConfig.copy(voiceConfig = CloudVoiceConfig(mode = VoiceMode.OFFLINE_ONLY)).canUseCloudVoice(everydayField),
        )
        assertFalse(
            "Cloud voice blocked in password field",
            dailyCloudConfig.canUseCloudVoice(everydayField.copy(isPasswordField = true)),
        )
        assertFalse(
            "Cloud voice blocked in Telegram",
            dailyCloudConfig.canUseCloudVoice(
                FieldPrivacyPolicy(packageName = "org.telegram.messenger", isHighSensitivityApp = true, forceIncognito = true),
            ),
        )

        // Cloud handwriting fence verification
        assertTrue("Cloud handwriting allowed in everyday non-incognito app", dailyCloudConfig.canUseCloudHandwriting(everydayField))
        assertFalse("Cloud handwriting blocked in incognito", dailyCloudConfig.copy(incognitoMode = true).canUseCloudHandwriting(everydayField))
        assertFalse("Cloud handwriting blocked when provider OFF", dailyCloudConfig.copy(cloudProvider = CloudProvider.OFF).canUseCloudHandwriting(everydayField))
        assertFalse(
            "Cloud handwriting blocked in password field",
            dailyCloudConfig.canUseCloudHandwriting(everydayField.copy(isPasswordField = true)),
        )
        assertFalse(
            "Cloud handwriting blocked in Telegram",
            dailyCloudConfig.canUseCloudHandwriting(
                FieldPrivacyPolicy(packageName = "org.telegram.messenger", isHighSensitivityApp = true, forceIncognito = true),
            ),
        )

        // Explicit user-tapped Translate / AI assistant fence verification (v2.3.2 per-session warning gate)
        assertTrue("Explicit assistant allowed in everyday app", dailyCloudConfig.canUseExplicitAssistant(everydayField))
        assertFalse("Everyday non-incognito needs no sensitive unlock gate", dailyCloudConfig.requiresSensitiveAssistantWarning(everydayField))

        val telegramPolicy = FieldPrivacyPolicy(
            packageName = "org.telegram.messenger",
            isHighSensitivityApp = true,
            forceIncognito = true,
        )
        assertTrue("Telegram MUST trigger sensitive warning gate", dailyCloudConfig.requiresSensitiveAssistantWarning(telegramPolicy))
        assertFalse("Explicit assistant MUST be disabled by default in Telegram", dailyCloudConfig.canUseExplicitAssistant(telegramPolicy))
        assertTrue(
            "Explicit assistant allowed ONLY after per-session temporary unlock in Telegram",
            dailyCloudConfig.canUseExplicitAssistant(telegramPolicy, unlockedOnceInSensitiveSession = true),
        )
        assertTrue(
            "Global incognito MUST trigger sensitive warning gate",
            dailyCloudConfig.copy(incognitoMode = true).requiresSensitiveAssistantWarning(everydayField),
        )
        assertFalse(
            "Explicit assistant disabled by default in incognito",
            dailyCloudConfig.copy(incognitoMode = true).canUseExplicitAssistant(everydayField),
        )
        assertFalse(
            "Explicit assistant MUST remain hard-blocked in password field even with unlock flag",
            dailyCloudConfig.canUseExplicitAssistant(everydayField.copy(isPasswordField = true), unlockedOnceInSensitiveSession = true),
        )
    }
}

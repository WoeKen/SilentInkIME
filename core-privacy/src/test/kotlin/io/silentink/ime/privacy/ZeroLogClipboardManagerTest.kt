package io.silentink.ime.privacy

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ZeroLogClipboardManagerTest {

    @Test
    fun filtersSensitiveOtpKeysAndProxyLinks() {
        assertEquals(SensitiveReason.OTP_CODE, ZeroLogClipboardManager.detectSensitiveContent("482910"))
        assertEquals(
            SensitiveReason.PROXY_OR_VPN_LINK,
            ZeroLogClipboardManager.detectSensitiveContent("vless://uuid@example.com:443?security=reality#node"),
        )
        assertEquals(
            SensitiveReason.PRIVATE_KEY_OR_CERT,
            ZeroLogClipboardManager.detectSensitiveContent("-----BEGIN OPENSSH PRIVATE KEY-----\nabc"),
        )
        assertEquals(
            SensitiveReason.NONE,
            ZeroLogClipboardManager.detectSensitiveContent("今天天气真不错"),
        )
    }

    @Test
    fun expiresUnpinnedEntriesAndShredsAll() {
        var now = 1_000L
        val mgr = ZeroLogClipboardManager(clockMs = { now })
        val cfg = PrivacyConfig(clipboardAutoExpireSeconds = 60, clipboardFilterSensitive = true)
        val normalField = FieldPrivacyPolicy()

        mgr.onSystemClipboardText("hello world", cfg, normalField)
        mgr.onSystemClipboardText("vless://secret@host:443", cfg, normalField)
        assertEquals(1, mgr.entries.value.size)

        now += 61_000L
        mgr.purgeExpired()
        assertTrue(mgr.entries.value.isEmpty())

        mgr.onSystemClipboardText("keep me", cfg, normalField)
        mgr.togglePin(mgr.entries.value.first().id)
        mgr.onScreenOff(cfg)
        assertEquals(1, mgr.entries.value.size)

        mgr.shredAll()
        assertFalse(mgr.entries.value.isNotEmpty())
    }
}

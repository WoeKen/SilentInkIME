package io.silentink.ime.updater

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReleaseUpdaterTest {

    @Test
    fun `semantic version comparison detects newer versions accurately`() {
        assertTrue(ReleaseUpdater.isRemoteVersionNewer("1.4.2-all-in-one", "v1.4.3"))
        assertTrue(ReleaseUpdater.isRemoteVersionNewer("1.4.3-all-in-one", "v1.10.0"))
        assertTrue(ReleaseUpdater.isRemoteVersionNewer("1.4.3", "v2.0.0"))

        assertFalse(ReleaseUpdater.isRemoteVersionNewer("1.4.3-all-in-one", "v1.4.3"))
        assertFalse(ReleaseUpdater.isRemoteVersionNewer("1.4.3-all-in-one", "v1.4.2"))
        assertFalse(ReleaseUpdater.isRemoteVersionNewer("1.4.3", "nightly"))
    }

    @Test
    fun `nightly timestamp comparison triggers update on newer build`() {
        assertTrue(ReleaseUpdater.isNightlyNewer("", "2026-12-31T10:15:00Z"))
        assertTrue(ReleaseUpdater.isNightlyNewer("2026-12-31T10:00:00Z", "2026-12-31T10:15:00Z"))
        assertFalse(ReleaseUpdater.isNightlyNewer("2026-12-31T10:15:00Z", "2026-12-31T10:15:00Z"))
        assertFalse(ReleaseUpdater.isNightlyNewer("2026-12-31T10:15:00Z", "2026-12-31T09:00:00Z"))
    }

    @Test
    fun `mirror prefix builder preserves direct https and rejects cleartext http`() {
        val target = "https://github.com/WoeKen/SilentInkIME/releases/download/v1.4.3/SilentInk-IME-v1.4.3-arm64-all-in-one.apk"
        assertEquals(target, ReleaseUpdater.applyMirrorPrefix(target, ""))
        assertEquals(
            "https://gh-proxy.com/$target",
            ReleaseUpdater.applyMirrorPrefix(target, "https://gh-proxy.com"),
        )
        assertEquals(
            "https://gh-proxy.com/$target",
            ReleaseUpdater.applyMirrorPrefix(target, "https://gh-proxy.com/"),
        )

        var threw = false
        try {
            ReleaseUpdater.applyMirrorPrefix(target, "http://insecure.example.com/")
        } catch (_: IllegalArgumentException) {
            threw = true
        }
        assertTrue("Cleartext http:// mirror must be rejected", threw)
    }

    @Test
    fun `sha256 parser extracts exact matching file hash`() {
        val sample = """
            810389f9fc17a297c4d4e63771f60eb882346eeca683c963f2602dd751838b51  SilentInk-IME-v1.4.3-arm64-all-in-one.apk
            aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa *other.apk
        """.trimIndent()
        assertEquals(
            "810389f9fc17a297c4d4e63771f60eb882346eeca683c963f2602dd751838b51",
            ReleaseUpdater.parseSha256ForFile(sample, "SilentInk-IME-v1.4.3-arm64-all-in-one.apk"),
        )
        assertNull(ReleaseUpdater.parseSha256ForFile(sample, "missing.apk"))
    }

    @Test
    fun `resumable download helpers sanitize tags and parse Content-Range`() {
        assertEquals("v1.5.2", ReleaseUpdater.sanitizeTagForFileName("v1.5.2"))
        assertEquals("v1.5.2_rc_1", ReleaseUpdater.sanitizeTagForFileName("v1.5.2/rc:1"))
        assertEquals(288571036L, ReleaseUpdater.parseContentRangeTotal("bytes 104857600-288571035/288571036"))
        assertNull(ReleaseUpdater.parseContentRangeTotal("bytes 0-100/*"))
        assertNull(ReleaseUpdater.parseContentRangeTotal(null))
    }
}

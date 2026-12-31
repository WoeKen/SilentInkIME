package io.silentink.ime.privacy

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BackupCryptoTest {

    @Test
    fun encryptsAndDecryptsSibakArchiveWithPassphrase() {
        val payload = "{\"incognito\":true,\"phrases\":{\"dz\":[\"离线测试\"]}}".encodeToByteArray()
        val pass = "SilentInk2026!".toCharArray()

        val encrypted = BackupCrypto.encryptBackup(payload, pass)
        assertEquals('S'.code.toByte(), encrypted[0])
        assertEquals('I'.code.toByte(), encrypted[1])
        assertEquals('B'.code.toByte(), encrypted[2])
        assertEquals('K'.code.toByte(), encrypted[3])

        val decrypted = BackupCrypto.decryptBackup(encrypted, pass)
        assertArrayEquals(payload, decrypted)

        val wrongPassFailed = runCatching {
            BackupCrypto.decryptBackup(encrypted, "WrongPass123".toCharArray())
        }.isFailure
        assertTrue(wrongPassFailed)
    }
}

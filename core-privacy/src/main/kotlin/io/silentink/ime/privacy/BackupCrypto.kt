package io.silentink.ime.privacy

import java.nio.ByteBuffer
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * Password-protected offline encrypted backup (.sibak) format for zero-cloud device migration.
 * Wire format:
 *   [4B Magic "SIBK"] [1B Version=1] [16B Salt] [12B GCM IV] [Ciphertext + 16B GCM Auth Tag]
 * KDF: PBKDF2WithHmacSHA256 (120,000 iterations, 256-bit AES key).
 */
object BackupCrypto {
    private val MAGIC = byteArrayOf('S'.code.toByte(), 'I'.code.toByte(), 'B'.code.toByte(), 'K'.code.toByte())
    private const val VERSION: Byte = 1
    private const val SALT_BYTES = 16
    private const val IV_BYTES = 12
    private const val GCM_TAG_BITS = 128
    private const val PBKDF2_ITERATIONS = 120_000
    private val secureRandom = SecureRandom()

    fun encryptBackup(plaintext: ByteArray, passphrase: CharArray): ByteArray {
        require(passphrase.size >= 6) { "加密口令至少需要 6 位字符" }
        val salt = ByteArray(SALT_BYTES).also { secureRandom.nextBytes(it) }
        val iv = ByteArray(IV_BYTES).also { secureRandom.nextBytes(it) }
        val keyBytes = deriveKey(passphrase, salt)
        try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(keyBytes, "AES"), GCMParameterSpec(GCM_TAG_BITS, iv))
            val ciphertext = cipher.doFinal(plaintext)
            return ByteBuffer.allocate(MAGIC.size + 1 + SALT_BYTES + IV_BYTES + ciphertext.size)
                .put(MAGIC)
                .put(VERSION)
                .put(salt)
                .put(iv)
                .put(ciphertext)
                .array()
        } finally {
            DataShredder.wipeBytes(keyBytes)
        }
    }

    fun decryptBackup(packet: ByteArray, passphrase: CharArray): ByteArray {
        val minSize = MAGIC.size + 1 + SALT_BYTES + IV_BYTES + 16
        require(packet.size >= minSize) { "无效的 .sibak 备份文件" }
        val buf = ByteBuffer.wrap(packet)
        val magic = ByteArray(4).also { buf.get(it) }
        require(magic.contentEquals(MAGIC)) { "文件头不匹配，不是静墨加密备份" }
        val version = buf.get()
        require(version == VERSION) { "不支持的备份版本：$version" }

        val salt = ByteArray(SALT_BYTES).also { buf.get(it) }
        val iv = ByteArray(IV_BYTES).also { buf.get(it) }
        val ciphertext = ByteArray(buf.remaining()).also { buf.get(it) }

        val keyBytes = deriveKey(passphrase, salt)
        return try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(keyBytes, "AES"), GCMParameterSpec(GCM_TAG_BITS, iv))
            cipher.doFinal(ciphertext)
        } finally {
            DataShredder.wipeBytes(keyBytes)
            DataShredder.wipeBytes(ciphertext)
        }
    }

    private fun deriveKey(passphrase: CharArray, salt: ByteArray): ByteArray {
        val spec = PBEKeySpec(passphrase, salt, PBKDF2_ITERATIONS, 256)
        return try {
            SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
        } finally {
            spec.clearPassword()
        }
    }
}

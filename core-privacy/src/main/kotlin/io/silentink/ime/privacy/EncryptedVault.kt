package io.silentink.ime.privacy

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.io.File
import java.nio.ByteBuffer
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Hardware-backed Android Keystore (AES-256-GCM) vault for opt-in local encrypted storage.
 * Never touches cloud backup directories (stores exclusively inside noBackupFilesDir).
 */
class EncryptedVault(
    context: Context,
    private val keyAlias: String = DEFAULT_KEY_ALIAS,
) {
    private val vaultDir: File = File(context.noBackupFilesDir, "silentink_vault").apply {
        if (!exists()) mkdirs()
    }

    private fun getOrCreateKey(): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        val existing = keyStore.getKey(keyAlias, null) as? SecretKey
        if (existing != null) return existing

        val keyGen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        val spec = KeyGenParameterSpec.Builder(
            keyAlias,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .setRandomizedEncryptionRequired(true)
            .build()
        keyGen.init(spec)
        return keyGen.generateKey()
    }

    fun writeEncrypted(name: String, plaintext: ByteArray) {
        val target = resolveSafeFile(name)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        val iv = cipher.iv
        val ciphertext = cipher.doFinal(plaintext)

        val packet = ByteBuffer.allocate(4 + iv.size + ciphertext.size)
            .putInt(iv.size)
            .put(iv)
            .put(ciphertext)
            .array()

        val tempFile = File(vaultDir, "${target.name}.tmp")
        tempFile.writeBytes(packet)
        if (!tempFile.renameTo(target)) {
            target.writeBytes(packet)
            DataShredder.shredFile(tempFile)
        }
        DataShredder.wipeBytes(packet)
        DataShredder.wipeBytes(ciphertext)
    }

    fun readEncrypted(name: String): ByteArray? {
        val target = resolveSafeFile(name)
        if (!target.exists()) return null
        val packet = target.readBytes()
        if (packet.size < 16) {
            DataShredder.wipeBytes(packet)
            return null
        }
        return try {
            val buffer = ByteBuffer.wrap(packet)
            val ivSize = buffer.int
            if (ivSize <= 0 || ivSize > 32 || buffer.remaining() <= ivSize) return null
            val iv = ByteArray(ivSize)
            buffer.get(iv)
            val ciphertext = ByteArray(buffer.remaining())
            buffer.get(ciphertext)

            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(GCM_TAG_BITS, iv))
            val plaintext = cipher.doFinal(ciphertext)
            DataShredder.wipeBytes(ciphertext)
            plaintext
        } catch (_: Throwable) {
            null
        } finally {
            DataShredder.wipeBytes(packet)
        }
    }

    fun deleteEntry(name: String): Boolean = DataShredder.shredFile(resolveSafeFile(name))

    fun totalBytesUsed(): Long {
        if (!vaultDir.exists()) return 0L
        return vaultDir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
    }

    /**
     * Panic shred: securely overwrites all encrypted files AND deletes the Keystore key.
     */
    fun shredAll(destroyKey: Boolean = false) {
        DataShredder.shredDirectory(vaultDir)
        vaultDir.mkdirs()
        if (destroyKey) {
            runCatching {
                val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
                if (keyStore.containsAlias(keyAlias)) {
                    keyStore.deleteEntry(keyAlias)
                }
            }
        }
    }

    private fun resolveSafeFile(name: String): File {
        val sanitized = name.replace(Regex("[^a-zA-Z0-9._-]"), "_")
        if (!vaultDir.exists()) vaultDir.mkdirs()
        return File(vaultDir, sanitized)
    }

    companion object {
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val DEFAULT_KEY_ALIAS = "silentink_local_vault_aes256"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val GCM_TAG_BITS = 128
    }
}

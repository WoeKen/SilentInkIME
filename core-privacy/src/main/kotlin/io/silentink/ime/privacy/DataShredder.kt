package io.silentink.ime.privacy

import java.io.File
import java.io.RandomAccessFile
import java.security.SecureRandom
import java.util.Arrays

/**
 * Cryptographic memory and file shredder.
 * Overwrites file sectors with random bytes and zeroes before unlinking,
 * and zeroes in-memory buffers immediately after use.
 */
object DataShredder {
    private val secureRandom = SecureRandom()

    fun wipeBytes(buffer: ByteArray?) {
        if (buffer != null) {
            Arrays.fill(buffer, 0.toByte())
        }
    }

    fun wipeChars(buffer: CharArray?) {
        if (buffer != null) {
            Arrays.fill(buffer, '\u0000')
        }
    }

    fun wipeShorts(buffer: ShortArray?) {
        if (buffer != null) {
            Arrays.fill(buffer, 0.toShort())
        }
    }

    fun wipeFloats(buffer: FloatArray?) {
        if (buffer != null) {
            Arrays.fill(buffer, 0f)
        }
    }

    /**
     * Overwrites a file with random bytes, then zeroes, flushes to storage, and deletes it.
     */
    fun shredFile(file: File): Boolean {
        if (!file.exists()) return true
        if (file.isDirectory) return shredDirectory(file)

        val length = file.length()
        if (length > 0L) {
            runCatching {
                RandomAccessFile(file, "rws").use { raf ->
                    val chunk = ByteArray(8192)
                    // Pass 1: random noise
                    var remaining = length
                    raf.seek(0L)
                    while (remaining > 0L) {
                        val toWrite = minOf(chunk.size.toLong(), remaining).toInt()
                        secureRandom.nextBytes(chunk)
                        raf.write(chunk, 0, toWrite)
                        remaining -= toWrite
                    }
                    // Pass 2: zero fill
                    Arrays.fill(chunk, 0.toByte())
                    remaining = length
                    raf.seek(0L)
                    while (remaining > 0L) {
                        val toWrite = minOf(chunk.size.toLong(), remaining).toInt()
                        raf.write(chunk, 0, toWrite)
                        remaining -= toWrite
                    }
                    raf.fd.sync()
                }
            }
        }
        return file.delete()
    }

    fun shredDirectory(dir: File): Boolean {
        if (!dir.exists()) return true
        var allDeleted = true
        dir.listFiles()?.forEach { child ->
            val ok = if (child.isDirectory) shredDirectory(child) else shredFile(child)
            if (!ok) allDeleted = false
        }
        return dir.delete() && allDeleted
    }
}

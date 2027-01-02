package io.silentink.ime.voice

import io.silentink.ime.privacy.CloudVoiceConfig
import io.silentink.ime.privacy.DataShredder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedOutputStream
import java.io.BufferedReader
import java.io.ByteArrayOutputStream
import java.io.InputStreamReader
import java.net.URL
import java.util.UUID
import javax.net.ssl.HttpsURLConnection

/**
 * Zero-disk, HTTPS-only OpenAI-compatible Cloud ASR client (v2.1.2).
 * Supports SiliconFlow (free mainland China FunAudioLLM/SenseVoiceSmall), Groq (whisper-large-v3-turbo),
 * OpenAI Whisper, or any user-configured HTTPS /audio/transcriptions relay.
 *
 * Security & Privacy Contract:
 * 1. ONLY invoked when PrivacyConfig.canUseCloudVoice(fieldPolicy) is strictly TRUE
 *    (hard-blocked in incognito mode, password fields, and all 42+ isolated GFW/E2EE/vault apps).
 * 2. Encodes PCM to an ephemeral RAM-only WAV buffer (zero flash writes) and zero-wipes it immediately after upload.
 * 3. Strictly enforces HttpsURLConnection (rejects plaintext HTTP); zero cookies, zero logs.
 */
object CloudVoiceClient {

    private const val CONNECT_TIMEOUT_MS = 3_500
    private const val READ_TIMEOUT_MS = 8_000
    private const val MAX_RESPONSE_CHARS = 16_384

    suspend fun transcribe(
        pcm16: ShortArray,
        sampleRate: Int,
        config: CloudVoiceConfig,
    ): Result<String> = withContext(Dispatchers.IO) {
        val endpoint = config.apiEndpoint.trim()
        val apiKey = config.apiKey.trim()
        val model = config.modelName.trim().ifEmpty { "FunAudioLLM/SenseVoiceSmall" }

        if (!endpoint.startsWith("https://")) {
            return@withContext Result.failure(IllegalArgumentException("云端语音接口必须使用 https:// 加密地址"))
        }
        if (apiKey.isEmpty()) {
            return@withContext Result.failure(IllegalArgumentException("未配置云端语音 API Key"))
        }

        val wavBytes = encodePcm16ToWav(pcm16, sampleRate)
        var conn: HttpsURLConnection? = null
        try {
            val boundary = "----SilentInkBoundary${UUID.randomUUID().toString().replace("-", "")}"
            conn = (URL(endpoint).openConnection() as? HttpsURLConnection)
                ?: return@withContext Result.failure(IllegalStateException("无法建立 HTTPS 连接"))
            conn.requestMethod = "POST"
            conn.connectTimeout = CONNECT_TIMEOUT_MS
            conn.readTimeout = READ_TIMEOUT_MS
            conn.useCaches = false
            conn.doOutput = true
            conn.instanceFollowRedirects = false
            conn.setRequestProperty("Authorization", "Bearer $apiKey")
            conn.setRequestProperty("Content-Type", "multipart/form-data; boundary=$boundary")
            conn.setRequestProperty("Accept", "application/json")
            conn.setRequestProperty("Connection", "keep-alive")
            conn.setRequestProperty("User-Agent", "SilentInk-IME/2.4")

            BufferedOutputStream(conn.outputStream, 32_768).use { out ->
                fun writeField(name: String, value: String) {
                    out.write("--$boundary\r\n".toByteArray(Charsets.UTF_8))
                    out.write("Content-Disposition: form-data; name=\"$name\"\r\n\r\n".toByteArray(Charsets.UTF_8))
                    out.write("$value\r\n".toByteArray(Charsets.UTF_8))
                }

                writeField("model", model)
                writeField("language", "zh")
                writeField("response_format", "json")

                out.write("--$boundary\r\n".toByteArray(Charsets.UTF_8))
                out.write(
                    "Content-Disposition: form-data; name=\"file\"; filename=\"speech.wav\"\r\n"
                        .toByteArray(Charsets.UTF_8),
                )
                out.write("Content-Type: audio/wav\r\n\r\n".toByteArray(Charsets.UTF_8))
                out.write(wavBytes)
                out.write("\r\n--$boundary--\r\n".toByteArray(Charsets.UTF_8))
                out.flush()
            }

            val status = conn.responseCode
            val stream = if (status in 200..299) conn.inputStream else conn.errorStream
            val body = if (stream != null) {
                BufferedReader(InputStreamReader(stream, Charsets.UTF_8)).use { reader ->
                    val sb = StringBuilder(256)
                    var line = reader.readLine()
                    while (line != null && sb.length < MAX_RESPONSE_CHARS) {
                        sb.append(line)
                        line = reader.readLine()
                    }
                    sb.toString()
                }
            } else {
                ""
            }

            if (status !in 200..299) {
                return@withContext Result.failure(IllegalStateException("云端语音 HTTP $status"))
            }
            val parsed = parseTranscriptionJson(body)
            if (parsed.isBlank()) {
                Result.failure(IllegalStateException("云端语音未返回有效文本"))
            } else {
                Result.success(parsed)
            }
        } catch (t: Throwable) {
            runCatching { conn?.disconnect() }
            Result.failure(t)
        } finally {
            // Keep clean HTTPS sockets pooled for Keep-Alive reuse (saves ~300-500ms TLS handshake on next utterance!)
            DataShredder.wipeBytes(wavBytes)
        }
    }

    /** Encodes mono 16-bit PCM directly into an in-memory standard RIFF WAV container. */
    internal fun encodePcm16ToWav(pcm16: ShortArray, sampleRate: Int): ByteArray {
        val dataSize = pcm16.size * 2
        val totalChunkSize = 36 + dataSize
        val byteRate = sampleRate * 2 // mono 16-bit = 2 bytes/sample
        val out = ByteArrayOutputStream(44 + dataSize)

        fun writeAscii(s: String) = out.write(s.toByteArray(Charsets.US_ASCII))
        fun writeIntLE(v: Int) {
            out.write(v and 0xFF)
            out.write((v ushr 8) and 0xFF)
            out.write((v ushr 16) and 0xFF)
            out.write((v ushr 24) and 0xFF)
        }
        fun writeShortLE(v: Int) {
            out.write(v and 0xFF)
            out.write((v ushr 8) and 0xFF)
        }

        writeAscii("RIFF")
        writeIntLE(totalChunkSize)
        writeAscii("WAVE")
        writeAscii("fmt ")
        writeIntLE(16) // PCM fmt chunk size
        writeShortLE(1) // PCM format
        writeShortLE(1) // Mono
        writeIntLE(sampleRate)
        writeIntLE(byteRate)
        writeShortLE(2) // Block align
        writeShortLE(16) // Bits per sample
        writeAscii("data")
        writeIntLE(dataSize)

        for (sample in pcm16) {
            val s = sample.toInt()
            out.write(s and 0xFF)
            out.write((s ushr 8) and 0xFF)
        }
        return out.toByteArray()
    }

    /** Pure-Kotlin JSON "text" field parser (works both on Android and JVM unit tests). */
    internal fun parseTranscriptionJson(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return ""
        if (!trimmed.startsWith("{")) return trimmed
        val keyIdx = trimmed.indexOf("\"text\"")
        if (keyIdx < 0) return ""
        val colonIdx = trimmed.indexOf(':', keyIdx + 6)
        if (colonIdx < 0) return ""
        val startQuote = trimmed.indexOf('"', colonIdx + 1)
        if (startQuote < 0) return ""

        val sb = StringBuilder()
        var i = startQuote + 1
        while (i < trimmed.length) {
            val c = trimmed[i]
            if (c == '\\' && i + 1 < trimmed.length) {
                val next = trimmed[i + 1]
                when (next) {
                    '"' -> { sb.append('"'); i += 2 }
                    '\\' -> { sb.append('\\'); i += 2 }
                    '/' -> { sb.append('/'); i += 2 }
                    'n' -> { sb.append(' '); i += 2 }
                    'r' -> { i += 2 }
                    't' -> { sb.append(' '); i += 2 }
                    'u' -> {
                        if (i + 5 < trimmed.length) {
                            val hex = trimmed.substring(i + 2, i + 6).toIntOrNull(16)
                            if (hex != null) sb.append(hex.toChar())
                            i += 6
                        } else {
                            i += 2
                        }
                    }
                    else -> { sb.append(next); i += 2 }
                }
            } else if (c == '"') {
                break
            } else {
                sb.append(c)
                i++
            }
        }
        return sb.toString().trim()
    }
}

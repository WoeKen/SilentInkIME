package io.silentink.ime.assistant

import io.silentink.ime.privacy.CloudAiConfig
import io.silentink.ime.ui.AssistantTask
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.URL
import java.net.URLEncoder
import javax.net.ssl.HttpsURLConnection

data class AssistantResult(
    val output: String,
    val engineLabel: String,
)

/**
 * Explicit user-initiated Translate & BYOK AI Rewrite client (v2.3.0).
 *
 * Security & Privacy Contract:
 * 1. NEVER invoked passively during typing — ONLY when the user explicitly opens the Translate/AI
 *    panel and taps an action button.
 * 2. ALWAYS strictly hard-blocked inside password fields (PrivacyConfig.canUseExplicitAssistant).
 * 3. Strictly HTTPS-only (HttpsURLConnection, zero cleartext, zero redirects, zero cookies, zero logs).
 * 4. Zero-config EN<->ZH translation uses smart dual-node failover:
 *    - translate.googleapis.com (fast ~200ms on proxy/VPN)
 *    - api.mymemory.translated.net (direct from mainland China without VPN, zero API key)
 * 5. Optional BYOK AI Polish/Concise/Formal uses the user's own OpenAI-compatible HTTPS API key
 *    (SiliconFlow free Qwen2.5-7B-Instruct, DeepSeek, OpenAI, etc.) stored AES-256 encrypted locally.
 */
class CloudAssistantClient {

    private val json = Json { ignoreUnknownKeys = true }

    @Volatile
    private var preferDirectMyMemory: Boolean = false

    suspend fun execute(
        task: AssistantTask,
        rawText: String,
        aiConfig: CloudAiConfig,
    ): Result<AssistantResult> {
        val text = rawText.trim().take(MAX_INPUT_CHARS)
        if (text.isEmpty()) {
            return Result.failure(IllegalArgumentException("输入框暂无可处理文字，请先输入或选中内容"))
        }

        return withContext(Dispatchers.IO) {
            when (task) {
                AssistantTask.ZH_TO_EN -> translateZeroConfig(text, sourceLang = "zh-CN", targetLang = "en", aiConfig = aiConfig)
                AssistantTask.EN_TO_ZH -> translateZeroConfig(text, sourceLang = "en", targetLang = "zh-CN", aiConfig = aiConfig)
                AssistantTask.AI_POLISH -> callByokAi(
                    text = text,
                    systemPrompt = "你是一个文字润色助手。请保持原意和语言种类不变，使表达更自然流畅、清晰得体。只输出润色后的最终文本，不要任何解释、引号或前缀。",
                    aiConfig = aiConfig,
                    tag = "AI 润色",
                )
                AssistantTask.AI_CONCISE -> callByokAi(
                    text = text,
                    systemPrompt = "你是一个精简改写助手。请保留核心信息与原语言，将句子改写得更简短干练。只输出改写后的最终文本，不要任何解释或前缀。",
                    aiConfig = aiConfig,
                    tag = "AI 精简",
                )
                AssistantTask.AI_FORMAL -> callByokAi(
                    text = text,
                    systemPrompt = "你是一个商务书面改写助手。请保持原意与原语言，将其改写为礼貌、专业、正式的书面表达。只输出最终文本，不要任何解释或前缀。",
                    aiConfig = aiConfig,
                    tag = "正式书面",
                )
            }
        }
    }

    private fun translateZeroConfig(
        text: String,
        sourceLang: String,
        targetLang: String,
        aiConfig: CloudAiConfig,
    ): Result<AssistantResult> {
        val order = if (preferDirectMyMemory) listOf("mymemory", "google") else listOf("google", "mymemory")
        for (provider in order) {
            val out = if (provider == "google") {
                translateViaGoogleGtx(text, targetLang)
            } else {
                translateViaMyMemory(text, sourceLang, targetLang)
            }
            if (!out.isNullOrBlank()) {
                preferDirectMyMemory = (provider == "mymemory")
                val label = if (provider == "google") "Google 翻译" else "直连翻译"
                return Result.success(AssistantResult(output = out.trim(), engineLabel = label))
            }
        }

        // Optional fallback to user's own BYOK AI key if configured
        if (aiConfig.apiKey.isNotBlank()) {
            val targetName = if (targetLang == "en") "地道自然的英文" else "地道自然的简体中文"
            return callByokAi(
                text = text,
                systemPrompt = "将用户输入准确翻译为$targetName。只输出译文，不要任何解释。",
                aiConfig = aiConfig,
                tag = "AI 翻译",
            )
        }

        return Result.failure(IllegalStateException("翻译请求超时，请检查网络后重试"))
    }

    private fun translateViaGoogleGtx(text: String, targetLang: String): String? {
        val encoded = URLEncoder.encode(text, "UTF-8")
        val endpoint = "https://$HOST_GOOGLE_TRANSLATE/translate_a/single?client=gtx&sl=auto&tl=$targetLang&dt=t&q=$encoded"
        val raw = httpGetHttps(endpoint, connectMs = 1_400, readMs = 2_400) ?: return null
        return parseGoogleTranslateJson(raw)
    }

    private fun translateViaMyMemory(text: String, sourceLang: String, targetLang: String): String? {
        val encoded = URLEncoder.encode(text, "UTF-8")
        val pair = URLEncoder.encode("$sourceLang|$targetLang", "UTF-8")
        val endpoint = "https://$HOST_MYMEMORY/get?q=$encoded&langpair=$pair"
        val raw = httpGetHttps(endpoint, connectMs = 2_200, readMs = 3_500) ?: return null
        return parseMyMemoryJson(raw)
    }

    private fun callByokAi(
        text: String,
        systemPrompt: String,
        aiConfig: CloudAiConfig,
        tag: String,
    ): Result<AssistantResult> {
        val apiKey = aiConfig.apiKey.trim()
        val endpoint = aiConfig.apiEndpoint.trim()
        val model = aiConfig.modelName.trim().ifEmpty { "Qwen/Qwen2.5-7B-Instruct" }
        if (apiKey.isEmpty()) {
            return Result.failure(
                IllegalStateException("请先在「App 设置 → 智能引擎与语音 → AI 润色配置」填入免费硅基流动 / OpenAI 密钥"),
            )
        }
        if (!endpoint.startsWith("https://")) {
            return Result.failure(IllegalArgumentException("AI 接口必须使用 HTTPS 加密地址"))
        }

        val bodyJson = buildJsonObject {
            put("model", model)
            put("temperature", 0.3)
            put("max_tokens", 512)
            put(
                "messages",
                buildJsonArray {
                    add(
                        buildJsonObject {
                            put("role", "system")
                            put("content", systemPrompt)
                        },
                    )
                    add(
                        buildJsonObject {
                            put("role", "user")
                            put("content", text)
                        },
                    )
                },
            )
        }.toString()

        var conn: HttpsURLConnection? = null
        return try {
            conn = (URL(endpoint).openConnection() as? HttpsURLConnection)
                ?: return Result.failure(IllegalStateException("无法建立 HTTPS 连接"))
            conn.requestMethod = "POST"
            conn.doOutput = true
            conn.connectTimeout = 4_000
            conn.readTimeout = 12_000
            conn.useCaches = false
            conn.instanceFollowRedirects = false
            conn.setRequestProperty("Authorization", "Bearer $apiKey")
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            conn.setRequestProperty("Accept", "application/json")
            conn.setRequestProperty("Connection", "close")

            val bytes = bodyJson.toByteArray(Charsets.UTF_8)
            conn.setFixedLengthStreamingMode(bytes.size)
            conn.outputStream.use { os ->
                os.write(bytes)
                os.flush()
            }

            val code = conn.responseCode
            if (code !in 200..299) {
                return Result.failure(IllegalStateException("AI 接口返回 HTTP $code，请检查密钥或模型名"))
            }
            val raw = readBoundedStream(conn)
            val content = parseOpenAiChatResponse(raw)
                ?: return Result.failure(IllegalStateException("AI 返回为空，请重试"))
            Result.success(AssistantResult(output = content.trim(), engineLabel = tag))
        } catch (t: Throwable) {
            Result.failure(IllegalStateException("AI 请求失败：${t.message ?: "网络异常"}"))
        } finally {
            runCatching { conn?.disconnect() }
        }
    }

    private fun httpGetHttps(endpoint: String, connectMs: Int, readMs: Int): String? {
        if (!endpoint.startsWith("https://")) return null
        var conn: HttpsURLConnection? = null
        return try {
            conn = (URL(endpoint).openConnection() as? HttpsURLConnection) ?: return null
            conn.requestMethod = "GET"
            conn.connectTimeout = connectMs
            conn.readTimeout = readMs
            conn.useCaches = false
            conn.instanceFollowRedirects = false
            conn.setRequestProperty("User-Agent", "Mozilla/5.0")
            conn.setRequestProperty("Accept", "application/json")
            conn.setRequestProperty("Connection", "close")
            if (conn.responseCode != 200) return null
            readBoundedStream(conn)
        } catch (_: Throwable) {
            null
        } finally {
            runCatching { conn?.disconnect() }
        }
    }

    private fun readBoundedStream(conn: HttpsURLConnection): String {
        return BufferedReader(InputStreamReader(conn.inputStream, Charsets.UTF_8)).use { reader ->
            val sb = StringBuilder(512)
            var line = reader.readLine()
            while (line != null && sb.length < MAX_RESPONSE_CHARS) {
                sb.append(line)
                line = reader.readLine()
            }
            sb.toString()
        }
    }

    internal fun parseGoogleTranslateJson(raw: String): String? {
        if (raw.isBlank()) return null
        return runCatching {
            val root = json.parseToJsonElement(raw).jsonArray
            val segments = root.firstOrNull()?.jsonArray ?: return null
            val sb = StringBuilder()
            for (seg in segments) {
                val piece = seg.jsonArray.firstOrNull()?.let { it as? JsonPrimitive }?.content ?: continue
                sb.append(piece)
            }
            sb.toString().trim().takeIf { it.isNotEmpty() }
        }.getOrNull()
    }

    internal fun parseMyMemoryJson(raw: String): String? {
        if (raw.isBlank()) return null
        return runCatching {
            val root = json.parseToJsonElement(raw).jsonObject
            val data = root["responseData"]?.jsonObject ?: return null
            val translated = data["translatedText"]?.jsonPrimitive?.content?.trim() ?: return null
            if (translated.isEmpty() || translated.startsWith("MYMEMORY WARNING", ignoreCase = true)) {
                null
            } else {
                translated
            }
        }.getOrNull()
    }

    internal fun parseOpenAiChatResponse(raw: String): String? {
        if (raw.isBlank()) return null
        return runCatching {
            val root = json.parseToJsonElement(raw).jsonObject
            val choices = root["choices"]?.jsonArray ?: return null
            val msg = choices.firstOrNull()?.jsonObject?.get("message")?.jsonObject ?: return null
            msg["content"]?.jsonPrimitive?.content?.trim()?.takeIf { it.isNotEmpty() }
        }.getOrNull()
    }

    companion object {
        private const val HOST_GOOGLE_TRANSLATE = "translate.googleapis.com"
        private const val HOST_MYMEMORY = "api.mymemory.translated.net"
        private const val MAX_INPUT_CHARS = 600
        private const val MAX_RESPONSE_CHARS = 16_384
    }
}

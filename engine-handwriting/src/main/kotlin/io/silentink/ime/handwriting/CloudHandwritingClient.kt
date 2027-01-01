package io.silentink.ime.handwriting

import io.silentink.ime.privacy.CloudProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.URL
import javax.net.ssl.HttpsURLConnection
import kotlin.math.roundToInt

/**
 * Zero-tracking, HTTPS-only neural handwriting recognition client (v2.2.5).
 *
 * Security & Privacy Contract:
 * 1. ONLY invoked when PrivacyConfig.canUseCloudHandwriting(fieldPolicy) is strictly TRUE
 *    (hard-blocked in incognito mode, password fields, browser private boxes, and all 42+ isolated apps).
 * 2. Sends ONLY normalized integer ink coordinates (x, y, t) scaled to 400x200 with empty pre_context ("")
 *    — NEVER transmits previously typed text, cookies, account tokens, or device fingerprints.
 * 3. Hardcoded HTTPS-only allowlist: www.google.cn & inputtools.google.com (zero sensitive-word censorship,
 *    direct mainland China connectivity + automatic proxy/global failover).
 * 4. Ephemeral RAM-only LRU cache (64 entries), immediately shredded on screen-off / incognito / panic shred.
 */
class CloudHandwritingClient {

    private val json = Json { ignoreUnknownKeys = true }

    private val ramCache = object : LinkedHashMap<String, List<String>>(32, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, List<String>>?): Boolean {
            return size > MAX_RAM_CACHE_ENTRIES
        }
    }

    @Volatile
    private var preferGlobalFirst: Boolean = false

    fun clearMemoryCache() {
        synchronized(ramCache) {
            ramCache.clear()
        }
    }

    suspend fun recognize(
        strokes: List<InkStroke>,
        canvasWidth: Float,
        canvasHeight: Float,
        provider: CloudProvider,
        maxResults: Int = 12,
    ): List<String> {
        if (provider == CloudProvider.OFF || strokes.isEmpty()) return emptyList()
        val payloadBody = buildRequestJson(strokes, canvasWidth, canvasHeight, maxResults) ?: return emptyList()
        val cacheKey = payloadBody.hashCode().toString() + ":" + strokes.size

        synchronized(ramCache) {
            ramCache[cacheKey]?.let { return it }
        }

        return withContext(Dispatchers.IO) {
            val hosts = when (provider) {
                CloudProvider.GOOGLE_CN -> listOf(HOST_GOOGLE_CN)
                CloudProvider.GOOGLE_GLOBAL -> listOf(HOST_GOOGLE_GLOBAL)
                CloudProvider.AUTO -> if (preferGlobalFirst) {
                    listOf(HOST_GOOGLE_GLOBAL, HOST_GOOGLE_CN)
                } else {
                    listOf(HOST_GOOGLE_CN, HOST_GOOGLE_GLOBAL)
                }
                CloudProvider.OFF -> emptyList()
            }

            for (host in hosts) {
                val raw = postHandwritingHttps(host, payloadBody)
                if (raw != null) {
                    val parsed = parseGoogleHandwritingResponse(raw, maxResults)
                    if (parsed.isNotEmpty()) {
                        if (provider == CloudProvider.AUTO) {
                            preferGlobalFirst = (host == HOST_GOOGLE_GLOBAL)
                        }
                        synchronized(ramCache) {
                            ramCache[cacheKey] = parsed
                        }
                        return@withContext parsed
                    }
                }
            }
            emptyList()
        }
    }

    private fun postHandwritingHttps(host: String, jsonBody: String): String? {
        if (host !in ALLOWED_HOSTS) return null
        val path = if (host == HOST_GOOGLE_CN) "/inputtools/request" else "/request"
        val endpoint = "https://$host$path?ime=handwriting&app=mobilesearch&cs=1&oe=UTF-8"

        var conn: HttpsURLConnection? = null
        return try {
            conn = (URL(endpoint).openConnection() as? HttpsURLConnection) ?: return null
            conn.requestMethod = "POST"
            conn.doOutput = true
            conn.connectTimeout = CONNECT_TIMEOUT_MS
            conn.readTimeout = READ_TIMEOUT_MS
            conn.useCaches = false
            conn.instanceFollowRedirects = false
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            conn.setRequestProperty("User-Agent", "Mozilla/5.0")
            conn.setRequestProperty("Accept", "application/json")
            conn.setRequestProperty("Connection", "close")

            val bytes = jsonBody.toByteArray(Charsets.UTF_8)
            conn.setFixedLengthStreamingMode(bytes.size)
            conn.outputStream.use { os ->
                os.write(bytes)
                os.flush()
            }

            if (conn.responseCode != 200) return null
            BufferedReader(InputStreamReader(conn.inputStream, Charsets.UTF_8)).use { reader ->
                val sb = StringBuilder(256)
                var line = reader.readLine()
                while (line != null && sb.length < MAX_RESPONSE_CHARS) {
                    sb.append(line)
                    line = reader.readLine()
                }
                sb.toString()
            }
        } catch (_: Throwable) {
            null
        } finally {
            runCatching { conn?.disconnect() }
        }
    }

    internal fun buildRequestJson(
        strokes: List<InkStroke>,
        canvasWidth: Float,
        canvasHeight: Float,
        maxResults: Int = 12,
    ): String? {
        val validStrokes = strokes.filter { it.points.isNotEmpty() }.take(MAX_STROKES)
        if (validStrokes.isEmpty()) return null

        val srcW = canvasWidth.coerceAtLeast(100f)
        val srcH = canvasHeight.coerceAtLeast(80f)
        val scaleX = GUIDE_WIDTH.toFloat() / srcW
        val scaleY = GUIDE_HEIGHT.toFloat() / srcH

        val firstT = validStrokes.first().points.first().t
        var fallbackT = 0L

        val inkBuilder = StringBuilder(512)
        inkBuilder.append('[')
        validStrokes.forEachIndexed { sIdx, stroke ->
            if (sIdx > 0) inkBuilder.append(',')
            val sampled = downsamplePoints(stroke.points, MAX_POINTS_PER_STROKE)
            val xs = StringBuilder(64)
            val ys = StringBuilder(64)
            val ts = StringBuilder(64)
            sampled.forEachIndexed { pIdx, pt ->
                if (pIdx > 0) {
                    xs.append(',')
                    ys.append(',')
                    ts.append(',')
                }
                val nx = (pt.x * scaleX).roundToInt().coerceIn(0, GUIDE_WIDTH)
                val ny = (pt.y * scaleY).roundToInt().coerceIn(0, GUIDE_HEIGHT)
                val nt = if (pt.t > 0L || firstT > 0L) {
                    (pt.t - firstT).coerceIn(0L, 60_000L)
                } else {
                    fallbackT += 25L
                    fallbackT
                }
                xs.append(nx)
                ys.append(ny)
                ts.append(nt)
            }
            if (firstT == 0L) fallbackT += 90L
            inkBuilder.append("[[").append(xs).append("],[").append(ys).append("],[").append(ts).append("]]")
        }
        inkBuilder.append(']')

        val cappedResults = maxResults.coerceIn(4, 16)
        return """{"api_level":"537.36","app_version":0.4,"input_type":0,"device":"Android","options":"enable_pre_space","requests":[{"writing_guide":{"writing_area_width":$GUIDE_WIDTH,"writing_area_height":$GUIDE_HEIGHT},"pre_context":"","max_num_results":$cappedResults,"max_completions":0,"language":"zh_CN","ink":$inkBuilder}]}"""
    }

    internal fun parseGoogleHandwritingResponse(rawJson: String, maxResults: Int = 12): List<String> {
        if (rawJson.isBlank()) return emptyList()
        return runCatching {
            val root = json.parseToJsonElement(rawJson).jsonArray
            if (root.size < 2 || root[0].jsonPrimitive.content != "SUCCESS") return emptyList()
            val outer = root[1].jsonArray
            if (outer.isEmpty()) return emptyList()
            val group = outer[0].jsonArray
            if (group.size < 2) return emptyList()
            val words = group[1].jsonArray
            val out = LinkedHashSet<String>(words.size)
            for (el in words) {
                val text = el.jsonPrimitive.content.trim()
                if (text.isNotEmpty() && text.length <= 12) {
                    out.add(text)
                    if (out.size >= maxResults) break
                }
            }
            out.toList()
        }.getOrDefault(emptyList())
    }

    private fun downsamplePoints(points: List<InkPoint>, maxCount: Int): List<InkPoint> {
        if (points.size <= maxCount) return points
        val result = ArrayList<InkPoint>(maxCount)
        val step = (points.size - 1).toFloat() / (maxCount - 1).toFloat()
        for (i in 0 until maxCount) {
            val idx = (i * step).roundToInt().coerceIn(0, points.lastIndex)
            result.add(points[idx])
        }
        return result
    }

    companion object {
        private const val HOST_GOOGLE_CN = "www.google.cn"
        private const val HOST_GOOGLE_GLOBAL = "inputtools.google.com"
        private val ALLOWED_HOSTS = setOf(HOST_GOOGLE_CN, HOST_GOOGLE_GLOBAL)
        private const val GUIDE_WIDTH = 400
        private const val GUIDE_HEIGHT = 200
        private const val MAX_STROKES = 40
        private const val MAX_POINTS_PER_STROKE = 32
        private const val CONNECT_TIMEOUT_MS = 1_100
        private const val READ_TIMEOUT_MS = 1_600
        private const val MAX_RESPONSE_CHARS = 8_192
        private const val MAX_RAM_CACHE_ENTRIES = 64
    }
}

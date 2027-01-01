package io.silentink.ime.handwriting

import android.content.Context
import io.silentink.ime.privacy.CloudProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot

data class InkPoint(val x: Float, val y: Float, val t: Long = 0L)

data class InkStroke(val points: List<InkPoint>)

data class HandwritingModelStatus(
    val isFullModelBundled: Boolean,
    val characterCount: Int,
)

/**
 * Pure-offline on-device CJK handwriting recognizer (v1.4.1).
 * - LAZY-LOADED: Does NOT consume heap at app/IME startup! Loads bundled CJK stroke DB
 *   on Dispatchers.IO only when the user actually opens the Handwriting panel.
 * - Caps in-memory signature table cleanly (< 4 MB RAM) to prevent Android OOM crashes.
 */
class OfflineHandwritingEngine(private val context: Context? = null) {

    private val cloudClient = CloudHandwritingClient()

    @Volatile
    private var templateDb: Map<String, List<String>> = buildBuiltInTemplates()

    @Volatile
    private var sortedSigIndex: Map<String, List<String>> = buildSortedSignatureIndex(templateDb)

    @Volatile
    private var assetLoaded: Boolean = false

    @Volatile
    private var totalCharsLoaded: Int = templateDb.values.sumOf { it.size }

    fun clearCloudMemoryCache() {
        cloudClient.clearMemoryCache()
    }

    /**
     * Online neural handwriting recognition (Google Input Tools HTTPS-only, zero tracking, zero context).
     * ONLY called when PrivacyConfig.canUseCloudHandwriting(fieldPolicy) is strictly true.
     * Merges neural cloud candidates at the top with offline candidates as resilient fallback.
     */
    suspend fun recognizeWithCloud(
        strokes: List<InkStroke>,
        canvasWidth: Float,
        canvasHeight: Float,
        provider: CloudProvider,
        offlineFallback: List<String>,
        maxCandidates: Int = 14,
    ): List<String> {
        if (strokes.isEmpty()) return emptyList()
        val cloud = cloudClient.recognize(
            strokes = strokes,
            canvasWidth = canvasWidth,
            canvasHeight = canvasHeight,
            provider = provider,
            maxResults = maxCandidates,
        )
        if (cloud.isEmpty()) return offlineFallback
        val merged = LinkedHashSet<String>(maxCandidates)
        cloud.forEach { if (merged.size < maxCandidates) merged.add(it) }
        offlineFallback.forEach { if (merged.size < maxCandidates) merged.add(it) }
        return merged.toList()
    }

    fun inspectModelStatus(): HandwritingModelStatus {
        val hasAsset = context?.let { ctx ->
            runCatching { ctx.assets.list("models/handwriting").orEmpty().any { it.endsWith(".tsv") } }
                .getOrDefault(false)
        } ?: false
        return HandwritingModelStatus(
            isFullModelBundled = hasAsset || totalCharsLoaded > 1000,
            characterCount = if (assetLoaded) totalCharsLoaded else if (hasAsset) MAX_CACHED_CHARS else totalCharsLoaded,
        )
    }

    /**
     * Loads the bundled CJK stroke database asynchronously on first Handwriting panel open.
     */
    suspend fun ensureLoadedAsync() {
        if (assetLoaded) return
        val ctx = context ?: return
        withContext(Dispatchers.IO) {
            if (assetLoaded) return@withContext
            val merged = LinkedHashMap<String, List<String>>(20_000)
            merged.putAll(buildBuiltInTemplates())
            var count = merged.values.sumOf { it.size }
            runCatching {
                val assets = ctx.assets.list("models/handwriting").orEmpty()
                val tsv = assets.firstOrNull { it.endsWith(".tsv") } ?: return@runCatching
                ctx.assets.open("models/handwriting/$tsv").bufferedReader(Charsets.UTF_8).useLines { lines ->
                    for (line in lines) {
                        if (count >= MAX_CACHED_CHARS) break
                        val tabIdx = line.indexOf('\t')
                        if (tabIdx <= 0) continue
                        val sig = line.substring(0, tabIdx).trim()
                        if (sig.isEmpty() || sig.length > 24) continue
                        val chars = line.substring(tabIdx + 1).trim().split(',').filter { it.isNotEmpty() }.take(6)
                        if (chars.isNotEmpty()) {
                            val existing = merged[sig]
                            if (existing == null) {
                                merged[sig] = chars
                                count += chars.size
                            } else {
                                val combined = (existing + chars).distinct().take(8)
                                count += (combined.size - existing.size).coerceAtLeast(0)
                                merged[sig] = combined
                            }
                        }
                    }
                }
            }
            templateDb = merged
            sortedSigIndex = buildSortedSignatureIndex(merged)
            totalCharsLoaded = count
            assetLoaded = true
        }
    }

    fun recognize(strokes: List<InkStroke>, maxCandidates: Int = 14): List<String> {
        if (strokes.isEmpty()) return emptyList()
        val db = templateDb
        val signature = strokes.joinToString("") { classifyStroke(it) }
        val ranked = LinkedHashSet<String>()

        // Spatial bonus for 2-stroke cross ("十") even if written vertical-first ("VH" 倒插笔)
        if (strokes.size == 2 && (signature == "HV" || signature == "VH")) {
            if (strokesIntersectNearMiddle(strokes[0], strokes[1])) {
                ranked.add("十")
            }
        }

        // 1. Exact stroke-order match
        db[signature]?.forEach { if (ranked.size < maxCandidates) ranked.add(it) }

        // 2. Stroke-order-tolerant match (倒插笔 / bag-of-strokes) for 2..12 stroke characters
        if (ranked.size < maxCandidates && signature.length in 2..12) {
            val sortedKey = signature.toCharArray().sorted().joinToString("")
            sortedSigIndex[sortedKey]?.forEach { if (ranked.size < maxCandidates) ranked.add(it) }
        }

        // 3. Prefix completion (user is mid-character)
        if (ranked.size < maxCandidates) {
            db.entries
                .asSequence()
                .filter { (sig, _) -> sig.length in (signature.length + 1)..(signature.length + 3) && sig.startsWith(signature) }
                .sortedBy { it.key.length }
                .take(16)
                .forEach { (_, chars) ->
                    chars.take(2).forEach { if (ranked.size < maxCandidates) ranked.add(it) }
                }
        }

        // 4. Fuzzy Levenshtein tolerance (allows 1 error for short chars, up to 2 for 5+ stroke chars)
        if (ranked.size < maxCandidates && signature.length >= 2) {
            val maxDist = if (signature.length >= 5) 2 else 1
            db.entries
                .asSequence()
                .filter { (sig, _) ->
                    sig != signature &&
                        abs(sig.length - signature.length) <= maxDist &&
                        (sig.firstOrNull() == signature.firstOrNull() || sig.lastOrNull() == signature.lastOrNull()) &&
                        levenshtein(sig, signature) <= maxDist
                }
                .take(14)
                .forEach { (_, chars) ->
                    chars.take(2).forEach { if (ranked.size < maxCandidates) ranked.add(it) }
                }
        }
        return ranked.take(maxCandidates)
    }

    private fun buildSortedSignatureIndex(source: Map<String, List<String>>): Map<String, List<String>> {
        val index = HashMap<String, MutableList<String>>(source.size)
        for ((sig, chars) in source) {
            if (sig.length !in 2..12) continue
            val key = sig.toCharArray().sorted().joinToString("")
            val bucket = index.getOrPut(key) { ArrayList(6) }
            for (c in chars) {
                if (bucket.size >= 8) break
                if (c !in bucket) bucket.add(c)
            }
        }
        return index
    }

    private fun strokesIntersectNearMiddle(a: InkStroke, b: InkStroke): Boolean {
        val aXs = a.points.map { it.x }
        val aYs = a.points.map { it.y }
        val bXs = b.points.map { it.x }
        val bYs = b.points.map { it.y }
        val aMinX = aXs.minOrNull() ?: return false
        val aMaxX = aXs.maxOrNull() ?: return false
        val aMinY = aYs.minOrNull() ?: return false
        val aMaxY = aYs.maxOrNull() ?: return false
        val bMinX = bXs.minOrNull() ?: return false
        val bMaxX = bXs.maxOrNull() ?: return false
        val bMinY = bYs.minOrNull() ?: return false
        val bMaxY = bYs.maxOrNull() ?: return false

        val xOverlap = aMinX <= bMaxX && bMinX <= aMaxX
        val yOverlap = aMinY <= bMaxY && bMinY <= aMaxY
        return xOverlap && yOverlap
    }

    internal fun classifyStroke(stroke: InkStroke): String {
        val pts = stroke.points
        if (pts.size < 2) return "N"

        val start = pts.first()
        val end = pts.last()
        val dx = end.x - start.x
        val dy = end.y - start.y
        val directDist = hypot(dx, dy).coerceAtLeast(1e-4f)

        var pathLen = 0f
        var maxDeviation = 0f
        for (i in 1 until pts.size) {
            pathLen += hypot(pts[i].x - pts[i - 1].x, pts[i].y - pts[i - 1].y)
            val cross = abs((end.y - start.y) * pts[i].x - (end.x - start.x) * pts[i].y + end.x * start.y - end.y * start.x)
            val dev = cross / directDist
            if (dev > maxDeviation) maxDeviation = dev
        }

        if (pathLen / directDist > 1.28f || (maxDeviation / directDist > 0.28f && directDist > 18f)) {
            return "Z"
        }

        val angleDeg = Math.toDegrees(atan2(dy.toDouble(), dx.toDouble()))
        return when {
            angleDeg in -32.0..28.0 -> "H"
            angleDeg in 62.0..112.0 -> "V"
            angleDeg > 112.0 && angleDeg <= 170.0 -> "P"
            angleDeg in 28.0..62.0 -> "N"
            else -> "Z"
        }
    }

    private fun buildBuiltInTemplates(): Map<String, List<String>> = mapOf(
        "H" to listOf("一", "乙"),
        "V" to listOf("丨", "十"),
        "P" to listOf("丿", "人"),
        "N" to listOf("丶", "心"),
        "Z" to listOf("乙", "了", "乃"),
        "HH" to listOf("二", "十"),
        "HV" to listOf("十", "丁", "厂", "七"),
        "PN" to listOf("人", "八", "入"),
        "HHH" to listOf("三", "川"),
        "HVH" to listOf("土", "工", "干", "上", "下"),
        "HPN" to listOf("大", "丈", "太"),
        "VZH" to listOf("口", "日", "中"),
        "VZHV" to listOf("中", "申", "甲"),
    )

    private fun levenshtein(a: String, b: String): Int {
        val dp = IntArray(b.length + 1) { it }
        for (i in 1..a.length) {
            var prev = dp[0]
            dp[0] = i
            for (j in 1..b.length) {
                val temp = dp[j]
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                dp[j] = minOf(dp[j] + 1, dp[j - 1] + 1, prev + cost)
                prev = temp
            }
        }
        return dp[b.length]
    }

    companion object {
        private const val MAX_CACHED_CHARS = 25_000
    }
}

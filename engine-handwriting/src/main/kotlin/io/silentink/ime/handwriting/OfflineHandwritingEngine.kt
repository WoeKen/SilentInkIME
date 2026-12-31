package io.silentink.ime.handwriting

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot

data class InkPoint(val x: Float, val y: Float)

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

    @Volatile
    private var templateDb: Map<String, List<String>> = buildBuiltInTemplates()

    @Volatile
    private var assetLoaded: Boolean = false

    @Volatile
    private var totalCharsLoaded: Int = templateDb.values.sumOf { it.size }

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
            totalCharsLoaded = count
            assetLoaded = true
        }
    }

    fun recognize(strokes: List<InkStroke>, maxCandidates: Int = 14): List<String> {
        if (strokes.isEmpty()) return emptyList()
        val db = templateDb
        val signature = strokes.joinToString("") { classifyStroke(it) }
        val ranked = LinkedHashSet<String>()

        db[signature]?.forEach { if (ranked.size < maxCandidates) ranked.add(it) }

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

        if (ranked.size < maxCandidates && signature.length >= 2) {
            db.entries
                .asSequence()
                .filter { (sig, _) ->
                    sig != signature &&
                        abs(sig.length - signature.length) <= 1 &&
                        sig.firstOrNull() == signature.firstOrNull() &&
                        levenshtein(sig, signature) <= 1
                }
                .take(12)
                .forEach { (_, chars) ->
                    chars.take(2).forEach { if (ranked.size < maxCandidates) ranked.add(it) }
                }
        }
        return ranked.take(maxCandidates)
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

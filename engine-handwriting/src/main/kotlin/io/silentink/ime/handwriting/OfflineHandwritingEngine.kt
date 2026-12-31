package io.silentink.ime.handwriting

import android.content.Context
import java.io.File
import java.io.FileOutputStream
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot

data class InkPoint(val x: Float, val y: Float)

data class InkStroke(val points: List<InkPoint>)

data class HandwritingModelStatus(
    val isFullModelBundled: Boolean,
    val modelSizeBytes: Long,
)

/**
 * Pure-offline on-device CJK handwriting recognizer.
 * - Captures ink strictly in volatile RAM (never logged or persisted).
 * - Supports bundled offline CJK stroke template databases (assets/models/handwriting/strokes_cjk.tsv)
 *   as well as a built-in geometric stroke-direction classifier fallback.
 */
class OfflineHandwritingEngine(context: Context? = null) {

    private val modelDir: File? = context?.let { File(it.noBackupFilesDir, "models/handwriting") }
    private val templateDb = LinkedHashMap<String, List<String>>()

    init {
        loadBuiltInTemplates()
        if (context != null) {
            extractAndLoadBundledTemplates(context)
        }
    }

    fun inspectModelStatus(): HandwritingModelStatus {
        val dir = modelDir ?: return HandwritingModelStatus(false, 0L)
        val files = dir.walkTopDown().filter { it.isFile && it.name != ".gitkeep" }.toList()
        val hasDb = files.any { it.name.endsWith(".tsv") || it.name.endsWith(".model") || it.name.endsWith(".bin") }
        return HandwritingModelStatus(
            isFullModelBundled = hasDb,
            modelSizeBytes = files.sumOf { it.length() },
        )
    }

    /**
     * Recognizes a list of drawn strokes into ranked CJK/Latin candidate characters.
     * Encodes each stroke into canonical Chinese calligraphy stroke classes:
     *   H = 横 (Horizontal), V = 竖 (Vertical), P = 撇 (Throw-left),
     *   N = 捺/点 (Press-right/Dot), Z = 折/钩 (Turn/Hook)
     */
    fun recognize(strokes: List<InkStroke>, maxCandidates: Int = 10): List<String> {
        if (strokes.isEmpty()) return emptyList()
        val signature = strokes.joinToString("") { classifyStroke(it) }
        val ranked = LinkedHashSet<String>()

        // Exact signature match
        templateDb[signature]?.forEach { ranked.add(it) }

        // Prefix & edit-distance-1 neighbors for handwriting forgiveness
        if (ranked.size < maxCandidates) {
            templateDb.entries
                .asSequence()
                .filter { (sig, _) ->
                    sig != signature && (
                        sig.startsWith(signature) ||
                            (abs(sig.length - signature.length) <= 1 && levenshtein(sig, signature) <= 1)
                        )
                }
                .sortedBy { abs(it.key.length - signature.length) }
                .forEach { (_, chars) ->
                    chars.forEach { if (ranked.size < maxCandidates) ranked.add(it) }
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
            // Perpendicular distance from start->end line to detect turns/hooks (折)
            val cross = abs((end.y - start.y) * pts[i].x - (end.x - start.x) * pts[i].y + end.x * start.y - end.y * start.x)
            val dev = cross / directDist
            if (dev > maxDeviation) maxDeviation = dev
        }

        // Sharp bend or curved fold indicates 折 (Z)
        if (pathLen / directDist > 1.28f || (maxDeviation / directDist > 0.28f && directDist > 18f)) {
            return "Z"
        }

        val angleDeg = Math.toDegrees(atan2(dy.toDouble(), dx.toDouble()))
        return when {
            angleDeg in -32.0..28.0 -> "H"      // 横 (Left -> Right)
            angleDeg in 62.0..112.0 -> "V"      // 竖 (Top -> Bottom)
            angleDeg > 112.0 && angleDeg <= 170.0 -> "P" // 撇 (Top-Right -> Bottom-Left)
            angleDeg in 28.0..62.0 -> "N"       // 捺 / 点 (Top-Left -> Bottom-Right)
            else -> "Z"
        }
    }

    private fun extractAndLoadBundledTemplates(context: Context) {
        val dir = modelDir ?: return
        runCatching {
            val assets = context.assets.list("models/handwriting").orEmpty()
            val tsv = assets.firstOrNull { it.endsWith(".tsv") } ?: return
            dir.mkdirs()
            val target = File(dir, tsv)
            if (!target.exists()) {
                context.assets.open("models/handwriting/$tsv").use { input ->
                    FileOutputStream(target).use { out -> input.copyTo(out) }
                }
            }
            target.bufferedReader().useLines { lines ->
                lines.forEach { line ->
                    val parts = line.split('\t')
                    if (parts.size >= 2) {
                        val sig = parts[0].trim()
                        val chars = parts[1].trim().split(',').filter { it.isNotEmpty() }
                        val existing = templateDb[sig].orEmpty()
                        templateDb[sig] = (existing + chars).distinct()
                    }
                }
            }
        }
    }

    private fun loadBuiltInTemplates() {
        val builtIn = mapOf(
            "H" to listOf("一", "乙"),
            "V" to listOf("丨", "十"),
            "P" to listOf("丿", "人"),
            "N" to listOf("丶", "心"),
            "Z" to listOf("乙", "了", "乃"),
            "HH" to listOf("二", "十"),
            "HV" to listOf("十", "丁", "厂", "七"),
            "PN" to listOf("人", "八", "入"),
            "ZN" to listOf("了", "又", "力"),
            "HHH" to listOf("三", "川"),
            "HVH" to listOf("土", "工", "干", "上", "下"),
            "HPN" to listOf("大", "丈", "太"),
            "VZH" to listOf("口", "日", "中"),
            "VZHV" to listOf("中", "申", "甲"),
            "HHPN" to listOf("天", "夫", "木"),
            "HVPN" to listOf("木", "本", "禾"),
            "VZHH" to listOf("日", "目", "白"),
            "HVVH" to listOf("井", "开", "共"),
            "VZHHV" to listOf("田", "由", "电"),
            "PHVHZN" to listOf("你", "他", "们"),
            "ZPHHZH" to listOf("好", "如", "她"),
            "PHVHHPN" to listOf("我", "找", "成"),
            "NPHZN" to listOf("安", "字", "家"),
            "NHPN" to listOf("文", "六", "主"),
            "VZHZHH" to listOf("国", "回", "因"),
            "PNHVH" to listOf("全", "金", "会"),
            "NHVZH" to listOf("言", "高", "亮"),
            "PNPN" to listOf("从", "众", "双"),
            "VHHV" to listOf("山", "出", "正"),
        )
        templateDb.putAll(builtIn)
    }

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
}

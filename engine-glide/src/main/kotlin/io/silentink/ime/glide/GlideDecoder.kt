package io.silentink.ime.glide

import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

data class TouchPoint(val x: Float, val y: Float)

data class GlideCandidate(
    val word: String,
    val score: Float,
)

/**
 * Pure-offline SHARK2-inspired geometric glide/swipe typing decoder for 26-key QWERTY layouts.
 * Operates strictly in RAM with zero logging and zero network calls.
 */
class GlideDecoder(
    private val vocabulary: List<String> = DEFAULT_VOCABULARY,
) {
    private val templates: Map<String, Pair<List<TouchPoint>, List<TouchPoint>>> by lazy {
        vocabulary
            .asSequence()
            .map { it.lowercase() }
            .filter { it.length >= 2 && it.all { ch -> ch in QWERTY_COORDS } }
            .distinct()
            .associateWith { word ->
                val raw = word.mapNotNull { QWERTY_COORDS[it] }
                val resampled = resample(raw, SAMPLE_COUNT)
                resampled to normalizeShape(resampled)
            }
    }

    /**
     * Decodes a normalized touch trajectory (x in [0, 1], y in [0, 1] over the 3 letter rows).
     */
    fun decode(normalizedPath: List<TouchPoint>, maxResults: Int = 5): List<GlideCandidate> {
        if (normalizedPath.size < 2) return emptyList()

        val inputLocation = resample(normalizedPath, SAMPLE_COUNT)
        val inputShape = normalizeShape(inputLocation)
        val startPt = inputLocation.first()
        val endPt = inputLocation.last()

        val scored = ArrayList<GlideCandidate>()
        for ((word, pair) in templates) {
            val (tplLoc, tplShape) = pair
            // Fast spatial pruning on start and end anchor keys
            val startDist = dist(startPt, tplLoc.first())
            val endDist = dist(endPt, tplLoc.last())
            if (startDist > ANCHOR_THRESHOLD || endDist > ANCHOR_THRESHOLD) continue

            val locError = averagePointDistance(inputLocation, tplLoc)
            val shapeError = averagePointDistance(inputShape, tplShape)
            val combined = locError * 0.65f + shapeError * 0.35f + (startDist + endDist) * 0.2f
            scored.add(GlideCandidate(word = word, score = combined))
        }

        return scored
            .sortedBy { it.score }
            .take(maxResults)
    }

    private fun resample(points: List<TouchPoint>, n: Int): List<TouchPoint> {
        if (points.size <= 1) {
            val p = points.firstOrNull() ?: TouchPoint(0f, 0f)
            return List(n) { p }
        }
        var totalLen = 0f
        for (i in 1 until points.size) {
            totalLen += dist(points[i - 1], points[i])
        }
        if (totalLen < 1e-5f) return List(n) { points.first() }

        val step = totalLen / (n - 1)
        val result = ArrayList<TouchPoint>(n)
        result.add(points.first())
        var accumulated = 0f
        var prev = points.first()
        var idx = 1
        while (idx < points.size && result.size < n) {
            val curr = points[idx]
            val seg = dist(prev, curr)
            if (accumulated + seg >= step && seg > 1e-6f) {
                val t = (step - accumulated) / seg
                val nx = prev.x + t * (curr.x - prev.x)
                val ny = prev.y + t * (curr.y - prev.y)
                val interpolated = TouchPoint(nx, ny)
                result.add(interpolated)
                prev = interpolated
                accumulated = 0f
            } else {
                accumulated += seg
                prev = curr
                idx++
            }
        }
        while (result.size < n) result.add(points.last())
        return result
    }

    private fun normalizeShape(points: List<TouchPoint>): List<TouchPoint> {
        var minX = Float.MAX_VALUE
        var maxX = -Float.MAX_VALUE
        var minY = Float.MAX_VALUE
        var maxY = -Float.MAX_VALUE
        var sumX = 0f
        var sumY = 0f
        for (p in points) {
            minX = min(minX, p.x)
            maxX = max(maxX, p.x)
            minY = min(minY, p.y)
            maxY = max(maxY, p.y)
            sumX += p.x
            sumY += p.y
        }
        val cx = sumX / points.size
        val cy = sumY / points.size
        val scale = max(maxX - minX, maxY - minY).coerceAtLeast(0.05f)
        return points.map { TouchPoint((it.x - cx) / scale, (it.y - cy) / scale) }
    }

    private fun averagePointDistance(a: List<TouchPoint>, b: List<TouchPoint>): Float {
        var sum = 0f
        val size = min(a.size, b.size)
        for (i in 0 until size) {
            sum += dist(a[i], b[i])
        }
        return sum / size.coerceAtLeast(1)
    }

    private fun dist(a: TouchPoint, b: TouchPoint): Float = hypot(a.x - b.x, a.y - b.y)

    companion object {
        private const val SAMPLE_COUNT = 24
        private const val ANCHOR_THRESHOLD = 0.24f

        val QWERTY_COORDS: Map<Char, TouchPoint> = buildMap {
            val row1 = "qwertyuiop"
            row1.forEachIndexed { i, c -> put(c, TouchPoint((i + 0.5f) / 10f, 1f / 6f)) }
            val row2 = "asdfghjkl"
            row2.forEachIndexed { i, c -> put(c, TouchPoint((i + 1.0f) / 10f, 3f / 6f)) }
            val row3 = "zxcvbnm"
            row3.forEachIndexed { i, c -> put(c, TouchPoint((i + 2.0f) / 10f, 5f / 6f)) }
        }

        val DEFAULT_VOCABULARY: List<String> = listOf(
            // High-frequency Pinyin syllables & phrases
            "ni", "hao", "nihao", "wo", "men", "women", "shi", "zhong", "wen", "zhongwen",
            "yin", "si", "yinsi", "an", "quan", "anquan", "shu", "ru", "fa", "shurufa",
            "jing", "mo", "jingmo", "li", "xian", "lixian", "wu", "hen", "wuhen",
            "zi", "you", "ziyou", "wang", "luo", "wangluo", "dai", "daili", "jia", "mi", "jiami",
            "xie", "xiexie", "ke", "yi", "keyi", "bu", "de", "le", "zai", "ma", "shen", "me",
            "shenme", "zhidao", "xianzai", "jintian", "mingtian", "shouji", "jianpan",
            // High-frequency English words
            "the", "and", "for", "you", "that", "with", "this", "from", "have", "hello", "world",
            "privacy", "private", "proxy", "secure", "security", "silent", "offline", "keyboard",
            "incognito", "encrypted", "android", "github", "kotlin", "thanks", "please", "message",
            "password", "network", "freedom", "custom", "voice", "swipe", "glide",
        )
    }
}

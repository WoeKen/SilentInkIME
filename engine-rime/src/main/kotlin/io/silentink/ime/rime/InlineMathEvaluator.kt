package io.silentink.ime.rime

import java.math.BigDecimal
import java.math.RoundingMode
import kotlin.math.abs

data class MathSuggestion(
    val expression: String,
    val resultText: String,
    val insertText: String,
    val replaceCharCount: Int = 0,
)

/**
 * 100% offline zero-latency inline arithmetic evaluator for the candidate toolbar & number pad (v2.2.7).
 * Recognizes trailing expressions like "128*36=", "(299+88)*2", "200*15%", "1000÷8=" and formats clean results.
 */
object InlineMathEvaluator {

    private val TRAILING_EXPR_REGEX = Regex("""([0-9.(][0-9.+\-*/×÷%()\s]{1,28}[0-9)%])\s*(=)?$""")
    private val OPERATOR_CHARS = setOf('+', '-', '*', '×', '/', '÷', '%')

    fun evaluateTrailing(textBeforeCursor: String): MathSuggestion? {
        if (textBeforeCursor.length < 2) return null
        val tail = textBeforeCursor.takeLast(36)
        val match = TRAILING_EXPR_REGEX.find(tail) ?: return null
        val rawExpr = match.groupValues[1].trim()
        val hasEquals = match.groupValues[2] == "="

        // Must contain at least one binary operator or percentage (avoid triggering on plain numbers or phone numbers)
        val hasOp = rawExpr.drop(1).any { it in OPERATOR_CHARS }
        if (!hasOp) return null
        // Avoid triggering on dates like 2026-12-31 (two dashes with 4-digit year prefix)
        if (Regex("""^\d{4}-\d{1,2}-\d{1,2}$""").matches(rawExpr)) return null

        val normalized = rawExpr
            .replace("×", "*")
            .replace("÷", "/")
            .replace(" ", "")

        val value = evalExpression(normalized) ?: return null
        if (!value.isFinite() || abs(value) > 1e13) return null

        val formatted = formatNumber(value)
        val insert = if (hasEquals) formatted else "=$formatted"
        return MathSuggestion(
            expression = rawExpr,
            resultText = formatted,
            insertText = insert,
            replaceCharCount = match.value.length,
        )
    }

    private fun formatNumber(value: Double): String {
        val bd = BigDecimal.valueOf(value)
            .setScale(4, RoundingMode.HALF_UP)
            .stripTrailingZeros()
        return if (bd.compareTo(BigDecimal.ZERO) == 0) "0" else bd.toPlainString()
    }

    private fun evalExpression(expr: String): Double? {
        val parser = Parser(expr)
        val result = parser.parseExpression() ?: return null
        return if (parser.pos == expr.length) result else null
    }

    private class Parser(private val s: String) {
        var pos = 0

        fun parseExpression(): Double? {
            var left = parseTerm() ?: return null
            while (pos < s.length) {
                when (s[pos]) {
                    '+' -> {
                        pos++
                        val right = parseTerm() ?: return null
                        left += right
                    }
                    '-' -> {
                        pos++
                        val right = parseTerm() ?: return null
                        left -= right
                    }
                    else -> break
                }
            }
            return left
        }

        private fun parseTerm(): Double? {
            var left = parseFactor() ?: return null
            while (pos < s.length) {
                when (s[pos]) {
                    '*' -> {
                        pos++
                        val right = parseFactor() ?: return null
                        left *= right
                    }
                    '/' -> {
                        pos++
                        val right = parseFactor() ?: return null
                        if (abs(right) < 1e-12) return null
                        left /= right
                    }
                    else -> break
                }
            }
            return left
        }

        private fun parseFactor(): Double? {
            if (pos >= s.length) return null
            if (s[pos] == '+') {
                pos++
                return parseFactor()
            }
            if (s[pos] == '-') {
                pos++
                return parseFactor()?.let { -it }
            }
            var value: Double
            if (s[pos] == '(') {
                pos++
                val inner = parseExpression() ?: return null
                if (pos >= s.length || s[pos] != ')') return null
                pos++
                value = inner
            } else {
                val start = pos
                var dotCount = 0
                while (pos < s.length && (s[pos].isDigit() || s[pos] == '.')) {
                    if (s[pos] == '.') dotCount++
                    if (dotCount > 1) return null
                    pos++
                }
                if (pos == start) return null
                value = s.substring(start, pos).toDoubleOrNull() ?: return null
            }
            while (pos < s.length && s[pos] == '%') {
                pos++
                value /= 100.0
            }
            return value
        }
    }
}

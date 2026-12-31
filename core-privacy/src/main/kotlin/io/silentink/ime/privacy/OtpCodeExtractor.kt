package io.silentink.ime.privacy

data class OtpSuggestion(
    val code: String,
    val label: String = "验证码",
)

/**
 * 100% local RAM-only SMS/OTP verification code detector (v2.1.0).
 * Reads clipboard strictly on-demand when an input field gains focus (zero background polling),
 * never logs or persists the code, and pairs with instant burn-after-paste.
 */
object OtpCodeExtractor {

    private val BARE_OTP_REGEX = Regex("""^\d{4,8}$""")
    private val OTP_KEYWORD_REGEX = Regex(
        """(验证码|校验码|动态码|确认码|安全码|动态密码|登录码|取件码|verification\s*code|verify\s*code|security\s*code|login\s*code|one[\s-]*time|passcode|\botp\b|code\s*(is|:))""",
        RegexOption.IGNORE_CASE,
    )
    private val DIGIT_CODE_REGEX = Regex("""(?<!\d)(\d{4,8})(?!\d)""")

    fun extract(rawClipboard: CharSequence?): OtpSuggestion? {
        if (rawClipboard.isNullOrBlank()) return null
        val text = rawClipboard.toString().trim()
        if (text.length > 240) return null

        // Case 1: User tapped system "Copy verification code" notification -> bare 4-8 digits
        if (BARE_OTP_REGEX.matches(text)) {
            if (isLikelyYear(text)) return null
            return OtpSuggestion(code = text, label = "验证码")
        }

        // Case 2: Full SMS message containing explicit OTP keyword + 4-8 digit code
        val kwMatch = OTP_KEYWORD_REGEX.find(text) ?: return null
        val label = if (text.contains("取件码")) "取件码" else "验证码"

        // Prefer the first 4-8 digit code appearing closest AFTER (or near) the keyword
        val allDigits = DIGIT_CODE_REGEX.findAll(text)
            .map { it.range.first to it.groupValues[1] }
            .filter { (_, code) -> !isLikelyYear(code) && !isLikelyTimeOrPrice(text, code) }
            .toList()
        if (allDigits.isEmpty()) return null

        val afterKw = allDigits.firstOrNull { (pos, _) -> pos >= kwMatch.range.first }
        val chosen = afterKw ?: allDigits.minByOrNull { (pos, _) -> kotlin.math.abs(pos - kwMatch.range.first) }
        return chosen?.let { OtpSuggestion(code = it.second, label = label) }
    }

    private fun isLikelyYear(code: String): Boolean {
        if (code.length != 4) return false
        val y = code.toIntOrNull() ?: return false
        return y in 1990..2035
    }

    private fun isLikelyTimeOrPrice(fullText: String, code: String): Boolean {
        val idx = fullText.indexOf(code)
        if (idx < 0) return false
        val before = fullText.getOrNull(idx - 1)
        val after = fullText.getOrNull(idx + code.length)
        val afterNext = fullText.getOrNull(idx + code.length + 1)
        if (before == ':' || after == ':' || before == '￥' || before == '$') {
            return true
        }
        // Only treat '.' as a decimal price if followed/preceded by a digit (not an English sentence period like "314159.")
        if (before == '.' && fullText.getOrNull(idx - 2)?.isDigit() == true) return true
        if (after == '.' && afterNext?.isDigit() == true) return true
        return false
    }
}

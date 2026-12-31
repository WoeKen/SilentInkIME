package io.silentink.ime.privacy

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class OtpCodeExtractorTest {

    @Test
    fun extractsChineseAndEnglishOtpCodes() {
        val s1 = OtpCodeExtractor.extract("【静墨】您的登录验证码是 849201，5分钟内有效，请勿泄露。")
        assertNotNull(s1)
        assertEquals("849201", s1!!.code)
        assertEquals("验证码", s1.label)

        val s2 = OtpCodeExtractor.extract("Your GitHub verification code is 314159.")
        assertNotNull(s2)
        assertEquals("314159", s2!!.code)

        val s3 = OtpCodeExtractor.extract("765432")
        assertNotNull(s3)
        assertEquals("765432", s3!!.code)

        val s4 = OtpCodeExtractor.extract("快递已到驿站，取件码 884210")
        assertNotNull(s4)
        assertEquals("884210", s4!!.code)
        assertEquals("取件码", s4.label)
    }

    @Test
    fun ignoresYearsNonOtpMessagesAndLongText() {
        assertNull(OtpCodeExtractor.extract("2026"))
        assertNull(OtpCodeExtractor.extract("今天花了 1280 元买了新耳机"))
        assertNull(OtpCodeExtractor.extract("https://github.com/WoeKen/SilentInkIME"))
        assertNull(OtpCodeExtractor.extract(""))
    }
}

package io.silentink.ime.rime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class InlineMathEvaluatorTest {

    @Test
    fun evaluatesTrailingArithmeticCleanly() {
        val m1 = InlineMathEvaluator.evaluateTrailing("一共 128*36=")
        assertNotNull(m1)
        assertEquals("4608", m1!!.resultText)
        assertEquals("4608", m1.insertText)

        val m2 = InlineMathEvaluator.evaluateTrailing("299+88")
        assertNotNull(m2)
        assertEquals("387", m2!!.resultText)
        assertEquals("=387", m2.insertText)

        val m3 = InlineMathEvaluator.evaluateTrailing("(12+8)×3.5=")
        assertNotNull(m3)
        assertEquals("70", m3!!.resultText)

        val m4 = InlineMathEvaluator.evaluateTrailing("100÷8")
        assertNotNull(m4)
        assertEquals("12.5", m4!!.resultText)
        assertEquals(5, m4.replaceCharCount)

        val m5 = InlineMathEvaluator.evaluateTrailing("200*15%")
        assertNotNull(m5)
        assertEquals("30", m5!!.resultText)
        assertEquals("=30", m5.insertText)
        assertEquals(7, m5.replaceCharCount)
    }

    @Test
    fun ignoresPlainNumbersDatesAndDivideByZero() {
        assertNull(InlineMathEvaluator.evaluateTrailing("13800138000"))
        assertNull(InlineMathEvaluator.evaluateTrailing("2026-12-31"))
        assertNull(InlineMathEvaluator.evaluateTrailing("10/0="))
        assertNull(InlineMathEvaluator.evaluateTrailing("hello"))
    }
}

package io.silentink.ime.handwriting

import org.junit.Assert.assertTrue
import org.junit.Test

class OfflineHandwritingEngineTest {

    @Test
    fun recognizesBasicHorizontalVerticalAndPeopleStrokes() {
        val engine = OfflineHandwritingEngine()
        val horiz = InkStroke(listOf(InkPoint(10f, 50f), InkPoint(90f, 50f)))
        assertTrue(engine.recognize(listOf(horiz)).contains("一"))

        val vert = InkStroke(listOf(InkPoint(50f, 10f), InkPoint(50f, 90f)))
        assertTrue(engine.recognize(listOf(horiz, vert)).contains("十"))

        val pie = InkStroke(listOf(InkPoint(60f, 10f), InkPoint(20f, 90f)))
        val na = InkStroke(listOf(InkPoint(40f, 20f), InkPoint(90f, 90f)))
        assertTrue(engine.recognize(listOf(pie, na)).contains("人"))
    }
}

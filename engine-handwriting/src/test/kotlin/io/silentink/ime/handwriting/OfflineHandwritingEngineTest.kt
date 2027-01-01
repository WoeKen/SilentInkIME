package io.silentink.ime.handwriting

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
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

        // Stroke-order tolerance (倒插笔): vertical first then horizontal still recognizes "十"
        assertEquals("十", engine.recognize(listOf(vert, horiz)).firstOrNull())

        val pie = InkStroke(listOf(InkPoint(60f, 10f), InkPoint(20f, 90f)))
        val na = InkStroke(listOf(InkPoint(40f, 20f), InkPoint(90f, 90f)))
        assertTrue(engine.recognize(listOf(pie, na)).contains("人"))
    }

    @Test
    fun buildsMinimalZeroContextCloudHandwritingRequestAndParsesResponse() {
        val client = CloudHandwritingClient()
        val strokes = listOf(
            InkStroke(listOf(InkPoint(50f, 100f, 1000L), InkPoint(200f, 100f, 1080L))),
            InkStroke(listOf(InkPoint(125f, 40f, 1180L), InkPoint(125f, 180f, 1260L))),
        )
        val req = client.buildRequestJson(strokes, canvasWidth = 800f, canvasHeight = 400f, maxResults = 12)
        assertNotNull(req)
        assertTrue("Must enforce empty pre_context for zero text leakage", req!!.contains("\"pre_context\":\"\""))
        assertTrue("Must target zh_CN", req.contains("\"language\":\"zh_CN\""))
        assertTrue("Must normalize coordinates into 400x200 guide", req.contains("[25,100],[50,50],[0,80]"))

        val sampleResponse = """["SUCCESS",[["ec5cccb750a95eb3",["大","一","大人","一人","人"],[],{"is_html_escaped":false}]]]"""
        val parsed = client.parseGoogleHandwritingResponse(sampleResponse, maxResults = 10)
        assertEquals(listOf("大", "一", "大人", "一人", "人"), parsed)
    }
}

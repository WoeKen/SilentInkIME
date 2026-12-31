package io.silentink.ime.glide

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GlideDecoderTest {

    @Test
    fun decodesExactKeyPathForHelloAndNihao() {
        val decoder = GlideDecoder()
        val helloPath = "hello".mapNotNull { GlideDecoder.QWERTY_COORDS[it] }
        val results = decoder.decode(helloPath)
        assertTrue(results.isNotEmpty())
        assertEquals("hello", results.first().word)

        val nihaoPath = "nihao".mapNotNull { GlideDecoder.QWERTY_COORDS[it] }
        val zhResults = decoder.decode(nihaoPath)
        assertTrue(zhResults.isNotEmpty())
        assertEquals("nihao", zhResults.first().word)
    }
}

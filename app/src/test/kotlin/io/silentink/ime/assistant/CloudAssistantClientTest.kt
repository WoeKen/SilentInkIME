package io.silentink.ime.assistant

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CloudAssistantClientTest {

    @Test
    fun parsesGoogleTranslateAndMyMemoryAndOpenAiResponses() {
        val client = CloudAssistantClient()

        val googleJson = """[[["Hello, ","你好，",null,null,1],["it is a great day.","今天天气真不错。",null,null,1]],null,"zh-CN"]"""
        assertEquals("Hello, it is a great day.", client.parseGoogleTranslateJson(googleJson))

        val myMemoryJson = """{"responseData":{"translatedText":"Hello, it's a lovely day today.","match":0.85},"responseStatus":200}"""
        assertEquals("Hello, it's a lovely day today.", client.parseMyMemoryJson(myMemoryJson))

        val myMemoryWarn = """{"responseData":{"translatedText":"MYMEMORY WARNING: YOU USED ALL AVAILABLE FREE TRANSLATIONS"}}"""
        assertNull(client.parseMyMemoryJson(myMemoryWarn))

        val openAiJson = """{"choices":[{"message":{"role":"assistant","content":"今天天气晴朗，心情格外舒畅。"}}]}"""
        assertEquals("今天天气晴朗，心情格外舒畅。", client.parseOpenAiChatResponse(openAiJson))
    }
}

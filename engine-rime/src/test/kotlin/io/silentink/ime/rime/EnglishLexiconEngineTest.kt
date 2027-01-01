package io.silentink.ime.rime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class EnglishLexiconEngineTest {

    @Test
    fun loadsBundled12kCocaLexiconAndRanksByRealFrequencyWithGlosses() {
        val engine = EnglishLexiconEngine()
        val assetFile = listOf(
            File("../app/src/main/assets/en_zh_gloss.tsv"),
            File("app/src/main/assets/en_zh_gloss.tsv"),
        ).firstOrNull { it.exists() }
        assertNotNull("Bundled en_zh_gloss.tsv must exist in app assets", assetFile)

        assetFile!!.inputStream().use { engine.loadFromStream(it) }
        assertTrue("Expected > 10,000 English entries, got ${engine.loadedEntryCount}", engine.loadedEntryCount > 10_000)

        // Frequency ranking: "ab" MUST suggest "about", "able", "ability", "above" (NOT alphabetical "abalone")
        val abCands = engine.decodeEnglish("ab", emptyList(), showGloss = true)
        assertEquals("about", abCands[0].text)
        assertTrue("Expected Chinese gloss on 'about'", abCands[0].comment.isNotEmpty())
        assertTrue("Expected 'able' in top 3 for 'ab', got ${abCands.take(4).map { it.text }}", abCands.take(3).any { it.text == "able" })
        assertTrue("Expected 'ability' in top 5 for 'ab'", abCands.take(5).any { it.text == "ability" })

        // IPA phonetic + full concise Chinese gloss for top 18dp strip
        val topGloss = engine.formatTopGloss("appreciate")
        assertTrue("Expected IPA + Chinese gloss for appreciate, got: $topGloss", topGloss.contains("/") && topGloss.contains("感激"))

        // Typo autocorrect with gloss & capitalization preserved
        val typo = engine.decodeEnglish("Appreicate", emptyList(), showGloss = true)
        assertEquals("Appreciate", typo.first().text)
        assertTrue("Expected gloss on typo candidate", typo.first().comment.contains("感激"))

        // English next-word Bigram associations with Chinese gloss
        val afterThank = engine.predictNextEnglishWords("thank", showGloss = true)
        assertEquals("you", afterThank.first().text)
        assertTrue(afterThank.first().comment.isNotEmpty())

        val afterLooking = engine.predictNextEnglishWords("looking", showGloss = true)
        assertEquals("forward", afterLooking.first().text)

        // Personal learned Bigram overrides built-in ranking
        val personal = engine.predictNextEnglishWords("deploy", learnedNextMap = mapOf("production" to 3), showGloss = true)
        assertEquals("production", personal.first().text)
    }

    @Test
    fun parsesYoudaoRareWordSuggestJsonCleanly() {
        val client = CloudPinyinClient()
        val raw = """{"result":{"msg":"success","code":200},"data":{"entries":[{"explain":"n. 意外发现美好事物的运气，机缘巧合","entry":"serendipity"}]}}"""
        val parsed = client.parseYoudaoSuggestGloss(raw, "serendipity")
        assertNotNull(parsed)
        assertTrue(parsed!!.second.contains("意外发现"))
        assertTrue(parsed.first.length in 1..4)
    }
}

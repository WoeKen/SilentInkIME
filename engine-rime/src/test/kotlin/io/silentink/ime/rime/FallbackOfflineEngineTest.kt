package io.silentink.ime.rime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FallbackOfflineEngineTest {

    @Test
    fun decodesLongSentenceSingleLetterAssociationsInitialsFuzzyAndLearning() {
        val engine = FallbackOfflineEngine()
        engine.addCustomEntries(mapOf("zdy" to listOf("自定义零审查短语")))

        val (custom, _) = engine.decode("zdy", InputSchema.PINYIN_26)
        assertTrue(custom.any { it.text == "自定义零审查短语" })

        // Long sentence Beam Viterbi: "nihaoshijie" -> "你好世界" (beats fragmented single chars!)
        val (sentence, _) = engine.decode("nihaoshijie", InputSchema.PINYIN_26)
        assertEquals("你好世界", sentence.first().text)

        // Spaced preedit formatting
        assertEquals("ni hao shi jie", engine.formatSpacedPreedit("nihaoshijie", InputSchema.PINYIN_26))

        // Single-letter smart Pinyin prediction
        val (singleW, _) = engine.decode("w", InputSchema.PINYIN_26)
        assertTrue(singleW.any { it.text == "我" })
        assertTrue(singleW.any { it.text == "我们" })

        // Next-word offline association
        val nextAfterToday = engine.predictNextWords("今天")
        assertTrue(nextAfterToday.any { it.text == "天气" })

        // Initials / 简拼
        val (initials, _) = engine.decode("nh", InputSchema.PINYIN_26)
        assertTrue(initials.any { it.text == "你好" })

        // Fuzzy Pinyin / 模糊音
        engine.fuzzyConfig = FuzzyPinyinConfig(enabled = true, zhZ = true)
        val (fuzzy, _) = engine.decode("zongwen", InputSchema.PINYIN_26)
        assertTrue(fuzzy.any { it.text == "中文" })

        // Partial prefix consumption / 续打
        val (partial, _) = engine.decode("nihaoyinsi", InputSchema.PINYIN_26)
        val nihaoCand = partial.firstOrNull { it.text == "你好" }
        assertTrue(nihaoCand != null)
        assertEquals(5, nihaoCand!!.consumedLength)

        // Opt-in local frequency learning
        engine.recordLearnedWord("ni", "逆")
        engine.recordLearnedWord("ni", "逆")
        val (learnedCands, _) = engine.decode("ni", InputSchema.PINYIN_26, applyLearnedBoost = true)
        assertEquals("逆", learnedCands.first().text)

        // Strictly ignored when incognito
        val (incognitoCands, _) = engine.decode("ni", InputSchema.PINYIN_26, applyLearnedBoost = false)
        assertEquals("你", incognitoCands.first().text)
    }

    @Test
    fun decodesExactAndTypoLongSentenceWithPartialPrefixUpFront() {
        val engine = FallbackOfflineEngine()

        // Exact long sentence: "nizhidaowozaiganma" -> "你知道我在干嘛" & "你知道我在干吗" + "你知道" prefix up front!
        val (exact, _) = engine.decode("nizhidaowozaiganma", InputSchema.PINYIN_26)
        assertEquals("你知道我在干嘛", exact[0].text)
        assertTrue("Top candidates must include 干吗 variant", exact.take(4).any { it.text == "你知道我在干吗" })
        assertTrue("Partial prefix 你知道 must appear within first 6 candidates", exact.take(6).any { it.text == "你知道" && it.consumedLength == 8 })

        // Fast-typing typo from real device screenshot: "nizhidaowozaigmma" -> recovers "你知道我在干嘛" / "你知道我在干吗"
        val (typoGmma, _) = engine.decode("nizhidaowozaigmma", InputSchema.PINYIN_26)
        assertTrue(
            "Typo nizhidaowozaigmma should recover 你知道我在干嘛/干吗, got: ${typoGmma.take(6).map { it.text }}",
            typoGmma.take(6).any { it.text == "你知道我在干嘛" || it.text == "你知道我在干吗" },
        )

        // Accidental double-tapped consonant: "nnihao" -> "你好"
        val (doubleN, _) = engine.decode("nnihao", InputSchema.PINYIN_26)
        assertTrue(
            "Double-tap nnihao should recover 你好, got: ${doubleN.take(5).map { it.text }}",
            doubleN.take(5).any { it.text == "你好" },
        )
    }

    @Test
    fun fullAlphabetRimeIceDictionaryCoversAToZEverydayPhrases() {
        // Runs against real bundled Rime Ice dicts when present (local + CI after asset fetch)
        val rimeDir = java.io.File("../app/src/main/assets/rime")
        if (!java.io.File(rimeDir, "cn_dicts/base.dict.yaml").exists()) return

        val tempDir = kotlin.io.path.createTempDirectory("silentink_dict_test").toFile()
        try {
            val cnDir = java.io.File(tempDir, "cn_dicts").apply { mkdirs() }
            java.io.File(rimeDir, "cn_dicts/8105.dict.yaml").copyTo(java.io.File(cnDir, "8105.dict.yaml"))
            java.io.File(rimeDir, "cn_dicts/base.dict.yaml").copyTo(java.io.File(cnDir, "base.dict.yaml"))

            val engine = FallbackOfflineEngine()
            engine.loadBundledRimeIceDictsAsyncSafe(tempDir, forceRebuildCache = true)
            assertTrue("Should load > 200,000 A-Z words, loaded: ${engine.loadedWordCount}", engine.loadedWordCount > 200_000)

            // Verify H-Z everyday phrases that were previously cut off!
            val expectedExact = mapOf(
                "zhidao" to "知道",
                "wozai" to "我在",
                "ganma" to "干嘛",
                "zenmele" to "怎么了",
                "meiguanxi" to "没关系",
                "shurufa" to "输入法",
                "sushe" to "宿舍",
                "pengyouquan" to "朋友圈",
                "mingtianjian" to "明天见",
                "shuijiao" to "睡觉",
                "taihaole" to "太好了",
            )
            for ((py, expected) in expectedExact) {
                val (cands, _) = engine.decode(py, InputSchema.PINYIN_26)
                assertTrue(
                    "Full A-Z dict missing '$expected' for '$py', top=${cands.take(5).map { it.text }}",
                    cands.take(5).any { it.text == expected },
                )
            }

            // Full sentence test on real Rime Ice weights
            val (sent, _) = engine.decode("nizhidaowozaiganma", InputSchema.PINYIN_26)
            assertTrue(
                "Real Rime Ice should decode nizhidaowozaiganma to 你知道我在干嘛/干吗, got: ${sent.take(5).map { it.text }}",
                sent.take(3).any { it.text == "你知道我在干嘛" || it.text == "你知道我在干吗" },
            )
            val (typo, _) = engine.decode("nizhidaowozaigmma", InputSchema.PINYIN_26)
            assertTrue(
                "Real Rime Ice should recover nizhidaowozaigmma to 你知道我在干嘛/干吗, got: ${typo.take(5).map { it.text }}",
                typo.take(5).any { it.text == "你知道我在干嘛" || it.text == "你知道我在干吗" },
            )

            // Sogou-parity tests: transposition typo, QWERTY neighbor typo, T9 sentence, mixed English, dynamic date, Emoji
            val (transposed, _) = engine.decode("nhiao", InputSchema.PINYIN_26)
            assertTrue("Transposition nhiao -> 你好", transposed.take(4).any { it.text == "你好" })

            val (neighbor, _) = engine.decode("nizhidap", InputSchema.PINYIN_26)
            assertTrue("Neighbor typo nizhidap -> 你知道", neighbor.take(4).any { it.text == "你知道" })

            val (t9Sentence, t9Syls) = engine.decode("64426", InputSchema.PINYIN_T9)
            assertTrue("T9 64426 -> 你好, got: ${t9Sentence.take(5).map { it.text }}", t9Sentence.take(5).any { it.text == "你好" })
            assertTrue("T9 sidebar syllables should include ni", t9Syls.contains("ni"))

            val (t9Zhidao, _) = engine.decode("944326", InputSchema.PINYIN_T9)
            assertTrue("T9 944326 -> 知道, got: ${t9Zhidao.take(5).map { it.text }}", t9Zhidao.take(5).any { it.text == "知道" })

            val (dateCands, _) = engine.decode("rq", InputSchema.PINYIN_26)
            assertTrue("Dynamic local date for rq", dateCands.any { it.text.contains("年") && it.text.contains("月") && it.text.contains("日") })

            val (emojiCands, _) = engine.decode("kaixin", InputSchema.PINYIN_26)
            assertTrue("Offline emoji for kaixin", emojiCands.any { it.text == "😄" })

            val (enMix, _) = engine.decode("github", InputSchema.PINYIN_26)
            assertTrue("Curated mixed English GitHub", enMix.any { it.text == "GitHub" })

            // Comprehensive Idiom (成语) maturity tests:
            // 1. Long 15-17 letter idioms inside sentences (previously broken by maxSpan=14!)
            val (idiomLong1, _) = engine.decode("zhunizhengzhengrishang", InputSchema.PINYIN_26)
            assertEquals("祝你蒸蒸日上", idiomLong1.first().text)
            val (idiomLong2, _) = engine.decode("guangmingzhengda", InputSchema.PINYIN_26)
            assertEquals("光明正大", idiomLong2.first().text)
            val (idiomLong3, _) = engine.decode("jinshangtianhua", InputSchema.PINYIN_26)
            assertEquals("锦上添花", idiomLong3.first().text)

            // 2. 4-letter idiom initials (简拼) ranked #1 (previously missing or beaten by 2+2 fragments!)
            val idiomInitials = mapOf(
                "yffs" to "一帆风顺",
                "hstz" to "画蛇添足",
                "szdt" to "守株待兔",
                "whcl" to "卧虎藏龙",
                "bgsy" to "杯弓蛇影",
                "kzqj" to "刻舟求剑",
                "zlwm" to "指鹿为马",
                "pfcz" to "破釜沉舟",
            )
            for ((code, expected) in idiomInitials) {
                val (cands, _) = engine.decode(code, InputSchema.PINYIN_26)
                assertTrue(
                    "Idiom initial '$code' should surface '$expected' in top 3, got: ${cands.take(5).map { it.text }}",
                    cands.take(3).any { it.text == expected },
                )
            }

            // 3. Mixed idiom shorthand (半全拼+半简拼)
            val (mix1, _) = engine.decode("yifanfs", InputSchema.PINYIN_26)
            assertTrue("Mixed shorthand yifanfs -> 一帆风顺, got: ${mix1.take(4).map { it.text }}", mix1.take(3).any { it.text == "一帆风顺" })
            val (mix2, _) = engine.decode("huashetz", InputSchema.PINYIN_26)
            assertTrue("Mixed shorthand huashetz -> 画蛇添足, got: ${mix2.take(4).map { it.text }}", mix2.take(3).any { it.text == "画蛇添足" })
            val (mix3, _) = engine.decode("guangmingzd", InputSchema.PINYIN_26)
            assertTrue("Mixed shorthand guangmingzd -> 光明正大, got: ${mix3.take(4).map { it.text }}", mix3.take(3).any { it.text == "光明正大" })

            // 4. 2-char prefix auto-completion to full 4-char idiom
            val (pref1, _) = engine.decode("huashe", InputSchema.PINYIN_26)
            assertTrue("Prefix huashe should auto-suggest 画蛇添足, got: ${pref1.take(5).map { it.text }}", pref1.take(5).any { it.text == "画蛇添足" })
            val (pref2, _) = engine.decode("shouzhu", InputSchema.PINYIN_26)
            assertTrue("Prefix shouzhu should auto-suggest 守株待兔, got: ${pref2.take(5).map { it.text }}", pref2.take(5).any { it.text == "守株待兔" })

            // 5. Literary/folk 5-8 char sayings, cross-commit context boost & deep next-word association
            val (laosou, _) = engine.decode("laosouxiwantong", InputSchema.PINYIN_26)
            assertEquals("老叟戏顽童", laosou.first().text)

            val (laosouInit, _) = engine.decode("lsxwt", InputSchema.PINYIN_26)
            assertTrue("Initials lsxwt -> 老叟戏顽童", laosouInit.take(3).any { it.text == "老叟戏顽童" })

            val nextAfterLaosou = engine.predictNextWords("老叟")
            assertTrue("Next-word after 老叟 -> 戏顽童", nextAfterLaosou.any { it.text == "戏顽童" })

            val (ctxBoosted, _) = engine.decode("xiwantong", InputSchema.PINYIN_26, prevContext = "老叟")
            assertEquals("戏顽童", ctxBoosted.first().text)

            val (verse, _) = engine.decode("shanchongshuifuyiwulu", InputSchema.PINYIN_26)
            assertEquals("山重水复疑无路", verse.first().text)

            val nextAfterVerse = engine.predictNextWords("山重水复")
            assertTrue("Next-word after 山重水复 -> 疑无路", nextAfterVerse.any { it.text == "疑无路" })

            val nextAfterNizai = engine.predictNextWords("你在")
            assertTrue("Next-word after 你在 -> 干嘛", nextAfterNizai.any { it.text == "干嘛" })

            // 6. v2.0.0 Smart Typo Repair v2 (cleanly-segmentable fast-typing slips)
            val (typoSheme, _) = engine.decode("sheme", InputSchema.PINYIN_26)
            assertTrue("Typo sheme -> 什么, got: ${typoSheme.take(4).map { it.text }}", typoSheme.take(3).any { it.text == "什么" })

            val (typoZidao, _) = engine.decode("zidao", InputSchema.PINYIN_26)
            assertTrue("Typo zidao -> 知道, got: ${typoZidao.take(4).map { it.text }}", typoZidao.take(3).any { it.text == "知道" })

            val (typoInline, _) = engine.decode("nizaisheme", InputSchema.PINYIN_26)
            assertTrue("Inline typo nizaisheme -> 你在什么, got: ${typoInline.take(5).map { it.text }}", typoInline.take(4).any { it.text == "你在什么" })

            // 7. v2.0.0 Statistical Bigram LM long sentence offline decoding (>25 letters)
            val (longDinner, _) = engine.decode("jintianwanshangquchihuoguo", InputSchema.PINYIN_26)
            assertEquals("今天晚上去吃火锅", longDinner.first().text)

            // 8. v2.0.0 Forget wrongly learned word
            engine.recordLearnedWord("nihao", "错词测试")
            assertTrue(engine.decode("nihao", InputSchema.PINYIN_26).first.any { it.text == "错词测试" })
            assertTrue(engine.forgetLearnedWord("错词测试"))
            assertTrue(engine.decode("nihao", InputSchema.PINYIN_26).first.none { it.text == "错词测试" })

            // 9. v2.1.0 Seamless Mixed Chinese-English sentences
            val (mixCnEn1, _) = engine.decode("woqugithubkanyixia", InputSchema.PINYIN_26)
            assertEquals("我去GitHub看一下", mixCnEn1.first().text)
            val (mixCnEn2, _) = engine.decode("wodeiphone", InputSchema.PINYIN_26)
            assertEquals("我的iPhone", mixCnEn2.first().text)
            val (mixCnEn3, _) = engine.decode("kaigewifi", InputSchema.PINYIN_26)
            assertEquals("开个WiFi", mixCnEn3.first().text)

            // 10. v2.1.0 Spatial touch border neighbor correction (e.g. "nijao" with border alt 'h' -> "你好", "bihao" with 'n' -> "你好")
            val (spatial1, _) = engine.decode("nijao", InputSchema.PINYIN_26, altChars = listOf(null, null, 'h', null, null))
            assertEquals("你好", spatial1.first().text)
            val (spatial2, _) = engine.decode("bihao", InputSchema.PINYIN_26, altChars = listOf('n', null, null, null, null))
            assertTrue("Spatial border bihao(n) -> 你好, got: ${spatial2.take(3).map { it.text }}", spatial2.take(2).any { it.text == "你好" })

            // 11. v2.1.0 Personal Bigram Self-Learning (adapts next-word associations to user's own habits!)
            engine.recordLearnedBigram("宿舍", "断网了")
            engine.recordLearnedBigram("宿舍", "断网了")
            val personalNext = engine.predictNextWords("宿舍", applyLearnedBoost = true)
            assertEquals("断网了", personalNext.first().text)
            val incognitoNext = engine.predictNextWords("宿舍", applyLearnedBoost = false)
            assertTrue("Incognito must ignore personal bigrams", incognitoNext.none { it.text == "断网了" })

            // 12. v2.1.0 T9 9-key cloud pinyin query resolution + Bigram context parity
            val t9CloudPy = engine.resolveCloudPinyinQuery("64426", InputSchema.PINYIN_T9, null)
            assertEquals("nihao", t9CloudPy)
            val (t9Ctx, _) = engine.decode("949268664", InputSchema.PINYIN_T9, prevContext = "老叟")
            assertTrue("T9 with context 老叟 -> 戏顽童, got: ${t9Ctx.take(5).map { it.text }}", t9Ctx.take(5).any { it.text == "戏顽童" })

            // 13. v2.3.0 English frequency-ranked completion, typo autocorrect & capitalization preservation
            val (enTypo1, _) = engine.decode("teh", InputSchema.ENGLISH_CODING)
            assertEquals("the", enTypo1.first().text)
            val (enTypo2, _) = engine.decode("Recieve", InputSchema.ENGLISH_CODING)
            assertEquals("Receive", enTypo2.first().text)
            val (enSwap, _) = engine.decode("helo", InputSchema.ENGLISH_CODING)
            assertEquals("hello", enSwap.first().text)

            // 14. v2.3.5 Explicit syllable separator (') for ambiguous pinyin & T9 (e.g. xi'an -> 西安, not 先)
            val (xianSep, _) = engine.decode("xi'an", InputSchema.PINYIN_26)
            assertEquals("西安", xianSep.first().text)
            assertEquals("xi'an", engine.formatSpacedPreedit("xi'an", InputSchema.PINYIN_26))
            assertEquals("xi'an", engine.resolveCloudPinyinQuery("xi'an", InputSchema.PINYIN_26, null))
            assertEquals("xi'an", CloudPinyinClient.sanitizePinyinWithSeparator("xi'an"))
            assertEquals("xi'an", CloudPinyinClient.sanitizePinyinWithSeparator("xi'an'"))
            val (t9Sep, _) = engine.decode("94'26", InputSchema.PINYIN_T9)
            assertTrue("T9 94'26 should contain 西安, got: ${t9Sep.take(6).map { it.text }}", t9Sep.take(6).any { it.text == "西安" })

            // 15. v2.4.3 Mixed full+initial fuzzy long sentences (e.g. wozdaonizgm -> 我知道你在干什么 / 我知道你在干嘛)
            val (fuzzy1, _) = engine.decode("wozdaonizgm", InputSchema.PINYIN_26)
            assertTrue(
                "wozdaonizgm should surface 我知道你在干什么 in top 3, got: ${fuzzy1.take(5).map { it.text }}",
                fuzzy1.take(3).any { it.text == "我知道你在干什么" },
            )
            assertTrue(
                "wozdaonizgm should also surface 我知道你在干嘛 in top 3, got: ${fuzzy1.take(5).map { it.text }}",
                fuzzy1.take(3).any { it.text == "我知道你在干嘛" },
            )
            val (fuzzy2, _) = engine.decode("wozdaonizgsm", InputSchema.PINYIN_26)
            assertEquals("我知道你在干什么", fuzzy2.first().text)
            val (fuzzy3, _) = engine.decode("woxzaichif", InputSchema.PINYIN_26)
            assertTrue(
                "woxzaichif should surface 我现在吃饭 in top 3, got: ${fuzzy3.take(5).map { it.text }}",
                fuzzy3.take(3).any { it.text == "我现在吃饭" },
            )
            val (fuzzy3b, _) = engine.decode("woxzaizchif", InputSchema.PINYIN_26)
            assertTrue(
                "woxzaizchif should surface 我想在这吃饭 or 我现在在吃饭 in top 3, got: ${fuzzy3b.take(5).map { it.text }}",
                fuzzy3b.take(3).any { it.text == "我想在这吃饭" || it.text == "我现在在吃饭" },
            )
            val (fuzzy4, _) = engine.decode("nijtianmyousj", InputSchema.PINYIN_26)
            assertTrue(
                "nijtianmyousj should surface 你今天没有时间 in top 3, got: ${fuzzy4.take(5).map { it.text }}",
                fuzzy4.take(3).any { it.text == "你今天没有时间" },
            )
            val (fuzzy4b, _) = engine.decode("njtianmyousj", InputSchema.PINYIN_26)
            assertTrue(
                "njtianmyousj should surface 那几天没有时间 or 你今天没有时间 in top 3, got: ${fuzzy4b.take(5).map { it.text }}",
                fuzzy4b.take(3).any { it.text == "那几天没有时间" || it.text == "你今天没有时间" },
            )
            val (fuzzy5, _) = engine.decode("wbzdaotazgm", InputSchema.PINYIN_26)
            assertTrue(
                "wbzdaotazgm should surface 我不知道他在干什么/干嘛 in top 3, got: ${fuzzy5.take(5).map { it.text }}",
                fuzzy5.take(3).any { it.text == "我不知道他在干什么" || it.text == "我不知道他在干嘛" },
            )
            assertEquals(
                "wozhidaonizaiganshenme",
                engine.resolveExpandedCloudFallbackQuery("wozdaonizgm", InputSchema.PINYIN_26),
            )
        } finally {
            tempDir.deleteRecursively()
        }
    }
}

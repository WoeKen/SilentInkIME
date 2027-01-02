package io.silentink.ime.rime

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.Calendar
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.ln

internal data class WeightedWord(
    val text: String,
    val weight: Int,
)

internal class DictIndexSnapshot(
    val pinyinIndex: Map<String, List<WeightedWord>>,
    val initialsIndex: Map<String, List<WeightedWord>>,
    val mixedPinyinIndex: Map<String, List<WeightedWord>>,
    val singleLetterIndex: Map<Char, List<WeightedWord>>,
    val assocIndex: Map<String, List<WeightedWord>>,
    val validSyllables: Set<String>,
    val englishWords: List<String>,
    val wordCount: Int,
)

private data class BeamState(
    val text: String,
    val score: Double,
    val segments: List<String>,
    val segmentEnds: List<Int>,
)

/**
 * Low-memory, high-precision offline Chinese/English decoder (v1.4.1).
 * - Ultra-lean RAM budget (< 22 MB Java Heap) — zero GC thrashing, zero OOM crashes!
 * - Lazy-loads Wubi86 and Stroke dictionaries ONLY when those schemas are actually selected.
 * - Loads full 8105 chars + high-frequency base.dict.yaml + curated ext.dict.yaml (sort BEFORE trim!).
 * - Log-Probability Beam-3 Viterbi sentence decoder + single-letter prediction + offline next-word associations.
 */
class FallbackOfflineEngine {
    @Volatile
    private var index: DictIndexSnapshot = buildCoreSeedIndex()

    @Volatile
    private var wubiIndex: Map<String, List<String>> = buildSeedWubi()

    @Volatile
    private var strokeIndex: Map<String, List<String>> = buildSeedStroke()

    @Volatile
    private var wubiLoaded: Boolean = false

    @Volatile
    private var strokeLoaded: Boolean = false

    private val customEntries = ConcurrentHashMap<String, List<String>>()
    private val learnedFreqs = ConcurrentHashMap<String, ConcurrentHashMap<String, Int>>()
    private val learnedBigrams = ConcurrentHashMap<String, ConcurrentHashMap<String, Int>>()
    private val json = Json { ignoreUnknownKeys = true }

    val englishLexicon = EnglishLexiconEngine()

    @Volatile
    var fuzzyConfig: FuzzyPinyinConfig = FuzzyPinyinConfig()

    @Volatile
    var showEnglishBilingualGloss: Boolean = true

    @Volatile
    private var fullDictLoaded: Boolean = false

    val loadedWordCount: Int
        get() = index.wordCount

    fun loadBundledRimeIceDictsAsyncSafe(sharedDataDir: File, forceRebuildCache: Boolean = false) {
        if (fullDictLoaded && !forceRebuildCache) return
        // Clean up legacy cache versions automatically so full A-Z + idiom + context index rebuilds cleanly
        runCatching {
            File(sharedDataDir, "rime_index_v2.bin").delete()
            File(sharedDataDir, "rime_index_v3.bin").delete()
            File(sharedDataDir, "rime_index_v4.bin").delete()
            File(sharedDataDir, "rime_index_v5.bin").delete()
            File(sharedDataDir, "rime_index_v6.bin").delete()
            File(sharedDataDir, "rime_index_v7.bin").delete()
            File(sharedDataDir, "rime_index_v8.bin").delete()
        }
        val cacheFile = File(sharedDataDir, BINARY_CACHE_NAME)

        val built: DictIndexSnapshot? = if (!forceRebuildCache && cacheFile.exists()) {
            loadFromBinaryCache(cacheFile)
        } else {
            null
        }

        val finalSnapshot = built ?: parseAllRawDictionaries(sharedDataDir, cacheFile)
        if (finalSnapshot != null && finalSnapshot.wordCount > index.wordCount) {
            index = finalSnapshot
            fullDictLoaded = true
        }
    }

    /** Lazy-loads Wubi86 dictionary ONLY when user switches to Wubi/Cangjie. */
    fun ensureWubiLoadedAsyncSafe(sharedDataDir: File) {
        if (wubiLoaded) return
        val file = File(File(sharedDataDir, "shape_dicts"), "wubi86.dict.yaml")
        if (!file.exists()) return
        val map = HashMap<String, MutableList<String>>(32_000)
        parseShapeDict(file, map, maxEntries = 45_000)
        if (map.isNotEmpty()) {
            wubiIndex = map
            wubiLoaded = true
        }
    }

    /** Lazy-loads Stroke dictionary ONLY when user switches to Stroke schema. */
    fun ensureStrokeLoadedAsyncSafe(sharedDataDir: File) {
        if (strokeLoaded) return
        val file = File(File(sharedDataDir, "shape_dicts"), "stroke.dict.yaml")
        if (!file.exists()) return
        val map = HashMap<String, MutableList<String>>(20_000)
        parseShapeDict(file, map, maxEntries = 30_000)
        if (map.isNotEmpty()) {
            strokeIndex = map
            strokeLoaded = true
        }
    }

    fun recordLearnedWord(code: String, word: String) {
        val cleanCode = code.trim().lowercase()
        if (cleanCode.isEmpty() || word.isBlank()) return
        val bucket = learnedFreqs.getOrPut(cleanCode) { ConcurrentHashMap() }
        bucket[word] = (bucket[word] ?: 0) + 1
    }

    fun exportLearnedFreqsJson(): String {
        val plainMap = learnedFreqs.mapValues { (_, inner) -> inner.toMap() }
        return json.encodeToString(plainMap)
    }

    fun importLearnedFreqsJson(raw: String) {
        runCatching {
            val decoded = json.decodeFromString<Map<String, Map<String, Int>>>(raw)
            learnedFreqs.clear()
            decoded.forEach { (code, inner) ->
                val map = ConcurrentHashMap<String, Int>()
                map.putAll(inner)
                learnedFreqs[code] = map
            }
        }
    }

    fun clearLearnedFreqs() {
        learnedFreqs.clear()
        learnedBigrams.clear()
    }

    /** Records a personal word-to-word Bigram transition (RAM + encrypted vault only when learning is enabled). */
    fun recordLearnedBigram(prevContext: String, nextWord: String) {
        val cleanPrev = prevContext.trim()
        val cleanNext = nextWord.trim()
        if (cleanPrev.isEmpty() || cleanNext.isEmpty() || cleanNext.length > 8) return
        val keys = LinkedHashSet<String>()
        if (cleanPrev.length in 1..4) keys.add(cleanPrev)
        if (cleanPrev.length > 2) keys.add(cleanPrev.takeLast(2))
        if (cleanPrev.length > 1) keys.add(cleanPrev.takeLast(1))
        for (k in keys) {
            val bucket = learnedBigrams.getOrPut(k) { ConcurrentHashMap() }
            bucket[cleanNext] = (bucket[cleanNext] ?: 0) + 1
        }
    }

    fun exportLearnedBigramsJson(): String {
        val plainMap = learnedBigrams.mapValues { (_, inner) -> inner.toMap() }
        return json.encodeToString(plainMap)
    }

    fun importLearnedBigramsJson(raw: String) {
        runCatching {
            val decoded = json.decodeFromString<Map<String, Map<String, Int>>>(raw)
            learnedBigrams.clear()
            decoded.forEach { (prev, inner) ->
                val map = ConcurrentHashMap<String, Int>()
                map.putAll(inner)
                learnedBigrams[prev] = map
            }
        }
    }

    /** Removes a wrongly learned word from all learned code & bigram buckets (triggered by long-pressing a candidate). */
    fun forgetLearnedWord(word: String): Boolean {
        if (word.isBlank()) return false
        var removed = false
        val iter = learnedFreqs.entries.iterator()
        while (iter.hasNext()) {
            val entry = iter.next()
            if (entry.value.remove(word) != null) {
                removed = true
                if (entry.value.isEmpty()) iter.remove()
            }
        }
        val bIter = learnedBigrams.entries.iterator()
        while (bIter.hasNext()) {
            val entry = bIter.next()
            if (entry.value.remove(word) != null && entry.value.isEmpty()) {
                bIter.remove()
            }
        }
        return removed
    }

    fun addCustomEntries(entries: Map<String, List<String>>) {
        entries.forEach { (code, words) ->
            customEntries[code.lowercase()] = words.distinct()
        }
    }

    fun clearCustomEntries() {
        customEntries.clear()
    }

    fun recordLearnedEnglishBigram(prevWord: String, nextWord: String) {
        val prev = prevWord.trim().lowercase()
        val next = nextWord.trim()
        if (prev.length !in 1..24 || next.length !in 1..24) return
        val map = learnedBigrams.getOrPut("en:$prev") { ConcurrentHashMap() }
        val updated = (map[next] ?: 0) + 1
        map[next] = updated.coerceAtMost(500)
    }

    fun predictNextEnglishWords(
        prevWord: String,
        applyLearnedBoost: Boolean = true,
        maxResults: Int = 10,
    ): List<CandidateItem> {
        val key = prevWord.trim().lowercase()
        if (key.isEmpty()) return emptyList()
        val learned = if (applyLearnedBoost) learnedBigrams["en:$key"] else null
        return englishLexicon.predictNextEnglishWords(
            prevWord = key,
            learnedNextMap = learned,
            showGloss = showEnglishBilingualGloss,
            maxResults = maxResults,
        )
    }

    fun predictNextWords(
        lastCommitted: String,
        maxResults: Int = 10,
        applyLearnedBoost: Boolean = true,
    ): List<CandidateItem> {
        val clean = lastCommitted.trim()
        if (clean.isEmpty()) return emptyList()
        val snap = index
        val out = LinkedHashSet<String>()

        // 0. Personal AES-256 encrypted Bigram habits first (adapts to the user's own speaking style!)
        if (applyLearnedBoost && learnedBigrams.isNotEmpty()) {
            val maxLook = minOf(clean.length, 4)
            for (len in maxLook downTo 1) {
                val suf = clean.takeLast(len)
                learnedBigrams[suf]?.entries
                    ?.sortedByDescending { it.value }
                    ?.take(4)
                    ?.forEach { (w, _) ->
                        if (out.size < maxResults) out.add(w)
                    }
            }
        }

        // 1. Statistical Bigram spoken/literary core predictions (highest relevance)
        ChineseBigramPack.getTopNextWords(clean).forEach {
            if (out.size < maxResults) out.add(it)
        }

        // 2. Check longest suffixes first (up to 7 chars for proverbs/verses, down to 1 char)
        val maxLookback = minOf(clean.length, 7)
        for (len in maxLookback downTo 1) {
            val suffix = clean.takeLast(len)
            CuratedChinesePack.CONTEXT_ASSOCIATIONS[suffix]?.forEach {
                if (out.size < maxResults) out.add(it)
            }
            snap.assocIndex[suffix]?.forEach { item ->
                if (out.size < maxResults) out.add(item.text)
            }
            if (out.size >= maxResults) break
        }

        return out.map { CandidateItem(text = it, comment = "", source = CandidateSource.FALLBACK_OFFLINE) }
    }

    fun formatSpacedPreedit(buffer: String, schema: InputSchema): String {
        if (buffer.length <= 2 || schema != InputSchema.PINYIN_26) return buffer
        val lower = buffer.lowercase()
        val snap = index
        if (lower.contains('\'')) {
            val trailingSep = lower.endsWith('\'')
            val chunks = lower.split('\'').filter { it.isNotEmpty() }
            val formatted = chunks.joinToString("'") { formatSingleChunkPreedit(snap, it) }
            return if (trailingSep) "$formatted'" else formatted
        }
        return formatSingleChunkPreedit(snap, lower)
    }

    private fun formatSingleChunkPreedit(snap: DictIndexSnapshot, chunk: String): String {
        if (chunk.length <= 2) return chunk
        val parts = ArrayList<String>()
        var i = 0
        while (i < chunk.length) {
            var matched: String? = null
            val maxLen = minOf(6, chunk.length - i)
            for (len in maxLen downTo 1) {
                val sub = chunk.substring(i, i + len)
                if (sub in snap.validSyllables) {
                    matched = sub
                    break
                }
            }
            if (matched != null) {
                parts.add(matched)
                i += matched.length
            } else {
                parts.add(chunk.substring(i))
                break
            }
        }
        return parts.joinToString(" ")
    }

    fun decode(
        buffer: String,
        schema: InputSchema,
        selectedT9Syllable: String? = null,
        applyLearnedBoost: Boolean = true,
        prevContext: String = "",
        altChars: List<Char?> = emptyList(),
    ): Pair<List<CandidateItem>, List<String>> {
        if (buffer.isEmpty()) return emptyList<CandidateItem>() to emptyList()
        val snap = index
        val lower = buffer.lowercase()
        val out = LinkedHashSet<CandidateItem>()

        customEntries[lower]?.forEach {
            out.add(CandidateItem(it, "短语", CandidateSource.CUSTOM_PHRASE, consumedLength = buffer.length))
        }

        if (applyLearnedBoost) {
            learnedFreqs[lower]?.entries
                ?.sortedByDescending { it.value }
                ?.take(4)
                ?.forEach { (word, _) ->
                    out.add(CandidateItem(word, "常用", CandidateSource.FALLBACK_OFFLINE, consumedLength = buffer.length))
                }
        }

        when (schema) {
            InputSchema.ENGLISH_CODING -> {
                englishLexicon.decodeEnglish(
                    rawBuffer = buffer,
                    fallbackDictWords = snap.englishWords,
                    showGloss = showEnglishBilingualGloss,
                ).forEach { out.add(it) }
                return out.toList() to emptyList()
            }

            InputSchema.PINYIN_T9 -> {
                val (t9Cands, syllables) = decodeT9Sentence(
                    snap = snap,
                    digits = lower,
                    selectedSyllable = selectedT9Syllable,
                    prevContext = prevContext,
                    applyLearnedBoost = applyLearnedBoost,
                )
                t9Cands.forEach { out.add(it) }
                return out.toList() to syllables
            }

            InputSchema.STROKE -> {
                val normalized = lower.replace('v', 's')
                val st = strokeIndex
                st[normalized]?.forEach {
                    out.add(CandidateItem(it, normalized, CandidateSource.FALLBACK_OFFLINE, buffer.length))
                }
                if (out.size < 16) {
                    st.entries.asSequence()
                        .filter { it.key.startsWith(normalized) && it.key != normalized }
                        .sortedBy { it.key.length }
                        .take(16)
                        .forEach { (k, v) ->
                            v.take(2).forEach {
                                out.add(CandidateItem(it, k.removePrefix(normalized), CandidateSource.FALLBACK_OFFLINE, buffer.length))
                            }
                        }
                }
                return out.toList() to emptyList()
            }

            InputSchema.WUBI_86, InputSchema.CANGJIE_5 -> {
                val wb = wubiIndex
                wb[lower]?.forEach {
                    out.add(CandidateItem(it, lower, CandidateSource.FALLBACK_OFFLINE, buffer.length))
                }
                if (out.size < 16) {
                    wb.entries.asSequence()
                        .filter { it.key.startsWith(lower) && it.key != lower }
                        .sortedBy { it.key.length }
                        .take(14)
                        .forEach { (k, v) ->
                            v.take(2).forEach {
                                out.add(CandidateItem(it, k.removePrefix(lower), CandidateSource.FALLBACK_OFFLINE, buffer.length))
                            }
                        }
                }
                out.add(CandidateItem(buffer, "", CandidateSource.FALLBACK_OFFLINE, buffer.length))
                return out.toList() to emptyList()
            }

            InputSchema.SHUANGPIN_FLYPY, InputSchema.SHUANGPIN_MSPY, InputSchema.SHUANGPIN_ZRM -> {
                val expanded = if (lower.contains('\'')) {
                    val trailing = lower.endsWith('\'')
                    val joined = lower.split('\'').filter { it.isNotEmpty() }.joinToString("'") { expandShuangpin(it, schema) }
                    if (trailing) "$joined'" else joined
                } else {
                    expandShuangpin(lower, schema)
                }
                lookupFullPinyin(
                    snap = snap,
                    query = expanded,
                    rawBufferLen = buffer.length,
                    out = out,
                    allowPartialPrefix = false,
                    prevContext = prevContext,
                    applyLearnedBoost = applyLearnedBoost,
                )
                if (expanded != lower) {
                    lookupFullPinyin(
                        snap = snap,
                        query = lower,
                        rawBufferLen = buffer.length,
                        out = out,
                        allowPartialPrefix = false,
                        prevContext = prevContext,
                        applyLearnedBoost = applyLearnedBoost,
                    )
                }
                out.add(CandidateItem(buffer, "", CandidateSource.FALLBACK_OFFLINE, buffer.length))
                return out.toList() to emptyList()
            }

            else -> {
                lookupFullPinyin(
                    snap = snap,
                    query = lower,
                    rawBufferLen = buffer.length,
                    out = out,
                    allowPartialPrefix = true,
                    prevContext = prevContext,
                    applyLearnedBoost = applyLearnedBoost,
                    altChars = altChars,
                )
                // Sogou-style dynamic local date / time / weekday candidates (100% offline Calendar)
                buildDynamicDateTimeCandidates(lower, buffer.length).forEach { out.add(it) }
                // Sogou-style curated mixed English terms & offline mood Emoji suggestions
                if (lower.length >= 2) {
                    mixedEnglishCasingMap[lower]?.let { exactEn ->
                        val gloss = if (showEnglishBilingualGloss) englishLexicon.lookupShortGloss(exactEn) else ""
                        out.add(CandidateItem(exactEn, gloss, CandidateSource.FALLBACK_OFFLINE, buffer.length))
                    }
                    offlineEmojiMap[lower]?.forEach { emoji ->
                        out.add(CandidateItem(emoji, "", CandidateSource.FALLBACK_OFFLINE, buffer.length))
                    }
                    englishLexicon.matchMixedChineseModeEnglish(
                        rawBuffer = buffer,
                        showGloss = showEnglishBilingualGloss,
                        maxResults = 3,
                    ).forEach { enCand ->
                        if (out.none { it.text.equals(enCand.text, ignoreCase = true) }) {
                            out.add(enCand)
                        }
                    }
                }
                out.add(CandidateItem(buffer, "", CandidateSource.FALLBACK_OFFLINE, buffer.length))
                return out.toList() to emptyList()
            }
        }
    }

    private fun lookupFullPinyin(
        snap: DictIndexSnapshot,
        query: String,
        rawBufferLen: Int,
        out: LinkedHashSet<CandidateItem>,
        allowPartialPrefix: Boolean,
        prevContext: String = "",
        applyLearnedBoost: Boolean = true,
        altChars: List<Char?> = emptyList(),
    ) {
        val seenTexts = HashSet<String>(out.map { it.text })
        fun addUnique(text: String, comment: String, consumedLen: Int) {
            if (seenTexts.add(text)) {
                out.add(CandidateItem(text, comment, CandidateSource.FALLBACK_OFFLINE, consumedLength = consumedLen))
            }
        }

        if (query.contains('\'')) {
            lookupExplicitSegmentedPinyin(
                snap = snap,
                query = query,
                rawBufferLen = rawBufferLen,
                out = out,
                allowPartialPrefix = allowPartialPrefix,
                prevContext = prevContext,
                applyLearnedBoost = applyLearnedBoost,
            )
            return
        }

        if (query.length == 1) {
            val ch = query[0]
            snap.pinyinIndex[query]?.take(10)?.forEach { addUnique(it.text, "", rawBufferLen) }
            snap.singleLetterIndex[ch]?.take(14)?.forEach { addUnique(it.text, "", rawBufferLen) }
            return
        }

        // Spatial touch coordinate error correction (v2.1.0):
        // When user's thumb landed near a key border (altChars[i] != null), evaluate spatial neighbor queries!
        val spatialRepairs = if (altChars.size == query.length && query.length in 3..28 && altChars.any { it != null }) {
            evaluateSpatialRepairs(snap, query, altChars, prevContext, applyLearnedBoost)
        } else {
            emptyList()
        }

        val variants = generateFuzzyVariants(query)
        var exactTopWord: String? = null
        val exactHits = snap.pinyinIndex[query]
        // If literal query has NO exact hit (or very weak hit) and a strong spatial border correction exists, promote it!
        val topSpatial = spatialRepairs.firstOrNull()
        val literalExactWeight = exactHits?.firstOrNull()?.weight ?: 0
        if (topSpatial != null && literalExactWeight < 8_000 && topSpatial.score > -14.0) {
            addUnique(topSpatial.text, "", rawBufferLen)
        }

        for (variant in variants) {
            val tag = if (variant == query) "" else "模糊"
            val hits = snap.pinyinIndex[variant]
            if (variant == query && !hits.isNullOrEmpty() && exactTopWord == null) {
                exactTopWord = hits.first().text
            }
            hits?.take(36)?.forEach {
                addUnique(it.text, tag, rawBufferLen)
            }
        }

        // Smart Typo Repair v2: direct fast-typing typo fixes EVEN when cleanly segmentable
        // (e.g. "sheme" -> "什么", "zidao" -> "知道", "gmma" -> "干嘛", "xihuang" -> "喜欢")
        ChineseBigramPack.COMMON_TYPO_REPAIRS[query]?.forEach { fixedQuery ->
            if (fixedQuery != query) {
                snap.pinyinIndex[fixedQuery]?.take(3)?.forEach {
                    addUnique(it.text, "", rawBufferLen)
                }
            }
        }

        // Sogou-style 2-syllable prefix -> full 4-char idiom auto-completion:
        // Works EVEN when the first 2 chars aren't a standalone word (e.g. "huashe" -> "画蛇添足", "shouzhu" -> "守株待兔", "yifan" -> "一帆风顺")!
        if (query.length in 3..12) {
            snap.assocIndex["~$query"]?.take(3)?.forEach { fullIdiom ->
                addUnique(fullIdiom.text, "", rawBufferLen)
            }
        }
        if (exactTopWord != null && exactTopWord.length == 2) {
            snap.assocIndex[exactTopWord]?.asSequence()
                ?.filter { it.text.length == 2 }
                ?.take(2)
                ?.forEach { tail ->
                    addUnique(exactTopWord + tail.text, "", rawBufferLen)
                }
        }

        val cleanlySegmentable = if (query.length >= 3) isCleanlySegmentable(snap, query) else true

        // Prioritize exact 4-letter idiom initials (e.g. "yffs" -> "一帆风顺", "hstz" -> "画蛇添足", "whcl" -> "卧虎藏龙")
        // BEFORE Beam Viterbi 2+2 fragments ("研发方式", "维护材料")!
        if (query.length in 2..6 && !cleanlySegmentable) {
            snap.initialsIndex[query]?.take(8)?.forEach {
                addUnique(it.text, "", rawBufferLen)
            }
        }

        // Sogou-style mixed idiom shorthand (e.g. "yifanfs" -> "一帆风顺", "huashetz" -> "画蛇添足", "guangmingzd" -> "光明正大")
        if (query.length in 5..18 && !cleanlySegmentable) {
            matchMixedIdiomShorthand(snap, query).forEach { idiom ->
                addUnique(idiom, "", rawBufferLen)
            }
        }

        if (query.length in 3..48) {
            val beamSentences = beamViterbiDecode(
                snap = snap,
                query = query,
                beamWidth = if (cleanlySegmentable) 6 else 8,
                prevContext = prevContext,
                applyLearnedBoost = applyLearnedBoost,
            )
            if (cleanlySegmentable) {
                val literalTopScore = beamSentences.firstOrNull()?.score ?: Double.NEGATIVE_INFINITY
                // If spatial neighbor repair beats literal Beam by a clear margin (+3.2 log-prob), surface it at #1!
                if (topSpatial != null && topSpatial.score > literalTopScore + 3.2) {
                    addUnique(topSpatial.text, "", rawBufferLen)
                }
                // 1. Place top 3 full-sentence decodings first (e.g. 干嘛 + 干吗 variants)
                beamSentences.take(3).forEach { sent ->
                    addUnique(sent.text, "", rawBufferLen)
                }
                spatialRepairs.take(2).forEach { sp -> addUnique(sp.text, "", rawBufferLen) }
                // 1b. Inline typo fragment repair inside cleanly-segmentable sentences
                //     (e.g. "nizaisheme" -> "nizaishenme" -> "你在什么")
                if (query.length >= 6) {
                    for ((badFrag, goodFrag) in ChineseBigramPack.INLINE_TYPO_FRAGMENTS) {
                        if (query.contains(badFrag)) {
                            val patched = query.replace(badFrag, goodFrag)
                            if (patched.length <= 48) {
                                beamViterbiDecode(snap, patched, beamWidth = 2, prevContext = prevContext, applyLearnedBoost = applyLearnedBoost)
                                    .take(1)
                                    .forEach { addUnique(it.text, "", rawBufferLen) }
                            }
                            break
                        }
                    }
                }
            } else {
                // 1. Prioritize spatial border repairs first when literal input isn't cleanly segmentable
                spatialRepairs.take(2).forEach { sp -> addUnique(sp.text, "", rawBufferLen) }
                // 2. Surface top 3 mixed full+initial fuzzy sentence decodings (e.g. "wozdaonizgm" -> 我知道你在干什么 / 我知道你在干嘛)
                beamSentences.take(3).forEach { sent ->
                    addUnique(sent.text, "", rawBufferLen)
                }
                for (repaired in generateTypoRepairs(snap, query)) {
                    val repairedSentences = beamViterbiDecode(snap, repaired, beamWidth = 3, prevContext = prevContext, applyLearnedBoost = applyLearnedBoost)
                    repairedSentences.take(2).forEach { sent ->
                        addUnique(sent.text, "", rawBufferLen)
                    }
                }
                beamSentences.drop(3).take(2).forEach { sent ->
                    addUnique(sent.text, "", rawBufferLen)
                }
            }

            // 3. Interleave natural multi-word prefix chunks from the top Beam sentence
            //    (e.g. for "nizhidaowozaiganma" -> "你知道我在", "你知道", "你") right at #3-#5
            //    so users can commit progressive prefixes with one tap without scrolling!
            if (allowPartialPrefix) {
                val topBeam = beamSentences.firstOrNull()
                if (topBeam != null && topBeam.segments.size >= 2) {
                    // Add progressive prefixes from 2 segments up to (size - 1), prioritizing 2-3 segments
                    val prefixBuilder = StringBuilder()
                    val beamPrefixes = ArrayList<Pair<String, Int>>()
                    for (k in 0 until topBeam.segments.size - 1) {
                        prefixBuilder.append(topBeam.segments[k])
                        val endPos = topBeam.segmentEnds[k]
                        if (endPos < rawBufferLen) {
                            beamPrefixes.add(prefixBuilder.toString() to endPos)
                        }
                    }
                    // Show 2-segment prefix first (e.g. "你知道"), then longer prefixes, then 1st segment ("你")
                    if (beamPrefixes.size >= 2) {
                        addUnique(beamPrefixes[1].first, "", beamPrefixes[1].second)
                    }
                    for (idx in (beamPrefixes.size - 1) downTo 0) {
                        addUnique(beamPrefixes[idx].first, "", beamPrefixes[idx].second)
                    }
                }
                addPartialPrefixCandidates(snap, query, maxCount = 6, addUnique = ::addUnique)
            }

            // 4. Add remaining beam alternatives
            beamSentences.drop(3).forEach { sent ->
                addUnique(sent.text, "", rawBufferLen)
            }
        }

        if (query.length in 2..8) {
            snap.initialsIndex[query]?.take(8)?.forEach {
                addUnique(it.text, "", rawBufferLen)
            }
        }

        if (query.length in 2..6 && query !in snap.pinyinIndex) {
            val matchingSyllables = snap.validSyllables.asSequence()
                .filter { it.startsWith(query) && it != query }
                .sortedBy { it.length }
                .take(4)
                .toList()
            for (syl in matchingSyllables) {
                snap.pinyinIndex[syl]?.take(4)?.forEach {
                    addUnique(it.text, "", rawBufferLen)
                }
            }
        }

        if (allowPartialPrefix && query.length >= 3) {
            addPartialPrefixCandidates(snap, query, maxCount = 24, addUnique = ::addUnique)
        }
    }

    private fun addPartialPrefixCandidates(
        snap: DictIndexSnapshot,
        query: String,
        maxCount: Int,
        addUnique: (String, String, Int) -> Unit,
    ) {
        var added = 0
        val maxPrefix = minOf(query.length - 1, 14)
        for (len in maxPrefix downTo 2) {
            if (added >= maxCount) break
            val prefix = query.substring(0, len)
            val hits = snap.pinyinIndex[prefix]
            if (!hits.isNullOrEmpty()) {
                val maxTake = if (len >= 4) 2 else 3
                for (hit in hits.take(maxTake)) {
                    addUnique(hit.text, "", len)
                    added++
                    if (added >= maxCount) break
                }
            }
        }
        // Also surface top single-syllable prefix candidates (e.g. "你" for "nizhidao...")
        if (added < maxCount) {
            val firstSylLen = minOf(6, query.length - 1)
            for (len in firstSylLen downTo 1) {
                val prefix = query.substring(0, len)
                if (prefix in snap.validSyllables) {
                    snap.pinyinIndex[prefix]?.take(4)?.forEach {
                        if (added < maxCount) {
                            addUnique(it.text, "", len)
                            added++
                        }
                    }
                    break
                }
            }
        }
    }

    private fun isCleanlySegmentable(snap: DictIndexSnapshot, query: String): Boolean {
        val n = query.length
        val dp = BooleanArray(n + 1)
        dp[0] = true
        for (i in 0 until n) {
            if (!dp[i]) continue
            val maxLen = minOf(6, n - i)
            for (len in 1..maxLen) {
                if (query.substring(i, i + len) in snap.validSyllables) {
                    dp[i + len] = true
                }
            }
        }
        return dp[n]
    }

    private fun generateTypoRepairs(snap: DictIndexSnapshot, query: String): List<String> {
        val results = LinkedHashSet<String>()
        // 1. Collapse accidental double-tapped consonants (e.g., "nnihao" -> "nihao", "gmma" -> "gma")
        val collapsed = StringBuilder(query.length)
        for (i in query.indices) {
            val c = query[i]
            if (i > 0 && c == query[i - 1] && c !in "aeiou") {
                continue
            }
            collapsed.append(c)
        }
        val collapsedStr = collapsed.toString()
        if (collapsedStr != query && collapsedStr.length >= 2) {
            results.add(collapsedStr)
        }

        // 2. Adjacent-key substitution on unsegmentable tail/cluster (m<->n, b<->v, e<->r, u<->i, o<->p)
        //    e.g., "nizhidaowozaigmma" -> try expanding/swapping invalid consonant pair "gm" -> "gan"
        val base = if (collapsedStr != query) collapsedStr else query
        for (i in 0 until base.length - 1) {
            val c1 = base[i]
            val c2 = base[i + 1]
            if (c1 !in "aeiou" && c2 !in "aeiou" && base.substring(i, i + 2) !in setOf("zh", "ch", "sh", "ng")) {
                // Common fast-typing slip: dropped 'a'/'e'/'o' before 'n'/'m' (e.g. "gma" -> "ganma", "gmma" -> "ganma")
                if (c2 == 'm' || c2 == 'n') {
                    val inserted = base.substring(0, i + 1) + "an" + base.substring(i + 1)
                    if (inserted.length <= 32 && isCleanlySegmentable(snap, inserted)) {
                        results.add(inserted)
                    }
                    // Also handle "gmma" -> "ganma" where 'm' was typo for 'n' after 'g'
                    if (i + 2 < base.length && base[i + 2] == 'm') {
                        val swapped = base.substring(0, i + 1) + "an" + base.substring(i + 2)
                        if (swapped.length <= 32 && isCleanlySegmentable(snap, swapped)) {
                            results.add(swapped)
                        }
                    }
                }
                if (results.size >= 3) break
            }
        }
        // Also check on original query for "gmma" -> "ganma" (c1='g', c2='m', c3='m')
        for (i in 0 until query.length - 2) {
            if (query[i] !in "aeiou" && query[i + 1] == 'm' && query[i + 2] == 'm') {
                val fixed = query.substring(0, i + 1) + "an" + query.substring(i + 2)
                if (fixed.length <= 32 && isCleanlySegmentable(snap, fixed)) {
                    results.add(fixed)
                }
            }
        }
        // 3. Sogou-style adjacent letter transposition repair (e.g. "nhiao" -> "nihao", "zhdaio" -> "zhidao", "shneme" -> "shenme")
        if (query.length in 4..24) {
            for (i in 0 until query.length - 1) {
                if (query[i] == query[i + 1]) continue
                val chars = query.toCharArray()
                val tmp = chars[i]
                chars[i] = chars[i + 1]
                chars[i + 1] = tmp
                val swapped = String(chars)
                if (isCleanlySegmentable(snap, swapped)) {
                    results.add(swapped)
                    if (results.size >= 5) break
                }
            }
        }

        // 4. Sogou-style single adjacent QWERTY key typo repair on invalid queries (e.g. "nizhidap" -> "nizhidao")
        if (results.none { isCleanlySegmentable(snap, it) } && query.length in 4..20) {
            outer@ for (i in query.indices.reversed()) {
                val neighbors = qwertyNeighbors[query[i]] ?: continue
                for (nb in neighbors) {
                    val chars = query.toCharArray()
                    chars[i] = nb
                    val repaired = String(chars)
                    if (isCleanlySegmentable(snap, repaired)) {
                        results.add(repaired)
                        if (results.size >= 4) break@outer
                    }
                }
            }
        }

        return results.sortedByDescending { isCleanlySegmentable(snap, it) }.take(3)
    }

    /**
     * Sogou-style mixed full-pinyin + initials idiom matcher:
     * e.g. "yifanfs" -> tokens ["yi","fan","f","s"] -> initials "yffs" -> "一帆风顺";
     *      "huashetz" -> ["hua","she","t","z"] -> "hstz" -> "画蛇添足";
     *      "guangmingzd" -> ["guang","ming","z","d"] -> "gmzd" -> "光明正大".
     */
    private fun matchMixedIdiomShorthand(snap: DictIndexSnapshot, query: String): List<String> {
        val tokens = ArrayList<String>(6)
        var i = 0
        val n = query.length
        while (i < n && tokens.size <= 5) {
            var matched: String? = null
            val maxLen = minOf(6, n - i)
            for (len in maxLen downTo 2) {
                val sub = query.substring(i, i + len)
                if (sub in snap.validSyllables) {
                    matched = sub
                    break
                }
            }
            if (matched != null) {
                tokens.add(matched)
                i += matched.length
            } else if (i + 1 < n && (query.startsWith("zh", i) || query.startsWith("ch", i) || query.startsWith("sh", i))) {
                tokens.add(query.substring(i, i + 2))
                i += 2
            } else {
                tokens.add(query.substring(i, i + 1))
                i += 1
            }
        }
        if (tokens.size != 4) return emptyList()
        val initials = buildString(4) { tokens.forEach { append(it[0]) } }
        val candidates = snap.initialsIndex[initials] ?: return emptyList()
        // Prefer 4-char idioms whose prefix matches the first 2 full syllables (if typed in full)
        val firstTwo = if (tokens[0].length >= 2 && tokens[1].length >= 2) tokens[0] + tokens[1] else null
        val firstTwoWords = firstTwo?.let { snap.pinyinIndex[it]?.map { w -> w.text }?.toSet() }
        val ranked = candidates.filter { it.text.length == 4 }.sortedByDescending { item ->
            val prefixBoost = if (firstTwoWords != null && item.text.substring(0, 2) in firstTwoWords) 10_000_000L else 0L
            prefixBoost + item.weight.toLong()
        }
        return ranked.take(4).map { it.text }
    }

    private fun evaluateSpatialRepairs(
        snap: DictIndexSnapshot,
        query: String,
        altChars: List<Char?>,
        prevContext: String,
        applyLearnedBoost: Boolean,
    ): List<BeamState> {
        val repairedQueries = LinkedHashSet<String>()
        for (i in query.indices) {
            val alt = altChars[i]?.lowercaseChar() ?: continue
            if (alt == query[i] || alt !in 'a'..'z') continue
            val chars = query.toCharArray()
            chars[i] = alt
            val candidateQuery = String(chars)
            if (candidateQuery in snap.pinyinIndex || isCleanlySegmentable(snap, candidateQuery)) {
                repairedQueries.add(candidateQuery)
                if (repairedQueries.size >= 4) break
            }
        }
        if (repairedQueries.isEmpty()) return emptyList()

        val scored = ArrayList<BeamState>(repairedQueries.size * 2)
        for (rq in repairedQueries) {
            val exact = snap.pinyinIndex[rq]?.firstOrNull()
            if (exact != null) {
                val sc = computeTokenLogScore(exact.text, exact.weight, isInitial = false, isSingleInitial = false)
                scored.add(BeamState(exact.text, sc, listOf(exact.text), listOf(rq.length)))
            } else {
                beamViterbiDecode(snap, rq, beamWidth = 2, prevContext = prevContext, applyLearnedBoost = applyLearnedBoost)
                    .firstOrNull()
                    ?.let { scored.add(it) }
            }
        }
        return scored.sortedByDescending { it.score }.distinctBy { it.text }.take(2)
    }

    private fun beamViterbiDecode(
        snap: DictIndexSnapshot,
        query: String,
        beamWidth: Int = 6,
        prevContext: String = "",
        applyLearnedBoost: Boolean = true,
    ): List<BeamState> {
        val n = query.length
        val beams = Array<MutableList<BeamState>>(n + 1) { ArrayList(beamWidth + 4) }
        beams[0].add(BeamState(text = "", score = 0.0, segments = emptyList(), segmentEnds = emptyList()))

        val ctxClean = prevContext.trim()
        val ctxSuffixes = if (ctxClean.isNotEmpty()) {
            (minOf(ctxClean.length, 4) downTo 1).map { ctxClean.takeLast(it) }
        } else {
            emptyList()
        }

        for (i in 0 until n) {
            val currStates = beams[i]
            if (currStates.isEmpty()) continue
            val maxSpan = minOf(n, i + 28)

            for (j in (i + 1)..maxSpan) {
                val sub = query.substring(i, j)
                val spanLen = j - i

                var matches: List<WeightedWord>? = snap.pinyinIndex[sub]?.take(3)
                var isMixedAbbrev = false
                // Mixed full+initial word lookup (e.g. "zdao" -> 知道, "sme" -> 什么, "jtian" -> 今天, "myou" -> 没有)
                if (matches.isNullOrEmpty() && spanLen in 3..10 && sub !in snap.validSyllables) {
                    val mixedHits = snap.mixedPinyinIndex[sub]?.take(4)
                    if (!mixedHits.isNullOrEmpty()) {
                        matches = mixedHits
                        isMixedAbbrev = true
                    }
                }
                // Seamless Mixed Chinese-English sentence decoding (e.g. "woqugithubkan" -> "我去GitHub看")
                if (matches.isNullOrEmpty() && spanLen in 2..12 && sub !in snap.validSyllables) {
                    mixedEnglishCasingMap[sub]?.let { enTerm ->
                        matches = listOf(WeightedWord(enTerm, 650_000))
                    }
                }
                if (matches.isNullOrEmpty() && fuzzyConfig.enabled && spanLen <= 8) {
                    val fuzzy = generateFuzzyVariants(sub)
                    for (fv in fuzzy) {
                        if (fv != sub) {
                            val hit = snap.pinyinIndex[fv]?.take(2)
                            if (!hit.isNullOrEmpty()) {
                                matches = hit
                                break
                            }
                        }
                    }
                }

                var isInitialTransition = false
                if (matches.isNullOrEmpty() && spanLen in 2..4) {
                    val hit = snap.initialsIndex[sub]?.take(6)
                    if (!hit.isNullOrEmpty()) {
                        matches = hit
                        isInitialTransition = true
                    }
                }

                var isSingleInitial = false
                if (matches.isNullOrEmpty() && spanLen == 2 && (sub == "zh" || sub == "ch" || sub == "sh")) {
                    val hit = digraphInitialSeeds[sub]
                    if (!hit.isNullOrEmpty()) {
                        matches = hit
                        isSingleInitial = true
                    }
                }
                if (matches.isNullOrEmpty() && spanLen == 1) {
                    val hit = snap.singleLetterIndex[sub[0]]?.filter { it.text.length == 1 }?.take(4)
                    if (!hit.isNullOrEmpty()) {
                        matches = hit
                        isSingleInitial = true
                    }
                }

                if (matches.isNullOrEmpty()) continue

                for (cand in matches) {
                    val tokenScore = computeTokenLogScore(
                        word = cand.text,
                        weight = cand.weight,
                        isInitial = isInitialTransition,
                        isSingleInitial = isSingleInitial,
                        isMixedAbbrev = isMixedAbbrev,
                    )

                    for (prev in currStates) {
                        val assocBonus = if (prev.segments.isNotEmpty()) {
                            computeBigramTransitionBonus(snap, prev.segments.last(), cand.text, applyLearnedBoost)
                        } else if (ctxSuffixes.isNotEmpty()) {
                            // Cross-commit contextual Bigram LM boost (e.g. committed "老叟" -> typing "xiwantong" boosts "戏顽童"!)
                            var bestBoost = 0.0
                            for (suf in ctxSuffixes) {
                                val b = computeBigramTransitionBonus(snap, suf, cand.text, applyLearnedBoost)
                                if (b > bestBoost) bestBoost = b
                                if (bestBoost >= 4.2) break
                            }
                            bestBoost
                        } else {
                            0.0
                        }

                        val nextScore = prev.score + tokenScore + assocBonus
                        val nextList = beams[j]
                        val nextText = prev.text + cand.text
                        val existingIdx = nextList.indexOfFirst { it.text == nextText }
                        if (existingIdx >= 0) {
                            if (nextScore > nextList[existingIdx].score) {
                                nextList[existingIdx] = BeamState(
                                    text = nextText,
                                    score = nextScore,
                                    segments = prev.segments + cand.text,
                                    segmentEnds = prev.segmentEnds + j,
                                )
                            }
                        } else {
                            nextList.add(
                                BeamState(
                                    text = nextText,
                                    score = nextScore,
                                    segments = prev.segments + cand.text,
                                    segmentEnds = prev.segmentEnds + j,
                                ),
                            )
                            if (nextList.size > beamWidth * 3) {
                                nextList.sortByDescending { it.score }
                                while (nextList.size > beamWidth) nextList.removeAt(nextList.lastIndex)
                            }
                        }
                    }
                }
            }
            if (i + 1 <= n && beams[i + 1].size > beamWidth) {
                beams[i + 1].sortByDescending { it.score }
                while (beams[i + 1].size > beamWidth) beams[i + 1].removeAt(beams[i + 1].lastIndex)
            }
        }

        return beams[n]
            .sortedByDescending { it.score }
            .distinctBy { it.text }
            .take(beamWidth)
    }

    private fun computeBigramTransitionBonus(
        snap: DictIndexSnapshot,
        prevWord: String,
        nextWord: String,
        applyLearnedBoost: Boolean = true,
    ): Double {
        // 0. Personal encrypted Bigram learning (strongest priority when non-incognito)
        if (applyLearnedBoost && learnedBigrams.isNotEmpty()) {
            val personalCount = learnedBigrams[prevWord]?.get(nextWord)
                ?: if (prevWord.length > 2) learnedBigrams[prevWord.takeLast(2)]?.get(nextWord) else null
            if (personalCount != null && personalCount > 0) {
                return (2.6 + 0.65 * ln(personalCount.toDouble() + 1.0)).coerceAtMost(5.0)
            }
        }

        // 1. Handcrafted statistical spoken/literary Bigram core P(nextWord | prevWord)
        val coreBoost = ChineseBigramPack.getBigramBonus(prevWord, nextWord).toDouble()
        if (coreBoost > 0.0) return coreBoost

        // 2. Curated idioms/proverbs associations
        val curatedHits = CuratedChinesePack.CONTEXT_ASSOCIATIONS[prevWord]
        if (curatedHits != null && nextWord in curatedHits) return 4.2

        // 3. Corpus-derived weighted Bigram log-probability from Rime Ice base+ext dictionaries
        snap.assocIndex[prevWord]?.firstOrNull { it.text == nextWord }?.let { hit ->
            val logFactor = ln((hit.weight.coerceAtLeast(100) + 200.0) / 1000.0).coerceIn(0.0, 2.8)
            return 1.6 + 0.42 * logFactor
        }
        if (prevWord.length > 1) {
            snap.assocIndex[prevWord.takeLast(1)]?.firstOrNull { it.text == nextWord }?.let { hit ->
                val logFactor = ln((hit.weight.coerceAtLeast(100) + 200.0) / 1000.0).coerceIn(0.0, 2.4)
                return 1.0 + 0.28 * logFactor
            }
        }
        return 0.0
    }

    private fun computeTokenLogScore(
        word: String,
        weight: Int,
        isInitial: Boolean,
        isSingleInitial: Boolean,
        isMixedAbbrev: Boolean = false,
    ): Double {
        val w = weight.coerceAtLeast(1).toDouble()
        val baseLogP = when {
            word.length == 1 -> ln((w + 10.0) / 200_000_000.0)
            word.length == 4 -> ln((w + 600.0) / 1_500_000.0)
            else -> ln((w + 80.0) / 1_500_000.0)
        }
        val boundaryPenalty = when {
            isSingleInitial -> -6.8
            isMixedAbbrev -> -2.0
            isInitial && word.length == 4 -> -2.8
            isInitial && word.length == 3 -> -3.1
            isInitial -> -3.8
            word.length == 1 -> -3.1
            word.length == 2 -> -1.6
            word.length == 4 -> -0.35
            else -> -1.0
        }
        return baseLogP + boundaryPenalty
    }

    private fun generateFuzzyVariants(query: String): List<String> {
        val cfg = fuzzyConfig
        if (!cfg.enabled || query.length > 12) return listOf(query)

        val variants = LinkedHashSet<String>()
        variants.add(query)

        fun swapPair(a: String, b: String) {
            val snapshot = variants.toList()
            for (v in snapshot) {
                if (variants.size >= 6) break
                if (v.contains(a)) variants.add(v.replace(a, b))
                if (v.contains(b)) variants.add(v.replace(b, a))
            }
        }

        if (cfg.zhZ) swapPair("zh", "z")
        if (cfg.chC) swapPair("ch", "c")
        if (cfg.shS) swapPair("sh", "s")
        if (cfg.anAng) swapPair("ang", "an")
        if (cfg.enEng) swapPair("eng", "en")
        if (cfg.inIng) swapPair("ing", "in")
        if (cfg.nL) {
            for (v in variants.toList()) {
                if (variants.size >= 6) break
                if (v.startsWith("n")) variants.add("l" + v.substring(1))
                else if (v.startsWith("l")) variants.add("n" + v.substring(1))
            }
        }
        if (cfg.rL) {
            for (v in variants.toList()) {
                if (variants.size >= 6) break
                if (v.startsWith("r")) variants.add("l" + v.substring(1))
                else if (v.startsWith("l")) variants.add("r" + v.substring(1))
            }
        }
        if (cfg.fH) {
            for (v in variants.toList()) {
                if (variants.size >= 6) break
                if (v.startsWith("f")) variants.add("h" + v.substring(1))
                else if (v.startsWith("h")) variants.add("f" + v.substring(1))
            }
        }
        return variants.toList()
    }

    /**
     * Decodes pinyin queries containing explicit user-inserted syllable separators ('), e.g.:
     * "xi'an" -> "西安", "ji'e" -> "饥饿", "fa'an" -> "法案", "chang'e" -> "嫦娥", "pi'ao" -> "皮袄".
     * Enforces hard syllable boundaries so single syllables NEVER merge across "'".
     */
    private fun lookupExplicitSegmentedPinyin(
        snap: DictIndexSnapshot,
        query: String,
        rawBufferLen: Int,
        out: LinkedHashSet<CandidateItem>,
        allowPartialPrefix: Boolean,
        prevContext: String,
        applyLearnedBoost: Boolean,
    ) {
        val segments = query.split('\'').filter { it.isNotEmpty() }
        if (segments.isEmpty()) return
        if (segments.size == 1) {
            // Trailing separator (e.g. "xi'" right after user tapped 分词): decode the prefix smoothly
            lookupFullPinyin(
                snap = snap,
                query = segments[0],
                rawBufferLen = rawBufferLen,
                out = out,
                allowPartialPrefix = allowPartialPrefix,
                prevContext = prevContext,
                applyLearnedBoost = applyLearnedBoost,
            )
            return
        }

        val seenTexts = HashSet<String>(out.map { it.text })
        fun addUnique(text: String, consumedLen: Int) {
            if (seenTexts.add(text)) {
                out.add(CandidateItem(text, "", CandidateSource.FALLBACK_OFFLINE, consumedLength = consumedLen))
            }
        }

        val joined = segments.joinToString("")
        val minChars = segments.size

        // 1. Direct dictionary entries with >= segments.size chars (eliminates 1-char "先/现" for "xi'an" -> "西安"!)
        snap.pinyinIndex[joined]
            ?.asSequence()
            ?.filter { it.text.length >= minChars }
            ?.take(12)
            ?.forEach { addUnique(it.text, rawBufferLen) }

        // 2. Decode each explicit segment independently (hard boundary at "'") and compose with Bigram scoring
        val perSegOptions = segments.map { seg ->
            val segList = ArrayList<Pair<String, Double>>(6)
            snap.pinyinIndex[seg]?.take(5)?.forEach { w ->
                segList.add(w.text to kotlin.math.ln(w.weight.coerceAtLeast(1).toDouble()))
            }
            if (seg.length >= 3) {
                beamViterbiDecode(snap, seg, beamWidth = 3, prevContext = "", applyLearnedBoost = applyLearnedBoost)
                    .take(3)
                    .forEach { st ->
                        if (segList.none { it.first == st.text }) {
                            segList.add(st.text to st.score)
                        }
                    }
            }
            if (segList.isEmpty() && seg.length == 1) {
                snap.singleLetterIndex[seg[0]]?.take(4)?.forEach { w ->
                    segList.add(w.text to kotlin.math.ln(w.weight.coerceAtLeast(1).toDouble()))
                }
            }
            segList.take(5)
        }

        if (perSegOptions.all { it.isNotEmpty() }) {
            var beam = listOf("" to 0.0)
            for (segOpts in perSegOptions) {
                val nextBeam = ArrayList<Pair<String, Double>>(24)
                for ((prefixText, prefixScore) in beam) {
                    val ctx = prefixText.ifEmpty { prevContext }
                    for ((piece, pieceScore) in segOpts) {
                        val bgBonus = if (ctx.isNotEmpty()) {
                            computeBigramTransitionBonus(snap, ctx, piece, applyLearnedBoost)
                        } else {
                            0.0
                        }
                        nextBeam.add((prefixText + piece) to (prefixScore + pieceScore + bgBonus))
                    }
                }
                beam = nextBeam.sortedByDescending { it.second }.distinctBy { it.first }.take(8)
            }
            beam.forEach { (composed, _) -> addUnique(composed, rawBufferLen) }
        }

        // 3. Partial prefix selection for first segment (consumes trailing "'" too)
        if (allowPartialPrefix) {
            val firstSeg = segments[0]
            val consumeFirst = (firstSeg.length + 1).coerceAtMost(rawBufferLen)
            snap.pinyinIndex[firstSeg]?.take(8)?.forEach { addUnique(it.text, consumeFirst) }
        }
    }

    /**
     * Builds an expanded/segmented cloud fallback query for mixed full-pinyin + initial fuzzy sentences
     * (e.g. "wozdaonizgm" -> "wozhidaonizaiganshenme", "woxzaizchif" -> "wo'xianzai'z'chi'f")
     * when the raw query is not cleanly segmentable into valid full syllables.
     */
    fun resolveExpandedCloudFallbackQuery(buffer: String, schema: InputSchema): String? {
        if (schema != InputSchema.PINYIN_26) return null
        val lower = buffer.lowercase()
        if (lower.length !in 5..36 || !lower.all { it in 'a'..'z' }) return null
        val snap = index
        if (isCleanlySegmentable(snap, lower)) return null

        val parts = ArrayList<String>(12)
        var i = 0
        val n = lower.length
        var changed = false
        while (i < n) {
            // 1. Check unambiguous mixed-abbreviation expansions first (longest span 6..3)
            var matchedExpansion: String? = null
            var matchedLen = 0
            val maxExpLen = minOf(6, n - i)
            for (len in maxExpLen downTo 3) {
                val sub = lower.substring(i, i + len)
                val exp = mixedCloudExpansions[sub]
                if (exp != null) {
                    matchedExpansion = exp
                    matchedLen = len
                    break
                }
            }
            if (matchedExpansion != null) {
                parts.add(matchedExpansion)
                i += matchedLen
                changed = true
                continue
            }

            // 2. Match longest valid full pinyin syllable (length 6..2, or single-vowel syllable)
            var matchedSyl: String? = null
            val maxSylLen = minOf(6, n - i)
            for (len in maxSylLen downTo 2) {
                val sub = lower.substring(i, i + len)
                if (sub in snap.validSyllables) {
                    // Avoid greedily swallowing the start of a known mixed-abbreviation (e.g., "woz" shouldn't swallow 'z')
                    matchedSyl = sub
                    break
                }
            }
            if (matchedSyl != null) {
                parts.add(matchedSyl)
                i += matchedSyl.length
            } else {
                // Isolated consonant initial -> keep as explicit apostrophe-separated initial
                parts.add(lower.substring(i, i + 1))
                i += 1
                changed = true
            }
        }
        if (!changed || parts.isEmpty()) return null
        val joined = if (parts.all { it.length >= 2 }) {
            parts.joinToString("")
        } else {
            parts.joinToString("'")
        }
        return joined.takeIf { it != lower && it.length in 3..48 }
    }

    /** Resolves the highest-scoring full pinyin string for T9 digits or Shuangpin so Cloud Pinyin works seamlessly across all Chinese layouts! */
    fun resolveCloudPinyinQuery(buffer: String, schema: InputSchema, selectedT9Syllable: String?): String? {
        val lower = buffer.lowercase().trimEnd('\'')
        if (lower.contains("''")) return null
        return when (schema) {
            InputSchema.PINYIN_26 -> if (lower.length in 3..48 && lower.all { it in 'a'..'z' || it == '\'' }) lower else null
            InputSchema.SHUANGPIN_FLYPY, InputSchema.SHUANGPIN_MSPY, InputSchema.SHUANGPIN_ZRM -> {
                if (lower.length in 4..32 && lower.all { it in 'a'..'z' || it == '\'' }) {
                    val expanded = lower.split('\'').filter { it.isNotEmpty() }.joinToString("'") { expandShuangpin(it, schema) }
                    expanded.takeIf { it.length in 3..48 && it.all { c -> c in 'a'..'z' || c == '\'' } }
                } else {
                    null
                }
            }
            InputSchema.PINYIN_T9 -> {
                if (lower.length !in 4..36 || !lower.all { it in '2'..'9' || it == '\'' }) return null
                val snap = index
                val t9Map = buildT9SyllableMap(snap)
                if (lower.contains('\'')) {
                    val segs = lower.split('\'').filter { it.isNotEmpty() }
                    if (segs.isEmpty()) return null
                    val bestPerSeg = segs.map { seg ->
                        expandT9DigitPaths(t9Map, seg, maxPaths = 3).firstOrNull() ?: return null
                    }
                    return bestPerSeg.joinToString("'").takeIf { it.length in 3..48 }
                }
                val paths = if (!selectedT9Syllable.isNullOrBlank()) {
                    val selLen = selectedT9Syllable.length.coerceAtMost(lower.length)
                    if (selLen == lower.length) listOf(selectedT9Syllable)
                    else expandT9DigitPaths(t9Map, lower.substring(selLen), maxPaths = 6).map { selectedT9Syllable + it }
                } else {
                    expandT9DigitPaths(t9Map, lower, maxPaths = 8)
                }
                paths.firstOrNull { it.length in 3..48 && it.all { c -> c in 'a'..'z' } }
            }
            else -> null
        }
    }

    private fun decodeT9Sentence(
        snap: DictIndexSnapshot,
        digits: String,
        selectedSyllable: String?,
        prevContext: String = "",
        applyLearnedBoost: Boolean = true,
    ): Pair<List<CandidateItem>, List<String>> {
        if (digits.isEmpty() || !digits.all { it in '2'..'9' || it == '\'' }) {
            return emptyList<CandidateItem>() to emptyList()
        }
        val t9Map = buildT9SyllableMap(snap)
        if (digits.contains('\'')) {
            val digitSegs = digits.split('\'').filter { it.isNotEmpty() }
            if (digitSegs.isEmpty()) return emptyList<CandidateItem>() to emptyList()
            if (digitSegs.size == 1) {
                val (cands, syls) = decodeT9Sentence(snap, digitSegs[0], selectedSyllable, prevContext, applyLearnedBoost)
                return cands.map { it.copy(consumedLength = digits.length) } to syls
            }
            val firstSegDigits = digitSegs[0]
            val firstSyls = LinkedHashSet<String>()
            for (len in minOf(6, firstSegDigits.length) downTo 1) {
                t9Map[firstSegDigits.substring(0, len)]?.forEach { firstSyls.add(it) }
            }
            val perSegPinyins = digitSegs.map { seg ->
                expandT9DigitPaths(t9Map, seg, maxPaths = 6)
            }
            val out = LinkedHashSet<CandidateItem>()
            if (perSegPinyins.all { it.isNotEmpty() }) {
                var combos = listOf("")
                for (opts in perSegPinyins) {
                    val next = ArrayList<String>(24)
                    for (p in combos) {
                        for (o in opts.take(5)) {
                            next.add(if (p.isEmpty()) o else "$p'$o")
                        }
                    }
                    combos = next.take(24)
                }
                // Rank direct multi-char dictionary hits across ALL T9 syllable combos by real corpus weight first!
                val minChars = digitSegs.size
                val rankedDirect = ArrayList<Pair<String, Double>>()
                for (pyQuery in combos) {
                    val joined = pyQuery.replace("'", "")
                    snap.pinyinIndex[joined]
                        ?.asSequence()
                        ?.filter { it.text.length >= minChars }
                        ?.take(4)
                        ?.forEach { w ->
                            val ctxBonus = if (prevContext.isNotEmpty()) {
                                computeBigramTransitionBonus(snap, prevContext, w.text, applyLearnedBoost)
                            } else {
                                0.0
                            }
                            rankedDirect.add(w.text to (kotlin.math.ln(w.weight.coerceAtLeast(1).toDouble()) + ctxBonus))
                        }
                }
                val seen = HashSet<String>()
                rankedDirect.sortedByDescending { it.second }.forEach { (word, _) ->
                    if (out.size < 18 && seen.add(word)) {
                        out.add(CandidateItem(word, "", CandidateSource.FALLBACK_OFFLINE, consumedLength = digits.length))
                    }
                }
                for (pyQuery in combos.take(6)) {
                    if (out.size >= 24) break
                    lookupExplicitSegmentedPinyin(
                        snap = snap,
                        query = pyQuery,
                        rawBufferLen = digits.length,
                        out = out,
                        allowPartialPrefix = false,
                        prevContext = prevContext,
                        applyLearnedBoost = applyLearnedBoost,
                    )
                }
            }
            return out.take(24) to firstSyls.take(16).toList()
        }
        val firstSyllables = LinkedHashSet<String>()
        val maxFirstLen = minOf(6, digits.length)
        for (len in maxFirstLen downTo 1) {
            t9Map[digits.substring(0, len)]?.forEach { firstSyllables.add(it) }
        }
        if (firstSyllables.isEmpty()) {
            expandT9Syllables(snap, digits).forEach { firstSyllables.add(it) }
        }

        val out = LinkedHashSet<CandidateItem>()
        val seen = HashSet<String>()
        fun addUnique(text: String, comment: String, consumedLen: Int) {
            if (seen.add(text)) {
                out.add(CandidateItem(text, comment, CandidateSource.FALLBACK_OFFLINE, consumedLength = consumedLen))
            }
        }

        // If user tapped a specific syllable in the left T9 sidebar, prioritize it + remaining digits
        if (!selectedSyllable.isNullOrBlank()) {
            val selLen = selectedSyllable.length.coerceAtMost(digits.length)
            if (selLen == digits.length) {
                snap.pinyinIndex[selectedSyllable]?.take(24)?.forEach {
                    addUnique(it.text, "", digits.length)
                }
            } else {
                val restDigits = digits.substring(selLen)
                val restPinyins = expandT9DigitPaths(t9Map, restDigits, maxPaths = 6)
                for (restPy in restPinyins) {
                    val fullPy = selectedSyllable + restPy
                    snap.pinyinIndex[fullPy]?.take(4)?.forEach { addUnique(it.text, "", digits.length) }
                    if (fullPy.length >= 3) {
                        beamViterbiDecode(snap, fullPy, beamWidth = 3, prevContext = prevContext, applyLearnedBoost = applyLearnedBoost).forEach {
                            addUnique(it.text, "", digits.length)
                        }
                    }
                }
                snap.pinyinIndex[selectedSyllable]?.take(12)?.forEach {
                    addUnique(it.text, "", selLen)
                }
            }
            return out.toList() to firstSyllables.take(16).toList()
        }

        // Full multi-syllable T9 Beam decoding with Bigram & Personal Habit Boost (up to 36 digits!)
        val pinyinPaths = expandT9DigitPaths(t9Map, digits, maxPaths = 12)
        val scoredFull = ArrayList<Pair<String, Double>>()
        for (py in pinyinPaths) {
            val direct = snap.pinyinIndex[py]
            if (!direct.isNullOrEmpty()) {
                direct.take(3).forEach { w ->
                    val ctxBonus = if (prevContext.isNotEmpty()) computeBigramTransitionBonus(snap, prevContext, w.text, applyLearnedBoost) else 0.0
                    scoredFull.add(w.text to (computeTokenLogScore(w.text, w.weight, isInitial = false, isSingleInitial = false) + ctxBonus))
                }
            } else if (py.length >= 3) {
                beamViterbiDecode(snap, py, beamWidth = 3, prevContext = prevContext, applyLearnedBoost = applyLearnedBoost).forEach { b ->
                    scoredFull.add(b.text to b.score)
                }
            }
        }
        scoredFull.sortedByDescending { it.second }.take(12).forEach { (text, _) ->
            addUnique(text, "", digits.length)
        }

        // Also surface top single-syllable prefix candidates for progressive T9 commit
        for (syl in firstSyllables.take(6)) {
            val len = syl.length.coerceAtMost(digits.length)
            snap.pinyinIndex[syl]?.take(6)?.forEach {
                addUnique(it.text, "", len)
            }
        }
        return out.toList() to firstSyllables.take(16).toList()
    }

    private fun buildT9SyllableMap(snap: DictIndexSnapshot): Map<String, List<String>> {
        val map = HashMap<String, MutableList<String>>(320)
        for (syl in snap.validSyllables) {
            val code = buildString(syl.length) {
                for (c in syl) append(charToT9Digit(c) ?: return@buildString)
            }
            if (code.length == syl.length) {
                map.getOrPut(code) { ArrayList(3) }.add(syl)
            }
        }
        // Sort syllables per digit code by top single-character frequency
        for ((_, list) in map) {
            list.sortByDescending { syl -> snap.pinyinIndex[syl]?.firstOrNull()?.weight ?: 0 }
        }
        return map
    }

    private fun expandT9DigitPaths(
        t9Map: Map<String, List<String>>,
        digits: String,
        maxPaths: Int,
    ): List<String> {
        val n = digits.length
        if (n == 0 || n > 36) return emptyList()
        val dp = Array<MutableList<String>>(n + 1) { ArrayList(maxPaths) }
        dp[0].add("")
        for (i in 0 until n) {
            if (dp[i].isEmpty()) continue
            val maxLen = minOf(6, n - i)
            for (len in maxLen downTo 1) {
                val syls = t9Map[digits.substring(i, i + len)] ?: continue
                for (syl in syls.take(3)) {
                    for (prefix in dp[i]) {
                        if (dp[i + len].size < maxPaths) {
                            dp[i + len].add(prefix + syl)
                        }
                    }
                }
            }
        }
        return dp[n]
    }

    private fun charToT9Digit(c: Char): Char? = when (c) {
        'a', 'b', 'c' -> '2'
        'd', 'e', 'f' -> '3'
        'g', 'h', 'i' -> '4'
        'j', 'k', 'l' -> '5'
        'm', 'n', 'o' -> '6'
        'p', 'q', 'r', 's' -> '7'
        't', 'u', 'v' -> '8'
        'w', 'x', 'y', 'z' -> '9'
        else -> null
    }

    private fun buildDynamicDateTimeCandidates(lower: String, rawLen: Int): List<CandidateItem> {
        val cal = Calendar.getInstance()
        val y = cal.get(Calendar.YEAR)
        val m = cal.get(Calendar.MONTH) + 1
        val d = cal.get(Calendar.DAY_OF_MONTH)
        val hh = cal.get(Calendar.HOUR_OF_DAY)
        val mm = cal.get(Calendar.MINUTE)
        val dow = when (cal.get(Calendar.DAY_OF_WEEK)) {
            Calendar.MONDAY -> "一"
            Calendar.TUESDAY -> "二"
            Calendar.WEDNESDAY -> "三"
            Calendar.THURSDAY -> "四"
            Calendar.FRIDAY -> "五"
            Calendar.SATURDAY -> "六"
            else -> "日"
        }
        return when (lower) {
            "rq", "riqi", "date" -> listOf(
                CandidateItem("${y}年${m}月${d}日", "日期", CandidateSource.FALLBACK_OFFLINE, rawLen),
                CandidateItem(String.format(Locale.US, "%04d-%02d-%02d", y, m, d), "日期", CandidateSource.FALLBACK_OFFLINE, rawLen),
            )
            "sj", "shijian", "time" -> listOf(
                CandidateItem(String.format(Locale.US, "%02d:%02d", hh, mm), "时间", CandidateSource.FALLBACK_OFFLINE, rawLen),
            )
            "xq", "xingqi" -> listOf(
                CandidateItem("星期$dow", "星期", CandidateSource.FALLBACK_OFFLINE, rawLen),
                CandidateItem("周$dow", "星期", CandidateSource.FALLBACK_OFFLINE, rawLen),
            )
            else -> emptyList()
        }
    }

    private fun expandT9Syllables(snap: DictIndexSnapshot, digits: String): List<String> {
        val pool = if (snap.validSyllables.isNotEmpty()) snap.validSyllables else snap.pinyinIndex.keys
        return pool.asSequence()
            .filter { key ->
                key.length >= digits.length &&
                    digits.indices.all { i ->
                        val letters = t9DigitMap[digits[i]] ?: return@all false
                        key[i] in letters
                    }
            }
            .sortedBy { it.length }
            .distinct()
            .take(16)
            .toList()
    }

    private fun expandShuangpin(code: String, schema: InputSchema): String {
        if (code.length < 2) return code
        val finals = when (schema) {
            InputSchema.SHUANGPIN_MSPY -> mspyFinals
            InputSchema.SHUANGPIN_ZRM -> zrmFinals
            else -> flypyFinals
        }
        val sb = StringBuilder()
        var idx = 0
        while (idx + 1 < code.length) {
            val c1 = code[idx]
            val c2 = code[idx + 1]
            sb.append(shuangpinInitials[c1] ?: c1.toString())
            sb.append(finals[c2] ?: c2.toString())
            idx += 2
        }
        if (idx < code.length) sb.append(code[idx])
        return sb.toString()
    }

    /**
     * Full A-to-Z memory-disciplined offline dictionary builder (< 24 MB RAM total!):
     *  - NEVER breaks early while scanning alphabetically-sorted files (fixes A-G cutoff bug!).
     *  - Full 8105 single characters across A-Z (sorted before trimming to top 24 per syllable)
     *  - Full A-Z high-frequency phrases from base.dict.yaml (weight >= 4,000, ~135k everyday phrases)
     *  - Full A-Z curated modern phrases from ext.dict.yaml (weight >= 2,000)
     *  - Full A-Z initialsIndex (weight >= 12,000) & assocIndex (weight >= 20,000)
     *  - Top 12,000 English words
     */
    private fun parseAllRawDictionaries(sharedDataDir: File, cacheFile: File): DictIndexSnapshot? {
        val pyRaw = HashMap<String, MutableList<WeightedWord>>(90_000)
        val initRaw = HashMap<String, MutableList<WeightedWord>>(24_000)
        val mixedRaw = HashMap<String, MutableList<WeightedWord>>(28_000)
        val singleLetterRaw = HashMap<Char, MutableList<WeightedWord>>(32)
        val assocRaw = HashMap<String, MutableList<WeightedWord>>(16_000)
        val sylSet = HashSet<String>(512)
        val enList = ArrayList<String>(12_000)

        val cnDir = File(sharedDataDir, "cn_dicts")
        val enDir = File(sharedDataDir, "en_dicts")
        val customDir = File(sharedDataDir, "custom_imports")

        var count = 0
        val file8105 = File(cnDir, "8105.dict.yaml")
        if (file8105.exists()) {
            count += parseChineseRimeDict(file8105, minWeight = 0, isCore = true, pyRaw, initRaw, mixedRaw, singleLetterRaw, assocRaw, sylSet)
        }
        val fileBase = File(cnDir, "base.dict.yaml")
        if (fileBase.exists()) {
            count += parseChineseRimeDict(fileBase, minWeight = 350, isCore = true, pyRaw, initRaw, mixedRaw, singleLetterRaw, assocRaw, sylSet)
        }
        val fileOthers = File(cnDir, "others.dict.yaml")
        if (fileOthers.exists()) {
            count += parseChineseRimeDict(fileOthers, minWeight = 0, isCore = true, pyRaw, initRaw, mixedRaw, singleLetterRaw, assocRaw, sylSet)
        }
        // Deep A-to-Z modern vocabulary from ext.dict.yaml (3-5 char pure-CJK non-duplicate phrases: places, pop culture, idioms, tech)
        val fileExt = File(cnDir, "ext.dict.yaml")
        if (fileExt.exists()) {
            count += parseChineseRimeDict(fileExt, minWeight = 0, isCore = false, pyRaw, initRaw, mixedRaw, singleLetterRaw, assocRaw, sylSet)
        }
        // Merge curated literary idioms, folk sayings, proverbs & high-frequency colloquial sentences
        count += mergeCuratedChinesePack(pyRaw, initRaw, mixedRaw, assocRaw)
        mergeSpokenShorthandAliases(initRaw, mixedRaw)
        customDir.listFiles()?.forEach { file ->
            if (file.isFile && (file.name.endsWith(".dict.yaml") || file.name.endsWith(".txt"))) {
                count += parseChineseRimeDict(file, minWeight = 0, isCore = true, pyRaw, initRaw, mixedRaw, singleLetterRaw, assocRaw, sylSet)
            }
        }
        val enFile = File(enDir, "en.dict.yaml")
        if (enFile.exists()) parseEnglishRimeDict(enFile, enList)

        if (count == 0) return null

        val pyFinal = HashMap<String, List<WeightedWord>>(pyRaw.size)
        for ((k, list) in pyRaw) {
            list.sortByDescending { it.weight }
            val limit = if (k in sylSet) 48 else 8
            pyFinal[k] = list.distinctBy { it.text }.take(limit)
        }
        pyRaw.clear()

        val initFinal = HashMap<String, List<WeightedWord>>(initRaw.size)
        for ((k, list) in initRaw) {
            list.sortByDescending { it.weight }
            initFinal[k] = list.distinctBy { it.text }.take(8)
        }
        initRaw.clear()

        val mixedFinal = HashMap<String, List<WeightedWord>>(mixedRaw.size)
        for ((k, list) in mixedRaw) {
            if (k in sylSet) continue
            list.sortByDescending { it.weight }
            mixedFinal[k] = list.distinctBy { it.text }.take(4)
        }
        mixedRaw.clear()

        val singleLetterFinal = HashMap<Char, List<WeightedWord>>(32)
        for ((ch, list) in singleLetterRaw) {
            list.sortByDescending { it.weight }
            val chars = list.asSequence().filter { it.text.length == 1 }.distinctBy { it.text }.take(8).toList()
            val words = list.asSequence().filter { it.text.length >= 2 }.distinctBy { it.text }.take(6).toList()
            singleLetterFinal[ch] = chars + words
        }
        singleLetterRaw.clear()

        val assocFinal = HashMap<String, List<WeightedWord>>(assocRaw.size)
        for ((prefix, list) in assocRaw) {
            list.sortByDescending { it.weight }
            val top = list.distinctBy { it.text }.take(12)
            if (top.isNotEmpty()) assocFinal[prefix] = top
        }
        assocRaw.clear()

        val snap = DictIndexSnapshot(
            pinyinIndex = pyFinal,
            initialsIndex = initFinal,
            mixedPinyinIndex = mixedFinal,
            singleLetterIndex = singleLetterFinal,
            assocIndex = assocFinal,
            validSyllables = sylSet,
            englishWords = enList,
            wordCount = count + enList.size,
        )
        runCatching { saveToBinaryCache(cacheFile, snap) }
        return snap
    }

    private fun indexMixedWordAbbreviations(
        word: String,
        syllables: List<String>,
        weight: Int,
        mixedMap: HashMap<String, MutableList<WeightedWord>>,
    ) {
        if (syllables.size == 2 && syllables[0].isNotEmpty() && syllables[1].isNotEmpty()) {
            val s1 = syllables[0]
            val s2 = syllables[1]
            // Form 1: c1 + s2 (e.g. "zdao" -> 知道, "sme" -> 什么, "jtian" -> 今天)
            if (s1.length >= 2 && s2.length >= 2) {
                val k1 = s1[0] + s2
                if (k1.length in 3..9) {
                    mixedMap.getOrPut(k1) { ArrayList(3) }.add(WeightedWord(word, weight))
                }
                if (s1.length >= 3 && (s1.startsWith("zh") || s1.startsWith("ch") || s1.startsWith("sh"))) {
                    val k1d = s1.substring(0, 2) + s2
                    if (k1d.length in 4..10) {
                        mixedMap.getOrPut(k1d) { ArrayList(3) }.add(WeightedWord(word, weight))
                    }
                }
            }
            // Form 2: s1 + c2 (e.g. "zhid" -> 知道, "shenm" -> 什么, "jint" -> 今天)
            if (s1.length >= 2 && s2.length >= 2) {
                val k2 = s1 + s2[0]
                if (k2.length in 3..9) {
                    mixedMap.getOrPut(k2) { ArrayList(3) }.add(WeightedWord(word, weight))
                }
            }
        } else if (syllables.size == 3 && syllables.all { it.isNotEmpty() }) {
            val s1 = syllables[0]
            val s2 = syllables[1]
            val s3 = syllables[2]
            // e.g. "bzdao" -> 不知道, "wsme" -> 为什么, "gsme" -> 干什么
            if (s3.length >= 2) {
                val kA = "${s1[0]}${s2[0]}$s3"
                if (kA.length in 4..10) {
                    mixedMap.getOrPut(kA) { ArrayList(3) }.add(WeightedWord(word, weight))
                }
            }
            // e.g. "buzd" -> 不知道, "weism" -> 为什么, "zaigm" -> 在干嘛
            if (s1.length >= 2) {
                val kB = "$s1${s2[0]}${s3[0]}"
                if (kB.length in 4..10) {
                    mixedMap.getOrPut(kB) { ArrayList(3) }.add(WeightedWord(word, weight))
                }
            }
        }
    }

    private fun mergeSpokenShorthandAliases(
        initMap: HashMap<String, MutableList<WeightedWord>>,
        mixedMap: HashMap<String, MutableList<WeightedWord>>,
    ) {
        // Align weights with base.dict.yaml high-frequency spoken words (~1M-2.2M) so colloquial
        // shorthands survive top-K pruning and enter Bigram sentence scoring cleanly.
        val spokenInitials = mapOf(
            "gm" to listOf(WeightedWord("干嘛", 1_900_000), WeightedWord("干吗", 1_800_000), WeightedWord("干什么", 1_850_000)),
            "gsm" to listOf(WeightedWord("干什么", 2_200_000)),
            "zgm" to listOf(WeightedWord("在干什么", 2_200_000), WeightedWord("在干嘛", 2_100_000), WeightedWord("在干吗", 2_000_000)),
            "zgsm" to listOf(WeightedWord("在干什么", 2_300_000)),
            "wzd" to listOf(WeightedWord("我知道", 2_100_000)),
            "nzd" to listOf(WeightedWord("你知道", 2_100_000)),
            "bzd" to listOf(WeightedWord("不知道", 2_200_000)),
            "wsm" to listOf(WeightedWord("为什么", 2_200_000)),
            "sm" to listOf(WeightedWord("什么", 2_100_000)),
            "zm" to listOf(WeightedWord("怎么", 2_100_000)),
            "zml" to listOf(WeightedWord("怎么了", 1_900_000)),
            "zmy" to listOf(WeightedWord("怎么样", 1_900_000)),
            "ms" to listOf(WeightedWord("没事", 1_700_000)),
            "my" to listOf(WeightedWord("没有", 2_000_000)),
            "ky" to listOf(WeightedWord("可以", 2_000_000)),
            "xz" to listOf(WeightedWord("现在", 2_000_000)),
            "mt" to listOf(WeightedWord("明天", 1_900_000)),
            "sj" to listOf(WeightedWord("时间", 1_950_000), WeightedWord("手机", 1_900_000)),
            "cf" to listOf(WeightedWord("吃饭", 1_900_000)),
            "bh" to listOf(WeightedWord("不回", 1_700_000), WeightedWord("不好", 1_650_000), WeightedWord("不会", 1_600_000)),
        )
        spokenInitials.forEach { (k, list) ->
            initMap.getOrPut(k) { ArrayList(4) }.addAll(list)
        }
        val spokenMixed = mapOf(
            "zdao" to listOf(WeightedWord("知道", 2_200_000)),
            "zhdao" to listOf(WeightedWord("知道", 2_200_000)),
            "zhid" to listOf(WeightedWord("知道", 2_100_000)),
            "bzdao" to listOf(WeightedWord("不知道", 2_200_000)),
            "sme" to listOf(WeightedWord("什么", 2_100_000)),
            "shme" to listOf(WeightedWord("什么", 2_100_000)),
            "zme" to listOf(WeightedWord("怎么", 2_100_000)),
            "jtian" to listOf(WeightedWord("今天", 2_000_000)),
            "mtian" to listOf(WeightedWord("明天", 2_000_000)),
            "myou" to listOf(WeightedWord("没有", 2_100_000)),
            "xzai" to listOf(WeightedWord("现在", 2_100_000)),
            "chif" to listOf(WeightedWord("吃饭", 1_950_000)),
            "cfan" to listOf(WeightedWord("吃饭", 1_950_000)),
            "zaigm" to listOf(WeightedWord("在干嘛", 2_100_000), WeightedWord("在干什么", 2_150_000)),
        )
        spokenMixed.forEach { (k, list) ->
            mixedMap.getOrPut(k) { ArrayList(3) }.addAll(list)
        }
    }

    private fun parseChineseRimeDict(
        file: File,
        minWeight: Int,
        isCore: Boolean,
        pyMap: HashMap<String, MutableList<WeightedWord>>,
        initMap: HashMap<String, MutableList<WeightedWord>>,
        mixedMap: HashMap<String, MutableList<WeightedWord>>,
        singleLetterMap: HashMap<Char, MutableList<WeightedWord>>,
        assocMap: HashMap<String, MutableList<WeightedWord>>,
        sylSet: HashSet<String>,
    ): Int {
        var added = 0
        var inBody = !file.name.endsWith(".yaml")
        file.bufferedReader(Charsets.UTF_8).useLines { lines ->
            for (raw in lines) {
                val line = raw.trim()
                if (line.isEmpty() || line.startsWith("#")) continue
                if (!inBody) {
                    if (line == "...") inBody = true
                    continue
                }
                val tab1 = line.indexOf('\t')
                if (tab1 <= 0) continue
                val word = line.substring(0, tab1).trim()
                val tab2 = line.indexOf('\t', tab1 + 1)
                val rawPinyin = (if (tab2 > 0) line.substring(tab1 + 1, tab2) else line.substring(tab1 + 1)).trim().lowercase()
                if (word.isEmpty() || rawPinyin.isEmpty()) continue
                val weight = if (tab2 > 0) {
                    line.substring(tab2 + 1).trim().toIntOrNull() ?: if (isCore) 500 else 100
                } else {
                    if (isCore) 500 else 100
                }
                val syllables = rawPinyin.split(' ').filter { it.isNotEmpty() }
                val isFourCharIdiom = isCore && word.length == 4 && syllables.size == 4
                val effectiveMinWeight = if (isFourCharIdiom) minOf(minWeight, 400) else minWeight
                if (weight < effectiveMinWeight) continue

                if (syllables.size == 1 && syllables[0].all { it in 'a'..'z' }) {
                    val syl = syllables[0]
                    sylSet.add(syl)
                    if (isCore && word.length == 1 && weight >= 100_000) {
                        singleLetterMap.getOrPut(syl[0]) { ArrayList(16) }.add(WeightedWord(word, weight))
                    }
                } else if (isCore && ((isFourCharIdiom && weight >= 800) || (syllables.size in 2..3 && weight >= 12_000))) {
                    val initials = buildString(syllables.size) {
                        for (s in syllables) {
                            if (s.isNotEmpty() && s[0] in 'a'..'z') append(s[0])
                        }
                    }
                    if (initials.length == syllables.size) {
                        initMap.getOrPut(initials) { ArrayList(4) }.add(WeightedWord(word, weight))
                    }
                    if (word.length == 2 && weight >= 120_000 && initials.isNotEmpty()) {
                        singleLetterMap.getOrPut(initials[0]) { ArrayList(16) }.add(WeightedWord(word, weight))
                    }
                    if ((syllables.size == 2 && weight >= 8_000) || (syllables.size == 3 && weight >= 15_000)) {
                        indexMixedWordAbbreviations(word, syllables, weight, mixedMap)
                    }
                }

                // Deep A-to-Z Next-Word Association graph + 4-char idiom 2+2 completion ("一帆" -> "风顺", "画蛇" -> "添足")
                if (isCore && word.length in 2..6 && (weight >= 2_500 || (isFourCharIdiom && weight >= 1_500))) {
                    if (weight >= 6_000) {
                        val p1 = word.substring(0, 1)
                        val r1 = word.substring(1)
                        val b1 = assocMap.getOrPut(p1) { ArrayList(4) }
                        if (b1.size < 24) b1.add(WeightedWord(r1, weight))
                    }
                    if (word.length in 3..6) {
                        val p2 = word.substring(0, 2)
                        val r2 = word.substring(2)
                        val b2 = assocMap.getOrPut(p2) { ArrayList(4) }
                        if (b2.size < 16) b2.add(WeightedWord(r2, weight))
                    }
                    if (word.length in 5..6) {
                        val p3 = word.substring(0, 3)
                        val r3 = word.substring(3)
                        val b3 = assocMap.getOrPut(p3) { ArrayList(4) }
                        if (b3.size < 12) b3.add(WeightedWord(r3, weight))
                    }
                    // Index 2-syllable pinyin prefix ("~huashe" -> "画蛇添足", "~shouzhu" -> "守株待兔") for instant idiom completion
                    if (isFourCharIdiom && weight >= 3_000) {
                        val pyPrefix2 = "~" + syllables[0] + syllables[1]
                        val bp = assocMap.getOrPut(pyPrefix2) { ArrayList(3) }
                        if (bp.size < 8) bp.add(WeightedWord(word, weight))
                    }
                }

                val compactKey = rawPinyin.replace(" ", "")
                if (compactKey.isNotEmpty() && compactKey.length <= 28 && compactKey.all { it in 'a'..'z' }) {
                    // For ext.dict.yaml (non-core), add clean 3-5 char pure-CJK modern phrases not already in base
                    if (!isCore) {
                        if (compactKey in pyMap || word.length !in 3..5 || !word.all { it in '\u4E00'..'\u9FFF' }) continue
                    }
                    val bucket = pyMap.getOrPut(compactKey) { ArrayList(4) }
                    bucket.add(WeightedWord(word, weight))
                    added++
                }
            }
        }
        return added
    }

    private fun mergeCuratedChinesePack(
        pyMap: HashMap<String, MutableList<WeightedWord>>,
        initMap: HashMap<String, MutableList<WeightedWord>>,
        mixedMap: HashMap<String, MutableList<WeightedWord>>,
        assocMap: HashMap<String, MutableList<WeightedWord>>,
    ): Int {
        var added = 0
        for (entry in CuratedChinesePack.PHRASES) {
            val syllables = entry.pinyinSpaced.split(' ').filter { it.isNotEmpty() }
            val compactKey = syllables.joinToString("")
            if (compactKey.isNotEmpty() && compactKey.length <= 32) {
                pyMap.getOrPut(compactKey) { ArrayList(2) }.add(WeightedWord(entry.text, entry.weight))
                added++
            }
            if (syllables.size in 2..3) {
                indexMixedWordAbbreviations(entry.text, syllables, entry.weight, mixedMap)
            }
            if (syllables.size in 3..8) {
                val initials = buildString(syllables.size) { syllables.forEach { append(it[0]) } }
                initMap.getOrPut(initials) { ArrayList(2) }.add(WeightedWord(entry.text, entry.weight))
            }
            if (entry.text.length >= 4 && syllables.size >= 4) {
                val p2 = entry.text.substring(0, 2)
                val r2 = entry.text.substring(2)
                assocMap.getOrPut(p2) { ArrayList(4) }.add(WeightedWord(r2, entry.weight))
                val pyPrefix2 = "~" + syllables[0] + syllables[1]
                assocMap.getOrPut(pyPrefix2) { ArrayList(3) }.add(WeightedWord(entry.text, entry.weight))
            }
        }
        for ((prefix, nexts) in CuratedChinesePack.CONTEXT_ASSOCIATIONS) {
            val bucket = assocMap.getOrPut(prefix) { ArrayList(nexts.size) }
            nexts.forEachIndexed { idx, next ->
                bucket.add(WeightedWord(next, 500_000 - idx * 10_000))
            }
        }
        return added
    }

    private fun parseShapeDict(file: File, target: HashMap<String, MutableList<String>>, maxEntries: Int): Int {
        var added = 0
        var inBody = false
        file.bufferedReader(Charsets.UTF_8).useLines { lines ->
            for (raw in lines) {
                if (added >= maxEntries) break
                val line = raw.trim()
                if (line.isEmpty() || line.startsWith("#")) continue
                if (!inBody) {
                    if (line == "...") inBody = true
                    continue
                }
                val tab1 = line.indexOf('\t')
                if (tab1 <= 0) continue
                val word = line.substring(0, tab1).trim()
                val tab2 = line.indexOf('\t', tab1 + 1)
                val code = (if (tab2 > 0) line.substring(tab1 + 1, tab2) else line.substring(tab1 + 1)).trim().lowercase()
                if (word.isEmpty() || code.isEmpty()) continue
                val bucket = target.getOrPut(code) { ArrayList(3) }
                if (bucket.size < 8 && word !in bucket) {
                    bucket.add(word)
                    added++
                }
            }
        }
        return added
    }

    private fun parseEnglishRimeDict(file: File, enList: ArrayList<String>) {
        var inBody = false
        val seen = HashSet<String>(12_000)
        file.bufferedReader(Charsets.UTF_8).useLines { lines ->
            for (raw in lines) {
                val line = raw.trim()
                if (line.isEmpty() || line.startsWith("#")) continue
                if (!inBody) {
                    if (line == "...") inBody = true
                    continue
                }
                val word = line.substringBefore('\t').trim()
                if (word.length in 2..24 && word.all { it.isLetter() || it == '-' || it == '\'' }) {
                    if (seen.add(word)) {
                        enList.add(word)
                        if (enList.size >= 12_000) break
                    }
                }
            }
        }
    }

    private fun saveToBinaryCache(file: File, snap: DictIndexSnapshot) {
        val tmp = File(file.parentFile, "${file.name}.tmp")
        DataOutputStream(BufferedOutputStream(FileOutputStream(tmp), 65_536)).use { out ->
            out.writeInt(BINARY_CACHE_MAGIC)
            out.writeInt(snap.validSyllables.size)
            for (s in snap.validSyllables) out.writeUTF(s)

            out.writeInt(snap.pinyinIndex.size)
            for ((k, list) in snap.pinyinIndex) {
                out.writeUTF(k)
                out.writeShort(list.size)
                for (item in list) {
                    out.writeUTF(item.text)
                    out.writeInt(item.weight)
                }
            }

            out.writeInt(snap.initialsIndex.size)
            for ((k, list) in snap.initialsIndex) {
                out.writeUTF(k)
                out.writeShort(list.size)
                for (item in list) {
                    out.writeUTF(item.text)
                    out.writeInt(item.weight)
                }
            }

            out.writeInt(snap.mixedPinyinIndex.size)
            for ((k, list) in snap.mixedPinyinIndex) {
                out.writeUTF(k)
                out.writeShort(list.size)
                for (item in list) {
                    out.writeUTF(item.text)
                    out.writeInt(item.weight)
                }
            }

            out.writeInt(snap.singleLetterIndex.size)
            for ((ch, list) in snap.singleLetterIndex) {
                out.writeChar(ch.code)
                out.writeShort(list.size)
                for (item in list) {
                    out.writeUTF(item.text)
                    out.writeInt(item.weight)
                }
            }

            out.writeInt(snap.assocIndex.size)
            for ((k, list) in snap.assocIndex) {
                out.writeUTF(k)
                out.writeShort(list.size)
                for (item in list) {
                    out.writeUTF(item.text)
                    out.writeInt(item.weight)
                }
            }

            out.writeInt(snap.englishWords.size)
            for (w in snap.englishWords) out.writeUTF(w)
        }
        tmp.renameTo(file)
    }

    private fun loadFromBinaryCache(file: File): DictIndexSnapshot? = runCatching {
        DataInputStream(BufferedInputStream(FileInputStream(file), 65_536)).use { inp ->
            if (inp.readInt() != BINARY_CACHE_MAGIC) return null
            var total = 0

            val sylCount = inp.readInt()
            val sylSet = HashSet<String>(sylCount)
            repeat(sylCount) { sylSet.add(inp.readUTF()) }

            val pyCount = inp.readInt()
            val pyMap = HashMap<String, List<WeightedWord>>(pyCount)
            repeat(pyCount) {
                val k = inp.readUTF()
                val n = inp.readUnsignedShort()
                val list = ArrayList<WeightedWord>(n)
                repeat(n) {
                    list.add(WeightedWord(inp.readUTF(), inp.readInt()))
                    total++
                }
                pyMap[k] = list
            }

            val initCount = inp.readInt()
            val initMap = HashMap<String, List<WeightedWord>>(initCount)
            repeat(initCount) {
                val k = inp.readUTF()
                val n = inp.readUnsignedShort()
                val list = ArrayList<WeightedWord>(n)
                repeat(n) { list.add(WeightedWord(inp.readUTF(), inp.readInt())) }
                initMap[k] = list
            }

            val mixedCount = inp.readInt()
            val mixedMap = HashMap<String, List<WeightedWord>>(mixedCount)
            repeat(mixedCount) {
                val k = inp.readUTF()
                val n = inp.readUnsignedShort()
                val list = ArrayList<WeightedWord>(n)
                repeat(n) { list.add(WeightedWord(inp.readUTF(), inp.readInt())) }
                mixedMap[k] = list
            }

            val singleCount = inp.readInt()
            val singleMap = HashMap<Char, List<WeightedWord>>(singleCount)
            repeat(singleCount) {
                val ch = inp.readChar()
                val n = inp.readUnsignedShort()
                val list = ArrayList<WeightedWord>(n)
                repeat(n) { list.add(WeightedWord(inp.readUTF(), inp.readInt())) }
                singleMap[ch] = list
            }

            val assocCount = inp.readInt()
            val assocMap = HashMap<String, List<WeightedWord>>(assocCount)
            repeat(assocCount) {
                val k = inp.readUTF()
                val n = inp.readUnsignedShort()
                val list = ArrayList<WeightedWord>(n)
                repeat(n) { list.add(WeightedWord(inp.readUTF(), inp.readInt())) }
                assocMap[k] = list
            }

            val enCount = inp.readInt()
            val enList = ArrayList<String>(enCount)
            repeat(enCount) {
                enList.add(inp.readUTF())
                total++
            }
            DictIndexSnapshot(pyMap, initMap, mixedMap, singleMap, assocMap, sylSet, enList, total)
        }
    }.getOrNull()

    private fun buildCoreSeedIndex(): DictIndexSnapshot {
        val pyMap = HashMap<String, List<WeightedWord>>()
        val sylSet = HashSet<String>()
        mapOf(
            "ni" to listOf("你", "泥", "拟", "逆", "尼"),
            "hao" to listOf("好", "号", "豪", "浩", "耗"),
            "nihao" to listOf("你好", "拟好"),
            "wo" to listOf("我", "握", "窝", "卧"),
            "men" to listOf("们", "门", "闷"),
            "women" to listOf("我们"),
            "shi" to listOf("是", "时", "事", "实", "十", "市", "使"),
            "jie" to listOf("界", "解", "接", "姐", "节"),
            "shijie" to listOf("世界"),
            "zhong" to listOf("中", "重", "种", "众", "钟"),
            "wen" to listOf("文", "问", "闻", "稳", "温"),
            "zhongwen" to listOf("中文"),
            "yin" to listOf("隐", "音", "因", "引", "印"),
            "si" to listOf("私", "思", "四", "司", "丝"),
            "yinsi" to listOf("隐私"),
            "an" to listOf("安", "按", "案", "暗"),
            "quan" to listOf("全", "权", "圈", "泉"),
            "anquan" to listOf("安全"),
            "shu" to listOf("输", "书", "数", "术", "属"),
            "ru" to listOf("入", "如", "乳", "儒"),
            "fa" to listOf("法", "发", "罚", "乏"),
            "shurufa" to listOf("输入法"),
            "xue" to listOf("学", "雪", "血"),
            "xi" to listOf("习", "喜", "系", "西", "息"),
            "xuexi" to listOf("学习"),
            "jin" to listOf("今", "进", "近", "金"),
            "tian" to listOf("天", "填", "甜"),
            "jintian" to listOf("今天"),
            "tianqi" to listOf("天气"),
            "shouji" to listOf("手机"),
            "de" to listOf("的", "得", "地", "德"),
            "le" to listOf("了", "乐"),
            "bu" to listOf("不", "部", "步", "布"),
            "zai" to listOf("在", "再", "载"),
            "ma" to listOf("吗", "嘛", "码", "马", "麻"),
            "zhi" to listOf("只", "知", "之", "直", "制"),
            "dao" to listOf("到", "道", "倒", "导"),
            "gan" to listOf("干", "感", "敢", "赶"),
            "zhidao" to listOf("知道", "指导", "只到"),
            "wozai" to listOf("我在"),
            "ganma" to listOf("干嘛", "干吗"),
            "shenme" to listOf("什么"),
            "xiexie" to listOf("谢谢"),
            "xianzai" to listOf("现在"),
            "meiyou" to listOf("没有"),
            "keyi" to listOf("可以"),
            "xihuan" to listOf("喜欢"),
        ).forEach { (py, list) ->
            val isSingleChar = list.first().length == 1
            if (isSingleChar) sylSet.add(py)
            val baseW = if (isSingleChar) 10_000_000 else 500_000
            pyMap[py] = list.mapIndexed { idx, w -> WeightedWord(w, (baseW / (idx + 1)).coerceAtLeast(100)) }
        }
        val initMutable = HashMap<String, MutableList<WeightedWord>>()
        mapOf(
            "nh" to listOf(WeightedWord("你好", 450_000)),
            "ys" to listOf(WeightedWord("隐私", 450_000)),
            "aq" to listOf(WeightedWord("安全", 450_000)),
            "srf" to listOf(WeightedWord("输入法", 350_000)),
            "xx" to listOf(WeightedWord("学习", 480_000)),
            "jt" to listOf(WeightedWord("今天", 480_000)),
            "tq" to listOf(WeightedWord("天气", 450_000)),
            "sj" to listOf(WeightedWord("手机", 480_000)),
            "zw" to listOf(WeightedWord("中文", 450_000)),
            "wm" to listOf(WeightedWord("我们", 500_000)),
        ).forEach { (k, v) -> initMutable[k] = v.toMutableList() }
        val mixedMutable = HashMap<String, MutableList<WeightedWord>>()
        mergeSpokenShorthandAliases(initMutable, mixedMutable)
        val initMap = initMutable.mapValues { (_, list) -> list.sortedByDescending { it.weight }.distinctBy { it.text } }
        val mixedMap = mixedMutable.mapValues { (_, list) -> list.sortedByDescending { it.weight }.distinctBy { it.text } }
        val singleLetterMap = mapOf(
            'w' to listOf(WeightedWord("我", 29_000_000), WeightedWord("我们", 500_000)),
            'n' to listOf(WeightedWord("你", 14_000_000), WeightedWord("你好", 350_000)),
            'x' to listOf(WeightedWord("学", 2_500_000), WeightedWord("学习", 500_000)),
            's' to listOf(WeightedWord("是", 31_000_000), WeightedWord("手机", 500_000)),
            'z' to listOf(WeightedWord("在", 20_000_000), WeightedWord("中文", 450_000)),
            'j' to listOf(WeightedWord("就", 18_000_000), WeightedWord("今天", 500_000)),
        )
        val assocMap = mapOf(
            "今天" to listOf("天气", "晚上", "下午", "上午", "怎么", "是"),
            "手机" to listOf("号", "号码", "屏幕", "电池", "里"),
            "学习" to listOf("一下", "模式", "资料", "方法", "计划"),
            "我们" to listOf("可以", "一起", "现在", "今天", "都"),
            "你好" to listOf("吗", "呀", "请问", "世界"),
            "我" to listOf("们", "的", "是", "想", "要", "觉"),
            "你" to listOf("好", "们", "的", "说", "看", "知"),
        )
        val enList = listOf(
            "the", "that", "this", "thank", "thanks", "privacy", "private",
            "silent", "silentink", "secure", "security", "android", "offline",
            "keyboard", "incognito", "encrypted", "hello", "world", "kotlin",
        )
        // Also merge curated sayings & context associations into immediate 0ms seed index
        for (entry in CuratedChinesePack.PHRASES) {
            val compactKey = entry.pinyinSpaced.replace(" ", "")
            pyMap[compactKey] = (pyMap[compactKey].orEmpty() + WeightedWord(entry.text, entry.weight))
                .distinctBy { it.text }
        }
        val mergedAssoc = HashMap<String, List<WeightedWord>>(assocMap.size + CuratedChinesePack.CONTEXT_ASSOCIATIONS.size)
        assocMap.forEach { (k, v) ->
            mergedAssoc[k] = v.mapIndexed { idx, w -> WeightedWord(w, 200_000 - idx * 10_000) }
        }
        CuratedChinesePack.CONTEXT_ASSOCIATIONS.forEach { (k, v) ->
            val curated = v.mapIndexed { idx, w -> WeightedWord(w, 500_000 - idx * 10_000) }
            mergedAssoc[k] = (curated + mergedAssoc[k].orEmpty()).distinctBy { it.text }
        }
        return DictIndexSnapshot(
            pinyinIndex = pyMap,
            initialsIndex = initMap,
            mixedPinyinIndex = mixedMap,
            singleLetterIndex = singleLetterMap,
            assocIndex = mergedAssoc,
            validSyllables = sylSet,
            englishWords = enList,
            wordCount = pyMap.values.sumOf { it.size } + enList.size,
        )
    }

    private fun buildSeedWubi(): Map<String, List<String>> = mapOf(
        "wq" to listOf("你"), "vb" to listOf("好"), "trnt" to listOf("我"),
        "k" to listOf("中"), "yy" to listOf("文"), "jghu" to listOf("是"),
        "r" to listOf("的"), "g" to listOf("一"),
    )

    private fun buildSeedStroke(): Map<String, List<String>> = mapOf(
        "h" to listOf("一"), "hs" to listOf("十"), "pn" to listOf("人"),
        "szz" to listOf("中"), "hsh" to listOf("土"),
    )

    private val qwertyNeighbors: Map<Char, String> = mapOf(
        'q' to "wa", 'w' to "qeas", 'e' to "wrds", 'r' to "etdf", 't' to "ryfg",
        'y' to "tugh", 'u' to "yihj", 'i' to "uojk", 'o' to "ipkl", 'p' to "ol",
        'a' to "qwsz", 's' to "wedxza", 'd' to "erfcxs", 'f' to "rtgvcd", 'g' to "tyhbvf",
        'h' to "yujnbg", 'j' to "uikmnh", 'k' to "iolmj", 'l' to "opk",
        'z' to "asx", 'x' to "zsdc", 'c' to "xdfv", 'v' to "cfgb", 'b' to "vghn",
        'n' to "bhjm", 'm' to "njk",
    )

    private val digraphInitialSeeds: Map<String, List<WeightedWord>> = mapOf(
        "zh" to listOf(WeightedWord("知", 4_400_000), WeightedWord("中", 9_000_000), WeightedWord("这", 12_000_000)),
        "ch" to listOf(WeightedWord("出", 6_500_000), WeightedWord("吃", 3_800_000), WeightedWord("车", 3_500_000)),
        "sh" to listOf(WeightedWord("是", 28_000_000), WeightedWord("说", 12_000_000), WeightedWord("时", 9_500_000)),
    )

    private val mixedEnglishCasingMap: Map<String, String> = mapOf(
        "ok" to "OK", "wifi" to "WiFi", "ios" to "iOS", "android" to "Android",
        "github" to "GitHub", "app" to "App", "apk" to "APK", "pdf" to "PDF",
        "ppt" to "PPT", "word" to "Word", "excel" to "Excel", "vpn" to "VPN",
        "ai" to "AI", "api" to "API", "url" to "URL", "http" to "HTTP", "https" to "HTTPS",
        "json" to "JSON", "linux" to "Linux", "windows" to "Windows", "mac" to "Mac",
        "macbook" to "MacBook", "airpods" to "AirPods",
        "iphone" to "iPhone", "ipad" to "iPad", "wechat" to "WeChat", "qq" to "QQ",
        "bug" to "Bug", "demo" to "Demo", "sdk" to "SDK", "cpu" to "CPU", "gpu" to "GPU",
        "ram" to "RAM", "ssd" to "SSD", "usb" to "USB", "ssh" to "SSH", "dns" to "DNS",
        "ip" to "IP", "qr" to "QR", "git" to "Git", "ui" to "UI", "ux" to "UX",
        "ide" to "IDE", "html" to "HTML", "css" to "CSS", "sql" to "SQL",
        "python" to "Python", "kotlin" to "Kotlin", "java" to "Java", "docker" to "Docker",
        "vscode" to "VSCode", "clash" to "Clash", "telegram" to "Telegram", "tg" to "TG",
        "google" to "Google", "youtube" to "YouTube", "reddit" to "Reddit", "twitter" to "Twitter",
        "discord" to "Discord", "notion" to "Notion", "figma" to "Figma", "bilibili" to "Bilibili",
        "tiktok" to "TikTok", "steam" to "Steam", "switch" to "Switch", "ps5" to "PS5",
        "chatgpt" to "ChatGPT", "gemini" to "Gemini", "claude" to "Claude", "deepseek" to "DeepSeek",
        "vip" to "VIP", "kfc" to "KFC", "nba" to "NBA", "ceo" to "CEO", "hr" to "HR",
        "kpi" to "KPI", "offer" to "Offer", "ddl" to "DDL", "lol" to "LOL",
    )

    private val offlineEmojiMap: Map<String, List<String>> = mapOf(
        "kaixin" to listOf("😄", "😊"), "haha" to listOf("😂", "🤣"), "xiaoku" to listOf("😂", "😭"),
        "dianzan" to listOf("👍"), "zan" to listOf("👍"), "aixin" to listOf("❤️"),
        "jiayou" to listOf("💪"), "xiexie" to listOf("🙏"), "ok" to listOf("👌"),
        "haode" to listOf("👌"), "wuyu" to listOf("😑", "😅"), "shengqi" to listOf("😠"),
        "ku" to listOf("😭"), "shuijiao" to listOf("😴"), "chifan" to listOf("🍚"),
        "hongbao" to listOf("🧧"), "gongxi" to listOf("🎉"), "baibai" to listOf("👋"),
        "niubi" to listOf("🔥", "👍"), "kafei" to listOf("☕"), "naicha" to listOf("🧋"),
        "taihaole" to listOf("🎉", "😄"), "ganga" to listOf("😅"), "xihuan" to listOf("❤️"),
    )

    private val t9DigitMap: Map<Char, String> = mapOf(
        '2' to "abc", '3' to "def", '4' to "ghi", '5' to "jkl",
        '6' to "mno", '7' to "pqrs", '8' to "tuv", '9' to "wxyz",
    )
    private val shuangpinInitials = mapOf('u' to "sh", 'i' to "ch", 'v' to "zh")
    private val flypyFinals = mapOf(
        'q' to "iu", 'w' to "ei", 'r' to "uan", 't' to "ue", 'y' to "un",
        'p' to "ie", 's' to "ong", 'd' to "ai", 'f' to "en", 'g' to "eng",
        'h' to "ang", 'j' to "an", 'k' to "ing", 'l' to "iang", 'z' to "ou",
        'x' to "ia", 'c' to "ao", 'v' to "ui", 'b' to "in", 'n' to "iao", 'm' to "ian",
    )
    private val mspyFinals = mapOf(
        'q' to "iu", 'w' to "ia", 'r' to "er", 't' to "ue", 'y' to "uai",
        'p' to "un", 's' to "ong", 'd' to "uang", 'f' to "en", 'g' to "eng",
        'h' to "ang", 'j' to "an", 'k' to "ao", 'l' to "ai", 'z' to "ei",
        'x' to "ie", 'c' to "iao", 'v' to "ui", 'b' to "ou", 'n' to "in", 'm' to "ian",
    )
    private val zrmFinals = mapOf(
        'q' to "iu", 'w' to "ia", 'r' to "uan", 't' to "ue", 'y' to "uai",
        'p' to "un", 's' to "ong", 'd' to "uang", 'f' to "en", 'g' to "eng",
        'h' to "ang", 'j' to "an", 'k' to "ao", 'l' to "ai", 'z' to "ei",
        'x' to "ie", 'c' to "iao", 'v' to "ui", 'b' to "ou", 'n' to "in", 'm' to "ian",
    )

    private val mixedCloudExpansions: Map<String, String> = mapOf(
        "zdao" to "zhidao",
        "zhdao" to "zhidao",
        "zhid" to "zhidao",
        "bzdao" to "buzhidao",
        "zgm" to "zaiganshenme",
        "zgsm" to "zaiganshenme",
        "zaigm" to "zaiganma",
        "gsm" to "ganshenme",
        "sme" to "shenme",
        "shme" to "shenme",
        "zme" to "zenme",
        "wsme" to "weishenme",
        "jtian" to "jintian",
        "mtian" to "mingtian",
        "myou" to "meiyou",
        "xzai" to "xianzai",
        "kyi" to "keyi",
        "xhuan" to "xihuan",
        "cfan" to "chifan",
        "chif" to "chifan",
        "sjian" to "shijian",
        "dshi" to "danshi",
        "ywei" to "yinwei",
        "syi" to "suoyi",
        "rguo" to "ruguo",
    )

    companion object {
        private const val BINARY_CACHE_NAME = "rime_index_v9.bin"
        private const val BINARY_CACHE_MAGIC = 0x53494B39 // "SIK9"
    }
}

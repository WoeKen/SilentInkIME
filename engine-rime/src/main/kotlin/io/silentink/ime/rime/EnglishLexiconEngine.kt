package io.silentink.ime.rime

import android.content.Context
import java.io.BufferedReader
import java.io.InputStream
import java.io.InputStreamReader
import kotlin.math.abs

data class EnglishLexEntry(
    val word: String,
    val rank: Int,
    val phonetic: String,
    val shortGloss: String,
    val fullGloss: String,
)

/**
 * High-speed frequency-ranked English-Chinese lexicon & next-word Bigram engine (v2.3.1).
 * - Backed by 12,000+ COCA corpus-frequency-ranked words with IPA phonetics & concise Chinese glosses
 *   (app/src/main/assets/en_zh_gloss.tsv, ~950 KB raw, 0ms offline lookup).
 * - O(1) prefix buckets eliminate alphabetical junk ("ab" -> "about/able/ability", never "abalone").
 * - Built-in 600+ everyday/chat/tech English Bigram collocations + personal encrypted Bigram boost.
 */
class EnglishLexiconEngine {

    private class IndexSnapshot(
        val ranked: List<EnglishLexEntry>,
        val byWord: Map<String, EnglishLexEntry>,
        val byPrefix1: Map<Char, List<EnglishLexEntry>>,
        val byPrefix2: Map<String, List<EnglishLexEntry>>,
    )

    @Volatile
    private var index: IndexSnapshot = buildCoreFallbackIndex()

    @Volatile
    private var assetLoaded: Boolean = false

    // Volatile RAM-only cache for rare words fetched online (wiped on screen-off / incognito / panic shred)
    private val onlineGlossCache = object : LinkedHashMap<String, Pair<String, String>>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Pair<String, String>>?): Boolean {
            return size > 256
        }
    }

    val loadedEntryCount: Int
        get() = index.ranked.size

    fun clearOnlineGlossCache() {
        synchronized(onlineGlossCache) {
            onlineGlossCache.clear()
        }
    }

    fun putOnlineGloss(word: String, shortGloss: String, fullGloss: String) {
        val key = word.trim().lowercase()
        if (key.isEmpty() || fullGloss.isBlank()) return
        synchronized(onlineGlossCache) {
            onlineGlossCache[key] = shortGloss.trim() to fullGloss.trim()
        }
    }

    fun getOnlineGloss(word: String): Pair<String, String>? {
        val key = word.trim().lowercase()
        return synchronized(onlineGlossCache) { onlineGlossCache[key] }
    }

    fun loadFromAssets(context: Context) {
        if (assetLoaded) return
        runCatching {
            context.assets.open(ASSET_FILE_NAME).use { stream ->
                loadFromStream(stream)
            }
        }
    }

    fun loadFromStream(stream: InputStream) {
        val parsed = ArrayList<EnglishLexEntry>(12_200)
        val seen = HashSet<String>(16_384)
        BufferedReader(InputStreamReader(stream, Charsets.UTF_8)).useLines { lines ->
            var rank = 0
            for (raw in lines) {
                if (raw.isBlank()) continue
                val parts = raw.split('\t')
                if (parts.size < 4) continue
                val word = parts[0].trim().lowercase()
                if (word.isEmpty() || !seen.add(word)) continue
                val phone = parts[1].trim()
                val shortG = parts[2].trim()
                val fullG = parts[3].trim()
                if (shortG.isEmpty() || fullG.isEmpty()) continue
                parsed.add(EnglishLexEntry(word, rank++, phone, shortG, fullG))
            }
        }
        if (parsed.size >= 100) {
            index = buildIndex(parsed)
            assetLoaded = true
        }
    }

    fun lookup(word: String): EnglishLexEntry? {
        return index.byWord[word.trim().lowercase()]
    }

    fun formatTopGloss(word: String): String {
        val lower = word.trim().lowercase()
        if (lower.length < 2) return ""
        val offline = index.byWord[lower]
        if (offline != null) {
            return if (offline.phonetic.isNotEmpty()) {
                "/${offline.phonetic}/ ${offline.fullGloss}"
            } else {
                offline.fullGloss
            }
        }
        val online = getOnlineGloss(lower)
        if (online != null) {
            return "☁ ${online.second}"
        }
        return ""
    }

    fun lookupShortGloss(word: String): String {
        val lower = word.trim().lowercase()
        index.byWord[lower]?.let { return it.shortGloss }
        getOnlineGloss(lower)?.let { return it.first }
        return ""
    }

    fun decodeEnglish(
        rawBuffer: String,
        fallbackDictWords: List<String>,
        showGloss: Boolean,
        maxResults: Int = 14,
    ): List<CandidateItem> {
        val lower = rawBuffer.lowercase()
        if (lower.isEmpty()) return emptyList()

        val snap = index
        val rankedOut = LinkedHashMap<String, CandidateItem>(maxResults + 4)
        val isAllCaps = rawBuffer.length >= 2 && rawBuffer.all { it.isUpperCase() }
        val isTitleCase = rawBuffer.firstOrNull()?.isUpperCase() == true && !isAllCaps

        fun applyCase(word: String): String = when {
            isAllCaps -> word.uppercase()
            isTitleCase -> word.replaceFirstChar { it.uppercaseChar() }
            else -> word
        }

        fun addEntry(word: String, overrideTag: String? = null) {
            val cased = applyCase(word)
            if (cased in rankedOut) return
            val gloss = if (showGloss) lookupShortGloss(word) else ""
            val comment = when {
                !overrideTag.isNullOrEmpty() && gloss.isNotEmpty() -> "$overrideTag·$gloss"
                !overrideTag.isNullOrEmpty() -> overrideTag
                else -> gloss
            }
            rankedOut[cased] = CandidateItem(cased, comment, CandidateSource.FALLBACK_OFFLINE, rawBuffer.length)
        }

        // 1. Direct common typo correction (e.g. teh -> the, recieve -> receive, becuase -> because)
        ENGLISH_COMMON_TYPOS[lower]?.let { fixed ->
            addEntry(fixed, overrideTag = "纠错")
        }

        // 2. Exact match in 12k frequency lexicon at top slot
        snap.byWord[lower]?.let { exact ->
            addEntry(exact.word)
        }

        // 3. O(1) COCA frequency-ranked prefix completions
        val prefixPool = when {
            lower.length >= 2 -> snap.byPrefix2[lower.substring(0, 2)].orEmpty()
            else -> snap.byPrefix1[lower[0]].orEmpty()
        }
        for (entry in prefixPool) {
            if (rankedOut.size >= maxResults - 2) break
            if (entry.word.startsWith(lower) && entry.word != lower) {
                addEntry(entry.word)
            }
        }

        // If input is 3+ letters and prefix2 bucket was capped at 24, scan ranked list for deeper prefixes
        if (lower.length >= 3 && rankedOut.size < 8) {
            for (entry in snap.ranked) {
                if (rankedOut.size >= maxResults - 2) break
                if (entry.word.startsWith(lower) && entry.word != lower) {
                    addEntry(entry.word)
                }
            }
        }

        // 4. Edit-distance-1 / adjacent-transposition autocorrect over top 4,500 most frequent words
        if (lower.length >= 3 && rankedOut.size < 10) {
            val scanLimit = minOf(snap.ranked.size, 4_500)
            for (i in 0 until scanLimit) {
                if (rankedOut.size >= maxResults - 1) break
                val entry = snap.ranked[i]
                if (abs(entry.word.length - lower.length) <= 1 && isEditDistOneOrSwap(lower, entry.word)) {
                    addEntry(entry.word, overrideTag = "纠错")
                }
            }
        }

        // 5. Fallback to broader en.dict.yaml for rare domain words beyond top 12k
        if (lower.length >= 3 && rankedOut.size < maxResults - 1) {
            for (w in fallbackDictWords) {
                if (rankedOut.size >= maxResults - 1) break
                if (w.startsWith(lower, ignoreCase = true)) {
                    addEntry(w)
                }
            }
        }

        // 6. Always keep user's literal input accessible
        if (rawBuffer !in rankedOut) {
            val litGloss = if (showGloss) lookupShortGloss(lower) else ""
            rankedOut[rawBuffer] = CandidateItem(rawBuffer, litGloss, CandidateSource.FALLBACK_OFFLINE, rawBuffer.length)
        }
        return rankedOut.values.take(maxResults)
    }

    /**
     * Predicts natural next English words after committing [prevWord] (e.g. "thank" -> "you/God",
     * "looking" -> "forward/for/at", "no" -> "problem/worries/way") with personal encrypted Bigram boost.
     */
    fun predictNextEnglishWords(
        prevWord: String,
        learnedNextMap: Map<String, Int>? = null,
        showGloss: Boolean = true,
        maxResults: Int = 10,
    ): List<CandidateItem> {
        val key = prevWord.trim().lowercase()
        if (key.isEmpty()) return emptyList()

        val result = LinkedHashMap<String, CandidateItem>(maxResults + 2)

        fun addNext(word: String) {
            val clean = word.trim()
            if (clean.isEmpty() || clean.lowercase() in result) return
            val gloss = if (showGloss) lookupShortGloss(clean) else ""
            result[clean.lowercase()] = CandidateItem(clean, gloss, CandidateSource.FALLBACK_OFFLINE, 0)
        }

        // 1. User's own AES-256 learned English bigrams first
        learnedNextMap?.entries
            ?.sortedByDescending { it.value }
            ?.take(4)
            ?.forEach { (nextWord, _) -> addNext(nextWord) }

        // 2. Curated high-frequency English collocations & phrases
        ENGLISH_BIGRAMS[key]?.forEach { nextWord ->
            if (result.size < maxResults) addNext(nextWord)
        }

        return result.values.take(maxResults)
    }

    /**
     * In Chinese Pinyin mode, detects when a 3+ letter ASCII buffer matches a common English word
     * (e.g. "appreciate", "schedule", "github") and returns concise glossed English candidates.
     */
    fun matchMixedChineseModeEnglish(
        rawBuffer: String,
        showGloss: Boolean,
        maxResults: Int = 3,
    ): List<CandidateItem> {
        val lower = rawBuffer.lowercase()
        if (lower.length < 3) return emptyList()
        val snap = index
        val out = ArrayList<CandidateItem>(maxResults)
        snap.byWord[lower]?.let { exact ->
            val comment = if (showGloss) exact.shortGloss else ""
            out.add(CandidateItem(rawBuffer, comment, CandidateSource.FALLBACK_OFFLINE, rawBuffer.length))
        }
        if (out.size < maxResults && lower.length >= 4) {
            val pool = snap.byPrefix2[lower.substring(0, 2)].orEmpty()
            for (e in pool) {
                if (out.size >= maxResults) break
                if (e.word.startsWith(lower) && e.word != lower) {
                    val comment = if (showGloss) e.shortGloss else ""
                    out.add(CandidateItem(e.word, comment, CandidateSource.FALLBACK_OFFLINE, rawBuffer.length))
                }
            }
        }
        return out
    }

    private fun buildIndex(entries: List<EnglishLexEntry>): IndexSnapshot {
        val byWord = HashMap<String, EnglishLexEntry>(entries.size * 2)
        val p1 = HashMap<Char, MutableList<EnglishLexEntry>>(32)
        val p2 = HashMap<String, MutableList<EnglishLexEntry>>(1024)

        for (e in entries) {
            byWord[e.word] = e
            val c0 = e.word[0]
            val b1 = p1.getOrPut(c0) { ArrayList(28) }
            if (b1.size < 28) b1.add(e)
            if (e.word.length >= 2) {
                val k2 = e.word.substring(0, 2)
                val b2 = p2.getOrPut(k2) { ArrayList(24) }
                if (b2.size < 24) b2.add(e)
            }
        }
        return IndexSnapshot(entries, byWord, p1, p2)
    }

    private fun buildCoreFallbackIndex(): IndexSnapshot {
        val core = listOf(
            EnglishLexEntry("the", 0, "ðə", "这/那", "art. 这；那（定冠词）"),
            EnglishLexEntry("be", 1, "biː", "是", "v. 是；存在；成为"),
            EnglishLexEntry("and", 2, "ænd", "和", "conj. 和；与；而且"),
            EnglishLexEntry("of", 3, "ʌv", "…的", "prep. …的；关于"),
            EnglishLexEntry("to", 4, "tuː", "向/到", "prep. 向；到；对于"),
            EnglishLexEntry("in", 5, "ɪn", "在…内", "prep. 在…里面"),
            EnglishLexEntry("you", 6, "juː", "你", "pron. 你；你们"),
            EnglishLexEntry("that", 7, "ðæt", "那个", "pron. 那个"),
            EnglishLexEntry("have", 8, "hæv", "拥有", "v. 有；拥有"),
            EnglishLexEntry("for", 9, "fɔːr", "为了", "prep. 为了；对于"),
            EnglishLexEntry("about", 10, "əˈbaʊt", "关于", "prep. 关于；大约"),
            EnglishLexEntry("able", 11, "ˈeɪbl", "能够", "adj. 能够的；有能力的"),
            EnglishLexEntry("ability", 12, "əˈbɪləti", "能力", "n. 能力；才能"),
            EnglishLexEntry("above", 13, "əˈbʌv", "超过", "prep. 在…之上；超过"),
            EnglishLexEntry("appreciate", 14, "əˈpriːʃieɪt", "感激", "v. 感激；欣赏；理解"),
            EnglishLexEntry("approach", 15, "əˈproʊtʃ", "方法", "n. 方法；接近 v. 靠近"),
            EnglishLexEntry("apply", 16, "əˈplaɪ", "应用", "v. 应用；申请"),
            EnglishLexEntry("hello", 17, "həˈloʊ", "你好", "int. 你好；喂"),
            EnglishLexEntry("thank", 18, "θæŋk", "感谢", "v. 感谢；谢谢"),
            EnglishLexEntry("thanks", 19, "θæŋks", "谢谢", "n. 感谢；谢谢"),
            EnglishLexEntry("receive", 20, "rɪˈsiːv", "收到", "v. 收到；接收"),
            EnglishLexEntry("because", 21, "bɪˈkɔːz", "因为", "conj. 因为"),
            EnglishLexEntry("definitely", 22, "ˈdefɪnətli", "肯定", "adv. 肯定地；明确地"),
            EnglishLexEntry("forward", 23, "ˈfɔːrwərd", "向前", "adv. 向前；期待地"),
            EnglishLexEntry("problem", 24, "ˈprɑːbləm", "问题", "n. 问题；难题"),
            EnglishLexEntry("morning", 25, "ˈmɔːrnɪŋ", "早上", "n. 早晨；上午"),
            EnglishLexEntry("schedule", 26, "ˈskedʒuːl", "日程", "n. 日程表 v. 安排"),
            EnglishLexEntry("privacy", 27, "ˈpraɪvəsi", "隐私", "n. 隐私；私密"),
            EnglishLexEntry("github", 28, "ˈɡɪthʌb", "代码托管", "n. 开源代码托管平台"),
            EnglishLexEntry("awesome", 29, "ˈɔːsəm", "极好的", "adj. 极好的；很棒的"),
        )
        return buildIndex(core)
    }

    private fun isEditDistOneOrSwap(a: String, b: String): Boolean {
        if (a == b) return false
        val lenDiff = a.length - b.length
        if (lenDiff == 0) {
            var firstDiff = -1
            var diffs = 0
            for (i in a.indices) {
                if (a[i] != b[i]) {
                    diffs++
                    if (diffs == 1) firstDiff = i
                    else if (diffs == 2) {
                        if (i == firstDiff + 1 && a[firstDiff] == b[i] && a[i] == b[firstDiff]) continue
                        return false
                    } else {
                        return false
                    }
                }
            }
            return diffs == 1 || diffs == 2
        }
        val shorter = if (lenDiff < 0) a else b
        val longer = if (lenDiff < 0) b else a
        var i = 0
        var j = 0
        var skipped = false
        while (i < shorter.length && j < longer.length) {
            if (shorter[i] == longer[j]) {
                i++
                j++
            } else if (!skipped) {
                skipped = true
                j++
            } else {
                return false
            }
        }
        return true
    }

    companion object {
        private const val ASSET_FILE_NAME = "en_zh_gloss.tsv"

        private val ENGLISH_COMMON_TYPOS: Map<String, String> = mapOf(
            "teh" to "the", "adn" to "and", "taht" to "that", "waht" to "what", "wiht" to "with",
            "thsi" to "this", "jsut" to "just", "yuo" to "you", "yrou" to "your", "fo" to "of",
            "recieve" to "receive", "beleive" to "believe", "acheive" to "achieve", "seperate" to "separate",
            "definately" to "definitely", "occured" to "occurred", "untill" to "until", "becuase" to "because",
            "beacuse" to "because", "thnak" to "thank", "thnaks" to "thanks", "helo" to "hello",
            "wrok" to "work", "writting" to "writing", "runing" to "running", "comming" to "coming",
            "tommorow" to "tomorrow", "tomorow" to "tomorrow", "gamil" to "gmail", "gogle" to "google",
            "githbu" to "github", "andriod" to "android", "ipohne" to "iPhone", "wecaht" to "WeChat",
            "plese" to "please", "plase" to "please", "sory" to "sorry", "probelm" to "problem",
            "freind" to "friend", "peopel" to "people", "realy" to "really", "alwyas" to "always",
            "acount" to "account", "passowrd" to "password", "mesage" to "message", "serach" to "search",
            "appreicate" to "appreciate", "scheudle" to "schedule", "langauge" to "language",
            "diffrent" to "different", "improtant" to "important", "exmaple" to "example",
            "enviroment" to "environment", "goverment" to "government", "neccessary" to "necessary",
        )

        /**
         * Curated high-frequency English next-word Bigram collocations (chat, work, academic, tech).
         */
        private val ENGLISH_BIGRAMS: Map<String, List<String>> = mapOf(
            "i" to listOf("am", "have", "think", "want", "will", "can", "don't", "just", "need", "know"),
            "i'm" to listOf("not", "sure", "sorry", "good", "here", "going", "ready", "fine"),
            "i've" to listOf("been", "got", "never", "already", "just"),
            "i'll" to listOf("be", "let", "check", "send", "do", "see"),
            "you" to listOf("are", "can", "have", "know", "want", "think", "should", "need", "too"),
            "you're" to listOf("welcome", "right", "not", "the", "going"),
            "we" to listOf("are", "can", "have", "need", "should", "will", "don't"),
            "they" to listOf("are", "have", "will", "can", "don't", "were"),
            "it" to listOf("is", "was", "will", "would", "looks", "seems", "sounds", "works"),
            "it's" to listOf("a", "not", "okay", "fine", "great", "good", "been", "all"),
            "that" to listOf("is", "was", "would", "sounds", "makes", "means"),
            "that's" to listOf("great", "awesome", "right", "true", "fine", "why", "what", "cool"),
            "this" to listOf("is", "one", "time", "week", "morning", "weekend", "way"),
            "there" to listOf("is", "are", "was", "were", "will"),
            "thank" to listOf("you", "god", "goodness"),
            "thanks" to listOf("for", "a", "so", "again", "very"),
            "how" to listOf("are", "about", "much", "long", "do", "to", "is", "many", "come"),
            "what" to listOf("is", "are", "do", "about", "a", "time", "happened", "else"),
            "where" to listOf("are", "is", "do", "did", "can", "we"),
            "when" to listOf("are", "is", "do", "will", "you", "we"),
            "why" to listOf("not", "do", "are", "is", "did", "would"),
            "who" to listOf("is", "are", "knows", "cares", "else"),
            "can" to listOf("you", "i", "we", "be", "help", "do"),
            "could" to listOf("you", "be", "we", "i", "have", "please"),
            "would" to listOf("you", "like", "be", "love", "have", "rather"),
            "should" to listOf("be", "we", "i", "have", "do", "not"),
            "will" to listOf("be", "do", "have", "let", "check", "send"),
            "don't" to listOf("worry", "know", "think", "mind", "forget", "have", "want", "care"),
            "didn't" to listOf("know", "see", "mean", "have", "get", "work"),
            "doesn't" to listOf("matter", "work", "make", "have", "seem"),
            "good" to listOf("morning", "night", "idea", "luck", "job", "afternoon", "evening", "point", "news"),
            "great" to listOf("job", "idea", "work", "day", "time", "news"),
            "nice" to listOf("to", "work", "job", "day", "one"),
            "happy" to listOf("birthday", "new", "to", "for", "with", "about"),
            "sorry" to listOf("for", "about", "to", "i", "that"),
            "please" to listOf("let", "check", "send", "help", "wait", "don't", "feel"),
            "looking" to listOf("forward", "for", "at", "good", "like"),
            "forward" to listOf("to"),
            "see" to listOf("you", "what", "if", "the", "that"),
            "talk" to listOf("to", "about", "later", "soon"),
            "let" to listOf("me", "us", "him", "her", "them", "you", "it"),
            "let's" to listOf("go", "do", "see", "try", "talk", "meet", "check"),
            "make" to listOf("sure", "sense", "it", "a", "up", "progress"),
            "makes" to listOf("sense", "me", "it", "a"),
            "take" to listOf("care", "a", "time", "it", "your", "out"),
            "sounds" to listOf("good", "great", "like", "awesome", "interesting", "fair"),
            "looks" to listOf("good", "great", "like", "nice", "fine"),
            "no" to listOf("problem", "worries", "way", "one", "idea", "more", "need", "thanks"),
            "of" to listOf("course", "the", "all", "my", "us", "them"),
            "by" to listOf("the", "far", "myself", "now", "chance"),
            "the" to listOf("way", "same", "best", "first", "next", "other", "new", "time", "world"),
            "in" to listOf("the", "fact", "order", "front", "addition", "time", "case", "my", "general"),
            "on" to listOf("the", "time", "my", "your", "top", "earth", "purpose"),
            "at" to listOf("least", "first", "all", "the", "home", "work", "once"),
            "for" to listOf("the", "you", "me", "a", "now", "sure", "example", "free"),
            "as" to listOf("soon", "well", "far", "long", "a", "if", "usual"),
            "soon" to listOf("as", "possible"),
            "a" to listOf("lot", "bit", "few", "little", "good", "great", "new", "moment"),
            "lot" to listOf("of"),
            "have" to listOf("a", "to", "been", "any", "time", "no", "some"),
            "want" to listOf("to", "a", "some", "more", "you"),
            "need" to listOf("to", "a", "some", "help", "more"),
            "going" to listOf("to", "be", "on", "well", "out"),
            "trying" to listOf("to", "my", "figure"),
            "working" to listOf("on", "with", "well", "hard", "from"),
            "wait" to listOf("a", "for", "until"),
            "check" to listOf("it", "out", "the", "if", "your"),
            "find" to listOf("out", "the", "a", "it"),
            "figure" to listOf("out"),
            "come" to listOf("on", "back", "up", "in", "over", "from"),
            "get" to listOf("it", "back", "ready", "started", "better", "some", "to"),
            "keep" to listOf("it", "going", "up", "in", "track"),
            "give" to listOf("me", "up", "it", "a", "you"),
            "feel" to listOf("free", "like", "good", "better", "sorry"),
            "free" to listOf("to", "time", "for"),
            "right" to listOf("now", "away", "here", "there"),
            "very" to listOf("much", "good", "nice", "well", "important", "interesting"),
            "so" to listOf("much", "far", "good", "many", "happy", "sorry"),
            "too" to listOf("much", "many", "bad", "late", "early"),
            "not" to listOf("sure", "yet", "really", "at", "only", "bad", "enough"),
            "all" to listOf("good", "right", "the", "set", "day", "about"),
            "just" to listOf("a", "in", "want", "let", "like", "got", "now"),
            "pretty" to listOf("good", "much", "sure", "cool", "nice"),
            "really" to listOf("appreciate", "good", "like", "want", "nice", "cool"),
            "open" to listOf("source", "the", "it", "up"),
            "pull" to listOf("request", "the", "from"),
            "merge" to listOf("into", "the", "conflict"),
            "build" to listOf("failed", "passed", "success", "and"),
            "new" to listOf("year", "version", "feature", "update", "release"),
            "next" to listOf("week", "time", "step", "month", "year"),
            "last" to listOf("night", "week", "time", "month", "year"),
            "every" to listOf("day", "time", "single", "week", "one"),
            "my" to listOf("friend", "name", "phone", "time", "life", "mind", "bad", "pleasure"),
            "your" to listOf("time", "help", "name", "phone", "turn", "welcome"),
            "are" to listOf("you", "we", "they", "there", "doing", "ready"),
            "do" to listOf("you", "not", "it", "that", "this", "we"),
            "did" to listOf("you", "not", "it", "that"),
            "is" to listOf("it", "that", "this", "not", "a", "the", "there", "fine"),
            "was" to listOf("it", "a", "not", "just", "very"),
            "am" to listOf("not", "so", "going", "ready", "here", "sorry"),
            "be" to listOf("back", "there", "right", "able", "careful", "honest", "sure"),
            "to" to listOf("be", "do", "go", "see", "get", "know", "make", "help", "work", "you"),
        )
    }
}

package io.silentink.ime.rime

/**
 * Pure-Kotlin offline fallback decoder used when prebuilt librime.so / full Rime Ice
 * dictionaries are not yet deployed (e.g., unit tests or lightweight dev builds).
 * Supports Full Pinyin, T9 Pinyin syllable expansion, Shuangpin (Xiaohe), Wubi basics,
 * English prefix completion, and zero-censorship custom user phrases.
 */
class FallbackOfflineEngine {
    private val pinyinDict: Map<String, List<String>> = mapOf(
        "ni" to listOf("你", "泥", "拟", "逆", "尼"),
        "hao" to listOf("好", "号", "豪", "浩", "耗"),
        "nihao" to listOf("你好", "拟好"),
        "wo" to listOf("我", "握", "窝", "卧"),
        "men" to listOf("们", "门", "闷"),
        "women" to listOf("我们"),
        "shi" to listOf("是", "时", "事", "实", "十", "市", "使"),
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
        "jing" to listOf("静", "经", "精", "境", "京"),
        "mo" to listOf("墨", "默", "模", "末", "莫"),
        "jingmo" to listOf("静墨"),
        "li" to listOf("离", "力", "理", "立", "里"),
        "xian" to listOf("线", "现", "先", "显", "限"),
        "lixian" to listOf("离线"),
        "wu" to listOf("无", "物", "五", "务", "误"),
        "hen" to listOf("痕", "很", "恨"),
        "wuhen" to listOf("无痕"),
        "zi" to listOf("自", "字", "资", "子"),
        "you" to listOf("由", "有", "又", "优", "游"),
        "ziyou" to listOf("自由"),
        "wang" to listOf("网", "王", "望", "往"),
        "luo" to listOf("络", "落", "罗", "逻"),
        "wangluo" to listOf("网络"),
        "dai" to listOf("代", "带", "待", "戴"),
        "daili" to listOf("代理"),
        "jia" to listOf("加", "家", "价", "假"),
        "mi" to listOf("密", "米", "迷", "秘"),
        "jiami" to listOf("加密"),
        "xie" to listOf("谢", "写", "协", "解"),
        "xiexie" to listOf("谢谢"),
        "ke" to listOf("可", "科", "课", "客"),
        "yi" to listOf("以", "一", "已", "意", "义"),
        "keyi" to listOf("可以"),
        "bu" to listOf("不", "部", "步", "布"),
        "de" to listOf("的", "得", "地", "德"),
        "le" to listOf("了", "乐"),
        "zai" to listOf("在", "再", "载"),
        "ma" to listOf("吗", "码", "马", "麻"),
        "shen" to listOf("什", "深", "身", "审", "神"),
        "me" to listOf("么"),
        "shenme" to listOf("什么"),
        "zhidao" to listOf("知道"),
        "xianza" to listOf("现在"),
        "xianzai" to listOf("现在"),
        "jintian" to listOf("今天"),
        "mingtian" to listOf("明天"),
        "shouji" to listOf("手机"),
        "jianpan" to listOf("键盘"),
    )

    private val englishWords: List<String> = listOf(
        "the", "that", "this", "there", "their", "thank", "thanks",
        "privacy", "private", "proxy", "protocol", "protect", "password",
        "silent", "silentink", "secure", "security", "shadowsocks", "shred",
        "android", "offline", "keyboard", "incognito", "encrypted", "cipher",
        "hello", "world", "github", "gradle", "kotlin", "function", "return",
        "const", "class", "import", "override", "suspend", "coroutine",
        "vless", "vmess", "trojan", "wireguard", "reality", "singbox",
    )

    private val t9DigitMap: Map<Char, String> = mapOf(
        '2' to "abc",
        '3' to "def",
        '4' to "ghi",
        '5' to "jkl",
        '6' to "mno",
        '7' to "pqrs",
        '8' to "tuv",
        '9' to "wxyz",
    )

    // Minimal Xiaohe Shuangpin mapping for fallback testing
    private val flypyInitials = mapOf('u' to "sh", 'i' to "ch", 'v' to "zh")
    private val flypyFinals = mapOf(
        'q' to "iu", 'w' to "ei", 'r' to "uan", 't' to "ue", 'y' to "un",
        'p' to "ie", 's' to "ong", 'd' to "ai", 'f' to "en", 'g' to "eng",
        'h' to "ang", 'j' to "an", 'k' to "ing", 'l' to "iang", 'z' to "ou",
        'x' to "ia", 'c' to "ao", 'v' to "ui", 'b' to "in", 'n' to "iao", 'm' to "ian",
    )

    private val wubiBasics = mapOf(
        "wq" to listOf("你"),
        "vb" to listOf("好"),
        "trnt" to listOf("我"),
        "k" to listOf("中"),
        "yy" to listOf("文"),
        "jghu" to listOf("是"),
        "r" to listOf("的"),
    )

    private val customEntries = LinkedHashMap<String, MutableList<String>>()

    fun addCustomEntries(entries: Map<String, List<String>>) {
        entries.forEach { (code, words) ->
            val bucket = customEntries.getOrPut(code.lowercase()) { mutableListOf() }
            words.forEach { w -> if (w !in bucket) bucket.add(w) }
        }
    }

    fun clearCustomEntries() {
        customEntries.clear()
    }

    fun decode(
        buffer: String,
        schema: InputSchema,
        selectedT9Syllable: String? = null,
    ): Pair<List<CandidateItem>, List<String>> {
        if (buffer.isEmpty()) return emptyList<CandidateItem>() to emptyList()
        val lower = buffer.lowercase()
        val out = LinkedHashSet<CandidateItem>()

        // Custom phrases always take top priority
        customEntries[lower]?.forEach { out.add(CandidateItem(it, "短语", CandidateSource.CUSTOM_PHRASE)) }

        when (schema) {
            InputSchema.ENGLISH_CODING -> {
                englishWords.filter { it.startsWith(lower) }
                    .sortedBy { it.length }
                    .take(12)
                    .forEach { out.add(CandidateItem(it, "", CandidateSource.FALLBACK_OFFLINE)) }
                out.add(CandidateItem(buffer, "", CandidateSource.FALLBACK_OFFLINE))
                return out.toList() to emptyList()
            }

            InputSchema.PINYIN_T9 -> {
                val syllables = expandT9Syllables(lower)
                val activeSyllable = selectedT9Syllable ?: syllables.firstOrNull()
                if (activeSyllable != null) {
                    pinyinDict[activeSyllable]?.forEach {
                        out.add(CandidateItem(it, activeSyllable, CandidateSource.FALLBACK_OFFLINE))
                    }
                    pinyinDict.entries
                        .filter { it.key.startsWith(activeSyllable) && it.key != activeSyllable }
                        .take(8)
                        .forEach { (k, v) ->
                            v.firstOrNull()?.let { out.add(CandidateItem(it, k, CandidateSource.FALLBACK_OFFLINE)) }
                        }
                }
                return out.toList() to syllables
            }

            InputSchema.WUBI_86, InputSchema.CANGJIE_5 -> {
                wubiBasics[lower]?.forEach { out.add(CandidateItem(it, lower, CandidateSource.FALLBACK_OFFLINE)) }
                wubiBasics.entries
                    .filter { it.key.startsWith(lower) && it.key != lower }
                    .forEach { (k, v) ->
                        v.forEach { out.add(CandidateItem(it, k.removePrefix(lower), CandidateSource.FALLBACK_OFFLINE)) }
                    }
                out.add(CandidateItem(buffer, "", CandidateSource.FALLBACK_OFFLINE))
                return out.toList() to emptyList()
            }

            InputSchema.SHUANGPIN_FLYPY, InputSchema.SHUANGPIN_MSPY, InputSchema.SHUANGPIN_ZRM -> {
                val expanded = expandFlypy(lower)
                lookupPinyin(expanded, out)
                lookupPinyin(lower, out)
                out.add(CandidateItem(buffer, "", CandidateSource.FALLBACK_OFFLINE))
                return out.toList() to emptyList()
            }

            else -> {
                lookupPinyin(lower, out)
                // Mixed CN/EN: append English word matches
                englishWords.filter { it.startsWith(lower) }
                    .take(4)
                    .forEach { out.add(CandidateItem(it, "EN", CandidateSource.FALLBACK_OFFLINE)) }
                out.add(CandidateItem(buffer, "", CandidateSource.FALLBACK_OFFLINE))
                return out.toList() to emptyList()
            }
        }
    }

    private fun lookupPinyin(query: String, out: LinkedHashSet<CandidateItem>) {
        pinyinDict[query]?.forEach { out.add(CandidateItem(it, "", CandidateSource.FALLBACK_OFFLINE)) }
        pinyinDict.entries
            .filter { it.key.startsWith(query) && it.key != query }
            .sortedBy { it.key.length }
            .take(10)
            .forEach { (_, list) ->
                list.take(2).forEach { out.add(CandidateItem(it, "", CandidateSource.FALLBACK_OFFLINE)) }
            }
    }

    private fun expandT9Syllables(digits: String): List<String> {
        val validKeys = pinyinDict.keys
        return validKeys.filter { key ->
            key.length >= digits.length &&
                digits.indices.all { i ->
                    val letters = t9DigitMap[digits[i]] ?: return@all false
                    key[i] in letters
                }
        }.sortedBy { it.length }.distinct().take(12)
    }

    private fun expandFlypy(code: String): String {
        if (code.length < 2) return code
        val sb = StringBuilder()
        var idx = 0
        while (idx + 1 < code.length) {
            val c1 = code[idx]
            val c2 = code[idx + 1]
            sb.append(flypyInitials[c1] ?: c1.toString())
            sb.append(flypyFinals[c2] ?: c2.toString())
            idx += 2
        }
        if (idx < code.length) sb.append(code[idx])
        return sb.toString()
    }
}

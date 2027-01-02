package io.silentink.ime.rime

/**
 * Compact statistical Chinese Bigram Language Model core & fast-typing typo repair table (v2.0.0).
 * 100% offline, zero-censorship, RAM-lightweight (< 120 KB).
 *
 * Supplies smoothed log-probability transition bonuses P(w_i | w_{i-1}) for Beam Viterbi
 * sentence decoding AND next-word context associations when offline or in incognito/isolated apps.
 */
object ChineseBigramPack {

    /**
     * Weighted Bigram transition table: prevWord -> (nextWord -> log-probability boost).
     * Boost values range from 1.6f (mild collocation) to 4.8f (strong idiomatic/spoken transition).
     */
    val BIGRAM_BONUSES: Map<String, Map<String, Float>> = mapOf(
        // Pronouns & everyday spoken grammar
        "我" to mapOf(
            "知道" to 3.4f, "觉得" to 3.4f, "现在" to 3.2f, "在" to 3.2f, "今天" to 3.0f,
            "明天" to 2.9f, "已经" to 3.0f, "想" to 3.1f, "要" to 3.0f, "们" to 3.3f,
            "这边" to 2.8f, "给你" to 3.1f, "正在" to 3.1f, "刚刚" to 2.9f, "本来" to 2.8f,
            "以为" to 2.9f, "不想" to 3.0f, "没有" to 3.2f, "可以" to 3.0f, "感觉" to 3.0f,
            "去" to 2.9f, "回" to 2.7f, "看看" to 2.9f, "先" to 2.8f, "也" to 2.9f,
        ),
        "你" to mapOf(
            "知道" to 3.5f, "在" to 3.4f, "现在" to 3.2f, "怎么" to 3.3f, "觉得" to 3.2f,
            "今天" to 3.0f, "明天" to 2.9f, "有没有" to 3.2f, "看看" to 3.1f, "先" to 2.9f,
            "干嘛" to 3.4f, "干吗" to 3.3f, "干什么" to 3.5f, "在干嘛" to 3.9f, "在干吗" to 3.8f,
            "在干什么" to 4.0f, "说" to 3.0f, "去" to 2.9f, "好" to 3.4f,
            "们" to 3.3f, "帮我" to 3.1f, "给我" to 3.0f, "吃饭" to 2.9f, "在哪" to 3.2f,
        ),
        "他" to mapOf(
            "在" to 3.3f, "知道" to 3.4f, "在干嘛" to 3.8f, "在干吗" to 3.7f, "在干什么" to 3.9f,
            "说" to 3.2f, "没有" to 3.2f, "怎么" to 3.2f, "今天" to 3.0f, "现在" to 3.1f,
        ),
        "知道" to mapOf(
            "你" to 3.6f, "你在" to 4.0f, "我" to 3.4f, "我在" to 3.9f, "他" to 3.3f,
            "他在" to 3.7f, "怎么" to 3.5f, "为什么" to 3.6f, "什么" to 3.5f, "吗" to 3.7f,
            "了" to 3.7f, "哪里" to 3.3f, "这是" to 3.4f,
        ),
        "我知道" to mapOf(
            "你在" to 4.2f, "你" to 3.7f, "了" to 3.8f, "他在" to 3.7f, "怎么" to 3.6f,
            "为什么" to 3.6f, "什么" to 3.5f, "这是" to 3.4f,
        ),
        "不知道" to mapOf(
            "你在" to 4.0f, "他在" to 3.8f, "怎么" to 3.8f, "为什么" to 3.8f, "什么" to 3.7f,
            "该" to 3.5f, "要不要" to 3.6f, "哪里" to 3.4f,
        ),
        "在" to mapOf(
            "干嘛" to 3.9f, "干吗" to 3.8f, "干什么" to 4.0f, "哪里" to 3.6f, "哪儿" to 3.5f,
            "宿舍" to 3.6f, "家" to 3.4f, "吃饭" to 3.5f, "上班" to 3.4f, "干活" to 3.3f,
            "忙" to 3.4f, "看" to 3.2f,
        ),
        "我们" to mapOf(
            "一起" to 3.6f, "可以" to 3.3f, "现在" to 3.2f, "今天" to 3.1f, "明天" to 3.0f,
            "去" to 3.2f, "先" to 3.0f, "都" to 3.1f, "已经" to 3.0f, "直接" to 2.9f,
        ),
        "你们" to mapOf(
            "现在" to 3.2f, "今天" to 3.0f, "怎么" to 3.1f, "一起" to 3.1f, "都" to 3.0f,
            "什么时候" to 3.2f, "在哪" to 3.1f, "吃饭" to 2.9f,
        ),
        "他们" to mapOf(
            "已经" to 3.2f, "现在" to 3.1f, "都是" to 3.1f, "说" to 3.0f, "去" to 2.9f,
            "还没有" to 3.0f, "应该" to 2.9f,
        ),
        "你知道" to mapOf(
            "我在" to 4.2f, "吗" to 3.8f, "怎么" to 3.6f, "为什么" to 3.6f, "什么" to 3.4f,
            "他在" to 3.5f, "这是" to 3.4f, "哪里" to 3.3f, "多少" to 3.2f,
        ),
        "我在" to mapOf(
            "干嘛" to 4.1f, "干吗" to 4.0f, "宿舍" to 3.8f, "路上" to 3.7f, "公司" to 3.6f,
            "家里" to 3.6f, "外面" to 3.5f, "吃饭" to 3.6f, "上班" to 3.5f, "学校" to 3.5f,
            "想" to 3.3f, "看" to 3.3f, "等" to 3.3f,
        ),
        "你在" to mapOf(
            "干嘛" to 4.2f, "干吗" to 4.0f, "干什么" to 4.0f, "哪儿" to 3.8f, "哪里" to 3.8f,
            "忙吗" to 3.7f, "宿舍" to 3.6f, "家吗" to 3.5f, "上班" to 3.4f,
        ),
        // Time & scheduling
        "今天" to mapOf(
            "晚上" to 3.8f, "天气" to 3.8f, "下午" to 3.6f, "上午" to 3.5f, "中午" to 3.5f,
            "早上" to 3.4f, "怎么" to 3.2f, "有空" to 3.4f, "去" to 3.1f, "真" to 3.0f,
            "太" to 3.0f, "有点" to 3.2f, "休息" to 3.2f, "上班" to 3.2f,
        ),
        "明天" to mapOf(
            "晚上" to 3.8f, "早上" to 3.7f, "上午" to 3.6f, "下午" to 3.6f, "中午" to 3.5f,
            "见" to 3.5f, "去" to 3.2f, "有空" to 3.4f, "要" to 3.1f, "天气" to 3.4f,
        ),
        "晚上" to mapOf(
            "去" to 3.4f, "一起" to 3.5f, "吃" to 3.5f, "吃饭" to 3.7f, "吃火锅" to 3.8f,
            "几点" to 3.6f, "七点" to 3.4f, "七点半" to 3.6f, "八点" to 3.4f, "回来" to 3.5f,
            "有空" to 3.5f, "早点睡" to 3.7f, "好" to 3.4f,
        ),
        "现在" to mapOf(
            "就" to 3.4f, "已经" to 3.4f, "在" to 3.3f, "可以" to 3.3f, "怎么" to 3.3f,
            "有空" to 3.4f, "方便" to 3.4f, "几点" to 3.5f, "回" to 3.1f, "去" to 3.1f,
        ),
        "什么时候" to mapOf(
            "回来" to 3.7f, "出发" to 3.6f, "有空" to 3.7f, "到" to 3.5f, "开始" to 3.5f,
            "结束" to 3.4f, "去" to 3.3f, "方便" to 3.4f,
        ),
        // High-frequency verbs & actions
        "去" to mapOf(
            "吃" to 3.3f, "吃饭" to 3.5f, "吃火锅" to 3.8f, "看电影" to 3.7f, "买" to 3.2f,
            "上班" to 3.3f, "学校" to 3.2f, "玩" to 3.1f, "逛街" to 3.4f, "睡觉" to 3.3f,
            "看看" to 3.2f, "哪里" to 3.3f,
        ),
        "吃" to mapOf(
            "火锅" to 3.7f, "饭" to 3.5f, "什么" to 3.6f, "烧烤" to 3.5f, "外卖" to 3.5f,
            "宵夜" to 3.4f, "早饭" to 3.4f, "午饭" to 3.4f, "晚饭" to 3.5f, "完了" to 3.4f,
        ),
        "买" to mapOf(
            "个" to 3.4f, "一个" to 3.5f, "东西" to 3.5f, "手机" to 3.4f, "耳机" to 3.5f,
            "电脑" to 3.4f, "衣服" to 3.4f, "菜" to 3.3f, "票" to 3.3f, "奶茶" to 3.5f,
        ),
        "在京东" to mapOf(
            "买" to 3.8f, "买个" to 4.0f, "下单" to 3.8f, "买了" to 3.8f, "看" to 3.2f,
        ),
        "在淘宝" to mapOf(
            "买" to 3.8f, "买个" to 4.0f, "下单" to 3.8f, "买了" to 3.8f, "逛" to 3.3f,
        ),
        "买个" to mapOf(
            "耳机" to 3.7f, "手机" to 3.6f, "东西" to 3.5f, "鼠标" to 3.5f, "键盘" to 3.5f,
            "充电宝" to 3.6f, "充电器" to 3.5f, "新的" to 3.4f,
        ),
        // Questions, negation, modals
        "怎么" to mapOf(
            "办" to 3.8f, "样" to 3.8f, "回事" to 3.9f, "了" to 3.7f, "可能" to 3.6f,
            "说" to 3.4f, "这么" to 3.5f, "还没" to 3.6f, "弄" to 3.4f, "解决" to 3.6f,
            "用" to 3.3f, "改" to 3.3f,
        ),
        "为什么" to mapOf(
            "会" to 3.5f, "这么" to 3.6f, "不" to 3.4f, "要" to 3.4f, "没有" to 3.5f,
            "总是" to 3.5f, "不能" to 3.5f, "这样" to 3.6f,
        ),
        "没有" to mapOf(
            "问题" to 3.8f, "办法" to 3.7f, "关系" to 3.8f, "时间" to 3.6f, "反应" to 3.6f,
            "必要" to 3.5f, "想到" to 3.5f, "收到" to 3.5f, "办法了" to 3.6f,
        ),
        "可以" to mapOf(
            "直接" to 3.4f, "试一下" to 3.6f, "试试" to 3.6f, "吗" to 3.6f, "的" to 3.4f,
            "了" to 3.4f, "帮忙" to 3.4f, "发给我" to 3.6f, "一起" to 3.4f,
        ),
        "不会" to mapOf(
            "吧" to 3.8f, "的" to 3.5f, "太" to 3.2f, "出问题" to 3.6f, "影响" to 3.4f,
            "卡顿" to 3.4f, "闪退" to 3.5f,
        ),
        "真的" to mapOf(
            "吗" to 3.8f, "假的" to 3.9f, "太" to 3.5f, "很" to 3.5f, "好" to 3.4f,
            "不错" to 3.6f, "很好" to 3.6f, "难受" to 3.5f, "好用" to 3.6f, "顺手" to 3.6f,
        ),
        "感觉" to mapOf(
            "挺好" to 3.6f, "不错" to 3.6f, "有点" to 3.6f, "不太" to 3.5f, "还是" to 3.5f,
            "可以" to 3.4f, "像" to 3.2f, "很" to 3.3f,
        ),
        "已经" to mapOf(
            "好了" to 3.6f, "完成" to 3.6f, "解决" to 3.6f, "更新" to 3.5f, "到了" to 3.6f,
            "开始" to 3.4f, "习惯" to 3.4f, "发布" to 3.4f,
        ),
        "直接" to mapOf(
            "下载" to 3.5f, "安装" to 3.5f, "打开" to 3.4f, "更新" to 3.5f, "发送" to 3.4f,
            "用" to 3.2f, "去" to 3.2f, "点" to 3.2f,
        ),
        "如果" to mapOf(
            "可以" to 3.5f, "没有" to 3.5f, "不行" to 3.5f, "需要" to 3.5f, "有" to 3.3f,
            "不想" to 3.5f, "觉得" to 3.4f,
        ),
        "但是" to mapOf(
            "现在" to 3.3f, "感觉" to 3.4f, "还是" to 3.6f, "没有" to 3.4f, "如果" to 3.3f,
            "平时" to 3.4f, "我" to 3.2f,
        ),
        // Tech, IME, daily life
        "输入法" to mapOf(
            "词库" to 3.8f, "联想" to 3.8f, "设置" to 3.7f, "手感" to 3.7f, "顺手" to 3.8f,
            "切换" to 3.6f, "隐私" to 3.7f, "更新" to 3.6f, "体验" to 3.6f, "键盘" to 3.6f,
        ),
        "手机" to mapOf(
            "屏幕" to 3.6f, "电池" to 3.5f, "号码" to 3.6f, "上" to 3.2f, "里" to 3.2f,
            "横屏" to 3.5f, "竖屏" to 3.5f, "息屏" to 3.6f, "卡顿" to 3.5f,
        ),
        "电脑" to mapOf(
            "桌面" to 3.6f, "屏幕" to 3.5f, "上" to 3.3f, "里" to 3.2f, "配置" to 3.4f,
            "重启" to 3.5f,
        ),
        "平时" to mapOf(
            "使用" to 3.7f, "用" to 3.4f, "打字" to 3.7f, "聊天" to 3.6f, "工作" to 3.4f,
        ),
        "有点" to mapOf(
            "难受" to 3.7f, "卡" to 3.5f, "慢" to 3.5f, "累" to 3.5f, "饿" to 3.5f,
            "奇怪" to 3.6f, "问题" to 3.5f, "不习惯" to 3.7f, "不太" to 3.5f,
        ),
        // Literary, idioms, folk sayings
        "老叟" to mapOf("戏顽童" to 4.8f, "童颜" to 3.4f, "白发" to 3.4f),
        "山重水复" to mapOf("疑无路" to 4.8f),
        "柳暗花明" to mapOf("又一村" to 4.8f),
        "塞翁失马" to mapOf("焉知非福" to 4.8f),
        "螳螂捕蝉" to mapOf("黄雀在后" to 4.8f),
        "醉翁之意" to mapOf("不在酒" to 4.8f),
        "项庄舞剑" to mapOf("意在沛公" to 4.8f),
        "海内存知己" to mapOf("天涯若比邻" to 4.8f),
        "落霞与孤鹜齐飞" to mapOf("秋水共长天一色" to 4.8f),
        "黑神话" to mapOf("悟空" to 4.6f),
    )

    /**
     * High-frequency fast-typing typos that are often cleanly segmentable as wrong syllables
     * (e.g. "sheme" -> "she+me" instead of "shenme" "什么"; "zidao" -> "知道"; "gmma" -> "干嘛").
     */
    val COMMON_TYPO_REPAIRS: Map<String, List<String>> = mapOf(
        "sheme" to listOf("shenme"),
        "senme" to listOf("shenme"),
        "shneme" to listOf("shenme"),
        "shnme" to listOf("shenme"),
        "sm" to listOf("shenme"),
        "zheme" to listOf("zheme", "zenme"),
        "zenm" to listOf("zenme"),
        "zengme" to listOf("zenme"),
        "zme" to listOf("zenme"),
        "zidao" to listOf("zhidao"),
        "zdao" to listOf("zhidao"),
        "zhdao" to listOf("zhidao"),
        "zhdaio" to listOf("zhidao"),
        "zhid" to listOf("zhidao"),
        "zhdo" to listOf("zhidao"),
        "bzhidao" to listOf("buzhidao"),
        "bzdao" to listOf("buzhidao"),
        "buzidao" to listOf("buzhidao"),
        "gmma" to listOf("ganma"),
        "gma" to listOf("ganma"),
        "ganm" to listOf("ganma"),
        "gsm" to listOf("ganshenme"),
        "zgm" to listOf("zaiganma", "zaiganshenme"),
        "zgsm" to listOf("zaiganshenme"),
        "nhiao" to listOf("nihao"),
        "niha" to listOf("nihao"),
        "wsm" to listOf("weishenme"),
        "weishm" to listOf("weishenme"),
        "weisheme" to listOf("weishenme"),
        "jiantian" to listOf("jintian"),
        "jint" to listOf("jintian"),
        "jtian" to listOf("jintian"),
        "mingt" to listOf("mingtian"),
        "xianz" to listOf("xianzai"),
        "xinzai" to listOf("xianzai"),
        "meiy" to listOf("meiyou"),
        "meiyo" to listOf("meiyou"),
        "shih" to listOf("shihou"),
        "shihuo" to listOf("shihou"),
        "xiex" to listOf("xiexie"),
        "kyei" to listOf("keyi"),
        "yijng" to listOf("yijing"),
        "yijin" to listOf("yijing"),
        "xihun" to listOf("xihuan"),
        "xihuang" to listOf("xihuan"),
        "wos" to listOf("woshi"),
        "wosh" to listOf("woshi"),
        "zhes" to listOf("zheshi"),
        "zhesh" to listOf("zheshi"),
        "buyo" to listOf("buyao"),
        "haod" to listOf("haode"),
        "zheyg" to listOf("zheyang"),
        "nayg" to listOf("nayang"),
        "shurfa" to listOf("shurufa"),
        "dianao" to listOf("diannao"),
        "shojui" to listOf("shouji"),
        "wanshg" to listOf("wanshang"),
        "wanshan" to listOf("wanshang"),
    )

    /** Common in-sentence typo fragments replaced inside long queries (e.g. "nizaisheme" -> "nizaishenme"). */
    val INLINE_TYPO_FRAGMENTS: List<Pair<String, String>> = listOf(
        "sheme" to "shenme",
        "senme" to "shenme",
        "gmma" to "ganma",
        "zidao" to "zhidao",
        "zhdaio" to "zhidao",
        "nhiao" to "nihao",
        "jiantian" to "jintian",
        "wanshan" to "wanshang",
        "xihuang" to "xihuan",
        "zengme" to "zenme",
    )

    fun getBigramBonus(prevWord: String, nextWord: String): Float {
        if (prevWord.isEmpty() || nextWord.isEmpty()) return 0f
        BIGRAM_BONUSES[prevWord]?.get(nextWord)?.let { return it }
        if (prevWord.length > 2) {
            BIGRAM_BONUSES[prevWord.takeLast(2)]?.get(nextWord)?.let { return it * 0.9f }
        }
        if (prevWord.length > 1) {
            BIGRAM_BONUSES[prevWord.takeLast(1)]?.get(nextWord)?.let { return it * 0.72f }
        }
        return 0f
    }

    fun getTopNextWords(prevContext: String): List<String> {
        val clean = prevContext.trim()
        if (clean.isEmpty()) return emptyList()
        val out = LinkedHashSet<String>()
        val maxLook = minOf(clean.length, 7)
        for (len in maxLook downTo 1) {
            val suf = clean.takeLast(len)
            BIGRAM_BONUSES[suf]?.entries
                ?.sortedByDescending { it.value }
                ?.forEach { out.add(it.key) }
        }
        return out.toList()
    }
}

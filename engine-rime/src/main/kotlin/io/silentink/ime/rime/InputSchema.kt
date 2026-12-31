package io.silentink.ime.rime

import kotlinx.serialization.Serializable

/**
 * Built-in uncensored input schemas supported by SilentInk IME.
 * Zero cloud filtering, zero sensitive-word blocklists.
 */
@Serializable
enum class InputSchema(
    val rimeSchemaId: String,
    val displayName: String,
    val shortBadge: String,
    val layoutType: LayoutFamily,
    val description: String,
) {
    PINYIN_26(
        rimeSchemaId = "rime_ice",
        displayName = "雾凇全拼（中英混输）",
        shortBadge = "全拼",
        layoutType = LayoutFamily.QWERTY_26,
        description = "26 键全拼 + 中英混输 + 英文单词联想（零审查完整词库）",
    ),
    PINYIN_T9(
        rimeSchemaId = "t9",
        displayName = "九宫格拼音（T9）",
        shortBadge = "9键",
        layoutType = LayoutFamily.T9_9KEY,
        description = "单手高频 9 宫格中文输入，左侧音节筛选栏",
    ),
    SHUANGPIN_FLYPY(
        rimeSchemaId = "double_pinyin_flypy",
        displayName = "小鹤双拼",
        shortBadge = "小鹤",
        layoutType = LayoutFamily.QWERTY_26,
        description = "26 键小鹤双拼 + 雾凇全量词库",
    ),
    SHUANGPIN_MSPY(
        rimeSchemaId = "double_pinyin_mspy",
        displayName = "微软双拼",
        shortBadge = "微软双",
        layoutType = LayoutFamily.QWERTY_26,
        description = "26 键微软双拼方案",
    ),
    SHUANGPIN_ZRM(
        rimeSchemaId = "double_pinyin",
        displayName = "自然码双拼",
        shortBadge = "自然码",
        layoutType = LayoutFamily.QWERTY_26,
        description = "26 键自然码双拼方案",
    ),
    WUBI_86(
        rimeSchemaId = "wubi86",
        displayName = "五笔 86",
        shortBadge = "五笔",
        layoutType = LayoutFamily.QWERTY_26,
        description = "经典五笔 86 形码输入",
    ),
    CANGJIE_5(
        rimeSchemaId = "cangjie5",
        displayName = "仓颉五代",
        shortBadge = "仓颉",
        layoutType = LayoutFamily.QWERTY_26,
        description = "仓颉五代繁简通打",
    ),
    STROKE(
        rimeSchemaId = "stroke",
        displayName = "五笔画",
        shortBadge = "笔画",
        layoutType = LayoutFamily.T9_9KEY,
        description = "横竖撇捺折五笔画离线输入",
    ),
    ENGLISH_CODING(
        rimeSchemaId = "melt_eng",
        displayName = "纯英文 / 编程增强",
        shortBadge = "EN/Code",
        layoutType = LayoutFamily.CODING_EN,
        description = "纯英文单词联想 + 常用代码符号/方向/修饰键快捷行",
    ),
}

@Serializable
enum class LayoutFamily {
    QWERTY_26,
    T9_9KEY,
    CODING_EN,
}

@Serializable
data class CandidateItem(
    val text: String,
    val comment: String = "",
    val source: CandidateSource = CandidateSource.RIME,
)

@Serializable
enum class CandidateSource {
    RIME,
    CUSTOM_PHRASE,
    GLIDE,
    HANDWRITING,
    VOICE,
    FALLBACK_OFFLINE,
}

data class EngineSnapshot(
    val schema: InputSchema = InputSchema.PINYIN_26,
    val preedit: String = "",
    val candidates: List<CandidateItem> = emptyList(),
    val t9Syllables: List<String> = emptyList(),
    val selectedT9Syllable: String? = null,
    val isNativeLibrimeActive: Boolean = false,
    val isIncognitoLocked: Boolean = true,
)

package io.silentink.ime.ui

import kotlinx.serialization.Serializable

@Serializable
enum class ThemePreset(val displayName: String) {
    MATERIAL_YOU("Material You 动态取色"),
    OLED_PURE_BLACK("OLED 纯黑省电"),
    CLASSIC_DARK("经典暗墨"),
    CLASSIC_LIGHT("经典素白"),
    INK_SLATE("静墨青灰"),
}

@Serializable
enum class KeyboardDisplayMode(val displayName: String) {
    STANDARD("标准全宽"),
    ONE_HANDED_LEFT("左手单手"),
    ONE_HANDED_RIGHT("右手单手"),
    FLOATING("悬浮键盘"),
    SPLIT("拇指分离"),
}

@Serializable
data class KeyboardUiConfig(
    val themePreset: ThemePreset = ThemePreset.MATERIAL_YOU,
    val displayMode: KeyboardDisplayMode = KeyboardDisplayMode.STANDARD,
    val keyboardHeightDp: Int = 256,
    val keyCornerRadiusDp: Int = 8,
    val keyHorizontalGapDp: Int = 5,
    val keyVerticalGapDp: Int = 8,
    val showKeyBorders: Boolean = false,
    val keyElevationShadowEnabled: Boolean = true,
    val keyPopupEnabled: Boolean = true,
    val showNumberRow: Boolean = false,
    val hapticFeedbackEnabled: Boolean = true,
    val keyClickSoundEnabled: Boolean = false,
    val glideTypingEnabled: Boolean = true,
    val flickUpSymbolsEnabled: Boolean = true,
    val smartOtpBannerEnabled: Boolean = true,
    val inlineCalculatorEnabled: Boolean = true,
    val autoReturnAfterSymbol: Boolean = true,
    val doubleSpacePeriodEnabled: Boolean = true,
    val customPhrases: Map<String, List<String>> = mapOf(
        "yx" to listOf("example@proton.me"),
        "dz" to listOf("自定义常用短语（仅本地加密存储）"),
    ),
)

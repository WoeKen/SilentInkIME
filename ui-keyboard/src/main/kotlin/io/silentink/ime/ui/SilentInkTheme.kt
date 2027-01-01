package io.silentink.ime.ui

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext

data class KeyboardPalette(
    val background: Color,
    val toolbarBackground: Color,
    val keyBackground: Color,
    val keyPressedBackground: Color,
    val keyBottomShadow: Color,
    val keyTopHighlight: Color,
    val actionKeyBackground: Color,
    val accentKeyBackground: Color,
    val keyText: Color,
    val keySubText: Color,
    val accentKeyText: Color,
    val keyBorder: Color,
    val incognitoBadgeBg: Color,
    val incognitoBadgeFg: Color,
    val dangerAccent: Color,
    val glideTrail: Color,
)

@Composable
fun rememberKeyboardPalette(
    preset: ThemePreset,
    incognitoActive: Boolean,
): KeyboardPalette {
    val isDark = isSystemInDarkTheme()
    val context = LocalContext.current

    val base = when (preset) {
        ThemePreset.OLED_PURE_BLACK -> KeyboardPalette(
            background = Color(0xFF000000),
            toolbarBackground = Color(0xFF070709),
            keyBackground = Color(0xFF17171B),
            keyPressedBackground = Color(0xFF282930),
            keyBottomShadow = Color(0xFF0B0B0D),
            keyTopHighlight = Color(0x14FFFFFF),
            actionKeyBackground = Color(0xFF101014),
            accentKeyBackground = Color(0xFF1E8E7A),
            keyText = Color(0xFFF3F5F9),
            keySubText = Color(0xFF7F8794),
            accentKeyText = Color(0xFFFFFFFF),
            keyBorder = Color(0xFF26272E),
            incognitoBadgeBg = Color(0xFF0D2E27),
            incognitoBadgeFg = Color(0xFF4ADEB8),
            dangerAccent = Color(0xFFFF6B6B),
            glideTrail = Color(0xFF4ADEB8),
        )

        ThemePreset.CLASSIC_LIGHT -> KeyboardPalette(
            background = Color(0xFFE7ECF2),
            toolbarBackground = Color(0xFFF2F5F9),
            keyBackground = Color(0xFFFFFFFF),
            keyPressedBackground = Color(0xFFE2E8F0),
            keyBottomShadow = Color(0xFFBCC5D1),
            keyTopHighlight = Color(0xE6FFFFFF),
            actionKeyBackground = Color(0xFFD5DDE7),
            accentKeyBackground = Color(0xFF1A6DF0),
            keyText = Color(0xFF14181F),
            keySubText = Color(0xFF647080),
            accentKeyText = Color(0xFFFFFFFF),
            keyBorder = Color(0xFFCCD4DE),
            incognitoBadgeBg = Color(0xFFD9F3EB),
            incognitoBadgeFg = Color(0xFF0E705B),
            dangerAccent = Color(0xFFD93025),
            glideTrail = Color(0xFF1A6DF0),
        )

        ThemePreset.INK_SLATE -> KeyboardPalette(
            background = Color(0xFF12171E),
            toolbarBackground = Color(0xFF181F29),
            keyBackground = Color(0xFF232D3A),
            keyPressedBackground = Color(0xFF324052),
            keyBottomShadow = Color(0xFF0A0E13),
            keyTopHighlight = Color(0x16FFFFFF),
            actionKeyBackground = Color(0xFF1A222D),
            accentKeyBackground = Color(0xFF268F7C),
            keyText = Color(0xFFECF2F8),
            keySubText = Color(0xFF8B98A8),
            accentKeyText = Color(0xFFFFFFFF),
            keyBorder = Color(0xFF323F50),
            incognitoBadgeBg = Color(0xFF12342E),
            incognitoBadgeFg = Color(0xFF56E0C2),
            dangerAccent = Color(0xFFFF7A7A),
            glideTrail = Color(0xFF56E0C2),
        )

        ThemePreset.CLASSIC_DARK -> KeyboardPalette(
            background = Color(0xFF1A1B1E),
            toolbarBackground = Color(0xFF212327),
            keyBackground = Color(0xFF30333A),
            keyPressedBackground = Color(0xFF424650),
            keyBottomShadow = Color(0xFF0E0F12),
            keyTopHighlight = Color(0x14FFFFFF),
            actionKeyBackground = Color(0xFF25282E),
            accentKeyBackground = Color(0xFF3B82F6),
            keyText = Color(0xFFF3F4F6),
            keySubText = Color(0xFF9CA3AF),
            accentKeyText = Color(0xFFFFFFFF),
            keyBorder = Color(0xFF3E424A),
            incognitoBadgeBg = Color(0xFF13332C),
            incognitoBadgeFg = Color(0xFF4ADEB8),
            dangerAccent = Color(0xFFF87171),
            glideTrail = Color(0xFF60A5FA),
        )

        ThemePreset.MATERIAL_YOU -> {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val scheme = if (isDark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
                val lightSurface = scheme.surfaceContainerLowest.luminance() > 0.5f
                KeyboardPalette(
                    background = scheme.surfaceContainerLowest,
                    toolbarBackground = scheme.surfaceContainerLow,
                    keyBackground = if (lightSurface) Color(0xFFFFFFFF) else scheme.surfaceContainerHigh,
                    keyPressedBackground = scheme.primaryContainer.copy(alpha = if (lightSurface) 0.55f else 0.45f),
                    keyBottomShadow = if (lightSurface) scheme.outlineVariant.copy(alpha = 0.72f) else Color(0x88000000),
                    keyTopHighlight = if (lightSurface) Color(0xE6FFFFFF) else Color(0x14FFFFFF),
                    actionKeyBackground = scheme.surfaceContainerHighest,
                    accentKeyBackground = scheme.primary,
                    keyText = scheme.onSurface,
                    keySubText = scheme.onSurfaceVariant,
                    accentKeyText = scheme.onPrimary,
                    keyBorder = scheme.outlineVariant.copy(alpha = 0.55f),
                    incognitoBadgeBg = scheme.tertiaryContainer,
                    incognitoBadgeFg = scheme.onTertiaryContainer,
                    dangerAccent = scheme.error,
                    glideTrail = scheme.primary,
                )
            } else if (isDark) {
                KeyboardPalette(
                    background = Color(0xFF181A1E),
                    toolbarBackground = Color(0xFF202328),
                    keyBackground = Color(0xFF2C3038),
                    keyPressedBackground = Color(0xFF3E4450),
                    keyBottomShadow = Color(0xFF0D0E11),
                    keyTopHighlight = Color(0x14FFFFFF),
                    actionKeyBackground = Color(0xFF23272D),
                    accentKeyBackground = Color(0xFF3A82F7),
                    keyText = Color(0xFFF1F5F9),
                    keySubText = Color(0xFF94A3B8),
                    accentKeyText = Color(0xFFFFFFFF),
                    keyBorder = Color(0xFF383E47),
                    incognitoBadgeBg = Color(0xFF13352E),
                    incognitoBadgeFg = Color(0xFF4ADEB8),
                    dangerAccent = Color(0xFFF87171),
                    glideTrail = Color(0xFF60A5FA),
                )
            } else {
                KeyboardPalette(
                    background = Color(0xFFECEFF4),
                    toolbarBackground = Color(0xFFF6F8FB),
                    keyBackground = Color(0xFFFFFFFF),
                    keyPressedBackground = Color(0xFFE2E8F0),
                    keyBottomShadow = Color(0xFFBEC7D3),
                    keyTopHighlight = Color(0xE6FFFFFF),
                    actionKeyBackground = Color(0xFFDCE3EC),
                    accentKeyBackground = Color(0xFF1D6CE0),
                    keyText = Color(0xFF181C24),
                    keySubText = Color(0xFF64748B),
                    accentKeyText = Color(0xFFFFFFFF),
                    keyBorder = Color(0xFFD0D8E2),
                    incognitoBadgeBg = Color(0xFFD7F2EA),
                    incognitoBadgeFg = Color(0xFF0E6E58),
                    dangerAccent = Color(0xFFD93025),
                    glideTrail = Color(0xFF1D6CE0),
                )
            }
        }
    }

    return if (incognitoActive) base else base.copy(
        incognitoBadgeBg = base.actionKeyBackground,
        incognitoBadgeFg = base.keySubText,
    )
}

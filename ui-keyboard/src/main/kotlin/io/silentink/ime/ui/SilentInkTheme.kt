package io.silentink.ime.ui

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext

data class KeyboardPalette(
    val background: Color,
    val toolbarBackground: Color,
    val keyBackground: Color,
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
            toolbarBackground = Color(0xFF080808),
            keyBackground = Color(0xFF151518),
            actionKeyBackground = Color(0xFF0E0E11),
            accentKeyBackground = Color(0xFF1E8E7A),
            keyText = Color(0xFFF2F4F8),
            keySubText = Color(0xFF7D8590),
            accentKeyText = Color(0xFFFFFFFF),
            keyBorder = Color(0xFF26262C),
            incognitoBadgeBg = Color(0xFF0D2E27),
            incognitoBadgeFg = Color(0xFF4ADEB8),
            dangerAccent = Color(0xFFFF6B6B),
            glideTrail = Color(0xFF4ADEB8),
        )

        ThemePreset.CLASSIC_LIGHT -> KeyboardPalette(
            background = Color(0xFFE9EDF2),
            toolbarBackground = Color(0xFFF4F6F9),
            keyBackground = Color(0xFFFFFFFF),
            actionKeyBackground = Color(0xFFD8DFE8),
            accentKeyBackground = Color(0xFF1B6EF3),
            keyText = Color(0xFF14181F),
            keySubText = Color(0xFF6B7280),
            accentKeyText = Color(0xFFFFFFFF),
            keyBorder = Color(0xFFCFD6DF),
            incognitoBadgeBg = Color(0xFFD9F3EB),
            incognitoBadgeFg = Color(0xFF0E705B),
            dangerAccent = Color(0xFFD93025),
            glideTrail = Color(0xFF1B6EF3),
        )

        ThemePreset.INK_SLATE -> KeyboardPalette(
            background = Color(0xFF141920),
            toolbarBackground = Color(0xFF1A212B),
            keyBackground = Color(0xFF232C38),
            actionKeyBackground = Color(0xFF1B232E),
            accentKeyBackground = Color(0xFF2B8A78),
            keyText = Color(0xFFEAF0F6),
            keySubText = Color(0xFF8B98A8),
            accentKeyText = Color(0xFFFFFFFF),
            keyBorder = Color(0xFF313D4D),
            incognitoBadgeBg = Color(0xFF14352F),
            incognitoBadgeFg = Color(0xFF56E0C2),
            dangerAccent = Color(0xFFFF7A7A),
            glideTrail = Color(0xFF56E0C2),
        )

        ThemePreset.CLASSIC_DARK -> KeyboardPalette(
            background = Color(0xFF1B1C1F),
            toolbarBackground = Color(0xFF222428),
            keyBackground = Color(0xFF2F3238),
            actionKeyBackground = Color(0xFF25282D),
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
                KeyboardPalette(
                    background = scheme.surfaceContainerLowest,
                    toolbarBackground = scheme.surfaceContainerLow,
                    keyBackground = scheme.surfaceContainerHigh,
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
                    keyBackground = Color(0xFF2B2F36),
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

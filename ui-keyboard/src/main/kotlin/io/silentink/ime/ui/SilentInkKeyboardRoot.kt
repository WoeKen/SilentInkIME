package io.silentink.ime.ui

import android.view.HapticFeedbackConstants
import android.view.SoundEffectConstants
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.KeyboardDoubleArrowLeft
import androidx.compose.material.icons.rounded.KeyboardDoubleArrowRight
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import io.silentink.ime.privacy.ClipboardEntry
import io.silentink.ime.rime.EngineSnapshot
import io.silentink.ime.rime.LayoutFamily
import io.silentink.ime.voice.VoiceUiState

@Composable
fun SilentInkKeyboardRoot(
    snapshot: EngineSnapshot,
    uiConfig: KeyboardUiConfig,
    activePanel: KeyboardPanel,
    shiftState: ShiftState,
    incognitoActive: Boolean,
    isPasswordMuted: Boolean,
    selectingMode: Boolean,
    clipboardEntries: List<ClipboardEntry>,
    voiceState: VoiceUiState,
    handwritingCandidates: List<String>,
    onAction: (KeyboardAction) -> Unit,
) {
    val palette = rememberKeyboardPalette(uiConfig.themePreset, incognitoActive)
    val view = LocalView.current

    val dispatchWithFeedback: (KeyboardAction) -> Unit = { action ->
        if (uiConfig.hapticFeedbackEnabled) {
            view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
        }
        if (uiConfig.keyClickSoundEnabled) {
            view.playSoundEffect(SoundEffectConstants.CLICK)
        }
        onAction(action)
    }

    val containerModifier = when (uiConfig.displayMode) {
        KeyboardDisplayMode.FLOATING -> Modifier
            .fillMaxWidth(0.92f)
            .padding(horizontal = 12.dp, vertical = 8.dp)
            .clip(RoundedCornerShape(16.dp))
            .border(1.dp, palette.keyBorder, RoundedCornerShape(16.dp))
            .background(palette.background)

        else -> Modifier
            .fillMaxWidth()
            .background(palette.background)
    }

    Box(
        modifier = Modifier.fillMaxWidth(),
        contentAlignment = when (uiConfig.displayMode) {
            KeyboardDisplayMode.ONE_HANDED_LEFT -> Alignment.CenterStart
            KeyboardDisplayMode.ONE_HANDED_RIGHT -> Alignment.CenterEnd
            else -> Alignment.Center
        },
    ) {
        Row(
            modifier = containerModifier,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (uiConfig.displayMode == KeyboardDisplayMode.ONE_HANDED_RIGHT) {
                OneHandedToggleRail(
                    toFullWidth = true,
                    alignRight = true,
                    palette = palette,
                    onRestore = { dispatchWithFeedback(KeyboardAction.SwitchDisplayMode(KeyboardDisplayMode.STANDARD)) },
                )
            }

            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(bottom = 4.dp),
            ) {
                KeyboardToolbarAndCandidates(
                    snapshot = snapshot,
                    activePanel = activePanel,
                    incognitoActive = incognitoActive,
                    isPasswordMuted = isPasswordMuted,
                    palette = palette,
                    onAction = dispatchWithFeedback,
                )

                when (activePanel) {
                    KeyboardPanel.CLIPBOARD -> ClipboardPanel(
                        entries = clipboardEntries,
                        palette = palette,
                        onAction = dispatchWithFeedback,
                    )

                    KeyboardPanel.EMOJI -> EmojiAndSymbolsPanel(
                        startOnSymbols = false,
                        palette = palette,
                        onAction = dispatchWithFeedback,
                    )

                    KeyboardPanel.SYMBOLS -> EmojiAndSymbolsPanel(
                        startOnSymbols = true,
                        palette = palette,
                        onAction = dispatchWithFeedback,
                    )

                    KeyboardPanel.TEXT_EDIT -> TextEditPanel(
                        selectingMode = selectingMode,
                        palette = palette,
                        onAction = dispatchWithFeedback,
                    )

                    KeyboardPanel.VOICE -> OfflineVoicePanel(
                        voiceState = voiceState,
                        palette = palette,
                        onAction = dispatchWithFeedback,
                    )

                    KeyboardPanel.HANDWRITING -> OfflineHandwritingPanel(
                        candidates = handwritingCandidates,
                        palette = palette,
                        onAction = dispatchWithFeedback,
                    )

                    KeyboardPanel.SCHEMA_PICKER -> SchemaAndModePickerPanel(
                        currentSchema = snapshot.schema,
                        currentMode = uiConfig.displayMode,
                        palette = palette,
                        onAction = dispatchWithFeedback,
                    )

                    KeyboardPanel.KEYBOARD -> {
                        when (snapshot.schema.layoutType) {
                            LayoutFamily.T9_9KEY -> T9NineKeyLayout(
                                snapshot = snapshot,
                                uiConfig = uiConfig,
                                palette = palette,
                                onAction = dispatchWithFeedback,
                            )

                            LayoutFamily.QWERTY_26,
                            LayoutFamily.CODING_EN,
                            -> QwertyAndCodingLayout(
                                schema = snapshot.schema,
                                shiftState = shiftState,
                                uiConfig = uiConfig,
                                palette = palette,
                                onAction = dispatchWithFeedback,
                            )
                        }
                    }
                }
            }

            if (uiConfig.displayMode == KeyboardDisplayMode.ONE_HANDED_LEFT) {
                OneHandedToggleRail(
                    toFullWidth = true,
                    alignRight = false,
                    palette = palette,
                    onRestore = { dispatchWithFeedback(KeyboardAction.SwitchDisplayMode(KeyboardDisplayMode.STANDARD)) },
                )
            }
        }
    }
}

@Composable
private fun OneHandedToggleRail(
    toFullWidth: Boolean,
    alignRight: Boolean,
    palette: KeyboardPalette,
    onRestore: () -> Unit,
) {
    Box(
        modifier = Modifier
            .width(42.dp)
            .clickable(onClick = onRestore)
            .padding(vertical = 24.dp),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = if (alignRight) Icons.Rounded.KeyboardDoubleArrowLeft
            else Icons.Rounded.KeyboardDoubleArrowRight,
            contentDescription = if (toFullWidth) "恢复全宽" else "单手模式",
            tint = palette.keySubText,
        )
    }
}

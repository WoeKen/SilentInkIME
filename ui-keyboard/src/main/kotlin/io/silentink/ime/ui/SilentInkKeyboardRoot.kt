package io.silentink.ime.ui

import android.content.Context
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.view.HapticFeedbackConstants
import android.view.SoundEffectConstants
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.KeyboardDoubleArrowLeft
import androidx.compose.material.icons.rounded.KeyboardDoubleArrowRight
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import io.silentink.ime.privacy.ClipboardEntry
import io.silentink.ime.privacy.FieldPrivacyPolicy
import io.silentink.ime.privacy.OtpSuggestion
import io.silentink.ime.rime.EngineSnapshot
import io.silentink.ime.rime.LayoutFamily
import io.silentink.ime.rime.MathSuggestion
import io.silentink.ime.voice.VoiceUiState

@Composable
fun SilentInkKeyboardRoot(
    snapshot: EngineSnapshot,
    uiConfig: KeyboardUiConfig,
    fieldPolicy: FieldPrivacyPolicy,
    activePanel: KeyboardPanel,
    shiftState: ShiftState,
    incognitoActive: Boolean,
    useRandomizedPasswordNumpad: Boolean,
    clipboardBurnAfterPaste: Boolean,
    selectingMode: Boolean,
    clipboardEntries: List<ClipboardEntry>,
    voiceState: VoiceUiState,
    handwritingCandidates: List<String>,
    handwritingCloudActive: Boolean = false,
    handwritingCloudFetching: Boolean = false,
    statusNotice: String?,
    undoDeletePreview: String? = null,
    otpSuggestion: OtpSuggestion? = null,
    mathSuggestion: MathSuggestion? = null,
    onNavBarColorSync: (colorArgb: Int, isLightBackground: Boolean) -> Unit,
    onAction: (KeyboardAction) -> Unit,
) {
    val palette = rememberKeyboardPalette(uiConfig.themePreset, incognitoActive)
    val view = LocalView.current
    val context = LocalContext.current

    // Sync Android system navigation bar color seamlessly with keyboard theme background
    LaunchedEffect(palette.background) {
        onNavBarColorSync(palette.background.toArgb(), palette.background.luminance() > 0.5f)
    }

    var forceFullKeyboardInNumeric by remember(fieldPolicy) {
        mutableStateOf(false)
    }

    val vibrator = remember(context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            (context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager)?.defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
        }
    }

    val dispatchWithFeedback: (KeyboardAction) -> Unit = { action ->
        if (uiConfig.hapticFeedbackEnabled) {
            performDistinctHaptic(vibrator, view, action)
        }
        if (uiConfig.keyClickSoundEnabled) {
            view.playSoundEffect(SoundEffectConstants.CLICK)
        }
        onAction(action)
    }

    val containerModifier = when (uiConfig.displayMode) {
        KeyboardDisplayMode.FLOATING -> Modifier
            .fillMaxWidth(0.92f)
            .navigationBarsPadding()
            .padding(horizontal = 12.dp, vertical = 8.dp)
            .clip(RoundedCornerShape(16.dp))
            .border(1.dp, palette.keyBorder, RoundedCornerShape(16.dp))
            .background(palette.background)

        else -> Modifier
            .fillMaxWidth()
            .background(palette.background)
            .navigationBarsPadding()
    }

    val isPasswordMuted = fieldPolicy.isPasswordField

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
                    alignRight = true,
                    palette = palette,
                    onRestore = { dispatchWithFeedback(KeyboardAction.SwitchDisplayMode(KeyboardDisplayMode.STANDARD)) },
                )
            }

            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(bottom = 6.dp),
            ) {
                KeyboardToolbarAndCandidates(
                    snapshot = snapshot,
                    activePanel = activePanel,
                    incognitoActive = incognitoActive,
                    isPasswordMuted = isPasswordMuted,
                    isHighSensitivityApp = fieldPolicy.isHighSensitivityApp,
                    statusNotice = statusNotice,
                    undoDeletePreview = undoDeletePreview,
                    otpSuggestion = otpSuggestion,
                    mathSuggestion = mathSuggestion,
                    palette = palette,
                    onAction = dispatchWithFeedback,
                )

                when {
                    activePanel == KeyboardPanel.KEYBOARD && useRandomizedPasswordNumpad && !forceFullKeyboardInNumeric -> {
                        RandomizedPasswordNumpad(
                            sessionKey = fieldPolicy,
                            editorAction = fieldPolicy.editorAction,
                            palette = palette,
                            onAction = dispatchWithFeedback,
                            onSwitchToStandardKeyboard = { forceFullKeyboardInNumeric = true },
                        )
                    }

                    activePanel == KeyboardPanel.KEYBOARD && fieldPolicy.isNumericOnly && !forceFullKeyboardInNumeric -> {
                        StandardNumberPad(
                            editorAction = fieldPolicy.editorAction,
                            palette = palette,
                            onAction = dispatchWithFeedback,
                            onSwitchToStandardKeyboard = { forceFullKeyboardInNumeric = true },
                        )
                    }

                    else -> AnimatedContent(
                        targetState = activePanel,
                        transitionSpec = {
                            (fadeIn(tween(135, easing = FastOutSlowInEasing)) +
                                slideInVertically(tween(135, easing = FastOutSlowInEasing)) { it / 14 }) togetherWith
                                fadeOut(tween(95, easing = FastOutSlowInEasing))
                        },
                        label = "imePanelTransition",
                    ) { targetPanel ->
                        when (targetPanel) {
                            KeyboardPanel.NUMBER_PAD -> StandardNumberPad(
                                editorAction = fieldPolicy.editorAction,
                                palette = palette,
                                onAction = dispatchWithFeedback,
                                onSwitchToStandardKeyboard = {
                                    dispatchWithFeedback(KeyboardAction.OpenPanel(KeyboardPanel.KEYBOARD))
                                },
                            )

                            KeyboardPanel.CANDIDATES_EXPANDED -> ExpandedCandidatesPanel(
                                candidates = snapshot.candidates,
                                palette = palette,
                                onAction = dispatchWithFeedback,
                            )

                            KeyboardPanel.CLIPBOARD -> ClipboardPanel(
                                entries = clipboardEntries,
                                burnAfterPaste = clipboardBurnAfterPaste,
                                palette = palette,
                                onAction = dispatchWithFeedback,
                            )

                            KeyboardPanel.EMOJI -> EmojiAndSymbolsPanel(
                                startOnSymbols = false,
                                autoReturnAfterSymbol = uiConfig.autoReturnAfterSymbol,
                                palette = palette,
                                onAction = dispatchWithFeedback,
                            )

                            KeyboardPanel.SYMBOLS -> EmojiAndSymbolsPanel(
                                startOnSymbols = true,
                                autoReturnAfterSymbol = uiConfig.autoReturnAfterSymbol,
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
                                cloudActive = handwritingCloudActive,
                                cloudFetching = handwritingCloudFetching,
                                palette = palette,
                                onAction = dispatchWithFeedback,
                            )

                            KeyboardPanel.SCHEMA_PICKER -> SchemaAndModePickerPanel(
                                currentSchema = snapshot.schema,
                                currentMode = uiConfig.displayMode,
                                palette = palette,
                                onAction = dispatchWithFeedback,
                            )

                            KeyboardPanel.MORE_TOOLS -> MoreToolsPanel(
                                incognitoActive = incognitoActive,
                                schemaBadge = snapshot.schema.shortBadge,
                                modeLabel = uiConfig.displayMode.displayName,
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
                                        editorAction = fieldPolicy.editorAction,
                                        isUriField = fieldPolicy.isUriField,
                                        isEmailField = fieldPolicy.isEmailField,
                                        uiConfig = uiConfig,
                                        palette = palette,
                                        onAction = dispatchWithFeedback,
                                    )
                                }
                            }
                        }
                    }
                }
            }

            if (uiConfig.displayMode == KeyboardDisplayMode.ONE_HANDED_LEFT) {
                OneHandedToggleRail(
                    alignRight = false,
                    palette = palette,
                    onRestore = { dispatchWithFeedback(KeyboardAction.SwitchDisplayMode(KeyboardDisplayMode.STANDARD)) },
                )
            }
        }
    }
}

private fun performDistinctHaptic(
    vibrator: Vibrator?,
    view: android.view.View,
    action: KeyboardAction,
) {
    val effectId = when (action) {
        is KeyboardAction.PanicShred,
        is KeyboardAction.ClipboardShredAll,
        -> VibrationEffect.EFFECT_DOUBLE_CLICK

        is KeyboardAction.Backspace,
        is KeyboardAction.DeleteWholeWord,
        is KeyboardAction.Enter,
        -> VibrationEffect.EFFECT_HEAVY_CLICK

        is KeyboardAction.KeyChar,
        is KeyboardAction.CommitDirect,
        is KeyboardAction.SelectCandidate,
        -> VibrationEffect.EFFECT_TICK

        else -> VibrationEffect.EFFECT_CLICK
    }
    val vibrated = runCatching {
        if (vibrator?.hasVibrator() == true) {
            vibrator.vibrate(VibrationEffect.createPredefined(effectId))
            true
        } else {
            false
        }
    }.getOrDefault(false)

    if (!vibrated) {
        view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
    }
}

@Composable
private fun OneHandedToggleRail(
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
            contentDescription = "恢复全宽",
            tint = palette.keySubText,
        )
    }
}

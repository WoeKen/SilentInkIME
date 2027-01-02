package io.silentink.ime.ui

import android.content.Context
import android.media.AudioManager
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.view.HapticFeedbackConstants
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
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.DragHandle
import androidx.compose.material.icons.rounded.KeyboardDoubleArrowLeft
import androidx.compose.material.icons.rounded.KeyboardDoubleArrowRight
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.silentink.ime.privacy.ClipboardEntry
import io.silentink.ime.privacy.FieldPrivacyPolicy
import io.silentink.ime.privacy.OtpSuggestion
import io.silentink.ime.rime.EngineSnapshot
import io.silentink.ime.rime.LayoutFamily
import io.silentink.ime.rime.MathSuggestion
import io.silentink.ime.voice.VoiceUiState
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

@Composable
fun SilentInkKeyboardRoot(
    snapshotFlow: StateFlow<EngineSnapshot>,
    uiConfig: KeyboardUiConfig,
    fieldPolicy: FieldPrivacyPolicy,
    activePanel: KeyboardPanel,
    shiftState: ShiftState,
    incognitoActive: Boolean,
    useRandomizedPasswordNumpad: Boolean,
    clipboardBurnAfterPaste: Boolean,
    selectingMode: Boolean,
    clipboardEntriesFlow: StateFlow<List<ClipboardEntry>>,
    voiceStateFlow: StateFlow<VoiceUiState>,
    handwritingCandidatesFlow: StateFlow<List<String>>,
    handwritingCloudActive: Boolean = false,
    handwritingCloudFetchingFlow: StateFlow<Boolean>,
    assistantStateFlow: StateFlow<AssistantUiState>,
    statusNoticeFlow: StateFlow<String?>,
    undoDeletePreviewFlow: StateFlow<String?>,
    otpSuggestionFlow: StateFlow<OtpSuggestion?>,
    quickPasteSuggestionFlow: StateFlow<QuickPasteSuggestion?>,
    mathSuggestionFlow: StateFlow<MathSuggestion?>,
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

    val audioManager = remember(context) {
        context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    }

    val latestUiConfig by rememberUpdatedState(uiConfig)
    val latestOnAction by rememberUpdatedState(onAction)
    // Stable callback identity across recompositions so key grids skip recomposing while typing!
    val dispatchWithFeedback: (KeyboardAction) -> Unit = remember(vibrator, view, audioManager) {
        { action: KeyboardAction ->
            val cfg = latestUiConfig
            if (cfg.hapticFeedbackEnabled) {
                performDistinctHaptic(vibrator, view, action)
            }
            if (cfg.keyClickSoundEnabled) {
                performDistinctKeySound(audioManager, cfg.keyClickVolume, action)
            }
            latestOnAction(action)
        }
    }

    // Only track schema & composing boolean at root so rapid candidate updates NEVER recompose the 26-key grid!
    val activeSchema by remember(snapshotFlow) {
        snapshotFlow.map { it.schema }.distinctUntilChanged()
    }.collectAsState(initial = snapshotFlow.value.schema)
    val isComposing by remember(snapshotFlow) {
        snapshotFlow.map { it.preedit.isNotEmpty() }.distinctUntilChanged()
    }.collectAsState(initial = snapshotFlow.value.preedit.isNotEmpty())

    val density = LocalDensity.current
    var dragOffsetXDp by remember(uiConfig.floatingOffsetXDp) { mutableFloatStateOf(uiConfig.floatingOffsetXDp) }
    var dragOffsetYDp by remember(uiConfig.floatingOffsetYDp) { mutableFloatStateOf(uiConfig.floatingOffsetYDp) }

    val containerModifier = when (uiConfig.displayMode) {
        KeyboardDisplayMode.FLOATING -> Modifier
            .padding(bottom = (-dragOffsetYDp).coerceIn(0f, 120f).dp)
            .offset {
                IntOffset(
                    x = with(density) { dragOffsetXDp.dp.roundToPx() },
                    y = 0,
                )
            }
            .fillMaxWidth(0.88f)
            .navigationBarsPadding()
            .padding(horizontal = 8.dp, vertical = 8.dp)
            .clip(RoundedCornerShape(18.dp))
            .border(1.dp, palette.keyBorder, RoundedCornerShape(18.dp))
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
                    onMirrorFlip = { dispatchWithFeedback(KeyboardAction.SwitchDisplayMode(KeyboardDisplayMode.ONE_HANDED_LEFT)) },
                    onRestore = { dispatchWithFeedback(KeyboardAction.SwitchDisplayMode(KeyboardDisplayMode.STANDARD)) },
                )
            }

            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(bottom = 6.dp),
            ) {
                IsolatedToolbarHost(
                    snapshotFlow = snapshotFlow,
                    activePanel = activePanel,
                    incognitoActive = incognitoActive,
                    isPasswordMuted = isPasswordMuted,
                    isHighSensitivityApp = fieldPolicy.isHighSensitivityApp,
                    statusNoticeFlow = statusNoticeFlow,
                    undoDeletePreviewFlow = undoDeletePreviewFlow,
                    otpSuggestionFlow = otpSuggestionFlow,
                    quickPasteSuggestionFlow = quickPasteSuggestionFlow,
                    mathSuggestionFlow = mathSuggestionFlow,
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

                            KeyboardPanel.CANDIDATES_EXPANDED -> {
                                val expandedSnap by snapshotFlow.collectAsState()
                                ExpandedCandidatesPanel(
                                    candidates = expandedSnap.candidates,
                                    palette = palette,
                                    onAction = dispatchWithFeedback,
                                )
                            }

                            KeyboardPanel.CLIPBOARD -> {
                                val clipEntries by clipboardEntriesFlow.collectAsState()
                                ClipboardPanel(
                                    entries = clipEntries,
                                    customPhrases = uiConfig.customPhrases,
                                    burnAfterPaste = clipboardBurnAfterPaste,
                                    palette = palette,
                                    onAction = dispatchWithFeedback,
                                )
                            }

                            KeyboardPanel.EMOJI -> EmojiAndSymbolsPanel(
                                startOnSymbols = false,
                                autoReturnAfterSymbol = uiConfig.autoReturnAfterSymbol,
                                recentEmojis = uiConfig.recentEmojis,
                                palette = palette,
                                onAction = dispatchWithFeedback,
                            )

                            KeyboardPanel.SYMBOLS -> EmojiAndSymbolsPanel(
                                startOnSymbols = true,
                                autoReturnAfterSymbol = uiConfig.autoReturnAfterSymbol,
                                recentEmojis = uiConfig.recentEmojis,
                                palette = palette,
                                onAction = dispatchWithFeedback,
                            )

                            KeyboardPanel.TEXT_EDIT -> TextEditPanel(
                                selectingMode = selectingMode,
                                palette = palette,
                                onAction = dispatchWithFeedback,
                            )

                            KeyboardPanel.VOICE -> {
                                val voiceState by voiceStateFlow.collectAsState()
                                OfflineVoicePanel(
                                    voiceState = voiceState,
                                    palette = palette,
                                    onAction = dispatchWithFeedback,
                                )
                            }

                            KeyboardPanel.HANDWRITING -> {
                                val hwCandidates by handwritingCandidatesFlow.collectAsState()
                                val hwCloudFetching by handwritingCloudFetchingFlow.collectAsState()
                                OfflineHandwritingPanel(
                                    candidates = hwCandidates,
                                    cloudActive = handwritingCloudActive,
                                    cloudFetching = hwCloudFetching,
                                    palette = palette,
                                    onAction = dispatchWithFeedback,
                                )
                            }

                            KeyboardPanel.TRANSLATE_AI -> {
                                val assistantState by assistantStateFlow.collectAsState()
                                TranslateAndAiPanel(
                                    state = assistantState,
                                    palette = palette,
                                    onAction = dispatchWithFeedback,
                                )
                            }

                            KeyboardPanel.SCHEMA_PICKER -> SchemaAndModePickerPanel(
                                currentSchema = activeSchema,
                                currentMode = uiConfig.displayMode,
                                palette = palette,
                                onAction = dispatchWithFeedback,
                            )

                            KeyboardPanel.MORE_TOOLS -> MoreToolsPanel(
                                incognitoActive = incognitoActive,
                                schemaBadge = activeSchema.shortBadge,
                                modeLabel = uiConfig.displayMode.displayName,
                                palette = palette,
                                onAction = dispatchWithFeedback,
                            )

                            KeyboardPanel.KEYBOARD -> {
                                when (activeSchema.layoutType) {
                                    LayoutFamily.T9_9KEY -> {
                                        val t9Snap by snapshotFlow.collectAsState()
                                        T9NineKeyLayout(
                                            snapshot = t9Snap,
                                            editorAction = fieldPolicy.editorAction,
                                            uiConfig = uiConfig,
                                            palette = palette,
                                            onAction = dispatchWithFeedback,
                                        )
                                    }

                                    LayoutFamily.QWERTY_26,
                                    LayoutFamily.CODING_EN,
                                    -> QwertyAndCodingLayout(
                                        schema = activeSchema,
                                        shiftState = shiftState,
                                        editorAction = fieldPolicy.editorAction,
                                        isUriField = fieldPolicy.isUriField,
                                        isEmailField = fieldPolicy.isEmailField,
                                        isComposing = isComposing,
                                        uiConfig = uiConfig,
                                        palette = palette,
                                        onAction = dispatchWithFeedback,
                                    )
                                }
                            }
                        }
                    }
                }
                if (uiConfig.displayMode == KeyboardDisplayMode.FLOATING) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(26.dp)
                            .background(palette.toolbarBackground)
                            .pointerInput(Unit) {
                                detectDragGestures(
                                    onDragEnd = {
                                        onAction(
                                            KeyboardAction.UpdateFloatingOffset(
                                                dxDp = dragOffsetXDp,
                                                dyDp = dragOffsetYDp,
                                            ),
                                        )
                                    },
                                ) { change, dragAmount ->
                                    change.consume()
                                    val dx = with(density) { dragAmount.x.toDp().value }
                                    val dy = with(density) { dragAmount.y.toDp().value }
                                    dragOffsetXDp = (dragOffsetXDp + dx).coerceIn(-28f, 28f)
                                    dragOffsetYDp = (dragOffsetYDp + dy).coerceIn(-120f, 0f)
                                }
                            }
                            .padding(horizontal = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = "按住拖动位置",
                            color = palette.keySubText,
                            fontSize = 10.sp,
                        )
                        Icon(
                            imageVector = Icons.Rounded.DragHandle,
                            contentDescription = "拖动悬浮键盘",
                            tint = palette.keySubText,
                            modifier = Modifier.size(18.dp),
                        )
                        Text(
                            text = "还原全宽",
                            color = palette.accentKeyBackground,
                            fontSize = 10.5.sp,
                            modifier = Modifier.clickable {
                                dragOffsetXDp = 0f
                                dragOffsetYDp = 0f
                                dispatchWithFeedback(KeyboardAction.ResetFloatingPosition)
                                dispatchWithFeedback(KeyboardAction.SwitchDisplayMode(KeyboardDisplayMode.STANDARD))
                            },
                        )
                    }
                }
            }

            if (uiConfig.displayMode == KeyboardDisplayMode.ONE_HANDED_LEFT) {
                OneHandedToggleRail(
                    alignRight = false,
                    palette = palette,
                    onMirrorFlip = { dispatchWithFeedback(KeyboardAction.SwitchDisplayMode(KeyboardDisplayMode.ONE_HANDED_RIGHT)) },
                    onRestore = { dispatchWithFeedback(KeyboardAction.SwitchDisplayMode(KeyboardDisplayMode.STANDARD)) },
                )
            }
        }
    }
}

@Composable
private fun IsolatedToolbarHost(
    snapshotFlow: StateFlow<EngineSnapshot>,
    activePanel: KeyboardPanel,
    incognitoActive: Boolean,
    isPasswordMuted: Boolean,
    isHighSensitivityApp: Boolean,
    statusNoticeFlow: StateFlow<String?>,
    undoDeletePreviewFlow: StateFlow<String?>,
    otpSuggestionFlow: StateFlow<OtpSuggestion?>,
    quickPasteSuggestionFlow: StateFlow<QuickPasteSuggestion?>,
    mathSuggestionFlow: StateFlow<MathSuggestion?>,
    palette: KeyboardPalette,
    onAction: (KeyboardAction) -> Unit,
) {
    val snapshot by snapshotFlow.collectAsState()
    val statusNotice by statusNoticeFlow.collectAsState()
    val undoDeletePreview by undoDeletePreviewFlow.collectAsState()
    val otpSuggestion by otpSuggestionFlow.collectAsState()
    val quickPasteSuggestion by quickPasteSuggestionFlow.collectAsState()
    val mathSuggestion by mathSuggestionFlow.collectAsState()

    KeyboardToolbarAndCandidates(
        snapshot = snapshot,
        activePanel = activePanel,
        incognitoActive = incognitoActive,
        isPasswordMuted = isPasswordMuted,
        isHighSensitivityApp = isHighSensitivityApp,
        statusNotice = statusNotice,
        undoDeletePreview = undoDeletePreview,
        otpSuggestion = otpSuggestion,
        quickPasteSuggestion = quickPasteSuggestion,
        mathSuggestion = mathSuggestion,
        palette = palette,
        onAction = onAction,
    )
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

/**
 * Plays distinct native Android IME keypress sounds via AudioManager.playSoundEffect(effect, volume).
 * Works reliably even when global Android "Touch sounds" is turned OFF, while strictly respecting
 * Silent and Vibrate ringer modes so it never clicks aloud when the phone is muted.
 */
private fun performDistinctKeySound(
    audioManager: AudioManager?,
    volume: Float,
    action: KeyboardAction,
) {
    val am = audioManager ?: return
    if (am.ringerMode != AudioManager.RINGER_MODE_NORMAL) return
    val effect = when (action) {
        is KeyboardAction.Space -> AudioManager.FX_KEYPRESS_SPACEBAR
        is KeyboardAction.Backspace,
        is KeyboardAction.DeleteWholeWord,
        -> AudioManager.FX_KEYPRESS_DELETE
        is KeyboardAction.Enter -> AudioManager.FX_KEYPRESS_RETURN
        is KeyboardAction.KeyChar,
        is KeyboardAction.CommitDirect,
        is KeyboardAction.SelectCandidate,
        is KeyboardAction.SelectAssociation,
        is KeyboardAction.EmojiSelected,
        -> AudioManager.FX_KEYPRESS_STANDARD
        is KeyboardAction.MoveCursor,
        is KeyboardAction.UpdateFloatingOffset,
        -> return
        else -> AudioManager.FX_KEY_CLICK
    }
    runCatching {
        am.playSoundEffect(effect, volume.coerceIn(0.1f, 1.0f))
    }
}

@Composable
private fun OneHandedToggleRail(
    alignRight: Boolean,
    palette: KeyboardPalette,
    onMirrorFlip: () -> Unit,
    onRestore: () -> Unit,
) {
    Column(
        modifier = Modifier
            .width(44.dp)
            .padding(vertical = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Box(
            modifier = Modifier
                .size(34.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(palette.actionKeyBackground)
                .clickable(onClick = onMirrorFlip),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.Rounded.SwapHoriz,
                contentDescription = "左右镜像切换",
                tint = palette.accentKeyBackground,
                modifier = Modifier.size(20.dp),
            )
        }
        Box(
            modifier = Modifier
                .size(34.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(palette.actionKeyBackground)
                .clickable(onClick = onRestore),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = if (alignRight) Icons.Rounded.KeyboardDoubleArrowLeft
                else Icons.Rounded.KeyboardDoubleArrowRight,
                contentDescription = "恢复全宽",
                tint = palette.keySubText,
                modifier = Modifier.size(20.dp),
            )
        }
    }
}

package io.silentink.ime.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.Undo
import androidx.compose.material.icons.rounded.Calculate
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.rounded.EmojiEmotions
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.GridView
import androidx.compose.material.icons.rounded.Keyboard
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.Pin
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.silentink.ime.privacy.OtpSuggestion
import io.silentink.ime.rime.CandidateSource
import io.silentink.ime.rime.EngineSnapshot
import io.silentink.ime.rime.MathSuggestion

/**
 * Minimalist 6-control toolbar + spaced-syllable candidate strip + cloud badges + offline next-word association bar (v2.0.0).
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun KeyboardToolbarAndCandidates(
    snapshot: EngineSnapshot,
    activePanel: KeyboardPanel,
    incognitoActive: Boolean,
    isPasswordMuted: Boolean,
    isHighSensitivityApp: Boolean,
    statusNotice: String?,
    undoDeletePreview: String?,
    otpSuggestion: OtpSuggestion? = null,
    quickPasteSuggestion: QuickPasteSuggestion? = null,
    mathSuggestion: MathSuggestion? = null,
    palette: KeyboardPalette,
    onAction: (KeyboardAction) -> Unit,
) {
    val candidateScrollState = rememberScrollState()
    LaunchedEffect(snapshot.preedit, snapshot.candidates.firstOrNull()?.text) {
        candidateScrollState.scrollTo(0)
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(palette.toolbarBackground),
    ) {
        // Strictly constant 1.5dp top hairline (never changes IME window height)
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(1.5.dp)
                .background(
                    if (incognitoActive || isHighSensitivityApp) palette.incognitoBadgeFg.copy(alpha = 0.55f)
                    else palette.toolbarBackground,
                ),
        )

        // Strictly constant 56dp top strip across ALL states (composing, idle, associations, math, OTP, undo, notices)
        // Eliminates the 18dp IME surface resize & screen flash on every word commit!
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(56.dp),
            contentAlignment = Alignment.Center,
        ) {
            when {
                statusNotice != null -> {
                    // Exclusive full-bar notice slot: underlying toolbar buttons are NOT mounted while visible,
                    // completely eliminating touch click-through; tapping anywhere on the notice dismisses it cleanly.
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .clickable { onAction(KeyboardAction.DismissNotice) }
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxSize()
                                .clip(RoundedCornerShape(10.dp))
                                .background(palette.incognitoBadgeBg)
                                .padding(horizontal = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.Center,
                        ) {
                            Text(
                                text = statusNotice,
                                color = palette.incognitoBadgeFg,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f, fill = false),
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Icon(
                                imageVector = Icons.Rounded.Close,
                                contentDescription = "关闭提示",
                                tint = palette.incognitoBadgeFg.copy(alpha = 0.72f),
                                modifier = Modifier.size(14.dp),
                            )
                        }
                    }
                }

                snapshot.preedit.isNotEmpty() && !isPasswordMuted &&
                    (activePanel == KeyboardPanel.KEYBOARD || activePanel == KeyboardPanel.CANDIDATES_EXPANDED) -> {
                    Column(modifier = Modifier.fillMaxSize()) {
                        // Compact 18dp spaced syllable preedit strip + live English IPA & Chinese gloss (zero height shift!)
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(18.dp)
                                .padding(horizontal = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = snapshot.displayPreedit.ifEmpty { snapshot.preedit },
                                color = palette.accentKeyBackground,
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.Medium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (snapshot.topEnglishGloss.isNotEmpty()) {
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = "· ${snapshot.topEnglishGloss}",
                                    color = palette.keySubText,
                                    fontSize = 10.5.sp,
                                    fontWeight = FontWeight.Normal,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                            } else {
                                Spacer(modifier = Modifier.weight(1f))
                                Text(
                                    text = when {
                                        isHighSensitivityApp -> "隔离·纯离线"
                                        incognitoActive -> "无痕·纯离线"
                                        snapshot.isCloudActive && snapshot.isCloudFetching -> "☁ 检索中"
                                        snapshot.isCloudActive -> "☁ 云增强"
                                        else -> "离线学习"
                                    },
                                    color = if (snapshot.isCloudActive && !incognitoActive && !isHighSensitivityApp) {
                                        palette.accentKeyBackground.copy(alpha = 0.9f)
                                    } else {
                                        palette.incognitoBadgeFg.copy(alpha = 0.85f)
                                    },
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.Medium,
                                )
                            }
                            Spacer(modifier = Modifier.width(6.dp))
                            Box(
                                modifier = Modifier
                                    .size(18.dp)
                                    .clip(RoundedCornerShape(5.dp))
                                    .clickable { onAction(KeyboardAction.ClearComposition) },
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Close,
                                    contentDescription = "清空重输",
                                    tint = palette.keySubText.copy(alpha = 0.8f),
                                    modifier = Modifier.size(13.dp),
                                )
                            }
                        }
                        // 38dp Candidate bar (18 + 38 = 56dp exact)
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(38.dp)
                                .padding(horizontal = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Row(
                                modifier = Modifier
                                    .weight(1f)
                                    .horizontalScroll(candidateScrollState),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                snapshot.candidates.forEachIndexed { idx, candidate ->
                                    val isCloud = candidate.source == CandidateSource.CLOUD
                                    Row(
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(9.dp))
                                            .background(if (idx == 0) palette.keyBackground else palette.toolbarBackground)
                                            .combinedClickable(
                                                onClick = { onAction(KeyboardAction.SelectCandidate(idx)) },
                                                onLongClick = {
                                                    if (candidate.comment == "常用") {
                                                        onAction(KeyboardAction.ForgetCandidate(idx))
                                                    }
                                                },
                                            )
                                            .padding(horizontal = 11.dp, vertical = 5.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Text(
                                            text = candidate.text,
                                            color = if (idx == 0) palette.accentKeyBackground else palette.keyText,
                                            fontSize = 15.5.sp,
                                            fontWeight = if (idx == 0) FontWeight.SemiBold else FontWeight.Normal,
                                        )
                                        if (candidate.comment.isNotEmpty()) {
                                            Spacer(modifier = Modifier.width(4.dp))
                                            Text(
                                                text = candidate.comment,
                                                color = if (isCloud) {
                                                    palette.accentKeyBackground.copy(alpha = 0.85f)
                                                } else {
                                                    palette.keySubText.copy(alpha = 0.72f)
                                                },
                                                fontSize = 10.sp,
                                            )
                                        }
                                    }
                                }
                            }
                            if (snapshot.candidates.size > 4) {
                                val expanded = activePanel == KeyboardPanel.CANDIDATES_EXPANDED
                                Box(
                                    modifier = Modifier
                                        .size(32.dp)
                                        .clip(RoundedCornerShape(9.dp))
                                        .background(palette.actionKeyBackground)
                                        .clickable {
                                            val next = if (expanded) KeyboardPanel.KEYBOARD else KeyboardPanel.CANDIDATES_EXPANDED
                                            onAction(KeyboardAction.OpenPanel(next))
                                        },
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Icon(
                                        imageVector = if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                                        contentDescription = "展开候选",
                                        tint = palette.keyText,
                                        modifier = Modifier.size(19.dp),
                                    )
                                }
                            }
                        }
                    }
                }

            mathSuggestion != null && !isPasswordMuted &&
                (activePanel == KeyboardPanel.KEYBOARD ||
                    activePanel == KeyboardPanel.NUMBER_PAD ||
                    activePanel == KeyboardPanel.SYMBOLS) -> {
                // Offline inline calculator result bar (works in main keyboard, standalone 123 Number Pad & Symbols!)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(44.dp)
                        .padding(horizontal = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    if (activePanel != KeyboardPanel.KEYBOARD) {
                        Box(
                            modifier = Modifier
                                .size(34.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(palette.actionKeyBackground)
                                .clickable { onAction(KeyboardAction.OpenPanel(KeyboardPanel.KEYBOARD)) },
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                                contentDescription = "返回键盘",
                                tint = palette.accentKeyBackground,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                    Row(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(10.dp))
                            .background(palette.keyBackground)
                            .clickable { onAction(KeyboardAction.ApplyMathResult(mathSuggestion.insertText)) }
                            .padding(horizontal = 10.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Calculate,
                            contentDescription = "随手算",
                            tint = palette.accentKeyBackground,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = "${mathSuggestion.expression} = ${mathSuggestion.resultText}",
                            color = palette.accentKeyBackground,
                            fontSize = 14.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                    }
                    if (mathSuggestion.replaceCharCount > 0) {
                        SubPanelQuickChip(
                            label = "仅结果",
                            textColor = palette.keyText,
                            palette = palette,
                        ) {
                            onAction(
                                KeyboardAction.ReplaceMathResult(
                                    deleteCount = mathSuggestion.replaceCharCount,
                                    resultText = mathSuggestion.resultText,
                                ),
                            )
                        }
                    }
                    Box(
                        modifier = Modifier
                            .size(30.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .clickable { onAction(KeyboardAction.DismissAssociations) },
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = "关闭",
                            tint = palette.keySubText,
                            modifier = Modifier.size(17.dp),
                        )
                    }
                }
            }

            activePanel != KeyboardPanel.KEYBOARD && activePanel != KeyboardPanel.CANDIDATES_EXPANDED -> {
                // Unified sub-panel navigation bar:
                // Left: prominent "← <panel>" return pill; Right: contextual quick-switch + right-thumb ⌨ return + ⌄ hide
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(44.dp)
                        .padding(horizontal = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(12.dp))
                            .background(palette.accentKeyBackground.copy(alpha = 0.14f))
                            .clickable { onAction(KeyboardAction.OpenPanel(KeyboardPanel.KEYBOARD)) }
                            .padding(horizontal = 11.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                            contentDescription = "返回键盘",
                            tint = palette.accentKeyBackground,
                            modifier = Modifier.size(17.dp),
                        )
                        Spacer(modifier = Modifier.width(5.dp))
                        Text(
                            text = subPanelTitle(activePanel),
                            color = palette.accentKeyBackground,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                        )
                    }

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        when (activePanel) {
                            KeyboardPanel.CLIPBOARD -> {
                                SubPanelQuickChip(
                                    label = "粉碎全部",
                                    textColor = palette.dangerAccent,
                                    palette = palette,
                                ) { onAction(KeyboardAction.ClipboardShredAll) }
                            }

                            KeyboardPanel.EMOJI -> {
                                SubPanelQuickChip(
                                    label = "符号",
                                    textColor = palette.keyText,
                                    palette = palette,
                                ) { onAction(KeyboardAction.OpenPanel(KeyboardPanel.SYMBOLS)) }
                            }

                            KeyboardPanel.SYMBOLS -> {
                                SubPanelQuickChip(
                                    label = "表情",
                                    textColor = palette.keyText,
                                    palette = palette,
                                ) { onAction(KeyboardAction.OpenPanel(KeyboardPanel.EMOJI)) }
                                SubPanelQuickChip(
                                    label = "123",
                                    textColor = palette.accentKeyBackground,
                                    palette = palette,
                                ) { onAction(KeyboardAction.OpenPanel(KeyboardPanel.NUMBER_PAD)) }
                            }

                            KeyboardPanel.NUMBER_PAD -> {
                                SubPanelQuickChip(
                                    label = "符号",
                                    textColor = palette.keyText,
                                    palette = palette,
                                ) { onAction(KeyboardAction.OpenPanel(KeyboardPanel.SYMBOLS)) }
                            }

                            KeyboardPanel.SCHEMA_PICKER,
                            KeyboardPanel.HANDWRITING,
                            KeyboardPanel.TRANSLATE_AI,
                            KeyboardPanel.TEXT_EDIT,
                            -> {
                                SubPanelQuickChip(
                                    label = "更多工具",
                                    textColor = palette.keySubText,
                                    palette = palette,
                                ) { onAction(KeyboardAction.OpenPanel(KeyboardPanel.MORE_TOOLS)) }
                            }

                            else -> Unit
                        }

                        AiryToolbarIcon(
                            icon = Icons.Rounded.Keyboard,
                            description = "返回主键盘",
                            active = true,
                            palette = palette,
                        ) {
                            onAction(KeyboardAction.OpenPanel(KeyboardPanel.KEYBOARD))
                        }

                        AiryToolbarIcon(
                            icon = Icons.Rounded.KeyboardArrowDown,
                            description = "收起键盘",
                            active = false,
                            palette = palette,
                        ) {
                            onAction(KeyboardAction.HideKeyboard)
                        }
                    }
                }
            }

            otpSuggestion != null && activePanel == KeyboardPanel.KEYBOARD -> {
                // Local RAM-only OTP one-tap fill & burn-after-paste banner
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(44.dp)
                        .padding(horizontal = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Row(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(10.dp))
                            .background(palette.incognitoBadgeBg)
                            .clickable { onAction(KeyboardAction.ApplyOtpCode(otpSuggestion.code)) }
                            .padding(horizontal = 12.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Pin,
                            contentDescription = otpSuggestion.label,
                            tint = palette.incognitoBadgeFg,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = "${otpSuggestion.label} ${otpSuggestion.code}",
                            color = palette.incognitoBadgeFg,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "点击填入并即焚",
                            color = palette.incognitoBadgeFg.copy(alpha = 0.8f),
                            fontSize = 11.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    Box(
                        modifier = Modifier
                            .size(32.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .clickable { onAction(KeyboardAction.DismissOtpCode) },
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = "忽略验证码",
                            tint = palette.keySubText,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            }

            quickPasteSuggestion != null && !isPasswordMuted && activePanel == KeyboardPanel.KEYBOARD -> {
                // Live 1-tap quick-paste suggestion bar (Sogou / Gboard / WeChat standard; masks secrets!)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(44.dp)
                        .padding(horizontal = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Row(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(10.dp))
                            .background(palette.keyBackground)
                            .clickable { onAction(KeyboardAction.ApplyQuickPaste(quickPasteSuggestion.text)) }
                            .padding(horizontal = 11.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            imageVector = if (quickPasteSuggestion.isMaskedSensitive) Icons.Rounded.Security else Icons.Rounded.ContentPaste,
                            contentDescription = "快捷粘贴",
                            tint = if (quickPasteSuggestion.isMaskedSensitive) palette.incognitoBadgeFg else palette.accentKeyBackground,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = "粘贴",
                            color = palette.accentKeyBackground,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = quickPasteSuggestion.previewText,
                            color = palette.keyText,
                            fontSize = 13.5.sp,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    Box(
                        modifier = Modifier
                            .size(32.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .clickable { onAction(KeyboardAction.DismissQuickPaste) },
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = "关闭粘贴提示",
                            tint = palette.keySubText,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            }

            undoDeletePreview != null && !isPasswordMuted && activePanel == KeyboardPanel.KEYBOARD -> {
                // Sogou-style 1-tap undo bar after swipe-deleting a word/sentence
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(44.dp)
                        .padding(horizontal = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Row(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(10.dp))
                            .background(palette.keyBackground)
                            .clickable { onAction(KeyboardAction.UndoLastDelete) }
                            .padding(horizontal = 12.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.Undo,
                            contentDescription = "撤销删除",
                            tint = palette.accentKeyBackground,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = "撤销删除「${undoDeletePreview.take(14)}${if (undoDeletePreview.length > 14) "…" else ""}」",
                            color = palette.keyText,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    Box(
                        modifier = Modifier
                            .size(32.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .clickable { onAction(KeyboardAction.DismissAssociations) },
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = "关闭",
                            tint = palette.keySubText,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            }

            snapshot.associations.isNotEmpty() && !isPasswordMuted && activePanel == KeyboardPanel.KEYBOARD -> {
                // Offline next-word association strip (one-tap sentence chaining)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(44.dp)
                        .padding(horizontal = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .background(palette.actionKeyBackground)
                            .padding(horizontal = 7.dp, vertical = 4.dp),
                    ) {
                        Text(
                            text = "联想",
                            color = palette.keySubText,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Medium,
                        )
                    }
                    Spacer(modifier = Modifier.width(6.dp))
                    Row(
                        modifier = Modifier
                            .weight(1f)
                            .horizontalScroll(candidateScrollState),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        snapshot.associations.forEachIndexed { idx, item ->
                            Row(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(palette.keyBackground)
                                    .clickable { onAction(KeyboardAction.SelectAssociation(idx)) }
                                    .padding(horizontal = 11.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = item.text,
                                    color = palette.keyText,
                                    fontSize = 15.sp,
                                )
                                if (item.comment.isNotEmpty()) {
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Text(
                                        text = item.comment,
                                        color = palette.keySubText.copy(alpha = 0.78f),
                                        fontSize = 10.sp,
                                    )
                                }
                            }
                        }
                    }
                    Box(
                        modifier = Modifier
                            .size(32.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .clickable { onAction(KeyboardAction.DismissAssociations) },
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = "关闭联想返回工具栏",
                            tint = palette.keySubText,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            }

            else -> {
                // Spacious 6-item minimalist toolbar
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(44.dp)
                        .padding(horizontal = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(12.dp))
                            .background(palette.incognitoBadgeBg)
                            .clickable { onAction(KeyboardAction.ToggleIncognito) }
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Security,
                            contentDescription = "切换无痕或学习模式",
                            tint = palette.incognitoBadgeFg,
                            modifier = Modifier.size(15.dp),
                        )
                        Spacer(modifier = Modifier.width(5.dp))
                        Text(
                            text = when {
                                isPasswordMuted -> "密码静音"
                                isHighSensitivityApp -> "隔离·离线"
                                incognitoActive -> "无痕"
                                snapshot.isCloudActive -> "☁ 学习"
                                else -> "学习"
                            },
                            color = palette.incognitoBadgeFg,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }

                    AiryToolbarIcon(
                        icon = Icons.Rounded.ContentPaste,
                        description = "剪贴板",
                        active = activePanel == KeyboardPanel.CLIPBOARD,
                        palette = palette,
                    ) {
                        onAction(KeyboardAction.OpenPanel(togglePanel(activePanel, KeyboardPanel.CLIPBOARD)))
                    }

                    val isEmojiOrSymbolsActive = activePanel == KeyboardPanel.EMOJI || activePanel == KeyboardPanel.SYMBOLS
                    AiryToolbarIcon(
                        icon = Icons.Rounded.EmojiEmotions,
                        description = "表情与符号",
                        active = isEmojiOrSymbolsActive,
                        palette = palette,
                    ) {
                        onAction(
                            KeyboardAction.OpenPanel(
                                if (isEmojiOrSymbolsActive) KeyboardPanel.KEYBOARD else KeyboardPanel.EMOJI,
                            ),
                        )
                    }

                    AiryToolbarIcon(
                        icon = Icons.Rounded.Mic,
                        description = "离线语音",
                        active = activePanel == KeyboardPanel.VOICE,
                        palette = palette,
                    ) {
                        onAction(KeyboardAction.OpenPanel(togglePanel(activePanel, KeyboardPanel.VOICE)))
                    }

                    AiryToolbarIcon(
                        icon = Icons.Rounded.GridView,
                        description = "更多工具",
                        active = activePanel == KeyboardPanel.MORE_TOOLS ||
                            activePanel == KeyboardPanel.SCHEMA_PICKER ||
                            activePanel == KeyboardPanel.HANDWRITING ||
                            activePanel == KeyboardPanel.TEXT_EDIT,
                        palette = palette,
                    ) {
                        onAction(KeyboardAction.OpenPanel(togglePanel(activePanel, KeyboardPanel.MORE_TOOLS)))
                    }

                    AiryToolbarIcon(
                        icon = Icons.Rounded.KeyboardArrowDown,
                        description = "收起键盘",
                        active = false,
                        palette = palette,
                    ) {
                        onAction(KeyboardAction.HideKeyboard)
                    }
                }
            }
            }
        }
    }
}

private fun togglePanel(current: KeyboardPanel, target: KeyboardPanel): KeyboardPanel {
    return if (current == target) KeyboardPanel.KEYBOARD else target
}

private fun subPanelTitle(panel: KeyboardPanel): String = when (panel) {
    KeyboardPanel.MORE_TOOLS -> "更多工具"
    KeyboardPanel.CLIPBOARD -> "剪贴板"
    KeyboardPanel.EMOJI -> "表情"
    KeyboardPanel.SYMBOLS -> "符号"
    KeyboardPanel.VOICE -> "智能语音"
    KeyboardPanel.HANDWRITING -> "手写输入"
    KeyboardPanel.TRANSLATE_AI -> "翻译 · AI"
    KeyboardPanel.SCHEMA_PICKER -> "输入方案"
    KeyboardPanel.TEXT_EDIT -> "文本编辑"
    KeyboardPanel.NUMBER_PAD -> "数字键盘"
    else -> "返回键盘"
}

@Composable
private fun SubPanelQuickChip(
    label: String,
    textColor: Color,
    palette: KeyboardPalette,
    onClick: () -> Unit,
) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(9.dp))
            .background(palette.actionKeyBackground)
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 6.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            color = textColor,
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
        )
    }
}

@Composable
private fun AiryToolbarIcon(
    icon: ImageVector,
    description: String,
    active: Boolean,
    palette: KeyboardPalette,
    onClick: () -> Unit,
) {
    Box(
        modifier = Modifier
            .size(36.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(if (active) palette.accentKeyBackground.copy(alpha = 0.18f) else palette.toolbarBackground)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = description,
            tint = if (active) palette.accentKeyBackground else palette.keyText.copy(alpha = 0.88f),
            modifier = Modifier.size(20.dp),
        )
    }
}

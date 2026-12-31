package io.silentink.ime.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Apps
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.rounded.DeleteForever
import androidx.compose.material.icons.rounded.Draw
import androidx.compose.material.icons.rounded.EmojiEmotions
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.OpenWith
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.silentink.ime.rime.EngineSnapshot

@Composable
fun KeyboardToolbarAndCandidates(
    snapshot: EngineSnapshot,
    activePanel: KeyboardPanel,
    incognitoActive: Boolean,
    isPasswordMuted: Boolean,
    palette: KeyboardPalette,
    onAction: (KeyboardAction) -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(palette.toolbarBackground),
    ) {
        if (snapshot.preedit.isNotEmpty() && !isPasswordMuted) {
            // Preedit composition strip
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 10.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = snapshot.preedit,
                    color = palette.accentKeyBackground,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(modifier = Modifier.weight(1f))
                if (incognitoActive) {
                    Text(
                        text = "无痕零落盘",
                        color = palette.incognitoBadgeFg,
                        fontSize = 10.sp,
                    )
                }
            }
            // Candidate bar
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(40.dp)
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                snapshot.candidates.forEachIndexed { idx, candidate ->
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .background(if (idx == 0) palette.keyBackground else palette.toolbarBackground)
                            .clickable { onAction(KeyboardAction.SelectCandidate(idx)) }
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = candidate.text,
                            color = if (idx == 0) palette.accentKeyBackground else palette.keyText,
                            fontSize = 16.sp,
                            fontWeight = if (idx == 0) FontWeight.SemiBold else FontWeight.Normal,
                        )
                        if (candidate.comment.isNotEmpty()) {
                            Spacer(modifier = Modifier.width(4.dp))
                            Text(
                                text = candidate.comment,
                                color = palette.keySubText,
                                fontSize = 10.sp,
                            )
                        }
                    }
                }
            }
        } else {
            // Main modern privacy & utility toolbar
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(44.dp)
                    .padding(horizontal = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                // Live Privacy / Incognito status pill
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(10.dp))
                        .background(palette.incognitoBadgeBg)
                        .clickable { onAction(KeyboardAction.ToggleIncognito) }
                        .padding(horizontal = 8.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Security,
                        contentDescription = "隐私状态",
                        tint = palette.incognitoBadgeFg,
                        modifier = Modifier.size(15.dp),
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(
                        text = when {
                            isPasswordMuted -> "密码静音"
                            incognitoActive -> "无痕"
                            else -> "加密学习"
                        },
                        color = palette.incognitoBadgeFg,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                }

                // Schema picker pill
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(
                            if (activePanel == KeyboardPanel.SCHEMA_PICKER) palette.accentKeyBackground
                            else palette.actionKeyBackground,
                        )
                        .clickable {
                            val next = if (activePanel == KeyboardPanel.SCHEMA_PICKER) KeyboardPanel.KEYBOARD
                            else KeyboardPanel.SCHEMA_PICKER
                            onAction(KeyboardAction.OpenPanel(next))
                        }
                        .padding(horizontal = 8.dp, vertical = 5.dp),
                ) {
                    Text(
                        text = snapshot.schema.shortBadge,
                        color = if (activePanel == KeyboardPanel.SCHEMA_PICKER) palette.accentKeyText else palette.keyText,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium,
                    )
                }

                ToolbarIconButton(
                    icon = Icons.Rounded.ContentPaste,
                    description = "剪贴板",
                    active = activePanel == KeyboardPanel.CLIPBOARD,
                    palette = palette,
                ) {
                    onAction(KeyboardAction.OpenPanel(togglePanel(activePanel, KeyboardPanel.CLIPBOARD)))
                }

                ToolbarIconButton(
                    icon = Icons.Rounded.EmojiEmotions,
                    description = "表情",
                    active = activePanel == KeyboardPanel.EMOJI,
                    palette = palette,
                ) {
                    onAction(KeyboardAction.OpenPanel(togglePanel(activePanel, KeyboardPanel.EMOJI)))
                }

                ToolbarIconButton(
                    icon = Icons.Rounded.OpenWith,
                    description = "编辑",
                    active = activePanel == KeyboardPanel.TEXT_EDIT,
                    palette = palette,
                ) {
                    onAction(KeyboardAction.OpenPanel(togglePanel(activePanel, KeyboardPanel.TEXT_EDIT)))
                }

                ToolbarIconButton(
                    icon = Icons.Rounded.Mic,
                    description = "离线语音",
                    active = activePanel == KeyboardPanel.VOICE,
                    palette = palette,
                ) {
                    onAction(KeyboardAction.OpenPanel(togglePanel(activePanel, KeyboardPanel.VOICE)))
                }

                ToolbarIconButton(
                    icon = Icons.Rounded.Draw,
                    description = "离线手写",
                    active = activePanel == KeyboardPanel.HANDWRITING,
                    palette = palette,
                ) {
                    onAction(KeyboardAction.OpenPanel(togglePanel(activePanel, KeyboardPanel.HANDWRITING)))
                }

                // One-tap Panic Shred button
                Box(
                    modifier = Modifier
                        .size(32.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .clickable { onAction(KeyboardAction.PanicShred) },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.DeleteForever,
                        contentDescription = "一键粉碎",
                        tint = palette.dangerAccent,
                        modifier = Modifier.size(19.dp),
                    )
                }

                ToolbarIconButton(
                    icon = Icons.Rounded.Settings,
                    description = "设置",
                    active = false,
                    palette = palette,
                ) {
                    onAction(KeyboardAction.OpenSettingsApp)
                }

                ToolbarIconButton(
                    icon = Icons.Rounded.KeyboardArrowDown,
                    description = "收起",
                    active = false,
                    palette = palette,
                ) {
                    onAction(KeyboardAction.HideKeyboard)
                }
            }
        }
    }
}

private fun togglePanel(current: KeyboardPanel, target: KeyboardPanel): KeyboardPanel {
    return if (current == target) KeyboardPanel.KEYBOARD else target
}

@Composable
private fun ToolbarIconButton(
    icon: ImageVector,
    description: String,
    active: Boolean,
    palette: KeyboardPalette,
    onClick: () -> Unit,
) {
    Box(
        modifier = Modifier
            .size(32.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(if (active) palette.accentKeyBackground.copy(alpha = 0.2f) else palette.toolbarBackground)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = description,
            tint = if (active) palette.accentKeyBackground else palette.keyText,
            modifier = Modifier.size(19.dp),
        )
    }
}

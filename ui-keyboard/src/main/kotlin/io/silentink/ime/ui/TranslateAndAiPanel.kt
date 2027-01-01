package io.silentink.ime.ui

import android.content.res.Configuration
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.Translate
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Explicit user-triggered Translate (EN<->ZH zero-config) & BYOK AI Rewrite panel (v2.3.0).
 * Reads the current selection or active sentence from the host editor; NEVER transmits passively.
 */
@Composable
fun TranslateAndAiPanel(
    state: AssistantUiState,
    palette: KeyboardPalette,
    onAction: (KeyboardAction) -> Unit,
) {
    val isLandscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    val panelHeight = if (isLandscape) 168.dp else 218.dp

    if (state.blockedByPassword) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(panelHeight)
                .padding(16.dp),
            contentAlignment = Alignment.Center,
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(
                    imageVector = Icons.Rounded.Security,
                    contentDescription = "密码保护",
                    tint = palette.incognitoBadgeFg,
                    modifier = Modifier.size(28.dp),
                )
                Text(
                    text = "当前为密码输入框，翻译与 AI 润色已强制禁用",
                    color = palette.keySubText,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                )
            }
        }
        return
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .height(panelHeight)
            .padding(horizontal = 8.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        // Source preview bar (auto-loaded from active input box / selection)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(9.dp))
                .background(palette.actionKeyBackground)
                .padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = Icons.Rounded.Translate,
                contentDescription = "原文",
                tint = palette.accentKeyBackground,
                modifier = Modifier.size(15.dp),
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = if (state.sourceText.isBlank()) "输入框暂无文字（可先打字或选中一段话）" else state.sourceText,
                color = if (state.sourceText.isBlank()) palette.keySubText else palette.keyText,
                fontSize = 12.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Spacer(modifier = Modifier.width(6.dp))
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(6.dp))
                    .background(palette.keyBackground)
                    .clickable { onAction(KeyboardAction.AssistantLoadFromEditor) }
                    .padding(horizontal = 7.dp, vertical = 3.dp),
                contentAlignment = Alignment.Center,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                    Icon(
                        imageVector = Icons.Rounded.Refresh,
                        contentDescription = "重读输入框",
                        tint = palette.keySubText,
                        modifier = Modifier.size(12.dp),
                    )
                    Text("重读", color = palette.keySubText, fontSize = 10.5.sp)
                }
            }
        }

        // Action pills: zero-config EN<->ZH translate + optional BYOK AI polish/concise/formal
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            AssistantTask.entries.forEach { task ->
                val selected = state.activeTask == task
                val isAiTask = task != AssistantTask.ZH_TO_EN && task != AssistantTask.EN_TO_ZH
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(9.dp))
                        .background(if (selected) palette.accentKeyBackground else palette.keyBackground)
                        .border(
                            width = if (selected) 0.dp else 0.5.dp,
                            color = palette.keyBorder,
                            shape = RoundedCornerShape(9.dp),
                        )
                        .clickable {
                            onAction(KeyboardAction.RunAssistant(task, state.sourceText))
                        }
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    if (isAiTask) {
                        Icon(
                            imageVector = Icons.Rounded.AutoAwesome,
                            contentDescription = null,
                            tint = if (selected) palette.accentKeyText else palette.accentKeyBackground,
                            modifier = Modifier.size(13.dp),
                        )
                    }
                    Text(
                        text = task.label,
                        color = if (selected) palette.accentKeyText else palette.keyText,
                        fontSize = 12.sp,
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                    )
                }
            }
        }

        // Result preview box
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .clip(RoundedCornerShape(10.dp))
                .background(palette.keyBackground)
                .border(0.6.dp, palette.keyBorder, RoundedCornerShape(10.dp))
                .padding(horizontal = 10.dp, vertical = 7.dp),
        ) {
            when {
                state.isLoading -> {
                    Row(
                        modifier = Modifier.fillMaxSize(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.Center,
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp,
                            color = palette.accentKeyBackground,
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "正在执行「${state.activeTask.label}」…",
                            color = palette.keySubText,
                            fontSize = 12.sp,
                        )
                    }
                }

                state.errorMessage != null -> {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.Center,
                    ) {
                        Text(
                            text = state.errorMessage,
                            color = palette.dangerAccent,
                            fontSize = 12.sp,
                        )
                        if (!state.hasAiKey && state.activeTask != AssistantTask.ZH_TO_EN && state.activeTask != AssistantTask.EN_TO_ZH) {
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                text = "前往 App 设置填写 API Key →",
                                color = palette.accentKeyBackground,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.clickable { onAction(KeyboardAction.OpenSettingsApp) },
                            )
                        }
                    }
                }

                state.resultText.isNotEmpty() -> {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .verticalScroll(rememberScrollState()),
                    ) {
                        Text(
                            text = state.resultText,
                            color = palette.keyText,
                            fontSize = 13.5.sp,
                            lineHeight = 19.sp,
                        )
                        if (state.statusNote.isNotEmpty()) {
                            Spacer(modifier = Modifier.height(2.dp))
                            Text(
                                text = "${state.statusNote} · 仅主动点击触发，零日志留存",
                                color = palette.keySubText,
                                fontSize = 10.sp,
                            )
                        }
                    }
                }

                else -> {
                    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Text(
                            text = "点上方「中 → 英 / 英 → 中」零配置直连翻译，或用自带 Key 一键 AI 润色",
                            color = palette.keySubText,
                            fontSize = 12.sp,
                        )
                    }
                }
            }
        }

        // Bottom commit actions
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            val hasResult = state.resultText.isNotEmpty() && !state.isLoading
            Box(
                modifier = Modifier
                    .weight(1.4f)
                    .height(34.dp)
                    .clip(RoundedCornerShape(9.dp))
                    .background(if (hasResult) palette.accentKeyBackground else palette.actionKeyBackground)
                    .clickable(enabled = hasResult) {
                        onAction(KeyboardAction.AssistantApplyResult(state.resultText, replaceSource = true))
                    },
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = "替换上屏",
                    color = if (hasResult) palette.accentKeyText else palette.keySubText,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            }
            Box(
                modifier = Modifier
                    .weight(1f)
                    .height(34.dp)
                    .clip(RoundedCornerShape(9.dp))
                    .background(palette.actionKeyBackground)
                    .clickable(enabled = hasResult) {
                        onAction(KeyboardAction.AssistantApplyResult(state.resultText, replaceSource = false))
                    },
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = "追加上屏",
                    color = if (hasResult) palette.keyText else palette.keySubText,
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.Medium,
                )
            }
        }
    }
}

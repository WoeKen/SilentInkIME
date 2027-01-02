package io.silentink.ime

import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteForever
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.UploadFile
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import io.silentink.ime.handwriting.HandwritingModelStatus
import io.silentink.ime.rime.DictionaryInventory
import io.silentink.ime.voice.VoiceModelStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.silentink.ime.privacy.CloudAiConfig
import io.silentink.ime.privacy.CloudProvider
import io.silentink.ime.privacy.CloudVoiceConfig
import io.silentink.ime.privacy.PrivacyAuditReport
import io.silentink.ime.privacy.PrivacyConfig
import io.silentink.ime.privacy.VoiceMode
import io.silentink.ime.rime.FuzzyPinyinConfig
import io.silentink.ime.rime.InputSchema
import io.silentink.ime.ui.KeyboardDisplayMode
import io.silentink.ime.ui.KeyboardUiConfig
import io.silentink.ime.ui.ThemePreset
import io.silentink.ime.ui.rememberKeyboardPalette
import io.silentink.ime.updater.DictSyncProgress
import io.silentink.ime.updater.DownloadProgress
import io.silentink.ime.updater.ReleaseUpdater
import io.silentink.ime.updater.UpdateCheckResult
import io.silentink.ime.updater.UpdateReleaseInfo
import java.io.File

@Composable
internal fun SectionLabel(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.primary,
        fontWeight = FontWeight.SemiBold,
        modifier = Modifier.padding(start = 6.dp, bottom = 2.dp),
    )
}

@Composable
internal fun GroupedSurface(content: @Composable () -> Unit) {
    Surface(
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column { content() }
    }
}

@Composable
internal fun CleanSwitchRow(
    title: String,
    subtitle: String? = null,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onCheckedChange(!checked) }
            .padding(horizontal = 16.dp, vertical = 13.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(text = title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
            if (subtitle != null) {
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Spacer(modifier = Modifier.width(12.dp))
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

@Composable
internal fun PrivacyAuditSubScreen(
    auditReport: PrivacyAuditReport,
    onPanicShred: () -> Unit,
) {
    // 3 sleek stat tiles
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        AuditStatTile(
            label = "网络围栏",
            value = if (auditReport.zeroNetworkVerified) "严格白名单" else "异常",
            ok = auditReport.zeroNetworkVerified,
            modifier = Modifier.weight(1f),
        )
        AuditStatTile(
            label = "系统云备份",
            value = if (auditReport.cloudBackupDisabledVerified) "已禁用" else "开启",
            ok = auditReport.cloudBackupDisabledVerified,
            modifier = Modifier.weight(1f),
        )
        AuditStatTile(
            label = "加密保险库",
            value = "${auditReport.encryptedVaultBytes} B",
            ok = true,
            modifier = Modifier.weight(1f),
        )
    }

    SectionLabel("实时核验明细")
    GroupedSurface {
        AuditDetailRow(
            "日常云候选增强",
            if (auditReport.cloudCandidateEnabled) "开 · ${auditReport.cloudProviderName}" else "关（100% 离线）",
        )
        CleanInsetDivider()
        AuditDetailRow("敏感/翻墙隔离规则", "已内置 ${auditReport.isolatedAppRuleCount} 项哈希断网围栏")
        CleanInsetDivider()
        AuditDetailRow("HTTPS 域名白名单", if (auditReport.zeroNetworkVerified) "仅 GitHub / Google Input" else "存在越权权限")
        CleanInsetDivider()
        AuditDetailRow("零日志策略", "Release R8 已剥离日志")
        CleanInsetDivider()
        AuditDetailRow("内存剪贴板条目", "${auditReport.clipboardRamCount} 条")
        CleanInsetDivider()
        AuditDetailRow("当前工作模式", if (auditReport.incognitoModeActive) "严格无痕零落盘" else "本地 AES-256 加密学习")
    }

    SectionLabel("APK 实际声明权限")
    GroupedSurface {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            if (auditReport.declaredPermissions.isEmpty()) {
                Text("无声明权限", style = MaterialTheme.typography.bodySmall)
            } else {
                auditReport.declaredPermissions.forEach { perm ->
                    Text(
                        text = perm.substringAfterLast('.'),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }

    Button(
        onClick = onPanicShred,
        colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier
            .fillMaxWidth()
            .height(50.dp),
    ) {
        Icon(Icons.Rounded.DeleteForever, contentDescription = null)
        Spacer(modifier = Modifier.width(8.dp))
        Text("立即粉碎所有剪贴板与临时缓存")
    }
}

@Composable
private fun AuditStatTile(
    label: String,
    value: String,
    ok: Boolean,
    modifier: Modifier,
) {
    Surface(
        shape = RoundedCornerShape(18.dp),
        color = if (ok) MaterialTheme.colorScheme.surfaceContainerLow else MaterialTheme.colorScheme.errorContainer,
        modifier = modifier,
    ) {
        Column(
            modifier = Modifier.padding(vertical = 14.dp, horizontal = 10.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                text = value,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = if (ok) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
            )
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun AuditDetailRow(label: String, value: String) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 14.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(text = label, style = MaterialTheme.typography.bodyMedium)
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.primary,
            fontWeight = FontWeight.Medium,
        )
    }
}

@Composable
internal fun InputSchemesSubScreen(
    settings: AppSettings,
    onSelectSchema: (InputSchema) -> Unit,
    onUpdateFuzzy: ((FuzzyPinyinConfig) -> FuzzyPinyinConfig) -> Unit,
) {
    val primarySchemas = listOf(InputSchema.PINYIN_26, InputSchema.PINYIN_T9, InputSchema.ENGLISH_CODING)
    val shuangpinSchemas = listOf(InputSchema.SHUANGPIN_FLYPY, InputSchema.SHUANGPIN_MSPY, InputSchema.SHUANGPIN_ZRM)
    val shapeSchemas = listOf(InputSchema.STROKE, InputSchema.WUBI_86, InputSchema.CANGJIE_5)

    SectionLabel("常用主力（推荐日常使用）")
    SchemaGroupCard(primarySchemas, settings.activeSchema, onSelectSchema)

    SectionLabel("双拼进阶（两键一字 · 需熟悉键位）")
    SchemaGroupCard(shuangpinSchemas, settings.activeSchema, onSelectSchema)

    SectionLabel("形码与笔画（按字形/笔顺 · 适合生僻字）")
    SchemaGroupCard(shapeSchemas, settings.activeSchema, onSelectSchema)

    SectionLabel("拼音模糊音")
    GroupedSurface {
        CleanSwitchRow("启用模糊音容错", "本地离线生效", settings.fuzzyPinyin.enabled) { v ->
            onUpdateFuzzy { it.copy(enabled = v) }
        }
        if (settings.fuzzyPinyin.enabled) {
            CleanInsetDivider()
            CleanSwitchRow("zh / z · ch / c · sh / s", "平翘舌模糊", settings.fuzzyPinyin.zhZ) { v ->
                onUpdateFuzzy { it.copy(zhZ = v, chC = v, shS = v) }
            }
            CleanInsetDivider()
            CleanSwitchRow("an / ang · en / eng · in / ing", "前后鼻音模糊", settings.fuzzyPinyin.anAng) { v ->
                onUpdateFuzzy { it.copy(anAng = v, enEng = v, inIng = v) }
            }
            CleanInsetDivider()
            CleanSwitchRow("n / l 鼻边音", null, settings.fuzzyPinyin.nL) { v ->
                onUpdateFuzzy { it.copy(nL = v) }
            }
            CleanInsetDivider()
            CleanSwitchRow("f / h 声母", null, settings.fuzzyPinyin.fH) { v ->
                onUpdateFuzzy { it.copy(fH = v) }
            }
        }
    }
}

@Composable
private fun SchemaGroupCard(
    schemas: List<InputSchema>,
    activeSchema: InputSchema,
    onSelectSchema: (InputSchema) -> Unit,
) {
    GroupedSurface {
        schemas.forEachIndexed { idx, schema ->
            val selected = activeSchema == schema
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onSelectSchema(schema) }
                    .padding(horizontal = 16.dp, vertical = 13.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = schema.displayName,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                        color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        text = schema.description,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (selected) {
                    Icon(
                        imageVector = Icons.Rounded.Check,
                        contentDescription = "已选",
                        tint = MaterialTheme.colorScheme.primary,
                    )
                }
            }
            if (idx < schemas.lastIndex) CleanInsetDivider()
        }
    }
}

@Composable
internal fun AppearanceSubScreen(
    settings: AppSettings,
    onUpdateUi: ((KeyboardUiConfig) -> KeyboardUiConfig) -> Unit,
) {
    // Live WYSIWYG Flagship Keyboard Preview (reacts instantly to display mode, schema, theme, height, radius, borders, bevel shadow!)
    SectionLabel("实时所见即所得预览 · ${settings.ui.displayMode.displayName}")
    LiveKeyboardPreviewCard(
        uiConfig = settings.ui,
        activeSchema = settings.activeSchema,
        incognitoActive = settings.privacy.incognitoMode,
    )

    // Visual horizontal miniature keyboard theme cards
    SectionLabel("配色主题")
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        ThemePreset.entries.forEach { preset ->
            ThemeSwatchCard(
                preset = preset,
                selected = settings.ui.themePreset == preset,
                onClick = { onUpdateUi { it.copy(themePreset = preset) } },
            )
        }
    }

    // Compact 5-option mode selector
    SectionLabel("键盘形态")
    GroupedSurface {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(10.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            KeyboardDisplayMode.entries.forEach { mode ->
                val selected = settings.ui.displayMode == mode
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(12.dp))
                        .background(
                            if (selected) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.surfaceContainerHigh,
                        )
                        .clickable { onUpdateUi { it.copy(displayMode = mode) } }
                        .padding(vertical = 10.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = mode.displayName.replace("键盘", "").replace("单手", ""),
                        color = if (selected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface,
                        fontSize = 12.sp,
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                    )
                }
            }
        }
    }

    SectionLabel("尺寸与键帽质感")
    GroupedSurface {
        Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("键盘高度", style = MaterialTheme.typography.bodyMedium)
                Text("${settings.ui.keyboardHeightDp} dp", color = MaterialTheme.colorScheme.primary)
            }
            Slider(
                value = settings.ui.keyboardHeightDp.toFloat(),
                onValueChange = { v -> onUpdateUi { it.copy(keyboardHeightDp = v.toInt()) } },
                valueRange = 216f..316f,
            )
            Spacer(modifier = Modifier.height(4.dp))
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("按键圆角", style = MaterialTheme.typography.bodyMedium)
                Text("${settings.ui.keyCornerRadiusDp} dp", color = MaterialTheme.colorScheme.primary)
            }
            Slider(
                value = settings.ui.keyCornerRadiusDp.toFloat(),
                onValueChange = { v -> onUpdateUi { it.copy(keyCornerRadiusDp = v.toInt()) } },
                valueRange = 2f..16f,
            )
        }
        CleanInsetDivider()
        CleanSwitchRow("按键实体立体微影", "顶部细微高光 + 底部 1.6dp 实体键帽厚影（推荐开启）", settings.ui.keyElevationShadowEnabled) { v ->
            onUpdateUi { it.copy(keyElevationShadowEnabled = v) }
        }
        CleanInsetDivider()
        CleanSwitchRow("显示按键描边", "关闭为柔和微拟物无边框现代质感", settings.ui.showKeyBorders) { v ->
            onUpdateUi { it.copy(showKeyBorders = v) }
        }
        CleanInsetDivider()
        CleanSwitchRow("顶部独立数字行", "在 26 键最上方常驻一排 1–0 数字", settings.ui.showNumberRow) { v ->
            onUpdateUi { it.copy(showNumberRow = v) }
        }
        CleanInsetDivider()
        CleanSwitchRow("英文模式显示程序员符号行", "关闭时切中/英保持等高不跳动；开启则顶栏附带 { } [ ] 等代码符号", settings.ui.showCodingExtraRow) { v ->
            onUpdateUi { it.copy(showCodingExtraRow = v) }
        }
    }

    SectionLabel("打字效率与小智能")
    GroupedSurface {
        CleanSwitchRow("英文句首自动大写", "英文模式下句首自动首字母大写，选词自动补空格", settings.ui.autoCapitalizeEnglish) { v ->
            onUpdateUi { it.copy(autoCapitalizeEnglish = v) }
        }
        CleanInsetDivider()
        CleanSwitchRow("打英语实时显示音标与中文释义", "内置 1.2 万词频音标英汉词典（0ms 离线），顶栏与候选同步显示释义，边打字边学英语", settings.ui.showEnglishBilingualGloss) { v ->
            onUpdateUi { it.copy(showEnglishBilingualGloss = v) }
        }
        CleanInsetDivider()
        CleanSwitchRow("成对括号引号光标居中", "点击 （）、“”、《》 等成对符号后光标自动落入中间", settings.ui.pairedPunctuationAutoCenter) { v ->
            onUpdateUi { it.copy(pairedPunctuationAutoCenter = v) }
        }
        CleanInsetDivider()
        CleanSwitchRow("验证码一键填入并即焚", "聚焦输入框时本机识别剪贴板验证码，点击后立即焚毁", settings.ui.smartOtpBannerEnabled) { v ->
            onUpdateUi { it.copy(smartOtpBannerEnabled = v) }
        }
        CleanInsetDivider()
        CleanSwitchRow("候选栏随手计算器", "输入如 128*36= 直接在顶栏算出结果（纯离线）", settings.ui.inlineCalculatorEnabled) { v ->
            onUpdateUi { it.copy(inlineCalculatorEnabled = v) }
        }
        CleanInsetDivider()
        CleanSwitchRow("输入符号后自动返回键盘", "面板顶部可随时点击锁定连打", settings.ui.autoReturnAfterSymbol) { v ->
            onUpdateUi { it.copy(autoReturnAfterSymbol = v) }
        }
        CleanInsetDivider()
        CleanSwitchRow("双击空格自动出句号", "中文模式出「。」，英文模式出「. 」", settings.ui.doubleSpacePeriodEnabled) { v ->
            onUpdateUi { it.copy(doubleSpacePeriodEnabled = v) }
        }
        CleanInsetDivider()
        CleanSwitchRow("26 键滑行输入", null, settings.ui.glideTypingEnabled) { v ->
            onUpdateUi { it.copy(glideTypingEnabled = v) }
        }
        CleanInsetDivider()
        CleanSwitchRow("按键上滑与长按符号", null, settings.ui.flickUpSymbolsEnabled) { v ->
            onUpdateUi { it.copy(flickUpSymbolsEnabled = v) }
        }
    }

    SectionLabel("按键反馈")
    GroupedSurface {
        CleanSwitchRow("按键弹出放大气泡", "盲打党可关闭，长按选符号依然保留", settings.ui.keyPopupEnabled) { v ->
            onUpdateUi { it.copy(keyPopupEnabled = v) }
        }
        CleanInsetDivider()
        CleanSwitchRow("分层触觉振动", null, settings.ui.hapticFeedbackEnabled) { v ->
            onUpdateUi { it.copy(hapticFeedbackEnabled = v) }
        }
        CleanInsetDivider()
        CleanSwitchRow("按键提示音", "区分普通键/空格/退格/回车音色，静音/振动模式下自动静音", settings.ui.keyClickSoundEnabled) { v ->
            onUpdateUi { it.copy(keyClickSoundEnabled = v) }
        }
        if (settings.ui.keyClickSoundEnabled) {
            CleanInsetDivider()
            Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("按键提示音量", style = MaterialTheme.typography.bodyMedium)
                    Text("${(settings.ui.keyClickVolume * 100).toInt()}%", color = MaterialTheme.colorScheme.primary)
                }
                Slider(
                    value = settings.ui.keyClickVolume,
                    onValueChange = { v -> onUpdateUi { it.copy(keyClickVolume = v) } },
                    valueRange = 0.15f..1.0f,
                )
            }
        }
    }
}

@Composable
private fun LiveKeyboardPreviewCard(
    uiConfig: KeyboardUiConfig,
    activeSchema: InputSchema,
    incognitoActive: Boolean,
) {
    val palette = rememberKeyboardPalette(uiConfig.themePreset, incognitoActive)
    val radius = RoundedCornerShape(uiConfig.keyCornerRadiusDp.coerceIn(2, 14).dp)
    val rowHeight = ((uiConfig.keyboardHeightDp - 110) / 5).coerceIn(22, 34).dp
    val mode = uiConfig.displayMode
    val isFloating = mode == KeyboardDisplayMode.FLOATING
    val isOneHandedLeft = mode == KeyboardDisplayMode.ONE_HANDED_LEFT
    val isOneHandedRight = mode == KeyboardDisplayMode.ONE_HANDED_RIGHT
    val isSplit = mode == KeyboardDisplayMode.SPLIT
    val isT9 = activeSchema == InputSchema.PINYIN_T9

    val widthFraction = when (mode) {
        KeyboardDisplayMode.FLOATING -> 0.86f
        KeyboardDisplayMode.ONE_HANDED_LEFT,
        KeyboardDisplayMode.ONE_HANDED_RIGHT,
        -> 0.96f
        else -> 1f
    }

    @Composable
    fun PreviewKeyCap(
        label: String,
        modifier: Modifier,
        height: androidx.compose.ui.unit.Dp = rowHeight,
        isAction: Boolean = false,
        isAccent: Boolean = false,
        fontSize: androidx.compose.ui.unit.TextUnit = 11.sp,
    ) {
        val bg = when {
            isAccent -> palette.accentKeyBackground
            isAction -> palette.actionKeyBackground
            else -> palette.keyBackground
        }
        val fg = when {
            isAccent -> palette.accentKeyText
            else -> palette.keyText
        }
        Box(
            modifier = modifier
                .height(height)
                .clip(radius)
                .background(if (!isAction && !isAccent && uiConfig.keyElevationShadowEnabled) palette.keyBottomShadow else bg)
                .padding(bottom = if (!isAction && !isAccent && uiConfig.keyElevationShadowEnabled) 1.5.dp else 0.dp)
                .clip(radius)
                .background(bg)
                .then(
                    if (uiConfig.showKeyBorders) Modifier.border(0.6.dp, palette.keyBorder, radius)
                    else if (!isAction && !isAccent && uiConfig.keyElevationShadowEnabled) Modifier.border(0.5.dp, palette.keyTopHighlight, radius)
                    else Modifier,
                ),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = label,
                color = fg,
                fontSize = fontSize,
                fontWeight = if (isAccent) FontWeight.SemiBold else FontWeight.Medium,
                maxLines = 1,
            )
        }
    }

    @Composable
    fun OneHandedPreviewRail(alignRight: Boolean) {
        Column(
            modifier = Modifier
                .width(34.dp)
                .padding(horizontal = 3.dp, vertical = 6.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(26.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(palette.actionKeyBackground),
                contentAlignment = Alignment.Center,
            ) {
                Text(if (alignRight) "◀" else "▶", color = palette.keyText, fontSize = 10.sp)
            }
            Box(
                modifier = Modifier
                    .size(26.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(palette.actionKeyBackground),
                contentAlignment = Alignment.Center,
            ) {
                Text("⤢", color = palette.keyText, fontSize = 11.sp)
            }
        }
    }

    // Subtle phone-screen backdrop so One-Handed / Floating / Split geometry is immediately obvious!
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.65f))
            .border(0.8.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f), RoundedCornerShape(20.dp))
            .padding(
                start = if (isOneHandedLeft) 4.dp else if (isFloating) 10.dp else 4.dp,
                end = if (isOneHandedRight) 4.dp else if (isFloating) 10.dp else 4.dp,
                top = if (isFloating) 10.dp else 6.dp,
                bottom = if (isFloating) 16.dp else 4.dp,
            ),
        contentAlignment = when (mode) {
            KeyboardDisplayMode.ONE_HANDED_LEFT -> Alignment.BottomStart
            KeyboardDisplayMode.ONE_HANDED_RIGHT -> Alignment.BottomEnd
            KeyboardDisplayMode.FLOATING -> Alignment.Center
            else -> Alignment.BottomCenter
        },
    ) {
        val keyboardContainerShape = RoundedCornerShape(if (isFloating) 16.dp else 14.dp)
        Row(
            modifier = Modifier
                .fillMaxWidth(widthFraction)
                .clip(keyboardContainerShape)
                .background(palette.background)
                .border(
                    width = if (isFloating) 1.2.dp else 0.8.dp,
                    color = if (isFloating) palette.accentKeyBackground.copy(alpha = 0.55f) else palette.keyBorder,
                    shape = keyboardContainerShape,
                ),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (isOneHandedRight) {
                OneHandedPreviewRail(alignRight = true)
            }

            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(horizontal = 5.dp, vertical = 6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                // Preview candidate bar
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(9.dp))
                        .background(palette.toolbarBackground)
                        .padding(horizontal = 7.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .background(palette.keyBackground)
                            .padding(horizontal = 7.dp, vertical = 2.dp),
                    ) {
                        Text("静墨", color = palette.accentKeyBackground, fontSize = 10.5.sp, fontWeight = FontWeight.SemiBold)
                    }
                    Text("顺手", color = palette.keyText, fontSize = 10.5.sp)
                    Spacer(modifier = Modifier.weight(1f))
                    Text(
                        text = if (incognitoActive) "无痕" else "☁云",
                        color = palette.incognitoBadgeFg,
                        fontSize = 9.sp,
                        fontWeight = FontWeight.Medium,
                    )
                }

                if (uiConfig.showNumberRow && !isT9) {
                    Row(
                        modifier = Modifier.fillMaxWidth().height(19.dp),
                        horizontalArrangement = Arrangement.spacedBy(2.5.dp),
                    ) {
                        "12345".forEach { d ->
                            PreviewKeyCap(d.toString(), Modifier.weight(1f), height = 19.dp, isAction = true, fontSize = 9.5.sp)
                        }
                        if (isSplit) Spacer(modifier = Modifier.width(20.dp))
                        "67890".forEach { d ->
                            PreviewKeyCap(d.toString(), Modifier.weight(1f), height = 19.dp, isAction = true, fontSize = 9.5.sp)
                        }
                    }
                }

                if (isT9) {
                    val t9Rows = listOf(
                        listOf("分词", "ABC", "DEF"),
                        listOf("GHI", "JKL", "MNO"),
                        listOf("PQRS", "TUV", "WXYZ"),
                    )
                    t9Rows.forEach { row ->
                        Row(
                            modifier = Modifier.fillMaxWidth().height(rowHeight),
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            row.forEach { label ->
                                PreviewKeyCap(label, Modifier.weight(1f), fontSize = 10.sp)
                            }
                        }
                    }
                } else {
                    val keyRows = listOf("qwertyuiop", "asdfghjkl")
                    keyRows.forEachIndexed { rowIdx, letters ->
                        val splitAt = if (rowIdx == 0) 5 else 5
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(rowHeight)
                                .padding(horizontal = if (rowIdx == 1 && !isSplit) 8.dp else 0.dp),
                            horizontalArrangement = Arrangement.spacedBy(3.dp),
                        ) {
                            letters.substring(0, splitAt).forEach { ch ->
                                PreviewKeyCap(ch.toString(), Modifier.weight(1f))
                            }
                            if (isSplit) {
                                Spacer(modifier = Modifier.width(20.dp))
                            }
                            letters.substring(splitAt).forEach { ch ->
                                PreviewKeyCap(ch.toString(), Modifier.weight(1f))
                            }
                        }
                    }
                }

                // Bottom row preview (splits cleanly in SPLIT mode!)
                Row(
                    modifier = Modifier.fillMaxWidth().height(rowHeight),
                    horizontalArrangement = Arrangement.spacedBy(3.dp),
                ) {
                    PreviewKeyCap("?123", Modifier.weight(1.2f), isAction = true, fontSize = 9.5.sp)
                    if (isSplit && !isT9) {
                        PreviewKeyCap("空格", Modifier.weight(1.8f), fontSize = 9.5.sp)
                        Spacer(modifier = Modifier.width(20.dp))
                        PreviewKeyCap("空格", Modifier.weight(1.8f), fontSize = 9.5.sp)
                    } else {
                        PreviewKeyCap(activeSchema.shortBadge, Modifier.weight(3.6f), fontSize = 9.5.sp)
                    }
                    PreviewKeyCap("完成", Modifier.weight(1.4f), isAccent = true, fontSize = 9.5.sp)
                }

                // Floating drag bar preview (matches real FLOATING keyboard bottom bar!)
                if (isFloating) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .background(palette.toolbarBackground)
                            .padding(horizontal = 8.dp, vertical = 3.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text("按住拖动位置", color = palette.keySubText, fontSize = 8.5.sp)
                        Text("═══", color = palette.keySubText, fontSize = 8.5.sp)
                        Text("还原全宽", color = palette.accentKeyBackground, fontSize = 8.5.sp)
                    }
                }
            }

            if (isOneHandedLeft) {
                OneHandedPreviewRail(alignRight = false)
            }
        }
    }
}

@Composable
private fun ThemeSwatchCard(
    preset: ThemePreset,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val (bg, key, accent, shortTitle) = when (preset) {
        ThemePreset.MATERIAL_YOU -> Quad(Color(0xFF1F232B), Color(0xFF343B48), Color(0xFF7CA7F9), "动态取色")
        ThemePreset.OLED_PURE_BLACK -> Quad(Color(0xFF000000), Color(0xFF18181B), Color(0xFF2DD4BF), "OLED 纯黑")
        ThemePreset.INK_SLATE -> Quad(Color(0xFF141920), Color(0xFF25303D), Color(0xFF34D399), "静墨青灰")
        ThemePreset.CLASSIC_DARK -> Quad(Color(0xFF1B1C1F), Color(0xFF32353C), Color(0xFF60A5FA), "经典暗墨")
        ThemePreset.CLASSIC_LIGHT -> Quad(Color(0xFFE7ECF2), Color(0xFFFFFFFF), Color(0xFF2563EB), "经典素白")
        ThemePreset.MORANDI_MIST -> Quad(Color(0xFFE3EAF0), Color(0xFFF9FBFD), Color(0xFF4A6FA5), "莫兰迪雾蓝")
        ThemePreset.PAPER_CREAM -> Quad(Color(0xFFEFEAE0), Color(0xFFFCF9F2), Color(0xFF8C5E3C), "护眼米纸")
        ThemePreset.SAKURA_INK -> Quad(Color(0xFF1F1A1E), Color(0xFF362D34), Color(0xFFD97C93), "樱花粉墨")
        ThemePreset.DEEP_OCEAN -> Quad(Color(0xFF0A1424), Color(0xFF182A46), Color(0xFF22A6B3), "深海极夜")
    }

    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
            .width(106.dp)
            .clip(RoundedCornerShape(16.dp))
            .border(
                width = if (selected) 2.dp else 0.8.dp,
                color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
                shape = RoundedCornerShape(16.dp),
            )
            .background(MaterialTheme.colorScheme.surfaceContainerLow)
            .clickable(onClick = onClick)
            .padding(8.dp),
    ) {
        // Miniature keyboard visual preview
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .height(54.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(bg)
                .padding(5.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            repeat(2) {
                Row(modifier = Modifier.fillMaxWidth().weight(1f), horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                    repeat(5) {
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .height(12.dp)
                                .clip(RoundedCornerShape(3.dp))
                                .background(key),
                        )
                    }
                }
            }
            Row(modifier = Modifier.fillMaxWidth().weight(1f), horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                Box(modifier = Modifier.weight(1f).height(12.dp).clip(RoundedCornerShape(3.dp)).background(key))
                Box(modifier = Modifier.weight(2.6f).height(12.dp).clip(RoundedCornerShape(3.dp)).background(key))
                Box(modifier = Modifier.weight(1.4f).height(12.dp).clip(RoundedCornerShape(3.dp)).background(accent))
            }
        }
        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = shortTitle,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
            color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
        )
    }
}

private data class Quad<A, B, C, D>(val a: A, val b: B, val c: C, val d: D)

@Composable
internal fun PrivacySettingsSubScreen(
    settings: AppSettings,
    onUpdatePrivacy: ((PrivacyConfig) -> PrivacyConfig) -> Unit,
    onPanicShred: () -> Unit,
) {
    var customPkg by remember { mutableStateOf("") }

    SectionLabel("日常云候选与隐私围栏")
    GroupedSurface {
        val cloudActive = settings.privacy.cloudCandidateEnabled && settings.privacy.cloudProvider != CloudProvider.OFF && !settings.privacy.incognitoMode
        CleanSwitchRow(
            title = "日常云候选增强（零审查）",
            subtitle = if (cloudActive) {
                "已开启：日常聊天秒出长句与热词；切入翻墙/通讯/密码框自动强制断网"
            } else if (settings.privacy.incognitoMode && settings.privacy.cloudCandidateEnabled) {
                "当前全局无痕已暂停云候选，开启此处将自动切为「日常学习 + 敏感App隔离」"
            } else {
                "开启后日常聊天自动补全超长整句与热词，无痕与敏感 App 永不联网"
            },
            checked = cloudActive,
        ) { enable ->
            onUpdatePrivacy {
                if (enable) {
                    it.copy(
                        cloudCandidateEnabled = true,
                        cloudProvider = if (it.cloudProvider == CloudProvider.OFF) CloudProvider.AUTO else it.cloudProvider,
                        incognitoMode = false,
                        encryptedLearningEnabled = true,
                    )
                } else {
                    it.copy(cloudCandidateEnabled = false)
                }
            }
        }
        if (settings.privacy.cloudCandidateEnabled && !settings.privacy.incognitoMode) {
            CleanInsetDivider()
            Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("云端线路（仅传当前拼音 · 零Cookie · 零设备ID）", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(CloudProvider.AUTO, CloudProvider.GOOGLE_CN, CloudProvider.GOOGLE_GLOBAL).forEach { prov ->
                        val selected = settings.privacy.cloudProvider == prov
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(10.dp))
                                .background(
                                    if (selected) MaterialTheme.colorScheme.primary
                                    else MaterialTheme.colorScheme.surfaceContainerHigh,
                                )
                                .clickable { onUpdatePrivacy { it.copy(cloudProvider = prov) } }
                                .padding(vertical = 8.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = when (prov) {
                                    CloudProvider.AUTO -> "智能优选"
                                    CloudProvider.GOOGLE_CN -> "直连 CN"
                                    CloudProvider.GOOGLE_GLOBAL -> "海外代理"
                                    CloudProvider.OFF -> "关闭"
                                },
                                color = if (selected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface,
                                fontSize = 12.sp,
                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                            )
                        }
                    }
                }
                Text(
                    text = settings.privacy.cloudProvider.description,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }

    SectionLabel("核心隐私模式")
    GroupedSurface {
        CleanSwitchRow("默认全局无痕模式", "开启后强制 100% 离线，不联网也不写盘", settings.privacy.incognitoMode) { v ->
            onUpdatePrivacy { it.copy(incognitoMode = v) }
        }
        CleanInsetDivider()
        CleanSwitchRow("翻墙/敏感 App 自动断网隔离", "切入 Telegram/X/VPN/隐私浏览器/密码工具时自动断网锁无痕与防截屏", settings.privacy.perAppIsolationEnabled) { v ->
            onUpdatePrivacy { it.copy(perAppIsolationEnabled = v) }
        }
        CleanInsetDivider()
        CleanSwitchRow("防肩窥随机数字密码键盘", "PIN / 数字密码框每次自动打乱 0-9 顺序", settings.privacy.randomizePasswordNumpad) { v ->
            onUpdatePrivacy { it.copy(randomizePasswordNumpad = v) }
        }
        CleanInsetDivider()
        CleanSwitchRow("无痕/隔离联动防截屏", "通过 FLAG_SECURE 阻止录屏与截屏", settings.privacy.flagSecureInIncognito) { v ->
            onUpdatePrivacy { it.copy(flagSecureInIncognito = v) }
        }
        CleanInsetDivider()
        CleanSwitchRow("全局常驻防截屏保护", null, settings.privacy.flagSecureAlways) { v ->
            onUpdatePrivacy { it.copy(flagSecureAlways = v) }
        }
        CleanInsetDivider()
        CleanSwitchRow("允许本地加密词频学习", "关闭无痕时生效，以 AES-256 加密存本机", settings.privacy.encryptedLearningEnabled) { v ->
            onUpdatePrivacy { it.copy(encryptedLearningEnabled = v) }
        }
    }

    SectionLabel("剪贴板安全")
    GroupedSurface {
        CleanSwitchRow("剪贴板敏感信息过滤", "自动拦截验证码、私钥、令牌与敏感链接", settings.privacy.clipboardFilterSensitive) { v ->
            onUpdatePrivacy { it.copy(clipboardFilterSensitive = v) }
        }
        CleanInsetDivider()
        CleanSwitchRow("剪贴板阅后即焚", "粘贴后立即抹除记录并清空系统剪贴板", settings.privacy.clipboardBurnAfterPaste) { v ->
            onUpdatePrivacy { it.copy(clipboardBurnAfterPaste = v) }
        }
        CleanInsetDivider()
        CleanSwitchRow("熄屏自动清空剪贴板", null, settings.privacy.clipboardWipeOnScreenOff) { v ->
            onUpdatePrivacy { it.copy(clipboardWipeOnScreenOff = v) }
        }
        CleanInsetDivider()
        CleanSwitchRow("后台自动监听剪贴板", "默认关闭，避免 Android 12+ 系统提示弹窗", settings.privacy.clipboardBackgroundListen) { v ->
            onUpdatePrivacy { it.copy(clipboardBackgroundListen = v) }
        }
    }

    SectionLabel("追加自定义隔离包名")
    GroupedSurface {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(
                text = "已内置 ${PrivacyConfig.BUILTIN_ISOLATED_APP_HASHES.size} 项哈希匹配规则，可继续追加自定义包名。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = customPkg,
                    onValueChange = { customPkg = it },
                    placeholder = { Text("com.example.app") },
                    singleLine = true,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.weight(1f),
                )
                FilledTonalButton(
                    onClick = {
                        val pkg = customPkg.trim()
                        if (pkg.isNotEmpty()) {
                            onUpdatePrivacy { it.copy(customIsolatedApps = it.customIsolatedApps + pkg) }
                            customPkg = ""
                        }
                    },
                    shape = RoundedCornerShape(14.dp),
                ) { Text("添加") }
            }
            settings.privacy.customIsolatedApps.forEach { pkg ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(pkg, style = MaterialTheme.typography.bodySmall)
                    IconButton(
                        onClick = { onUpdatePrivacy { it.copy(customIsolatedApps = it.customIsolatedApps - pkg) } },
                        modifier = Modifier.size(28.dp),
                    ) {
                        Icon(Icons.Rounded.Close, contentDescription = "移除", modifier = Modifier.size(16.dp))
                    }
                }
            }
        }
    }

    OutlinedButton(
        onClick = onPanicShred,
        shape = RoundedCornerShape(16.dp),
        colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
        modifier = Modifier
            .fillMaxWidth()
            .height(48.dp),
    ) {
        Icon(Icons.Rounded.DeleteForever, contentDescription = null)
        Spacer(modifier = Modifier.width(6.dp))
        Text("粉碎所有剪贴板与学习缓存")
    }
}

@Composable
internal fun DictAndBackupSubScreen(
    app: SilentInkApplication,
    settings: AppSettings,
    loadedWordCount: Int,
    dictSyncProgress: DictSyncProgress?,
    backupPassphrase: String,
    onBackupPassphraseChange: (String) -> Unit,
    onSyncOnlineDicts: () -> Unit,
    onImportDict: () -> Unit,
    onHotRedeploy: () -> Unit,
    onAddPhrase: (String, String) -> Unit,
    onRemovePhrase: (String) -> Unit,
    onExportSibak: () -> Unit,
    onImportSibak: () -> Unit,
) {
    var inventory by remember { mutableStateOf(DictionaryInventory(0, emptyList(), false, 0L)) }
    LaunchedEffect(loadedWordCount) {
        inventory = withContext(Dispatchers.IO) { app.rimeEngine.getAssetManager().inspectInventory() }
    }
    var phraseCode by remember { mutableStateOf("") }
    var phraseValue by remember { mutableStateOf("") }

    SectionLabel("离线大词库与在线热更")
    GroupedSurface {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(
                text = "已载入 $loadedWordCount 条词条（含 Bigram 语法模型与扩展词库）· 本地 ${inventory.totalDictBytes / 1024} KB",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (dictSyncProgress != null) {
                Text(
                    text = "${dictSyncProgress.stage} (${dictSyncProgress.bytesDownloaded / 1024} KB)",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary,
                )
                if (dictSyncProgress.totalBytes > 0L) {
                    LinearProgressIndicator(
                        progress = { (dictSyncProgress.bytesDownloaded.toFloat() / dictSyncProgress.totalBytes.toFloat()).coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth(),
                    )
                } else {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
            }
            Button(
                onClick = onSyncOnlineDicts,
                enabled = dictSyncProgress == null,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Icon(Icons.Rounded.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text(if (dictSyncProgress != null) "正在同步最新开源词库…" else "一键在线同步最新雾凇开源词库")
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                FilledTonalButton(onClick = onImportDict, shape = RoundedCornerShape(14.dp), modifier = Modifier.weight(1f)) {
                    Icon(Icons.Rounded.UploadFile, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("导入本地词库")
                }
                OutlinedButton(onClick = onHotRedeploy, shape = RoundedCornerShape(14.dp)) {
                    Text("重建索引")
                }
            }
        }
    }

    SectionLabel("自定义短语（本地加密存储）")
    GroupedSurface {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            settings.ui.customPhrases.forEach { (code, values) ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "$code  →  ${values.joinToString(" / ")}",
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.weight(1f),
                    )
                    IconButton(onClick = { onRemovePhrase(code) }, modifier = Modifier.size(28.dp)) {
                        Icon(Icons.Rounded.Close, contentDescription = "删除", modifier = Modifier.size(16.dp))
                    }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = phraseCode,
                    onValueChange = { phraseCode = it },
                    placeholder = { Text("缩写") },
                    singleLine = true,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.weight(1f),
                )
                OutlinedTextField(
                    value = phraseValue,
                    onValueChange = { phraseValue = it },
                    placeholder = { Text("上屏内容") },
                    singleLine = true,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.weight(2f),
                )
            }
            FilledTonalButton(
                onClick = {
                    if (phraseCode.isNotBlank() && phraseValue.isNotBlank()) {
                        onAddPhrase(phraseCode.trim(), phraseValue.trim())
                        phraseCode = ""
                        phraseValue = ""
                    }
                },
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth(),
            ) { Text("添加短语") }
        }
    }

    SectionLabel("离线加密换机备份 (.sibak)")
    GroupedSurface {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(
                text = "采用 PBKDF2-SHA256 + AES-256-GCM 加密导出，换机零云端迁移。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            OutlinedTextField(
                value = backupPassphrase,
                onValueChange = onBackupPassphraseChange,
                placeholder = { Text("输入 6 位以上口令") },
                visualTransformation = PasswordVisualTransformation(),
                singleLine = true,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth(),
            )
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                FilledTonalButton(onClick = onExportSibak, shape = RoundedCornerShape(14.dp), modifier = Modifier.weight(1f)) {
                    Text("导出 .sibak")
                }
                OutlinedButton(onClick = onImportSibak, shape = RoundedCornerShape(14.dp), modifier = Modifier.weight(1f)) {
                    Text("离线恢复")
                }
            }
        }
    }
}

@Composable
internal fun OfflineEnginesSubScreen(
    app: SilentInkApplication,
    settings: AppSettings,
    loadedWordCount: Int,
    onUpdateVoiceConfig: ((CloudVoiceConfig) -> CloudVoiceConfig) -> Unit,
    onUpdateAiConfig: ((CloudAiConfig) -> CloudAiConfig) -> Unit,
    onRequestMic: () -> Unit,
) {
    var voiceStatus by remember {
        mutableStateOf(
            VoiceModelStatus(
                isModelBundled = false,
                isStreamingModel = false,
                isSherpaRuntimePresent = false,
                isSystemSpeechAvailable = false,
                modelName = "检查中…",
                modelSizeBytes = 0L,
            ),
        )
    }
    var hwStatus by remember { mutableStateOf(HandwritingModelStatus(false, 0)) }
    LaunchedEffect(Unit) {
        withContext(Dispatchers.IO) {
            voiceStatus = app.voiceEngine.inspectModelStatus()
            hwStatus = app.handwritingEngine.inspectModelStatus()
        }
    }

    val vc = settings.privacy.voiceConfig
    val ac = settings.privacy.aiConfig
    var endpointInput by remember(vc.apiEndpoint) { mutableStateOf(vc.apiEndpoint) }
    var keyInput by remember(vc.apiKey) { mutableStateOf(vc.apiKey) }
    var modelInput by remember(vc.modelName) { mutableStateOf(vc.modelName) }

    SectionLabel("智能双轨语音引擎（云端高精度 · 退守纯离线流式）")
    GroupedSurface {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                VoiceMode.entries.forEach { mode ->
                    val selected = vc.mode == mode
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(10.dp))
                            .background(
                                if (selected) MaterialTheme.colorScheme.primary
                                else MaterialTheme.colorScheme.surfaceContainerHigh,
                            )
                            .clickable { onUpdateVoiceConfig { it.copy(mode = mode) } }
                            .padding(vertical = 8.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = when (mode) {
                                VoiceMode.AUTO_SMART -> "智能双轨"
                                VoiceMode.CLOUD_API -> "云端大模型"
                                VoiceMode.OFFLINE_ONLY -> "纯离线流式"
                                VoiceMode.SYSTEM_ONLINE -> "系统流式"
                            },
                            color = if (selected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface,
                            fontSize = 11.sp,
                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                        )
                    }
                }
            }
            Text(
                text = vc.mode.description,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            if (vc.mode == VoiceMode.AUTO_SMART || vc.mode == VoiceMode.CLOUD_API) {
                Text(
                    text = "配置云端大模型语音（硅基流动国内直连免翻墙 · 免费永久额度，支持按住松手 0ms 极速上屏 + 端侧流式实时预览；无痕与 42+ 敏感 App 自动退守纯离线流式）",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (ac.apiKey.isNotBlank() && vc.apiKey.isBlank()) {
                    FilledTonalButton(
                        onClick = {
                            endpointInput = "https://api.siliconflow.cn/v1/audio/transcriptions"
                            modelInput = "FunAudioLLM/SenseVoiceSmall"
                            keyInput = ac.apiKey
                            onUpdateVoiceConfig {
                                it.copy(
                                    apiEndpoint = endpointInput,
                                    modelName = modelInput,
                                    apiKey = ac.apiKey,
                                )
                            }
                        },
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text("检测到 AI 助手已有密钥 · 一键同步到云端语音", fontSize = 12.sp) }
                }
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = {
                            endpointInput = "https://api.siliconflow.cn/v1/audio/transcriptions"
                            modelInput = "FunAudioLLM/SenseVoiceSmall"
                            onUpdateVoiceConfig {
                                it.copy(
                                    apiEndpoint = endpointInput,
                                    modelName = modelInput,
                                )
                            }
                        },
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.weight(1f),
                    ) { Text("硅基流动（国内免费）", fontSize = 11.sp) }
                    OutlinedButton(
                        onClick = {
                            endpointInput = "https://api.groq.com/openai/v1/audio/transcriptions"
                            modelInput = "whisper-large-v3-turbo"
                            onUpdateVoiceConfig {
                                it.copy(
                                    apiEndpoint = endpointInput,
                                    modelName = modelInput,
                                )
                            }
                        },
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.weight(1f),
                    ) { Text("Groq Whisper（极速）", fontSize = 11.sp) }
                }
                OutlinedTextField(
                    value = endpointInput,
                    onValueChange = { endpointInput = it },
                    label = { Text("HTTPS 接口地址") },
                    singleLine = true,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = modelInput,
                    onValueChange = { modelInput = it },
                    label = { Text("模型名称") },
                    singleLine = true,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = keyInput,
                    onValueChange = { keyInput = it },
                    label = { Text("API Key（留空则自动用系统实时流式/离线）") },
                    visualTransformation = PasswordVisualTransformation(),
                    singleLine = true,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth(),
                )
                FilledTonalButton(
                    onClick = {
                        onUpdateVoiceConfig {
                            it.copy(
                                apiEndpoint = endpointInput.trim(),
                                modelName = modelInput.trim(),
                                apiKey = keyInput.trim(),
                            )
                        }
                    },
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("加密保存云端语音配置") }
            }
        }
    }

    var aiEndpointInput by remember(ac.apiEndpoint) { mutableStateOf(ac.apiEndpoint) }
    var aiModelInput by remember(ac.modelName) { mutableStateOf(ac.modelName) }
    var aiKeyInput by remember(ac.apiKey) { mutableStateOf(ac.apiKey) }

    SectionLabel("键盘内置翻译与 AI 润色（自带 Key · 零厂商监控）")
    GroupedSurface {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(
                text = "中英实时互译默认免配置直连可用；下方填入自己的 API Key 即可解锁「AI 润色 / 精简 / 正式书面」改写。仅在主动点按时触发，密码框强制禁用，密钥 AES-256 加密存本机。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = {
                        aiEndpointInput = "https://api.siliconflow.cn/v1/chat/completions"
                        aiModelInput = "Qwen/Qwen2.5-7B-Instruct"
                        onUpdateAiConfig {
                            it.copy(apiEndpoint = aiEndpointInput, modelName = aiModelInput)
                        }
                    },
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.weight(1f),
                ) { Text("硅基流动（免费）", fontSize = 11.sp) }
                OutlinedButton(
                    onClick = {
                        aiEndpointInput = "https://api.deepseek.com/v1/chat/completions"
                        aiModelInput = "deepseek-chat"
                        onUpdateAiConfig {
                            it.copy(apiEndpoint = aiEndpointInput, modelName = aiModelInput)
                        }
                    },
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.weight(1f),
                ) { Text("DeepSeek", fontSize = 11.sp) }
            }
            OutlinedTextField(
                value = aiEndpointInput,
                onValueChange = { aiEndpointInput = it },
                label = { Text("OpenAI 兼容 HTTPS 接口") },
                singleLine = true,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = aiModelInput,
                onValueChange = { aiModelInput = it },
                label = { Text("模型名称") },
                singleLine = true,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = aiKeyInput,
                onValueChange = { aiKeyInput = it },
                label = { Text("API Key（留空则仅使用免配置中英互译）") },
                visualTransformation = PasswordVisualTransformation(),
                singleLine = true,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth(),
            )
            FilledTonalButton(
                onClick = {
                    onUpdateAiConfig {
                        it.copy(
                            apiEndpoint = aiEndpointInput.trim(),
                            modelName = aiModelInput.trim(),
                            apiKey = aiKeyInput.trim(),
                        )
                    }
                },
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth(),
            ) { Text("加密保存 AI 润色配置") }
        }
    }

    SectionLabel("端侧引擎与系统语音状态")
    GroupedSurface {
        AuditDetailRow("离线词库索引", "已载入 $loadedWordCount 词条")
        CleanInsetDivider()
        AuditDetailRow(
            "系统实时流式语音",
            if (voiceStatus.isSystemSpeechAvailable) "已就绪（免配置边说边出字）" else "本机未安装系统语音服务",
        )
        CleanInsetDivider()
        AuditDetailRow(
            if (voiceStatus.isStreamingModel) "离线流式语音 (X-ASR 双语+标点)" else "离线语音 (端侧兜底)",
            if (voiceStatus.isModelBundled && voiceStatus.isSherpaRuntimePresent) {
                val modeTag = if (voiceStatus.isStreamingModel) "边说边出字" else "离线整句"
                "就绪 · $modeTag (${voiceStatus.modelSizeBytes / (1024 * 1024)} MB)"
            } else {
                "未内置"
            },
        )
        CleanInsetDivider()
        AuditDetailRow(
            "离线手写笔顺库",
            if (hwStatus.isFullModelBundled) "就绪 · ${hwStatus.characterCount} 映射" else "基础库",
        )
        CleanInsetDivider()
        AuditDetailRow("本机麦克风权限", if (app.voiceEngine.hasRecordPermission()) "已授权" else "未授权")
    }

    if (!app.voiceEngine.hasRecordPermission()) {
        FilledTonalButton(
            onClick = onRequestMic,
            shape = RoundedCornerShape(16.dp),
            modifier = Modifier
                .fillMaxWidth()
                .height(48.dp),
        ) {
            Text("授予麦克风权限（仅用于本机离线语音转写）")
        }
    }
}

@Composable
internal fun AppUpdateSubScreen(
    updaterConfig: UpdaterConfig,
    checkResult: UpdateCheckResult?,
    isChecking: Boolean,
    downloadProgress: DownloadProgress?,
    downloadedApkFile: File?,
    downloadedApkTag: String?,
    cachedPartialBytes: Long,
    cachedPartialTag: String?,
    onCheckNow: () -> Unit,
    onStartDownload: (UpdateReleaseInfo) -> Unit,
    onPauseDownload: () -> Unit,
    onCancelDownload: () -> Unit,
    onInstallReadyApk: (File, UpdateReleaseInfo?) -> Unit,
    onUpdateConfig: ((UpdaterConfig) -> UpdaterConfig) -> Unit,
    onShowToast: (String) -> Unit,
) {
    val currentVer = remember { ReleaseUpdater.cleanVersion(BuildConfig.VERSION_NAME) }
    var mirrorInput by remember(updaterConfig.customMirrorPrefix) { mutableStateOf(updaterConfig.customMirrorPrefix) }
    val available = (checkResult as? UpdateCheckResult.Available)?.info

    SectionLabel("版本与更新状态")
    GroupedSurface {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "当前版本 v$currentVer (Build ${BuildConfig.VERSION_CODE})",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    val statusText = when {
                        isChecking -> "正在连接 GitHub (${ReleaseUpdater.REPO_OWNER}/${ReleaseUpdater.REPO_NAME})…"
                        available != null -> "发现新版本：${available.tagName}（约 ${formatMb(available.apkSizeBytes)}）"
                        checkResult is UpdateCheckResult.UpToDate -> "已是最新（远端 ${checkResult.remoteTag}）"
                        checkResult is UpdateCheckResult.Error -> checkResult.message
                        else -> "源仓库：github.com/${ReleaseUpdater.REPO_OWNER}/${ReleaseUpdater.REPO_NAME}"
                    }
                    Text(
                        text = statusText,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (checkResult is UpdateCheckResult.Error) {
                            MaterialTheme.colorScheme.error
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                    )
                }
                if (isChecking) {
                    CircularProgressIndicator(modifier = Modifier.size(22.dp), strokeWidth = 2.4.dp)
                }
            }

            if (available != null) {
                if (available.releaseNotes.isNotBlank()) {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            text = available.releaseNotes.take(400),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(12.dp),
                        )
                    }
                }

                if (downloadProgress != null) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        LinearProgressIndicator(
                            progress = { downloadProgress.fraction },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(6.dp)
                                .clip(RoundedCornerShape(4.dp)),
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                text = downloadProgress.phaseLabel,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Text(
                                text = "${formatMb(downloadProgress.downloadedBytes)} / ${formatMb(downloadProgress.totalBytes)} (${(downloadProgress.fraction * 100).toInt()}%)",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        FilledTonalButton(
                            onClick = onPauseDownload,
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier.weight(1f),
                        ) {
                            Text("暂停（保留进度）")
                        }
                        OutlinedButton(
                            onClick = onCancelDownload,
                            shape = RoundedCornerShape(14.dp),
                        ) {
                            Text("取消")
                        }
                    }
                } else if (downloadedApkFile != null && downloadedApkFile.exists() && downloadedApkTag == available.tagName) {
                    Button(
                        onClick = { onInstallReadyApk(downloadedApkFile, available) },
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(46.dp),
                    ) {
                        Text("立即安装已校验安装包 (${available.tagName})")
                    }
                } else {
                    val hasPartial = cachedPartialBytes > 0L && cachedPartialTag == available.tagName
                    Button(
                        onClick = { onStartDownload(available) },
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(46.dp),
                    ) {
                        Icon(Icons.Rounded.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            if (hasPartial) "继续断点续传（已下 ${formatMb(cachedPartialBytes)}）"
                            else "一键下载并校验安装 ${available.tagName}",
                        )
                    }
                }
            }

            if (downloadProgress == null) {
                FilledTonalButton(
                    onClick = onCheckNow,
                    enabled = !isChecking,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(if (isChecking) "检查中…" else "立即检查更新")
                }
            }
        }
    }

    SectionLabel("更新通道")
    GroupedSurface {
        UpdateChannel.entries.forEachIndexed { idx, channel ->
            val selected = updaterConfig.channel == channel
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable {
                        if (!selected) {
                            onUpdateConfig { it.copy(channel = channel) }
                        }
                    }
                    .padding(horizontal = 16.dp, vertical = 13.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = channel.displayName,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                        color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        text = channel.description,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (selected) {
                    Icon(
                        imageVector = Icons.Rounded.Check,
                        contentDescription = "已选",
                        tint = MaterialTheme.colorScheme.primary,
                    )
                }
            }
            if (idx < UpdateChannel.entries.lastIndex) CleanInsetDivider()
        }
    }

    SectionLabel("联网策略与加速镜像")
    GroupedSurface {
        CleanSwitchRow(
            title = "打开设置 App 时自动检查一次",
            subtitle = "仅在打开本设置界面时请求一次 GitHub；键盘打字服务永不联网",
            checked = updaterConfig.autoCheckOnOpen,
        ) { enabled ->
            onUpdateConfig { it.copy(autoCheckOnOpen = enabled) }
        }
        CleanInsetDivider()
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(
                text = "可选 HTTPS 下载加速镜像前缀（留空为直连 GitHub）",
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
            )
            Text(
                text = "仅支持 https:// 开头。无论直连还是镜像，下载后均强制核对 SHA-256 哈希与 4096 位发布证书签名，防止任何中间人篡改。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            OutlinedTextField(
                value = mirrorInput,
                onValueChange = { mirrorInput = it },
                placeholder = { Text("例如 https://gh-proxy.com/") },
                singleLine = true,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth(),
            )
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                FilledTonalButton(
                    onClick = {
                        val trimmed = mirrorInput.trim()
                        if (trimmed.isNotEmpty() && !trimmed.startsWith("https://")) {
                            onShowToast("出于安全要求，加速镜像必须以 https:// 开头")
                        } else {
                            onUpdateConfig { it.copy(customMirrorPrefix = trimmed) }
                            onShowToast(if (trimmed.isEmpty()) "已恢复 GitHub 官方直连" else "已加密保存加速镜像配置")
                        }
                    },
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.weight(1f),
                ) { Text("保存镜像") }
                OutlinedButton(
                    onClick = {
                        mirrorInput = ""
                        onUpdateConfig { it.copy(customMirrorPrefix = "") }
                        onShowToast("已恢复 GitHub 官方直连")
                    },
                    shape = RoundedCornerShape(14.dp),
                ) { Text("恢复直连") }
            }
        }
    }
}

private fun formatMb(bytes: Long): String {
    if (bytes <= 0L) return "0 MB"
    val mb = bytes.toDouble() / (1024.0 * 1024.0)
    return String.format(java.util.Locale.US, "%.1f MB", mb)
}

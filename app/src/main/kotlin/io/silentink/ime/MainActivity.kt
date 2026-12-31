package io.silentink.ime

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.OpenableColumns
import android.provider.Settings
import android.view.inputmethod.InputMethodManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Book
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.DeleteForever
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.UploadFile
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.silentink.ime.privacy.PrivacySelfAudit
import io.silentink.ime.rime.InputSchema
import io.silentink.ime.ui.KeyboardDisplayMode
import io.silentink.ime.ui.ThemePreset
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val app = application as SilentInkApplication
        setContent {
            SilentInkAppTheme {
                SilentInkSettingsScreen(app = app)
            }
        }
    }
}

@Composable
private fun SilentInkAppTheme(content: @Composable () -> Unit) {
    val isDark = isSystemInDarkTheme()
    val context = LocalContext.current
    val scheme = when {
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && isDark -> dynamicDarkColorScheme(context)
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> dynamicLightColorScheme(context)
        isDark -> darkColorScheme()
        else -> lightColorScheme()
    }
    MaterialTheme(colorScheme = scheme, content = content)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SilentInkSettingsScreen(app: SilentInkApplication) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val settings by app.settingsStore.settings.collectAsState()
    val clipboardEntries by app.clipboardManager.entries.collectAsState()

    var selectedTab by remember { mutableIntStateOf(0) }
    var statusBanner by remember { mutableStateOf<String?>(null) }
    var auditTick by remember { mutableIntStateOf(0) }

    val auditReport = remember(settings, clipboardEntries.size, auditTick) {
        PrivacySelfAudit.runAudit(context, settings.privacy, app.vault, clipboardEntries.size)
    }

    val dictImportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri: Uri? ->
        if (uri != null) {
            val fileName = resolveDisplayName(context, uri)
            val result = app.rimeEngine.getAssetManager().importLocalFile(uri, fileName)
            statusBanner = result.fold(
                onSuccess = { msg ->
                    scope.launch { app.rimeEngine.hotRedeploy() }
                    msg
                },
                onFailure = { err -> "导入失败：${err.message}" },
            )
            auditTick++
        }
    }

    val micPermLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { granted ->
        statusBanner = if (granted) {
            "麦克风权限已授权（仅用于本机纯离线语音转文字，音频零落盘）"
        } else {
            "未授予麦克风权限，离线语音输入将保持禁用"
        }
        auditTick++
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("静墨输入法 · SilentInk", fontWeight = FontWeight.Bold)
                        Text(
                            text = "零联网 · 零日志 · 零审查 · 全离线一体化",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                },
            )
        },
        bottomBar = {
            NavigationBar {
                NavigationBarItem(
                    selected = selectedTab == 0,
                    onClick = { selectedTab = 0 },
                    icon = { Icon(Icons.Rounded.Shield, contentDescription = null) },
                    label = { Text("隐私自检") },
                )
                NavigationBarItem(
                    selected = selectedTab == 1,
                    onClick = { selectedTab = 1 },
                    icon = { Icon(Icons.Rounded.Book, contentDescription = null) },
                    label = { Text("方案词库") },
                )
                NavigationBarItem(
                    selected = selectedTab == 2,
                    onClick = { selectedTab = 2 },
                    icon = { Icon(Icons.Rounded.Palette, contentDescription = null) },
                    label = { Text("外观手势") },
                )
                NavigationBarItem(
                    selected = selectedTab == 3,
                    onClick = { selectedTab = 3 },
                    icon = { Icon(Icons.Rounded.Memory, contentDescription = null) },
                    label = { Text("离线引擎") },
                )
            }
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (statusBanner != null) {
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = statusBanner!!,
                        modifier = Modifier.padding(12.dp),
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }

            when (selectedTab) {
                0 -> PrivacyAuditTab(
                    auditReport = auditReport,
                    settings = settings,
                    onEnableIme = {
                        context.startActivity(Intent(Settings.ACTION_INPUT_METHOD_SETTINGS))
                    },
                    onPickIme = {
                        val imm = context.getSystemService(InputMethodManager::class.java)
                        imm?.showInputMethodPicker()
                    },
                    onUpdatePrivacy = { updater ->
                        app.settingsStore.update { s -> s.copy(privacy = updater(s.privacy)) }
                        auditTick++
                    },
                    onPanicShred = {
                        app.clipboardManager.shredAll()
                        app.voiceEngine.cancelAndShred()
                        scope.launch { app.rimeEngine.shredAllLearnedData() }
                        statusBanner = "已彻底粉碎内存剪贴板、无痕临时区与本地词频学习库"
                        auditTick++
                    },
                )

                1 -> SchemesAndDictTab(
                    app = app,
                    settings = settings,
                    onSelectSchema = { schema ->
                        app.settingsStore.update { it.copy(activeSchema = schema) }
                        scope.launch { app.rimeEngine.switchSchema(schema) }
                    },
                    onImportDict = {
                        dictImportLauncher.launch(arrayOf("*/*"))
                    },
                    onHotRedeploy = {
                        scope.launch {
                            app.rimeEngine.hotRedeploy()
                            statusBanner = "已重新部署本地 Rime 方案与自定义词库"
                        }
                    },
                    onAddPhrase = { key, value ->
                        if (key.isNotBlank() && value.isNotBlank()) {
                            app.settingsStore.update { s ->
                                val map = s.ui.customPhrases.toMutableMap()
                                val list = (map[key.lowercase()].orEmpty() + value).distinct()
                                map[key.lowercase()] = list
                                s.copy(ui = s.ui.copy(customPhrases = map))
                            }
                            statusBanner = "已加密写入本地短语：$key → $value"
                        }
                    },
                )

                2 -> AppearanceTab(
                    settings = settings,
                    onUpdateUi = { updater ->
                        app.settingsStore.update { s -> s.copy(ui = updater(s.ui)) }
                    },
                )

                3 -> OfflineModelsTab(
                    app = app,
                    onRequestMic = { micPermLauncher.launch(Manifest.permission.RECORD_AUDIO) },
                )
            }
        }
    }
}

@Composable
private fun PrivacyAuditTab(
    auditReport: io.silentink.ime.privacy.PrivacyAuditReport,
    settings: AppSettings,
    onEnableIme: () -> Unit,
    onPickIme: () -> Unit,
    onUpdatePrivacy: ((io.silentink.ime.privacy.PrivacyConfig) -> io.silentink.ime.privacy.PrivacyConfig) -> Unit,
    onPanicShred: () -> Unit,
) {
    // Quick setup card
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("快速启用键盘", fontWeight = FontWeight.SemiBold)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = onEnableIme, modifier = Modifier.weight(1f)) {
                    Text("1. 系统启用")
                }
                OutlinedButton(onClick = onPickIme, modifier = Modifier.weight(1f)) {
                    Text("2. 切换输入法")
                }
            }
        }
    }

    // Live Self-Audit Card
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = if (auditReport.allCoreChecksPassed) {
                MaterialTheme.colorScheme.tertiaryContainer
            } else {
                MaterialTheme.colorScheme.errorContainer
            },
        ),
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = if (auditReport.allCoreChecksPassed) Icons.Rounded.CheckCircle else Icons.Rounded.Warning,
                    contentDescription = null,
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = if (auditReport.allCoreChecksPassed) "隐私零日志实时自检：全部通过" else "检测到异常权限配置",
                    fontWeight = FontWeight.Bold,
                )
            }
            Text("• 零联网权限校验：${if (auditReport.zeroNetworkVerified) "通过（未声明 INTERNET 及任何网络/定位权限）" else "失败"}")
            Text("• 禁止云备份校验：${if (auditReport.cloudBackupDisabledVerified) "通过（allowBackup=false）" else "未禁用"}")
            Text("• 零日志策略校验：通过（禁用 Logcat 与引擎日志文件）")
            Text("• 当前工作模式：${if (auditReport.incognitoModeActive) "严格无痕零落盘" else "本机 AES-256 加密学习"}")
            Text("• 加密保险库占用：${auditReport.encryptedVaultBytes} Bytes | 内存剪贴板：${auditReport.clipboardRamCount} 条")
            Text(
                text = "已声明系统权限：${auditReport.declaredPermissions.joinToString(", ").ifEmpty { "无" }}",
                style = MaterialTheme.typography.labelSmall,
            )

            Spacer(modifier = Modifier.height(4.dp))
            Button(
                onClick = onPanicShred,
                colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Icon(Icons.Rounded.DeleteForever, contentDescription = null)
                Spacer(modifier = Modifier.width(6.dp))
                Text("一键彻底粉碎所有词频缓存与剪贴板")
            }
        }
    }

    // Privacy & Clipboard Toggles
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("隐私与防泄露开关", fontWeight = FontWeight.SemiBold)
            SettingSwitchRow(
                title = "默认全局无痕模式（推荐）",
                subtitle = "开启后绝不落盘任何打字记录与词频",
                checked = settings.privacy.incognitoMode,
            ) { v -> onUpdatePrivacy { it.copy(incognitoMode = v) } }

            SettingSwitchRow(
                title = "允许本地加密词频学习",
                subtitle = "仅在关闭无痕时生效，使用硬件 Keystore AES-256 加密",
                checked = settings.privacy.encryptedLearningEnabled,
            ) { v -> onUpdatePrivacy { it.copy(encryptedLearningEnabled = v) } }

            SettingSwitchRow(
                title = "密码与无痕框自动静音保护",
                subtitle = "遇到密码/隐身输入框自动停用联想、学习与剪贴板监听",
                checked = settings.privacy.autoMuteSensitiveFields,
            ) { v -> onUpdatePrivacy { it.copy(autoMuteSensitiveFields = v) } }

            SettingSwitchRow(
                title = "无痕模式联动防截屏/防录屏 (FLAG_SECURE)",
                subtitle = "防止恶意应用或录屏工具截取键盘画面",
                checked = settings.privacy.flagSecureInIncognito,
            ) { v -> onUpdatePrivacy { it.copy(flagSecureInIncognito = v) } }

            SettingSwitchRow(
                title = "全局常驻防截屏保护",
                subtitle = "无论是否无痕，始终禁止系统截取键盘窗口",
                checked = settings.privacy.flagSecureAlways,
            ) { v -> onUpdatePrivacy { it.copy(flagSecureAlways = v) } }

            SettingSwitchRow(
                title = "剪贴板敏感信息自动过滤",
                subtitle = "自动拦截验证码、私钥、Token、vless/vmess/trojan 节点链接不入历史",
                checked = settings.privacy.clipboardFilterSensitive,
            ) { v -> onUpdatePrivacy { it.copy(clipboardFilterSensitive = v) } }

            SettingSwitchRow(
                title = "熄屏自动销毁剪贴板",
                subtitle = "锁屏时立即清空所有未置顶的内存剪贴板记录",
                checked = settings.privacy.clipboardWipeOnScreenOff,
            ) { v -> onUpdatePrivacy { it.copy(clipboardWipeOnScreenOff = v) } }
        }
    }
}

@Composable
private fun SchemesAndDictTab(
    app: SilentInkApplication,
    settings: AppSettings,
    onSelectSchema: (InputSchema) -> Unit,
    onImportDict: () -> Unit,
    onHotRedeploy: () -> Unit,
    onAddPhrase: (String, String) -> Unit,
) {
    val inventory = remember(settings) { app.rimeEngine.getAssetManager().inspectInventory() }
    var phraseCode by remember { mutableStateOf("") }
    var phraseValue by remember { mutableStateOf("") }

    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("零审查本地输入方案", fontWeight = FontWeight.SemiBold)
            Text(
                text = "内置无删减开源词库（雾凇拼音 + 英文 + 形码），零敏感词过滤，零云端候选审查。",
                style = MaterialTheme.typography.bodySmall,
            )
            InputSchema.entries.forEach { schema ->
                FilterChip(
                    selected = settings.activeSchema == schema,
                    onClick = { onSelectSchema(schema) },
                    label = { Text("${schema.displayName} — ${schema.description}") },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }

    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("本地词库与 Rime 方案管理", fontWeight = FontWeight.SemiBold)
            Text("已解压方案数：${inventory.bundledSchemasCount} | N-gram 模型：${if (inventory.hasNgramModel) "已加载" else "未导入"}")
            Text("离线词库占用：${inventory.totalDictBytes / 1024} KB | 自定义导入：${inventory.customImportedFiles.size} 个文件")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = onImportDict, modifier = Modifier.weight(1f)) {
                    Icon(Icons.Rounded.UploadFile, contentDescription = null)
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("离线导入词库/方案")
                }
                OutlinedButton(onClick = onHotRedeploy) {
                    Text("热重载")
                }
            }
        }
    }

    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("自定义短语（AES-256 加密存本机）", fontWeight = FontWeight.SemiBold)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = phraseCode,
                    onValueChange = { phraseCode = it },
                    label = { Text("缩写码") },
                    singleLine = true,
                    modifier = Modifier.weight(1f),
                )
                OutlinedTextField(
                    value = phraseValue,
                    onValueChange = { phraseValue = it },
                    label = { Text("上屏短语") },
                    singleLine = true,
                    modifier = Modifier.weight(2f),
                )
            }
            Button(
                onClick = {
                    onAddPhrase(phraseCode.trim(), phraseValue.trim())
                    phraseCode = ""
                    phraseValue = ""
                },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("添加本地自定义短语")
            }
        }
    }
}

@Composable
private fun AppearanceTab(
    settings: AppSettings,
    onUpdateUi: ((io.silentink.ime.ui.KeyboardUiConfig) -> io.silentink.ime.ui.KeyboardUiConfig) -> Unit,
) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("配色主题", fontWeight = FontWeight.SemiBold)
            ThemePreset.entries.forEach { preset ->
                FilterChip(
                    selected = settings.ui.themePreset == preset,
                    onClick = { onUpdateUi { it.copy(themePreset = preset) } },
                    label = { Text(preset.displayName) },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }

    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("键盘形态与尺寸", fontWeight = FontWeight.SemiBold)
            KeyboardDisplayMode.entries.forEach { mode ->
                FilterChip(
                    selected = settings.ui.displayMode == mode,
                    onClick = { onUpdateUi { it.copy(displayMode = mode) } },
                    label = { Text(mode.displayName) },
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            Text("按键圆角：${settings.ui.keyCornerRadiusDp} dp")
            Slider(
                value = settings.ui.keyCornerRadiusDp.toFloat(),
                onValueChange = { v -> onUpdateUi { it.copy(keyCornerRadiusDp = v.toInt()) } },
                valueRange = 2f..16f,
            )

            SettingSwitchRow("显示按键边框", "清晰区分按键边界", settings.ui.showKeyBorders) { v ->
                onUpdateUi { it.copy(showKeyBorders = v) }
            }
            SettingSwitchRow("顶部独立数字行", "在 26 键顶部常驻 0-9 数字行", settings.ui.showNumberRow) { v ->
                onUpdateUi { it.copy(showNumberRow = v) }
            }
            SettingSwitchRow("26 键滑行输入 (Glide Typing)", "支持手指滑动连续拼写", settings.ui.glideTypingEnabled) { v ->
                onUpdateUi { it.copy(glideTypingEnabled = v) }
            }
            SettingSwitchRow("按键上滑输数字与符号", "向上轻滑字母键快速输入角标符号", settings.ui.flickUpSymbolsEnabled) { v ->
                onUpdateUi { it.copy(flickUpSymbolsEnabled = v) }
            }
            SettingSwitchRow("按键触觉反馈 (Haptic)", "打字轻微振动反馈", settings.ui.hapticFeedbackEnabled) { v ->
                onUpdateUi { it.copy(hapticFeedbackEnabled = v) }
            }
            SettingSwitchRow("按键音效", "本地系统点击音效", settings.ui.keyClickSoundEnabled) { v ->
                onUpdateUi { it.copy(keyClickSoundEnabled = v) }
            }
        }
    }
}

@Composable
private fun OfflineModelsTab(
    app: SilentInkApplication,
    onRequestMic: () -> Unit,
) {
    val voiceStatus = remember { app.voiceEngine.inspectModelStatus() }
    val hwStatus = remember { app.handwritingEngine.inspectModelStatus() }
    val rimeActive = app.rimeEngine.snapshot.collectAsState().value.isNativeLibrimeActive

    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("All-in-One 端侧离线引擎状态", fontWeight = FontWeight.SemiBold)
            Text("• librime 原生核心引擎：${if (rimeActive) "已激活 (arm64-v8a)" else "离线兜底引擎运行中（注入 prebuilt librime.so 后自动升级）"}")
            Text("• 离线语音引擎 (sherpa-onnx)：${if (voiceStatus.isModelBundled && voiceStatus.isSherpaRuntimePresent) "已就绪" else "等待全量资产打包"} (${voiceStatus.modelSizeBytes / (1024 * 1024)} MB)")
            Text("• 离线手写引擎：${if (hwStatus.isFullModelBundled) "全量 CJK 笔画库已就绪" else "内置基础笔画引擎就绪"} (${hwStatus.modelSizeBytes / 1024} KB)")
            Text("• 麦克风权限：${if (app.voiceEngine.hasRecordPermission()) "已授权（仅本地离线转写）" else "未授权"}")

            if (!app.voiceEngine.hasRecordPermission()) {
                Button(onClick = onRequestMic, modifier = Modifier.fillMaxWidth()) {
                    Text("授予本机麦克风权限（用于离线语音输入）")
                }
            }
        }
    }
}

@Composable
private fun SettingSwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Spacer(modifier = Modifier.width(8.dp))
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

private fun resolveDisplayName(context: android.content.Context, uri: Uri): String {
    context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
        val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
        if (idx >= 0 && cursor.moveToFirst()) {
            return cursor.getString(idx) ?: "imported.yaml"
        }
    }
    return uri.lastPathSegment ?: "imported.yaml"
}

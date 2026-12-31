package io.silentink.ime

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.OpenableColumns
import android.provider.Settings
import android.view.inputmethod.InputMethodManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Book
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Keyboard
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import io.silentink.ime.privacy.PrivacyAuditReport
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.silentink.ime.privacy.DataShredder
import io.silentink.ime.privacy.PrivacySelfAudit
import kotlinx.coroutines.launch

internal enum class SettingsRoute(val title: String) {
    HOME("静墨输入法"),
    PRIVACY_AUDIT("隐私零日志自检"),
    INPUT_SCHEMES("输入方案与模糊音"),
    APPEARANCE("外观主题与手感"),
    PRIVACY_SETTINGS("隐私与剪贴板安全"),
    DICT_AND_BACKUP("词库、短语与备份"),
    OFFLINE_ENGINES("端侧离线引擎"),
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val app = application as SilentInkApplication
        setContent {
            SilentInkAppTheme {
                SilentInkCompanionApp(app = app)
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
private fun SilentInkCompanionApp(app: SilentInkApplication) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val settings by app.settingsStore.settings.collectAsState()
    val clipboardEntries by app.clipboardManager.entries.collectAsState()
    val loadedWordCount by app.rimeEngine.loadedWordCount.collectAsState()

    var route by remember { mutableStateOf(SettingsRoute.HOME) }
    var auditTick by remember { mutableIntStateOf(0) }
    var backupPassphrase by remember { mutableStateOf("") }
    val snackbarHostState = remember { SnackbarHostState() }

    fun showToast(msg: String) {
        scope.launch {
            snackbarHostState.currentSnackbarData?.dismiss()
            snackbarHostState.showSnackbar(msg)
        }
    }

    BackHandler(enabled = route != SettingsRoute.HOME) {
        route = SettingsRoute.HOME
    }

    var auditReport by remember {
        mutableStateOf(
            PrivacyAuditReport(
                declaredPermissions = emptyList(),
                forbiddenNetworkPermissionsFound = emptyList(),
                zeroNetworkVerified = true,
                cloudBackupDisabledVerified = true,
                zeroLogPolicyVerified = true,
                incognitoModeActive = settings.privacy.incognitoMode,
                encryptedVaultBytes = 0L,
                clipboardRamCount = clipboardEntries.size,
            ),
        )
    }

    LaunchedEffect(settings.privacy.incognitoMode, clipboardEntries.size, auditTick) {
        auditReport = withContext(Dispatchers.IO) {
            PrivacySelfAudit.runAudit(context, settings.privacy, app.vault, clipboardEntries.size)
        }
    }

    val dictImportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri: Uri? ->
        if (uri != null) {
            val fileName = resolveDisplayName(context, uri)
            val result = app.rimeEngine.getAssetManager().importLocalFile(uri, fileName)
            result.fold(
                onSuccess = { msg ->
                    scope.launch { app.rimeEngine.hotRedeploy() }
                    showToast(msg)
                },
                onFailure = { err -> showToast("导入失败：${err.message}") },
            )
            auditTick++
        }
    }

    val exportBackupLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/octet-stream"),
    ) { uri: Uri? ->
        if (uri != null) {
            val passChars = backupPassphrase.toCharArray()
            val msg = runCatching {
                val encrypted = app.settingsStore.exportEncryptedBackup(passChars)
                context.contentResolver.openOutputStream(uri)?.use { it.write(encrypted) }
                    ?: error("无法写入目标文件")
                DataShredder.wipeBytes(encrypted)
                "已离线导出加密备份 (.sibak)"
            }.getOrElse { "导出失败：${it.message}" }
            DataShredder.wipeChars(passChars)
            backupPassphrase = ""
            showToast(msg)
        }
    }

    val importBackupLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri: Uri? ->
        if (uri != null) {
            val passChars = backupPassphrase.toCharArray()
            val msg = runCatching {
                val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                    ?: error("无法读取备份文件")
                try {
                    app.settingsStore.importEncryptedBackup(bytes, passChars).getOrThrow()
                    "已离线恢复配置与短语"
                } finally {
                    DataShredder.wipeBytes(bytes)
                }
            }.getOrElse { "恢复失败（请检查口令）：${it.message}" }
            DataShredder.wipeChars(passChars)
            backupPassphrase = ""
            auditTick++
            showToast(msg)
        }
    }

    val micPermLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { granted ->
        showToast(if (granted) "已授予麦克风权限（仅本机离线转写）" else "未授予麦克风权限")
        auditTick++
    }

    val onPanicShred: () -> Unit = {
        app.clipboardManager.shredAll()
        runCatching {
            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) cm.clearPrimaryClip()
            else cm.setPrimaryClip(ClipData.newPlainText("", ""))
        }
        app.voiceEngine.cancelAndShred()
        scope.launch { app.rimeEngine.shredAllLearnedData() }
        auditTick++
        showToast("已彻底粉碎内存、系统剪贴板与学习缓存")
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            if (route != SettingsRoute.HOME) {
                TopAppBar(
                    title = { Text(route.title, fontWeight = FontWeight.SemiBold) },
                    navigationIcon = {
                        IconButton(onClick = { route = SettingsRoute.HOME }) {
                            Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "返回")
                        }
                    },
                )
            }
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(18.dp),
        ) {
            when (route) {
                SettingsRoute.HOME -> HomeHubScreen(
                    auditReport = auditReport,
                    settings = settings,
                    loadedWordCount = loadedWordCount,
                    onEnableIme = { context.startActivity(Intent(Settings.ACTION_INPUT_METHOD_SETTINGS)) },
                    onPickIme = { context.getSystemService(InputMethodManager::class.java)?.showInputMethodPicker() },
                    onNavigate = { route = it },
                )

                SettingsRoute.PRIVACY_AUDIT -> PrivacyAuditSubScreen(
                    auditReport = auditReport,
                    onPanicShred = onPanicShred,
                )

                SettingsRoute.INPUT_SCHEMES -> InputSchemesSubScreen(
                    settings = settings,
                    onSelectSchema = { schema ->
                        app.settingsStore.update { it.copy(activeSchema = schema) }
                        scope.launch { app.rimeEngine.switchSchema(schema) }
                    },
                    onUpdateFuzzy = { updater ->
                        app.settingsStore.update { s -> s.copy(fuzzyPinyin = updater(s.fuzzyPinyin)) }
                        scope.launch { app.rimeEngine.setFuzzyPinyin(app.settingsStore.settings.value.fuzzyPinyin) }
                    },
                )

                SettingsRoute.APPEARANCE -> AppearanceSubScreen(
                    settings = settings,
                    onUpdateUi = { updater ->
                        app.settingsStore.update { s -> s.copy(ui = updater(s.ui)) }
                    },
                )

                SettingsRoute.PRIVACY_SETTINGS -> PrivacySettingsSubScreen(
                    settings = settings,
                    onUpdatePrivacy = { updater ->
                        app.settingsStore.update { s -> s.copy(privacy = updater(s.privacy)) }
                        auditTick++
                    },
                    onPanicShred = onPanicShred,
                )

                SettingsRoute.DICT_AND_BACKUP -> DictAndBackupSubScreen(
                    app = app,
                    settings = settings,
                    loadedWordCount = loadedWordCount,
                    backupPassphrase = backupPassphrase,
                    onBackupPassphraseChange = { backupPassphrase = it },
                    onImportDict = { dictImportLauncher.launch(arrayOf("*/*")) },
                    onHotRedeploy = {
                        scope.launch {
                            app.rimeEngine.hotRedeploy()
                            showToast("二进制离线索引已重建")
                        }
                    },
                    onAddPhrase = { code, text ->
                        app.settingsStore.update { s ->
                            val map = s.ui.customPhrases.toMutableMap()
                            map[code.lowercase()] = (map[code.lowercase()].orEmpty() + text).distinct()
                            s.copy(ui = s.ui.copy(customPhrases = map))
                        }
                        showToast("已加密保存短语：$code")
                    },
                    onRemovePhrase = { code ->
                        app.settingsStore.update { s ->
                            val map = s.ui.customPhrases.toMutableMap()
                            map.remove(code)
                            s.copy(ui = s.ui.copy(customPhrases = map))
                        }
                    },
                    onExportSibak = {
                        if (backupPassphrase.length < 6) showToast("请先输入至少 6 位加密口令")
                        else exportBackupLauncher.launch("silentink_backup.sibak")
                    },
                    onImportSibak = {
                        if (backupPassphrase.length < 6) showToast("请先输入解密口令（至少 6 位）")
                        else importBackupLauncher.launch(arrayOf("*/*"))
                    },
                )

                SettingsRoute.OFFLINE_ENGINES -> OfflineEnginesSubScreen(
                    app = app,
                    loadedWordCount = loadedWordCount,
                    onRequestMic = { micPermLauncher.launch(Manifest.permission.RECORD_AUDIO) },
                )
            }
            Spacer(modifier = Modifier.height(12.dp))
        }
    }
}

@Composable
private fun HomeHubScreen(
    auditReport: io.silentink.ime.privacy.PrivacyAuditReport,
    settings: AppSettings,
    loadedWordCount: Int,
    onEnableIme: () -> Unit,
    onPickIme: () -> Unit,
    onNavigate: (SettingsRoute) -> Unit,
) {
    var testInputText by remember { mutableStateOf("") }

    // Clean airy header
    Column(modifier = Modifier.padding(top = 10.dp)) {
        Text(
            text = "静墨输入法",
            style = MaterialTheme.typography.headlineMedium,
            fontWeight = FontWeight.Bold,
        )
        Spacer(modifier = Modifier.height(2.dp))
        Text(
            text = "SilentInk v1.4.2 · 零联网 · 零日志 · 零审查",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }

    // Sleek Hero Privacy Status Card (tap to drill into full audit)
    Surface(
        shape = RoundedCornerShape(22.dp),
        color = if (auditReport.allCoreChecksPassed) {
            MaterialTheme.colorScheme.tertiaryContainer
        } else {
            MaterialTheme.colorScheme.errorContainer
        },
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onNavigate(SettingsRoute.PRIVACY_AUDIT) },
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 18.dp, vertical = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(44.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.45f)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = if (auditReport.allCoreChecksPassed) Icons.Rounded.CheckCircle else Icons.Rounded.Warning,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onTertiaryContainer,
                    modifier = Modifier.size(24.dp),
                )
            }
            Spacer(modifier = Modifier.width(14.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = if (auditReport.allCoreChecksPassed) "安全防护运行中" else "权限状态异常",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onTertiaryContainer,
                )
                Spacer(modifier = Modifier.height(3.dp))
                Text(
                    text = "零网络权限 · 禁云备份 · ${if (settings.privacy.incognitoMode) "无痕零落盘" else "本地加密学习"}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onTertiaryContainer.copy(alpha = 0.8f),
                )
            }
            Icon(
                imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                contentDescription = "查看自检详情",
                tint = MaterialTheme.colorScheme.onTertiaryContainer.copy(alpha = 0.7f),
            )
        }
    }

    // Quick 2-step enable row
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        FilledTonalButton(
            onClick = onEnableIme,
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier
                .weight(1f)
                .height(46.dp),
        ) {
            Text("1. 系统启用")
        }
        OutlinedButton(
            onClick = onPickIme,
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier
                .weight(1f)
                .height(46.dp),
        ) {
            Text("2. 切换输入法")
        }
    }

    // Built-in Live Test Input Box
    OutlinedTextField(
        value = testInputText,
        onValueChange = { testInputText = it },
        placeholder = { Text("点此直接试打，即时感受主题、高度与手感…") },
        shape = RoundedCornerShape(16.dp),
        singleLine = true,
        modifier = Modifier.fillMaxWidth(),
    )

    // Single calm Material 3 grouped hub card
    Surface(
        shape = RoundedCornerShape(22.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column {
            HubRowItem(
                icon = Icons.Rounded.Keyboard,
                iconBg = MaterialTheme.colorScheme.primaryContainer,
                iconTint = MaterialTheme.colorScheme.onPrimaryContainer,
                title = "输入方案与模糊音",
                subtitle = "${settings.activeSchema.displayName}${if (settings.fuzzyPinyin.enabled) " · 模糊音开" else ""}",
                onClick = { onNavigate(SettingsRoute.INPUT_SCHEMES) },
            )
            CleanInsetDivider()
            HubRowItem(
                icon = Icons.Rounded.Palette,
                iconBg = MaterialTheme.colorScheme.secondaryContainer,
                iconTint = MaterialTheme.colorScheme.onSecondaryContainer,
                title = "外观主题与手感",
                subtitle = "${settings.ui.themePreset.displayName} · ${settings.ui.displayMode.displayName}",
                onClick = { onNavigate(SettingsRoute.APPEARANCE) },
            )
            CleanInsetDivider()
            HubRowItem(
                icon = Icons.Rounded.Shield,
                iconBg = MaterialTheme.colorScheme.tertiaryContainer,
                iconTint = MaterialTheme.colorScheme.onTertiaryContainer,
                title = "隐私与剪贴板安全",
                subtitle = "${if (settings.privacy.incognitoMode) "无痕开" else "无痕关"} · ${if (settings.privacy.perAppIsolationEnabled) "增强隔离开" else "隔离关"}",
                onClick = { onNavigate(SettingsRoute.PRIVACY_SETTINGS) },
            )
            CleanInsetDivider()
            HubRowItem(
                icon = Icons.Rounded.Book,
                iconBg = MaterialTheme.colorScheme.primaryContainer,
                iconTint = MaterialTheme.colorScheme.onPrimaryContainer,
                title = "词库、短语与加密备份",
                subtitle = "已载入 $loadedWordCount 词条 · ${settings.ui.customPhrases.size} 条短语",
                onClick = { onNavigate(SettingsRoute.DICT_AND_BACKUP) },
            )
            CleanInsetDivider()
            HubRowItem(
                icon = Icons.Rounded.Memory,
                iconBg = MaterialTheme.colorScheme.secondaryContainer,
                iconTint = MaterialTheme.colorScheme.onSecondaryContainer,
                title = "端侧离线引擎",
                subtitle = "SenseVoice 零拷贝语音 · 17万汉字笔顺手写",
                onClick = { onNavigate(SettingsRoute.OFFLINE_ENGINES) },
            )
        }
    }
}

@Composable
internal fun HubRowItem(
    icon: ImageVector,
    iconBg: Color,
    iconTint: Color,
    title: String,
    subtitle: String,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(40.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(iconBg),
            contentAlignment = Alignment.Center,
        ) {
            Icon(imageVector = icon, contentDescription = null, tint = iconTint, modifier = Modifier.size(21.dp))
        }
        Spacer(modifier = Modifier.width(14.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(text = title, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
            )
        }
        Icon(
            imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
        )
    }
}

@Composable
internal fun CleanInsetDivider() {
    HorizontalDivider(
        modifier = Modifier.padding(horizontal = 16.dp),
        thickness = 0.6.dp,
        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f),
    )
}

private fun resolveDisplayName(context: Context, uri: Uri): String {
    context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
        val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
        if (idx >= 0 && cursor.moveToFirst()) {
            return cursor.getString(idx) ?: "imported.yaml"
        }
    }
    return uri.lastPathSegment ?: "imported.yaml"
}

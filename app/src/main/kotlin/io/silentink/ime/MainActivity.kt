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
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.material.icons.rounded.SystemUpdate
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.silentink.ime.privacy.CloudProvider
import io.silentink.ime.privacy.DataShredder
import io.silentink.ime.privacy.PrivacySelfAudit
import io.silentink.ime.updater.ReleaseUpdater
import io.silentink.ime.updater.UpdateCheckResult
import io.silentink.ime.updater.UpdateReleaseInfo
import kotlinx.coroutines.launch
import java.io.File

internal enum class SettingsRoute(val title: String) {
    HOME("静墨输入法"),
    PRIVACY_AUDIT("隐私零日志自检"),
    INPUT_SCHEMES("输入方案与模糊音"),
    APPEARANCE("外观主题与手感"),
    PRIVACY_SETTINGS("隐私与剪贴板安全"),
    DICT_AND_BACKUP("词库、短语与备份"),
    OFFLINE_ENGINES("端侧离线引擎"),
    APP_UPDATE("软件实时更新"),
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
    val updateState by app.updateManager.state.collectAsState()
    val dictSyncState by app.dictSyncManager.state.collectAsState()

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

    fun installDownloadedApk(file: File, release: UpdateReleaseInfo?) {
        if (!ReleaseUpdater.canRequestPackageInstalls(context)) {
            showToast("请允许「静墨输入法」安装应用，授权后返回再点安装（无需重新下载）")
            runCatching { context.startActivity(ReleaseUpdater.createInstallPermissionIntent(context)) }
            return
        }
        if (release != null && release.channel == UpdateChannel.NIGHTLY && release.assetUpdatedAt.isNotBlank()) {
            app.settingsStore.update { s ->
                s.copy(updater = s.updater.copy(lastInstalledNightlyUpdatedAt = release.assetUpdatedAt))
            }
        }
        ReleaseUpdater.launchApkInstaller(context, file).onFailure { err ->
            showToast("无法调起系统安装器：${err.message}")
        }
    }

    LaunchedEffect(Unit) {
        app.updateManager.autoCheckOnceIfEnabled(app.settingsStore.settings.value.updater)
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

    LaunchedEffect(
        settings.privacy.incognitoMode,
        settings.privacy.cloudCandidateEnabled,
        settings.privacy.cloudProvider,
        settings.privacy.customIsolatedApps.size,
        clipboardEntries.size,
        auditTick,
    ) {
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
        AnimatedContent(
            targetState = route,
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
            transitionSpec = {
                val goingForward = targetState != SettingsRoute.HOME
                val enterSlide = slideInHorizontally(tween(210, easing = FastOutSlowInEasing)) {
                    if (goingForward) it / 5 else -it / 5
                }
                val exitSlide = slideOutHorizontally(tween(180, easing = FastOutSlowInEasing)) {
                    if (goingForward) -it / 6 else it / 6
                }
                (enterSlide + fadeIn(tween(190))) togetherWith (exitSlide + fadeOut(tween(140)))
            },
            label = "settingsRouteTransition",
        ) { currentRoute ->
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(18.dp),
            ) {
                when (currentRoute) {
                    SettingsRoute.HOME -> HomeHubScreen(
                        auditReport = auditReport,
                        settings = settings,
                        loadedWordCount = loadedWordCount,
                        updateCheckResult = updateState.checkResult,
                        isCheckingUpdate = updateState.isChecking,
                        isDownloadingUpdate = updateState.downloadProgress != null,
                        downloadFraction = updateState.downloadProgress?.fraction ?: 0f,
                        onEnableIme = { context.startActivity(Intent(Settings.ACTION_INPUT_METHOD_SETTINGS)) },
                        onPickIme = { context.getSystemService(InputMethodManager::class.java)?.showInputMethodPicker() },
                        onQuickToggleCloud = {
                            val currentlyOn = settings.privacy.cloudCandidateEnabled &&
                                settings.privacy.cloudProvider != CloudProvider.OFF &&
                                !settings.privacy.incognitoMode
                            app.settingsStore.update { s ->
                                if (currentlyOn) {
                                    s.copy(privacy = s.privacy.copy(cloudCandidateEnabled = false))
                                } else {
                                    s.copy(
                                        privacy = s.privacy.copy(
                                            cloudCandidateEnabled = true,
                                            cloudProvider = if (s.privacy.cloudProvider == CloudProvider.OFF) CloudProvider.AUTO else s.privacy.cloudProvider,
                                            incognitoMode = false,
                                            encryptedLearningEnabled = true,
                                        ),
                                    )
                                }
                            }
                            auditTick++
                        },
                        onQuickToggleIncognito = {
                            val nextIncog = !settings.privacy.incognitoMode
                            app.settingsStore.update { s ->
                                s.copy(
                                    privacy = s.privacy.copy(
                                        incognitoMode = nextIncog,
                                        encryptedLearningEnabled = if (!nextIncog) true else s.privacy.encryptedLearningEnabled,
                                    ),
                                )
                            }
                            auditTick++
                        },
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
                    dictSyncProgress = dictSyncState.progress,
                    backupPassphrase = backupPassphrase,
                    onBackupPassphraseChange = { backupPassphrase = it },
                    onSyncOnlineDicts = {
                        app.dictSyncManager.startSync(
                            mirrorPrefix = app.settingsStore.settings.value.updater.customMirrorPrefix,
                            onComplete = ::showToast,
                        )
                    },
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
                    settings = settings,
                    loadedWordCount = loadedWordCount,
                    onUpdateVoiceConfig = { updater ->
                        app.settingsStore.update { s ->
                            s.copy(privacy = s.privacy.copy(voiceConfig = updater(s.privacy.voiceConfig)))
                        }
                        showToast("语音引擎配置已加密保存")
                    },
                    onRequestMic = { micPermLauncher.launch(Manifest.permission.RECORD_AUDIO) },
                )

                SettingsRoute.APP_UPDATE -> AppUpdateSubScreen(
                    updaterConfig = settings.updater,
                    checkResult = updateState.checkResult,
                    isChecking = updateState.isChecking,
                    downloadProgress = updateState.downloadProgress,
                    downloadedApkFile = updateState.readyApkFile,
                    downloadedApkTag = updateState.readyApkTag,
                    cachedPartialBytes = updateState.cachedPartialBytes,
                    cachedPartialTag = updateState.cachedPartialTag,
                    onCheckNow = {
                        app.updateManager.checkForUpdate(app.settingsStore.settings.value.updater, onFeedback = ::showToast)
                    },
                    onStartDownload = { info ->
                        app.updateManager.startOrResumeDownload(
                            release = info,
                            customMirrorPrefix = app.settingsStore.settings.value.updater.customMirrorPrefix,
                            onReadyToInstall = { apkFile, rel ->
                                showToast("SHA-256 校验通过，正在调起安装器")
                                installDownloadedApk(apkFile, rel)
                            },
                            onError = ::showToast,
                        )
                    },
                    onPauseDownload = {
                        app.updateManager.pauseOrCancelDownload(deletePartial = false)
                        showToast("已暂停下载，已保留断点进度")
                    },
                    onCancelDownload = {
                        app.updateManager.pauseOrCancelDownload(deletePartial = true)
                        showToast("已取消下载并清理临时文件")
                    },
                    onInstallReadyApk = { file, info -> installDownloadedApk(file, info) },
                    onUpdateConfig = { updater ->
                        val nextCfg = updater(app.settingsStore.settings.value.updater)
                        app.settingsStore.update { it.copy(updater = nextCfg) }
                        if (nextCfg.channel != settings.updater.channel) {
                            app.updateManager.checkForUpdate(nextCfg, onFeedback = ::showToast)
                        }
                    },
                    onShowToast = ::showToast,
                )
            }
            Spacer(modifier = Modifier.height(12.dp))
        }
        }
    }
}

@Composable
private fun HomeHubScreen(
    auditReport: io.silentink.ime.privacy.PrivacyAuditReport,
    settings: AppSettings,
    loadedWordCount: Int,
    updateCheckResult: UpdateCheckResult?,
    isCheckingUpdate: Boolean,
    isDownloadingUpdate: Boolean,
    downloadFraction: Float,
    onEnableIme: () -> Unit,
    onPickIme: () -> Unit,
    onQuickToggleCloud: () -> Unit,
    onQuickToggleIncognito: () -> Unit,
    onNavigate: (SettingsRoute) -> Unit,
) {
    var testInputText by remember { mutableStateOf("") }
    val currentCleanVersion = remember { ReleaseUpdater.cleanVersion(BuildConfig.VERSION_NAME) }
    val availableUpdate = (updateCheckResult as? UpdateCheckResult.Available)?.info

    // Flagship Brand Header with new sculpted SilentInk keycap-nib emblem
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(50.dp)
                .clip(RoundedCornerShape(15.dp))
                .background(
                    Brush.linearGradient(
                        colors = listOf(Color(0xFF13222E), Color(0xFF070D13)),
                    ),
                )
                .border(0.8.dp, Color(0x444ADEB8), RoundedCornerShape(15.dp)),
            contentAlignment = Alignment.Center,
        ) {
            Image(
                painter = painterResource(id = R.drawable.ic_launcher_foreground),
                contentDescription = "静墨输入法 Logo",
                modifier = Modifier.size(58.dp),
            )
        }
        Spacer(modifier = Modifier.width(14.dp))
        Column {
            Text(
                text = "静墨输入法",
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold,
            )
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = "SilentInk v$currentCleanVersion · 离线大模型 · 隐私围栏 · 零日志",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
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
                    text = "${if (auditReport.cloudCandidateEnabled) "日常☁增强 · 敏感App断网" else "全场景纯离线"} · 禁云备份 · ${if (settings.privacy.incognitoMode) "无痕零落盘" else "本地加密"}",
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 1,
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

    // Unobtrusive update banner shown ONLY when a newer GitHub Release is detected
    if (availableUpdate != null) {
        Surface(
            shape = RoundedCornerShape(18.dp),
            color = MaterialTheme.colorScheme.primaryContainer,
            modifier = Modifier
                .fillMaxWidth()
                .clickable { onNavigate(SettingsRoute.APP_UPDATE) },
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 13.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = Icons.Rounded.SystemUpdate,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                    modifier = Modifier.size(22.dp),
                )
                Spacer(modifier = Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "发现新版本 ${availableUpdate.tagName}",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                    )
                    Text(
                        text = "点此软件内一键下载 · 强制 SHA-256 校验覆盖升级",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.8f),
                    )
                }
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.7f),
                )
            }
        }
    }

    // Quick 1-tap mode status pills (everyday Cloud Boost vs strict Incognito)
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        val cloudOn = auditReport.cloudCandidateEnabled
        Surface(
            shape = RoundedCornerShape(14.dp),
            color = if (cloudOn) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerLow,
            modifier = Modifier
                .weight(1f)
                .clickable(onClick = onQuickToggleCloud),
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 11.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center,
            ) {
                Text(
                    text = if (cloudOn) "☁ 日常云增强 · 开" else "☁ 日常云增强 · 关",
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = if (cloudOn) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        val incogOn = settings.privacy.incognitoMode
        Surface(
            shape = RoundedCornerShape(14.dp),
            color = if (incogOn) MaterialTheme.colorScheme.tertiaryContainer else MaterialTheme.colorScheme.surfaceContainerLow,
            modifier = Modifier
                .weight(1f)
                .clickable(onClick = onQuickToggleIncognito),
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 11.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center,
            ) {
                Text(
                    text = if (incogOn) "全局无痕 · 开" else "本地学习 · 开",
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = if (incogOn) MaterialTheme.colorScheme.onTertiaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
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
                title = "隐私围栏与云候选",
                subtitle = "${if (auditReport.cloudCandidateEnabled) "日常☁云增强开" else if (settings.privacy.incognitoMode) "全局无痕纯离线" else "纯离线学习"} · 敏感隔离${if (settings.privacy.perAppIsolationEnabled) "开" else "关"}",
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
                title = "语音与手写引擎",
                subtitle = "语音：${settings.privacy.voiceConfig.mode.displayName} · 离线手写就绪",
                onClick = { onNavigate(SettingsRoute.OFFLINE_ENGINES) },
            )
            CleanInsetDivider()
            val updateSubtitle = when {
                isDownloadingUpdate -> "正在后台下载更新 ${(downloadFraction * 100).toInt()}% · 点此查看"
                isCheckingUpdate -> "正在检查 GitHub 新版本…"
                availableUpdate != null -> "发现新版本 ${availableUpdate.tagName} · 点此一键升级"
                updateCheckResult is UpdateCheckResult.UpToDate -> "已是最新 v$currentCleanVersion · ${settings.updater.channel.displayName}"
                else -> "当前 v$currentCleanVersion · ${settings.updater.channel.displayName}"
            }
            HubRowItem(
                icon = Icons.Rounded.SystemUpdate,
                iconBg = if (availableUpdate != null) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.tertiaryContainer,
                iconTint = if (availableUpdate != null) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onTertiaryContainer,
                title = "软件实时更新",
                subtitle = updateSubtitle,
                onClick = { onNavigate(SettingsRoute.APP_UPDATE) },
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

package io.silentink.ime

import io.silentink.ime.privacy.BackupCrypto
import io.silentink.ime.privacy.DataShredder
import io.silentink.ime.privacy.EncryptedVault
import io.silentink.ime.privacy.PrivacyConfig
import io.silentink.ime.rime.FuzzyPinyinConfig
import io.silentink.ime.rime.InputSchema
import io.silentink.ime.ui.KeyboardUiConfig
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable
enum class UpdateChannel(val displayName: String, val description: String) {
    STABLE("正式稳定版", "跟踪 GitHub Latest 正式发版，稳定优先"),
    NIGHTLY("Nightly 实时版", "每次主分支代码推送云端自动构建，第一时间体验"),
}

@Serializable
data class UpdaterConfig(
    val autoCheckOnOpen: Boolean = true,
    val channel: UpdateChannel = UpdateChannel.STABLE,
    val customMirrorPrefix: String = "",
    val lastInstalledNightlyUpdatedAt: String = "",
)

@Serializable
data class AppSettings(
    val privacy: PrivacyConfig = PrivacyConfig(),
    val ui: KeyboardUiConfig = KeyboardUiConfig(),
    val activeSchema: InputSchema = InputSchema.PINYIN_26,
    val fuzzyPinyin: FuzzyPinyinConfig = FuzzyPinyinConfig(),
    val updater: UpdaterConfig = UpdaterConfig(),
)

/**
 * Hardware-backed encrypted settings store inside EncryptedVault (AES-256-GCM, noBackupFilesDir).
 * All disk/Keystore encryption writes run asynchronously on a serialized IO dispatcher
 * so UI sliders and toggles NEVER block the Main Thread.
 */
class SettingsStore(private val vault: EncryptedVault) {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    private val ioScope = CoroutineScope(
        SupervisorJob() +
            Dispatchers.IO.limitedParallelism(1) +
            CoroutineExceptionHandler { _, _ -> },
    )
    private var pendingSaveJob: Job? = null

    private val _settings = MutableStateFlow(loadFromVault())
    val settings: StateFlow<AppSettings> = _settings.asStateFlow()

    fun update(transform: (AppSettings) -> AppSettings) {
        val next = transform(_settings.value)
        _settings.value = next
        scheduleAsyncSave(next)
    }

    fun exportEncryptedBackup(passphrase: CharArray): ByteArray {
        val plain = json.encodeToString(_settings.value).encodeToByteArray()
        return try {
            BackupCrypto.encryptBackup(plain, passphrase)
        } finally {
            DataShredder.wipeBytes(plain)
        }
    }

    fun importEncryptedBackup(packet: ByteArray, passphrase: CharArray): Result<AppSettings> = runCatching {
        val plain = BackupCrypto.decryptBackup(packet, passphrase)
        try {
            val decoded = json.decodeFromString<AppSettings>(plain.decodeToString())
            _settings.value = decoded
            scheduleAsyncSave(decoded, immediate = true)
            decoded
        } finally {
            DataShredder.wipeBytes(plain)
        }
    }

    fun resetAndShred() {
        pendingSaveJob?.cancel()
        val defaults = AppSettings()
        _settings.value = defaults
        ioScope.launch {
            vault.shredAll(destroyKey = false)
            saveToVaultInternal(defaults)
        }
    }

    private fun scheduleAsyncSave(snapshot: AppSettings, immediate: Boolean = false) {
        pendingSaveJob?.cancel()
        pendingSaveJob = ioScope.launch {
            if (!immediate) delay(120L)
            saveToVaultInternal(snapshot)
        }
    }

    private fun loadFromVault(): AppSettings {
        val raw = vault.readEncrypted(SETTINGS_KEY) ?: return AppSettings()
        return try {
            val text = raw.decodeToString()
            json.decodeFromString<AppSettings>(text)
        } catch (_: Throwable) {
            AppSettings()
        } finally {
            DataShredder.wipeBytes(raw)
        }
    }

    private fun saveToVaultInternal(settings: AppSettings) {
        val encoded = json.encodeToString(settings).encodeToByteArray()
        try {
            vault.writeEncrypted(SETTINGS_KEY, encoded)
        } finally {
            DataShredder.wipeBytes(encoded)
        }
    }

    companion object {
        private const val SETTINGS_KEY = "silentink_settings.enc"
    }
}

package io.silentink.ime

import io.silentink.ime.privacy.DataShredder
import io.silentink.ime.privacy.EncryptedVault
import io.silentink.ime.privacy.PrivacyConfig
import io.silentink.ime.rime.InputSchema
import io.silentink.ime.ui.KeyboardUiConfig
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable
data class AppSettings(
    val privacy: PrivacyConfig = PrivacyConfig(),
    val ui: KeyboardUiConfig = KeyboardUiConfig(),
    val activeSchema: InputSchema = InputSchema.PINYIN_26,
)

/**
 * Hardware-backed encrypted settings store inside EncryptedVault (AES-256-GCM, noBackupFilesDir).
 * Never writes plain-text preferences or custom phrases to SharedPreferences.
 */
class SettingsStore(private val vault: EncryptedVault) {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private val _settings = MutableStateFlow(loadFromVault())
    val settings: StateFlow<AppSettings> = _settings.asStateFlow()

    fun update(transform: (AppSettings) -> AppSettings) {
        val next = transform(_settings.value)
        _settings.value = next
        saveToVault(next)
    }

    fun resetAndShred() {
        vault.shredAll(destroyKey = false)
        val defaults = AppSettings()
        _settings.value = defaults
        saveToVault(defaults)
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

    private fun saveToVault(settings: AppSettings) {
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

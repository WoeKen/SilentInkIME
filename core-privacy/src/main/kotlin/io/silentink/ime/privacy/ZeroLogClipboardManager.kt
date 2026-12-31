package io.silentink.ime.privacy

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.UUID

enum class SensitiveReason {
    NONE,
    OTP_CODE,
    PRIVATE_KEY_OR_CERT,
    SENSITIVE_URI,
    AUTH_TOKEN_OR_SECRET,
    SEED_PHRASE_CANDIDATE,
}

data class ClipboardEntry(
    val id: String = UUID.randomUUID().toString(),
    val text: String,
    val createdAtMs: Long,
    val expiresAtMs: Long?,
    val pinned: Boolean = false,
    val sensitiveReason: SensitiveReason = SensitiveReason.NONE,
)

/**
 * Pure in-memory zero-log clipboard manager.
 * - Never writes clipboard history to disk by default.
 * - Detects OTP codes, private keys, JWT/API tokens, and proxy links (vmess/vless/trojan/ss/hy2).
 * - Supports TTL auto-expiration, screen-off wipe, and instant one-tap shred.
 */
class ZeroLogClipboardManager(
    private val clockMs: () -> Long = { System.currentTimeMillis() },
) {
    private val _entries = MutableStateFlow<List<ClipboardEntry>>(emptyList())
    val entries: StateFlow<List<ClipboardEntry>> = _entries.asStateFlow()

    @Volatile
    private var lastCapturedHash: Int = 0

    fun onSystemClipboardText(
        rawText: CharSequence?,
        config: PrivacyConfig,
        fieldPolicy: FieldPrivacyPolicy,
        isSystemSensitiveExtra: Boolean = false,
    ) {
        if (fieldPolicy.suppressClipboardCapture) return
        val text = rawText?.toString()?.takeIf { it.isNotBlank() } ?: return
        val hash = text.hashCode()
        if (hash == lastCapturedHash) return
        lastCapturedHash = hash

        val reason = if (isSystemSensitiveExtra) {
            SensitiveReason.AUTH_TOKEN_OR_SECRET
        } else {
            detectSensitiveContent(text)
        }

        // If sensitive filtering is enabled, skip storing secrets/proxy links/keys/OTPs altogether.
        if (config.clipboardFilterSensitive && reason != SensitiveReason.NONE) {
            return
        }

        val now = clockMs()
        val expiresAt = if (config.clipboardAutoExpireSeconds > 0) {
            now + config.clipboardAutoExpireSeconds * 1000L
        } else {
            null
        }

        purgeExpired(now)
        val current = _entries.value.filterNot { it.text == text && !it.pinned }
        val entry = ClipboardEntry(
            text = text,
            createdAtMs = now,
            expiresAtMs = expiresAt,
            pinned = false,
            sensitiveReason = reason,
        )
        val updated = (listOf(entry) + current)
            .sortedByDescending { it.pinned }
            .take(config.clipboardMaxItems.coerceAtLeast(1))
        _entries.value = updated
    }

    fun togglePin(id: String) {
        _entries.value = _entries.value.map { entry ->
            if (entry.id == id) {
                entry.copy(pinned = !entry.pinned, expiresAtMs = if (!entry.pinned) null else entry.expiresAtMs)
            } else {
                entry
            }
        }.sortedByDescending { it.pinned }
    }

    fun remove(id: String) {
        _entries.value = _entries.value.filterNot { it.id == id }
    }

    /**
     * Handles burn-after-reading when user pastes an entry.
     * Returns true if the entry was burned (caller should also clear Android system clipboard).
     */
    fun onEntryPasted(id: String, config: PrivacyConfig): Boolean {
        if (!config.clipboardBurnAfterPaste) return false
        val target = _entries.value.firstOrNull { it.id == id } ?: return false
        if (target.pinned) return false
        _entries.value = _entries.value.filterNot { it.id == id }
        lastCapturedHash = 0
        return true
    }

    fun purgeExpired(nowMs: Long = clockMs()) {
        _entries.value = _entries.value.filter { entry ->
            entry.pinned || entry.expiresAtMs == null || entry.expiresAtMs > nowMs
        }
    }

    fun onScreenOff(config: PrivacyConfig) {
        if (!config.clipboardWipeOnScreenOff) return
        _entries.value = _entries.value.filter { it.pinned }
        lastCapturedHash = 0
    }

    /** Instant total shred of all clipboard history, including pinned items. */
    fun shredAll() {
        _entries.value = emptyList()
        lastCapturedHash = 0
    }

    companion object {
        private val OTP_REGEX = Regex("^\\s*\\d{4,8}\\s*$")
        private val PRIVATE_KEY_REGEX = Regex("-----BEGIN [A-Z0-9 ]*PRIVATE KEY-----")
        private val SENSITIVE_URI_REGEX = Regex(
            "(?i)(vmess|vless|trojan|ss|ssr|hysteria2|hy2|tuic|wireguard|wg|magnet)://\\S+",
        )
        private val JWT_OR_TOKEN_REGEX = Regex(
            "(eyJ[A-Za-z0-9_-]{10,}\\.[A-Za-z0-9_-]{10,}\\.[A-Za-z0-9_-]{10,}|" +
                "(?i)(bearer\\s+[a-z0-9._-]{16,}|(sk|pk|ghp|gho|xoxb|xoxp)_[A-Za-z0-9_-]{16,}|" +
                "(password|passwd|secret|api_key|apikey|access_token)\\s*[:=]\\s*\\S+))",
        )
        private val SEED_PHRASE_REGEX = Regex("^([a-z]{3,10}\\s+){11,23}[a-z]{3,10}$")

        fun detectSensitiveContent(text: String): SensitiveReason {
            val trimmed = text.trim()
            if (OTP_REGEX.matches(trimmed)) return SensitiveReason.OTP_CODE
            if (PRIVATE_KEY_REGEX.containsMatchIn(trimmed)) return SensitiveReason.PRIVATE_KEY_OR_CERT
            if (SENSITIVE_URI_REGEX.containsMatchIn(trimmed)) return SensitiveReason.SENSITIVE_URI
            if (JWT_OR_TOKEN_REGEX.containsMatchIn(trimmed)) return SensitiveReason.AUTH_TOKEN_OR_SECRET
            if (SEED_PHRASE_REGEX.matches(trimmed)) return SensitiveReason.SEED_PHRASE_CANDIDATE
            return SensitiveReason.NONE
        }
    }
}

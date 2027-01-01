package io.silentink.ime

import android.app.Application
import io.silentink.ime.assistant.CloudAssistantClient
import io.silentink.ime.glide.GlideDecoder
import io.silentink.ime.handwriting.OfflineHandwritingEngine
import io.silentink.ime.privacy.EncryptedVault
import io.silentink.ime.privacy.ZeroLogClipboardManager
import io.silentink.ime.rime.RimeEngine
import io.silentink.ime.updater.DictSyncSessionManager
import io.silentink.ime.updater.UpdateSessionManager
import io.silentink.ime.voice.OfflineVoiceEngine

/**
 * Shared process-scoped container linking the IME Service and the Companion Settings/Audit App.
 * Zero analytics SDKs, zero crash reporters, zero network clients initialized here.
 */
class SilentInkApplication : Application() {

    lateinit var vault: EncryptedVault
        private set
    lateinit var settingsStore: SettingsStore
        private set
    lateinit var clipboardManager: ZeroLogClipboardManager
        private set
    lateinit var rimeEngine: RimeEngine
        private set
    lateinit var glideDecoder: GlideDecoder
        private set
    lateinit var voiceEngine: OfflineVoiceEngine
        private set
    lateinit var handwritingEngine: OfflineHandwritingEngine
        private set

    /** Lazily created ONLY when MainActivity opens; never touched by SilentInkImeService. */
    val updateManager: UpdateSessionManager by lazy { UpdateSessionManager(applicationContext) }
    val dictSyncManager: DictSyncSessionManager by lazy { DictSyncSessionManager(rimeEngine) }

    /** Lazily created ONLY when the user explicitly taps the Translate / AI Rewrite panel. */
    val assistantClient: CloudAssistantClient by lazy { CloudAssistantClient() }

    override fun onCreate() {
        super.onCreate()
        vault = EncryptedVault(this)
        settingsStore = SettingsStore(vault)
        clipboardManager = ZeroLogClipboardManager()
        rimeEngine = RimeEngine(this, vault)
        glideDecoder = GlideDecoder()
        voiceEngine = OfflineVoiceEngine(this)
        handwritingEngine = OfflineHandwritingEngine(this)
    }
}

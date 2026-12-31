package io.silentink.ime.rime

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

data class KeyProcessResult(
    val committedText: String? = null,
    val consumed: Boolean = false,
)

/**
 * Unified offline input engine facade coordinating native librime + zero-log incognito isolation
 * + built-in fallback offline decoder + custom user phrases.
 */
class RimeEngine(context: Context) {
    private val assetManager = LocalAssetManager(context.applicationContext)
    private val fallback = FallbackOfflineEngine()
    private val mutex = Mutex()

    private val _snapshot = MutableStateFlow(EngineSnapshot())
    val snapshot: StateFlow<EngineSnapshot> = _snapshot.asStateFlow()

    private var activeSchema: InputSchema = InputSchema.PINYIN_26
    private var nativeStarted: Boolean = false
    private var incognitoMode: Boolean = true
    private var composingBuffer = StringBuilder()
    private var selectedT9Syllable: String? = null

    suspend fun initialize(incognito: Boolean) = mutex.withLock {
        incognitoMode = incognito
        assetManager.ensureBundledAssetsExtracted()
        val userDir = if (incognito) assetManager.ephemeralIncognitoDir else assetManager.persistentUserDir
        nativeStarted = RimeNativeBridge.startup(
            sharedDir = assetManager.sharedDataDir.absolutePath,
            userDir = userDir.absolutePath,
            fullCheck = false,
        )
        if (nativeStarted) {
            RimeNativeBridge.selectSchema(activeSchema.rimeSchemaId)
            // Disable userdb learning inside librime when incognito is enabled
            RimeNativeBridge.setOption("_silentink_incognito", incognito)
        }
        publishState()
    }

    suspend fun setIncognitoMode(incognito: Boolean) = mutex.withLock {
        if (incognitoMode == incognito) return@withLock
        incognitoMode = incognito
        if (nativeStarted) {
            RimeNativeBridge.clearComposition()
            RimeNativeBridge.shutdown()
            if (incognito) {
                assetManager.shredIncognitoWorkspace()
            }
            val userDir = if (incognito) assetManager.ephemeralIncognitoDir else assetManager.persistentUserDir
            nativeStarted = RimeNativeBridge.startup(
                sharedDir = assetManager.sharedDataDir.absolutePath,
                userDir = userDir.absolutePath,
                fullCheck = false,
            )
            if (nativeStarted) {
                RimeNativeBridge.selectSchema(activeSchema.rimeSchemaId)
            }
        }
        composingBuffer.clear()
        selectedT9Syllable = null
        publishState()
    }

    suspend fun switchSchema(schema: InputSchema) = mutex.withLock {
        activeSchema = schema
        composingBuffer.clear()
        selectedT9Syllable = null
        if (nativeStarted) {
            RimeNativeBridge.clearComposition()
            RimeNativeBridge.selectSchema(schema.rimeSchemaId)
        }
        publishState()
    }

    suspend fun setCustomPhrases(phrases: Map<String, List<String>>) = mutex.withLock {
        fallback.clearCustomEntries()
        fallback.addCustomEntries(phrases)
        publishState()
    }

    suspend fun processChar(ch: Char, suppressSuggestions: Boolean = false): KeyProcessResult = mutex.withLock {
        if (suppressSuggestions) {
            return@withLock KeyProcessResult(committedText = ch.toString(), consumed = true)
        }

        if (nativeStarted && activeSchema != InputSchema.PINYIN_T9) {
            val handled = RimeNativeBridge.processKey(ch.code, 0)
            if (handled) {
                val state = RimeNativeBridge.pollState()
                _snapshot.value = EngineSnapshot(
                    schema = activeSchema,
                    preedit = state.preedit,
                    candidates = state.candidates.map { CandidateItem(it.text, it.comment, CandidateSource.RIME) },
                    isNativeLibrimeActive = true,
                    isIncognitoLocked = incognitoMode,
                )
                return@withLock KeyProcessResult(
                    committedText = state.commit.takeIf { it.isNotEmpty() },
                    consumed = true,
                )
            }
        }

        // Offline fallback or T9 digit composition
        composingBuffer.append(ch)
        selectedT9Syllable = null
        publishState()
        KeyProcessResult(committedText = null, consumed = true)
    }

    suspend fun processBackspace(): Boolean = mutex.withLock {
        if (nativeStarted && _snapshot.value.preedit.isNotEmpty()) {
            RimeNativeBridge.processKey(KEY_BACKSPACE, 0)
            val state = RimeNativeBridge.pollState()
            _snapshot.value = EngineSnapshot(
                schema = activeSchema,
                preedit = state.preedit,
                candidates = state.candidates.map { CandidateItem(it.text, it.comment, CandidateSource.RIME) },
                isNativeLibrimeActive = true,
                isIncognitoLocked = incognitoMode,
            )
            return@withLock true
        }
        if (composingBuffer.isNotEmpty()) {
            composingBuffer.deleteCharAt(composingBuffer.length - 1)
            selectedT9Syllable = null
            publishState()
            return@withLock true
        }
        false
    }

    suspend fun selectT9Syllable(syllable: String) = mutex.withLock {
        selectedT9Syllable = syllable
        publishState()
    }

    suspend fun selectCandidate(index: Int): String? = mutex.withLock {
        val current = _snapshot.value
        val chosen = current.candidates.getOrNull(index) ?: return@withLock null
        if (nativeStarted && current.isNativeLibrimeActive) {
            RimeNativeBridge.selectCandidate(index)
            val state = RimeNativeBridge.pollState()
            _snapshot.value = EngineSnapshot(
                schema = activeSchema,
                preedit = state.preedit,
                candidates = state.candidates.map { CandidateItem(it.text, it.comment, CandidateSource.RIME) },
                isNativeLibrimeActive = true,
                isIncognitoLocked = incognitoMode,
            )
            return@withLock state.commit.ifEmpty { chosen.text }
        }
        composingBuffer.clear()
        selectedT9Syllable = null
        publishState()
        chosen.text
    }

    suspend fun commitRawComposition(): String? = mutex.withLock {
        val preedit = _snapshot.value.preedit
        if (preedit.isEmpty()) return@withLock null
        clearCompositionInternal()
        preedit
    }

    suspend fun clearComposition() = mutex.withLock {
        clearCompositionInternal()
    }

    suspend fun shredAllLearnedData() = mutex.withLock {
        clearCompositionInternal()
        if (nativeStarted) {
            RimeNativeBridge.shutdown()
            nativeStarted = false
        }
        assetManager.shredLearnedUserDb()
        val userDir = if (incognitoMode) assetManager.ephemeralIncognitoDir else assetManager.persistentUserDir
        nativeStarted = RimeNativeBridge.startup(
            sharedDir = assetManager.sharedDataDir.absolutePath,
            userDir = userDir.absolutePath,
            fullCheck = false,
        )
        if (nativeStarted) {
            RimeNativeBridge.selectSchema(activeSchema.rimeSchemaId)
        }
        publishState()
    }

    suspend fun hotRedeploy() = mutex.withLock {
        clearCompositionInternal()
        if (nativeStarted) {
            RimeNativeBridge.shutdown()
            nativeStarted = false
        }
        val userDir = if (incognitoMode) assetManager.ephemeralIncognitoDir else assetManager.persistentUserDir
        nativeStarted = RimeNativeBridge.startup(
            sharedDir = assetManager.sharedDataDir.absolutePath,
            userDir = userDir.absolutePath,
            fullCheck = true,
        )
        if (nativeStarted) {
            RimeNativeBridge.selectSchema(activeSchema.rimeSchemaId)
        }
        publishState()
    }

    fun getAssetManager(): LocalAssetManager = assetManager

    private fun clearCompositionInternal() {
        if (nativeStarted) {
            RimeNativeBridge.clearComposition()
        }
        composingBuffer.clear()
        selectedT9Syllable = null
        publishState()
    }

    private fun publishState() {
        val raw = composingBuffer.toString()
        val (cands, syllables) = fallback.decode(raw, activeSchema, selectedT9Syllable)
        _snapshot.value = EngineSnapshot(
            schema = activeSchema,
            preedit = selectedT9Syllable ?: raw,
            candidates = cands,
            t9Syllables = syllables,
            selectedT9Syllable = selectedT9Syllable,
            isNativeLibrimeActive = nativeStarted,
            isIncognitoLocked = incognitoMode,
        )
    }

    companion object {
        private const val KEY_BACKSPACE = 0xff08
    }
}

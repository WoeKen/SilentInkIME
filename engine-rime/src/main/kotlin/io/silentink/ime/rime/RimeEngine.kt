package io.silentink.ime.rime

import android.content.Context
import io.silentink.ime.privacy.DataShredder
import io.silentink.ime.privacy.EncryptedVault
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

data class KeyProcessResult(
    val committedText: String? = null,
    val preedit: String = "",
    val consumed: Boolean = false,
)

/**
 * Unified offline input engine facade (v1.2.0):
 * - Non-blocking background dictionary warm-up (zero startup key-input freeze).
 * - Real opt-in AES-256-GCM encrypted local frequency learning (read-only / disabled in incognito).
 * - Native librime JNI integration + zero-censorship Rime Ice/Wubi/Stroke fallback engine.
 */
class RimeEngine(
    context: Context,
    private val vault: EncryptedVault? = null,
) {
    private val assetManager = LocalAssetManager(context.applicationContext)
    private val fallback = FallbackOfflineEngine()
    private val mutex = Mutex()
    private val dictLoadMutex = Mutex()
    private val bgScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _snapshot = MutableStateFlow(EngineSnapshot())
    val snapshot: StateFlow<EngineSnapshot> = _snapshot.asStateFlow()

    /** Emits only when dictionary word count changes (so MainActivity never recomposes on every keystroke!). */
    private val _loadedWordCount = MutableStateFlow(fallback.loadedWordCount)
    val loadedWordCount: StateFlow<Int> = _loadedWordCount.asStateFlow()

    private var activeSchema: InputSchema = InputSchema.PINYIN_26
    private var nativeStarted: Boolean = false
    private var incognitoMode: Boolean = true
    private var canWriteLearning: Boolean = false
    private var composingBuffer = StringBuilder()
    private var selectedT9Syllable: String? = null
    private var currentAssociations: List<CandidateItem> = emptyList()
    // Tracks progressive partial commits (e.g. "你知道" + "我在" + "干吗") to auto-learn full self-made phrase
    private var pendingPhraseCode = StringBuilder()
    private var pendingPhraseText = StringBuilder()
    // Ephemeral RAM-only rolling tail (max 7 chars) for cross-commit contextual association & bigram boost
    private var recentCommittedTail: String = ""

    /**
     * Non-blocking initialization: immediately serves core words while extracting
     * full dictionaries and building binary cache asynchronously on Dispatchers.IO.
     */
    fun initializeAsync(incognito: Boolean, allowLearningWrite: Boolean) {
        incognitoMode = incognito
        canWriteLearning = allowLearningWrite && !incognito
        publishState()

        bgScope.launch {
            dictLoadMutex.withLock {
                loadEncryptedLearningFromVault()
                assetManager.ensureBundledAssetsExtracted()
                fallback.loadBundledRimeIceDictsAsyncSafe(assetManager.sharedDataDir, forceRebuildCache = false)
                _loadedWordCount.value = fallback.loadedWordCount
            }
            val userDir = if (incognitoMode) assetManager.ephemeralIncognitoDir else assetManager.persistentUserDir
            val started = RimeNativeBridge.startup(
                sharedDir = assetManager.sharedDataDir.absolutePath,
                userDir = userDir.absolutePath,
                fullCheck = false,
            )
            mutex.withLock {
                nativeStarted = started
                if (nativeStarted) {
                    RimeNativeBridge.selectSchema(activeSchema.rimeSchemaId)
                    RimeNativeBridge.setOption("_silentink_incognito", incognitoMode)
                }
                publishState()
            }
        }
    }

    suspend fun setLearningPolicy(incognito: Boolean, allowLearningWrite: Boolean) = mutex.withLock {
        val incognitoChanged = incognitoMode != incognito
        incognitoMode = incognito
        canWriteLearning = allowLearningWrite && !incognito
        if (incognitoChanged && nativeStarted) {
            RimeNativeBridge.clearComposition()
            RimeNativeBridge.shutdown()
            if (incognito) assetManager.shredIncognitoWorkspace()
            val userDir = if (incognito) assetManager.ephemeralIncognitoDir else assetManager.persistentUserDir
            nativeStarted = RimeNativeBridge.startup(
                sharedDir = assetManager.sharedDataDir.absolutePath,
                userDir = userDir.absolutePath,
                fullCheck = false,
            )
            if (nativeStarted) RimeNativeBridge.selectSchema(activeSchema.rimeSchemaId)
        }
        publishState()
    }

    suspend fun switchSchema(schema: InputSchema) = mutex.withLock {
        activeSchema = schema
        composingBuffer.clear()
        selectedT9Syllable = null
        currentAssociations = emptyList()
        if (nativeStarted) {
            RimeNativeBridge.clearComposition()
            RimeNativeBridge.selectSchema(schema.rimeSchemaId)
        }
        // Lazy-load Wubi / Stroke dictionaries only when user actually switches to them
        if (schema == InputSchema.WUBI_86 || schema == InputSchema.CANGJIE_5) {
            bgScope.launch { fallback.ensureWubiLoadedAsyncSafe(assetManager.sharedDataDir) }
        } else if (schema == InputSchema.STROKE) {
            bgScope.launch { fallback.ensureStrokeLoadedAsyncSafe(assetManager.sharedDataDir) }
        }
        publishState()
    }

    suspend fun setCustomPhrases(phrases: Map<String, List<String>>) = mutex.withLock {
        fallback.clearCustomEntries()
        fallback.addCustomEntries(phrases)
        publishState()
    }

    suspend fun setFuzzyPinyin(config: FuzzyPinyinConfig) = mutex.withLock {
        fallback.fuzzyConfig = config
        publishState()
    }

    suspend fun processChar(ch: Char, suppressSuggestions: Boolean = false): KeyProcessResult =
        withContext(Dispatchers.Default) {
            mutex.withLock {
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
                            loadedWordCount = fallback.loadedWordCount,
                        )
                        return@withLock KeyProcessResult(
                            committedText = state.commit.takeIf { it.isNotEmpty() },
                            preedit = state.preedit,
                            consumed = true,
                        )
                    }
                }

                composingBuffer.append(ch)
                selectedT9Syllable = null
                currentAssociations = emptyList()
                publishState()
                KeyProcessResult(committedText = null, preedit = _snapshot.value.preedit, consumed = true)
            }
        }

    suspend fun processBackspace(): Boolean = withContext(Dispatchers.Default) {
        mutex.withLock {
            if (nativeStarted && _snapshot.value.preedit.isNotEmpty()) {
                RimeNativeBridge.processKey(KEY_BACKSPACE, 0)
                val state = RimeNativeBridge.pollState()
                _snapshot.value = EngineSnapshot(
                    schema = activeSchema,
                    preedit = state.preedit,
                    candidates = state.candidates.map { CandidateItem(it.text, it.comment, CandidateSource.RIME) },
                    isNativeLibrimeActive = true,
                    isIncognitoLocked = incognitoMode,
                    loadedWordCount = fallback.loadedWordCount,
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
    }

    suspend fun selectT9Syllable(syllable: String) = mutex.withLock {
        selectedT9Syllable = syllable
        publishState()
    }

    suspend fun selectCandidate(index: Int): String? = withContext(Dispatchers.Default) {
        mutex.withLock {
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
                    loadedWordCount = fallback.loadedWordCount,
                )
                return@withLock state.commit.ifEmpty { chosen.text }
            }

            val consumeLen = chosen.consumedLength.takeIf { it > 0 } ?: composingBuffer.length
            val consumedCode = composingBuffer.substring(0, minOf(consumeLen, composingBuffer.length))
            if (canWriteLearning && consumedCode.isNotEmpty()) {
                fallback.recordLearnedWord(consumedCode, chosen.text)
                if (consumeLen < composingBuffer.length) {
                    // User selected a partial prefix -> accumulate full phrase for Sogou-style self-made phrase learning
                    pendingPhraseCode.append(consumedCode)
                    pendingPhraseText.append(chosen.text)
                } else if (pendingPhraseCode.isNotEmpty()) {
                    pendingPhraseCode.append(consumedCode)
                    pendingPhraseText.append(chosen.text)
                    val fullCode = pendingPhraseCode.toString()
                    val fullText = pendingPhraseText.toString()
                    if (fullCode.length in 3..24 && fullText.length in 2..12) {
                        fallback.recordLearnedWord(fullCode, fullText)
                    }
                    pendingPhraseCode.clear()
                    pendingPhraseText.clear()
                }
                persistEncryptedLearningAsync()
            } else if (consumeLen >= composingBuffer.length) {
                pendingPhraseCode.clear()
                pendingPhraseText.clear()
            }

            if (consumeLen >= composingBuffer.length) {
                composingBuffer.clear()
                recentCommittedTail = (recentCommittedTail + chosen.text).takeLast(7)
                currentAssociations = fallback.predictNextWords(recentCommittedTail)
            } else {
                composingBuffer.delete(0, consumeLen)
                recentCommittedTail = (recentCommittedTail + chosen.text).takeLast(7)
                currentAssociations = emptyList()
            }
            selectedT9Syllable = null
            publishState()
            chosen.text
        }
    }

    suspend fun selectAssociation(index: Int): String? = mutex.withLock {
        val chosen = currentAssociations.getOrNull(index) ?: return@withLock null
        recentCommittedTail = (recentCommittedTail + chosen.text).takeLast(7)
        currentAssociations = fallback.predictNextWords(recentCommittedTail)
        publishState()
        chosen.text
    }

    suspend fun clearAssociations() = mutex.withLock {
        recentCommittedTail = ""
        if (currentAssociations.isNotEmpty()) {
            currentAssociations = emptyList()
            publishState()
        }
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

    suspend fun shredAllLearnedData() = withContext(Dispatchers.IO) {
        mutex.withLock {
            clearCompositionInternal()
            fallback.clearLearnedFreqs()
            vault?.deleteEntry(LEARNED_VAULT_KEY)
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
            if (nativeStarted) RimeNativeBridge.selectSchema(activeSchema.rimeSchemaId)
            publishState()
        }
    }

    suspend fun hotRedeploy() = withContext(Dispatchers.IO) {
        dictLoadMutex.withLock {
            fallback.loadBundledRimeIceDictsAsyncSafe(assetManager.sharedDataDir, forceRebuildCache = true)
            _loadedWordCount.value = fallback.loadedWordCount
        }
        mutex.withLock {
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
            if (nativeStarted) RimeNativeBridge.selectSchema(activeSchema.rimeSchemaId)
            publishState()
        }
    }

    fun getAssetManager(): LocalAssetManager = assetManager

    private fun loadEncryptedLearningFromVault() {
        val v = vault ?: return
        val raw = v.readEncrypted(LEARNED_VAULT_KEY) ?: return
        try {
            fallback.importLearnedFreqsJson(raw.decodeToString())
        } finally {
            DataShredder.wipeBytes(raw)
        }
    }

    private fun persistEncryptedLearningAsync() {
        val v = vault ?: return
        bgScope.launch {
            val bytes = fallback.exportLearnedFreqsJson().encodeToByteArray()
            try {
                v.writeEncrypted(LEARNED_VAULT_KEY, bytes)
            } finally {
                DataShredder.wipeBytes(bytes)
            }
        }
    }

    private fun clearCompositionInternal() {
        if (nativeStarted) RimeNativeBridge.clearComposition()
        composingBuffer.clear()
        pendingPhraseCode.clear()
        pendingPhraseText.clear()
        recentCommittedTail = ""
        selectedT9Syllable = null
        currentAssociations = emptyList()
        publishState()
    }

    private fun publishState() {
        val raw = composingBuffer.toString()
        val (cands, syllables) = fallback.decode(
            buffer = raw,
            schema = activeSchema,
            selectedT9Syllable = selectedT9Syllable,
            applyLearnedBoost = !incognitoMode,
            prevContext = recentCommittedTail,
        )
        val preeditStr = selectedT9Syllable ?: raw
        val displayPreedit = if (selectedT9Syllable != null) {
            selectedT9Syllable!!
        } else {
            fallback.formatSpacedPreedit(raw, activeSchema)
        }
        _snapshot.value = EngineSnapshot(
            schema = activeSchema,
            preedit = preeditStr,
            displayPreedit = displayPreedit,
            candidates = cands,
            associations = if (preeditStr.isEmpty()) currentAssociations else emptyList(),
            t9Syllables = syllables,
            selectedT9Syllable = selectedT9Syllable,
            isNativeLibrimeActive = nativeStarted,
            isIncognitoLocked = incognitoMode,
            loadedWordCount = fallback.loadedWordCount,
        )
    }

    companion object {
        private const val KEY_BACKSPACE = 0xff08
        private const val LEARNED_VAULT_KEY = "silentink_learned_freqs.enc"
    }
}

package io.silentink.ime.rime

import android.content.Context
import io.silentink.ime.privacy.CloudProvider
import io.silentink.ime.privacy.DataShredder
import io.silentink.ime.privacy.EncryptedVault
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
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
    private val appContext = context.applicationContext
    private val assetManager = LocalAssetManager(appContext)
    private val fallback = FallbackOfflineEngine()
    private val cloudClient = CloudPinyinClient()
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
    private var cloudAllowedForCurrentField: Boolean = false
    private var cloudProvider: CloudProvider = CloudProvider.OFF
    private var activeCloudJob: Job? = null
    private var activeCloudQuery: String = ""
    private var activeCloudResults: List<CandidateItem> = emptyList()
    private var activeGlossJob: Job? = null
    private var activeGlossWord: String = ""
    private var isCloudFetchingNow: Boolean = false
    private var composingBuffer = StringBuilder()
    private val composingAltChars = ArrayList<Char?>(32)
    private var selectedT9Syllable: String? = null
    private var currentAssociations: List<CandidateItem> = emptyList()
    // Tracks progressive partial commits (e.g. "你知道" + "我在" + "干吗") to auto-learn full self-made phrase
    private var pendingPhraseCode = StringBuilder()
    private var pendingPhraseText = StringBuilder()
    // Ephemeral RAM-only rolling tail (max 7 chars) for cross-commit contextual association & bigram boost
    private var recentCommittedTail: String = ""
    private var recentEnglishWord: String = ""
    // Dirty-check caches so repeated onStartInputView calls skip redundant work
    private var lastAppliedCustomPhrases: Map<String, List<String>>? = null
    private var lastAppliedFuzzyConfig: FuzzyPinyinConfig? = null
    private var lastAppliedBilingualGloss: Boolean? = null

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
                fallback.englishLexicon.loadFromAssets(appContext)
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

    suspend fun setLearningPolicy(
        incognito: Boolean,
        allowLearningWrite: Boolean,
        allowCloudCandidate: Boolean = false,
        cloudProvider: CloudProvider = CloudProvider.OFF,
    ) = mutex.withLock {
        val incognitoChanged = incognitoMode != incognito
        incognitoMode = incognito
        canWriteLearning = allowLearningWrite && !incognito
        this.cloudAllowedForCurrentField = allowCloudCandidate && !incognito && cloudProvider != CloudProvider.OFF
        this.cloudProvider = if (this.cloudAllowedForCurrentField) cloudProvider else CloudProvider.OFF
        if (!this.cloudAllowedForCurrentField) {
            cancelCloudLookupLocked()
            if (incognito) {
                cloudClient.clearMemoryCache()
                fallback.englishLexicon.clearOnlineGlossCache()
            }
        }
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

    fun clearCloudMemoryCache() {
        cloudClient.clearMemoryCache()
        fallback.englishLexicon.clearOnlineGlossCache()
    }

    /**
     * Single-lock atomic session sync called on every onStartInputView():
     * replaces 5 sequential mutex acquisitions & 5 redundant UI recompositions with
     * one dirty-checked lock acquisition and a single snapshot emission.
     */
    suspend fun syncSessionPolicy(
        incognito: Boolean,
        allowLearningWrite: Boolean,
        allowCloudCandidate: Boolean,
        cloudProvider: CloudProvider,
        clearComposition: Boolean,
        customPhrases: Map<String, List<String>>,
        fuzzyPinyin: FuzzyPinyinConfig,
        showEnglishBilingualGloss: Boolean,
    ) = mutex.withLock {
        val incognitoChanged = incognitoMode != incognito
        incognitoMode = incognito
        canWriteLearning = allowLearningWrite && !incognito
        this.cloudAllowedForCurrentField = allowCloudCandidate && !incognito && cloudProvider != CloudProvider.OFF
        this.cloudProvider = if (this.cloudAllowedForCurrentField) cloudProvider else CloudProvider.OFF
        if (!this.cloudAllowedForCurrentField) {
            cancelCloudLookupLocked()
            if (incognito) {
                cloudClient.clearMemoryCache()
                fallback.englishLexicon.clearOnlineGlossCache()
            }
        }
        if (clearComposition) {
            cancelCloudLookupLocked()
            composingBuffer.clear()
            composingAltChars.clear()
            selectedT9Syllable = null
            currentAssociations = emptyList()
            pendingPhraseCode.clear()
            pendingPhraseText.clear()
            recentCommittedTail = ""
            recentEnglishWord = ""
            if (nativeStarted) {
                RimeNativeBridge.clearComposition()
            }
        }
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
        if (lastAppliedCustomPhrases != customPhrases) {
            fallback.clearCustomEntries()
            fallback.addCustomEntries(customPhrases)
            lastAppliedCustomPhrases = customPhrases
        }
        if (lastAppliedFuzzyConfig != fuzzyPinyin) {
            fallback.fuzzyConfig = fuzzyPinyin
            lastAppliedFuzzyConfig = fuzzyPinyin
        }
        if (lastAppliedBilingualGloss != showEnglishBilingualGloss) {
            fallback.showEnglishBilingualGloss = showEnglishBilingualGloss
            lastAppliedBilingualGloss = showEnglishBilingualGloss
        }
        publishState()
    }

    suspend fun setEnglishBilingualGloss(enabled: Boolean) = mutex.withLock {
        if (lastAppliedBilingualGloss == enabled) return@withLock
        fallback.showEnglishBilingualGloss = enabled
        lastAppliedBilingualGloss = enabled
        publishState()
    }

    suspend fun switchSchema(schema: InputSchema) = mutex.withLock {
        activeSchema = schema
        composingBuffer.clear()
        composingAltChars.clear()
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
        if (lastAppliedCustomPhrases == phrases) return@withLock
        fallback.clearCustomEntries()
        fallback.addCustomEntries(phrases)
        lastAppliedCustomPhrases = phrases
        publishState()
    }

    suspend fun setFuzzyPinyin(config: FuzzyPinyinConfig) = mutex.withLock {
        if (lastAppliedFuzzyConfig == config) return@withLock
        fallback.fuzzyConfig = config
        lastAppliedFuzzyConfig = config
        publishState()
    }

    suspend fun processChar(
        ch: Char,
        suppressSuggestions: Boolean = false,
        altChar: Char? = null,
    ): KeyProcessResult =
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
                composingAltChars.add(altChar)
                selectedT9Syllable = null
                currentAssociations = emptyList()
                publishState()
                KeyProcessResult(committedText = null, preedit = _snapshot.value.preedit, consumed = true)
            }
        }

    suspend fun insertSyllableSeparator(): KeyProcessResult =
        withContext(Dispatchers.Default) {
            mutex.withLock {
                if (composingBuffer.isEmpty() || composingBuffer.last() == '\'') {
                    return@withLock KeyProcessResult(committedText = null, preedit = _snapshot.value.preedit, consumed = true)
                }
                if (nativeStarted && activeSchema != InputSchema.PINYIN_T9) {
                    val handled = RimeNativeBridge.processKey('\''.code, 0)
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
                composingBuffer.append('\'')
                composingAltChars.add(null)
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
                if (composingAltChars.isNotEmpty()) composingAltChars.removeAt(composingAltChars.lastIndex)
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
            val consumedCode = composingBuffer.substring(0, minOf(consumeLen, composingBuffer.length)).replace("'", "")
            val prevTailBeforeCommit = recentCommittedTail
            if (canWriteLearning && consumedCode.isNotEmpty()) {
                fallback.recordLearnedWord(consumedCode, chosen.text)
                if (prevTailBeforeCommit.isNotEmpty()) {
                    fallback.recordLearnedBigram(prevTailBeforeCommit, chosen.text)
                }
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
                composingAltChars.clear()
                if (activeSchema == InputSchema.ENGLISH_CODING) {
                    if (canWriteLearning && recentEnglishWord.isNotEmpty()) {
                        fallback.recordLearnedEnglishBigram(recentEnglishWord, chosen.text)
                        persistEncryptedLearningAsync()
                    }
                    recentEnglishWord = chosen.text
                    recentCommittedTail = ""
                    currentAssociations = fallback.predictNextEnglishWords(recentEnglishWord, applyLearnedBoost = !incognitoMode)
                } else {
                    recentEnglishWord = ""
                    recentCommittedTail = (recentCommittedTail + chosen.text).takeLast(7)
                    currentAssociations = fallback.predictNextWords(recentCommittedTail, applyLearnedBoost = !incognitoMode)
                }
            } else {
                composingBuffer.delete(0, consumeLen)
                repeat(minOf(consumeLen, composingAltChars.size)) { composingAltChars.removeAt(0) }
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
        if (activeSchema == InputSchema.ENGLISH_CODING) {
            if (canWriteLearning && recentEnglishWord.isNotEmpty()) {
                fallback.recordLearnedEnglishBigram(recentEnglishWord, chosen.text)
                persistEncryptedLearningAsync()
            }
            recentEnglishWord = chosen.text
            currentAssociations = fallback.predictNextEnglishWords(recentEnglishWord, applyLearnedBoost = !incognitoMode)
        } else {
            if (canWriteLearning && recentCommittedTail.isNotEmpty()) {
                fallback.recordLearnedBigram(recentCommittedTail, chosen.text)
                persistEncryptedLearningAsync()
            }
            recentCommittedTail = (recentCommittedTail + chosen.text).takeLast(7)
            currentAssociations = fallback.predictNextWords(recentCommittedTail, applyLearnedBoost = !incognitoMode)
        }
        publishState()
        chosen.text
    }

    suspend fun forgetLearnedCandidate(index: Int): String? = withContext(Dispatchers.Default) {
        mutex.withLock {
            val chosen = _snapshot.value.candidates.getOrNull(index) ?: return@withLock null
            val removed = fallback.forgetLearnedWord(chosen.text)
            if (!removed) return@withLock null
            persistEncryptedLearningAsync()
            publishState()
            chosen.text
        }
    }

    suspend fun clearAssociations() = mutex.withLock {
        recentCommittedTail = ""
        recentEnglishWord = ""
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
            cloudClient.clearMemoryCache()
            fallback.englishLexicon.clearOnlineGlossCache()
            fallback.clearLearnedFreqs()
            vault?.deleteEntry(LEARNED_VAULT_KEY)
            vault?.deleteEntry(LEARNED_BIGRAMS_VAULT_KEY)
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
        v.readEncrypted(LEARNED_VAULT_KEY)?.let { raw ->
            try {
                fallback.importLearnedFreqsJson(raw.decodeToString())
            } finally {
                DataShredder.wipeBytes(raw)
            }
        }
        v.readEncrypted(LEARNED_BIGRAMS_VAULT_KEY)?.let { rawBg ->
            try {
                fallback.importLearnedBigramsJson(rawBg.decodeToString())
            } finally {
                DataShredder.wipeBytes(rawBg)
            }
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
            val bgBytes = fallback.exportLearnedBigramsJson().encodeToByteArray()
            try {
                v.writeEncrypted(LEARNED_BIGRAMS_VAULT_KEY, bgBytes)
            } finally {
                DataShredder.wipeBytes(bgBytes)
            }
        }
    }

    private fun cancelCloudLookupLocked() {
        activeCloudJob?.cancel()
        activeCloudJob = null
        activeCloudQuery = ""
        activeCloudResults = emptyList()
        activeGlossJob?.cancel()
        activeGlossJob = null
        activeGlossWord = ""
        isCloudFetchingNow = false
    }

    private fun clearCompositionInternal() {
        if (nativeStarted) RimeNativeBridge.clearComposition()
        cancelCloudLookupLocked()
        composingBuffer.clear()
        composingAltChars.clear()
        pendingPhraseCode.clear()
        pendingPhraseText.clear()
        recentCommittedTail = ""
        recentEnglishWord = ""
        selectedT9Syllable = null
        currentAssociations = emptyList()
        publishState()
    }

    private fun publishState() {
        val raw = composingBuffer.toString()
        val (offlineCands, syllables) = fallback.decode(
            buffer = raw,
            schema = activeSchema,
            selectedT9Syllable = selectedT9Syllable,
            applyLearnedBoost = !incognitoMode,
            prevContext = recentCommittedTail,
            altChars = if (activeSchema == InputSchema.PINYIN_26) composingAltChars.toList() else emptyList(),
        )

        val cloudQuery = if (cloudAllowedForCurrentField && !incognitoMode && cloudProvider != CloudProvider.OFF) {
            fallback.resolveCloudPinyinQuery(raw, activeSchema, selectedT9Syllable)
        } else {
            null
        }

        val mergedCandidates = if (cloudQuery != null) {
            val cacheKey = "${activeSchema.name}:$raw:$cloudQuery"
            if (activeCloudQuery == cacheKey && activeCloudResults.isNotEmpty()) {
                mergeCloudCandidates(offlineCands, activeCloudResults, raw.length)
            } else {
                if (activeCloudQuery != cacheKey) {
                    scheduleCloudLookupLocked(raw = raw, cacheKey = cacheKey, cloudPinyin = cloudQuery, provider = cloudProvider)
                }
                offlineCands
            }
        } else {
            if (activeCloudJob != null || activeCloudResults.isNotEmpty() || isCloudFetchingNow) {
                cancelCloudLookupLocked()
            }
            offlineCands
        }

        val preeditStr = selectedT9Syllable ?: raw
        val displayPreedit = if (selectedT9Syllable != null) {
            selectedT9Syllable!!
        } else {
            fallback.formatSpacedPreedit(raw, activeSchema)
        }

        // Compute live English IPA phonetic + Chinese gloss for the top 18dp strip (0ms offline, optional cloud rare-word fallback)
        var topGloss = ""
        if (fallback.showEnglishBilingualGloss && preeditStr.isNotEmpty() && mergedCandidates.isNotEmpty()) {
            val topWord = mergedCandidates.first().text
            val isAsciiEnglishWord = topWord.length in 2..28 && topWord.all { it in 'a'..'z' || it in 'A'..'Z' || it == '\'' || it == '-' }
            val shouldShowGloss = activeSchema == InputSchema.ENGLISH_CODING || (isAsciiEnglishWord && topWord.length >= 3)
            if (shouldShowGloss && isAsciiEnglishWord) {
                topGloss = fallback.englishLexicon.formatTopGloss(topWord)
                if (topGloss.isEmpty() &&
                    activeSchema == InputSchema.ENGLISH_CODING &&
                    topWord.length >= 4 &&
                    cloudAllowedForCurrentField &&
                    !incognitoMode &&
                    cloudProvider != CloudProvider.OFF
                ) {
                    scheduleRareEnglishGlossLookupLocked(raw = raw, word = topWord.lowercase())
                }
            }
        }

        _snapshot.value = EngineSnapshot(
            schema = activeSchema,
            preedit = preeditStr,
            displayPreedit = displayPreedit,
            topEnglishGloss = topGloss,
            candidates = mergedCandidates,
            associations = if (preeditStr.isEmpty()) currentAssociations else emptyList(),
            t9Syllables = syllables,
            selectedT9Syllable = selectedT9Syllable,
            isNativeLibrimeActive = nativeStarted,
            isIncognitoLocked = incognitoMode,
            isCloudActive = cloudAllowedForCurrentField && !incognitoMode && cloudProvider != CloudProvider.OFF,
            isCloudFetching = isCloudFetchingNow,
            loadedWordCount = fallback.loadedWordCount,
        )
    }

    private fun scheduleRareEnglishGlossLookupLocked(raw: String, word: String) {
        if (activeGlossWord == word) return
        activeGlossJob?.cancel()
        activeGlossWord = word
        activeGlossJob = bgScope.launch {
            delay(180L)
            val fetched = cloudClient.fetchEnglishGloss(word) ?: return@launch
            mutex.withLock {
                fallback.englishLexicon.putOnlineGloss(word, fetched.first, fetched.second)
                if (composingBuffer.toString() == raw &&
                    cloudAllowedForCurrentField &&
                    !incognitoMode &&
                    cloudProvider != CloudProvider.OFF
                ) {
                    publishState()
                }
            }
        }
    }

    private fun scheduleCloudLookupLocked(
        raw: String,
        cacheKey: String,
        cloudPinyin: String,
        provider: CloudProvider,
    ) {
        activeCloudJob?.cancel()
        activeCloudQuery = cacheKey
        activeCloudResults = emptyList()
        isCloudFetchingNow = true
        activeCloudJob = bgScope.launch {
            delay(CLOUD_DEBOUNCE_MS)
            val fallbackHint = fallback.resolveExpandedCloudFallbackQuery(raw, activeSchema)
            val fetched = cloudClient.fetchCandidates(
                rawPinyin = cloudPinyin,
                provider = provider,
                maxResults = 5,
                fallbackExpandedQuery = fallbackHint,
            ).map { item ->
                // Map full-span cloud match back to raw buffer length (handles T9 digits & Shuangpin cleanly)
                if (item.consumedLength >= cloudPinyin.length) {
                    item.copy(consumedLength = raw.length)
                } else {
                    item
                }
            }
            mutex.withLock {
                if (composingBuffer.toString() == raw &&
                    cloudAllowedForCurrentField &&
                    !incognitoMode &&
                    cloudProvider != CloudProvider.OFF
                ) {
                    activeCloudQuery = cacheKey
                    activeCloudResults = fetched
                    isCloudFetchingNow = false
                    publishState()
                } else {
                    isCloudFetchingNow = false
                }
            }
        }
    }

    private fun mergeCloudCandidates(
        offline: List<CandidateItem>,
        cloud: List<CandidateItem>,
        rawLen: Int,
    ): List<CandidateItem> {
        if (cloud.isEmpty()) return offline
        val result = ArrayList<CandidateItem>(offline.size + cloud.size)
        val seen = HashSet<String>(offline.size + cloud.size)

        // Preserve user's explicit custom phrase or learned top-1 at slot #0 if present
        var offlineStartIdx = 0
        val firstOffline = offline.firstOrNull()
        if (firstOffline != null && (firstOffline.source == CandidateSource.CUSTOM_PHRASE || firstOffline.comment == "常用")) {
            result.add(firstOffline)
            seen.add(firstOffline.text)
            offlineStartIdx = 1
        }

        // Promote full-span cloud sentence(s) right up front with ☁ badge (deduplicated against local)
        val fullCloud = cloud.filter { it.consumedLength >= rawLen }.take(2)
        for (c in fullCloud) {
            if (seen.add(c.text)) {
                result.add(c)
            }
        }

        // Append remaining offline candidates cleanly
        for (i in offlineStartIdx until offline.size) {
            val item = offline[i]
            if (seen.add(item.text)) {
                result.add(item)
            }
        }

        // Append any extra cloud partial/alt suggestions
        for (c in cloud) {
            if (seen.add(c.text)) {
                result.add(c)
            }
        }
        return result
    }

    companion object {
        private const val KEY_BACKSPACE = 0xff08
        private const val LEARNED_VAULT_KEY = "silentink_learned_freqs.enc"
        private const val LEARNED_BIGRAMS_VAULT_KEY = "silentink_learned_bigrams.enc"
        private const val CLOUD_DEBOUNCE_MS = 110L
    }
}

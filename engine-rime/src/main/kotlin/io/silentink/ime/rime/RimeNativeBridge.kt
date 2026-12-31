package io.silentink.ime.rime

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
internal data class NativeRimeCandidateDto(
    val text: String = "",
    val comment: String = "",
)

@Serializable
internal data class NativeRimeStateDto(
    val commit: String = "",
    val preedit: String = "",
    val candidates: List<NativeRimeCandidateDto> = emptyList(),
)

/**
 * Low-level JNI bridge to libsilentink_rime_jni.so (wrapping librime).
 * Gracefully degrades to false/empty if native prebuilt libraries have not yet been bundled.
 */
object RimeNativeBridge {
    private val json = Json { ignoreUnknownKeys = true }

    @Volatile
    private var libraryLoaded: Boolean = false

    init {
        libraryLoaded = runCatching {
            System.loadLibrary("silentink_rime_jni")
            true
        }.getOrDefault(false)
    }

    fun isAvailable(): Boolean = libraryLoaded && runCatching { nativeIsLibrimeLinked() }.getOrDefault(false)

    fun startup(sharedDir: String, userDir: String, fullCheck: Boolean): Boolean {
        if (!isAvailable()) return false
        return runCatching { nativeStartup(sharedDir, userDir, fullCheck) }.getOrDefault(false)
    }

    fun shutdown() {
        if (!libraryLoaded) return
        runCatching { nativeShutdown() }
    }

    fun selectSchema(schemaId: String): Boolean {
        if (!isAvailable()) return false
        return runCatching { nativeSelectSchema(schemaId) }.getOrDefault(false)
    }

    fun setOption(option: String, value: Boolean) {
        if (!isAvailable()) return
        runCatching { nativeSetOption(option, value) }
    }

    fun processKey(keycode: Int, mask: Int = 0): Boolean {
        if (!isAvailable()) return false
        return runCatching { nativeProcessKey(keycode, mask) }.getOrDefault(false)
    }

    fun selectCandidate(index: Int): Boolean {
        if (!isAvailable()) return false
        return runCatching { nativeSelectCandidate(index) }.getOrDefault(false)
    }

    fun clearComposition() {
        if (!isAvailable()) return
        runCatching { nativeClearComposition() }
    }

    internal fun pollState(): NativeRimeStateDto {
        if (!isAvailable()) return NativeRimeStateDto()
        val raw = runCatching { nativeGetCommitAndContextJson() }.getOrDefault("{}")
        return runCatching { json.decodeFromString<NativeRimeStateDto>(raw) }
            .getOrDefault(NativeRimeStateDto())
    }

    @JvmStatic private external fun nativeIsLibrimeLinked(): Boolean
    @JvmStatic private external fun nativeStartup(sharedDir: String, userDir: String, fullCheck: Boolean): Boolean
    @JvmStatic private external fun nativeShutdown()
    @JvmStatic private external fun nativeSelectSchema(schemaId: String): Boolean
    @JvmStatic private external fun nativeSetOption(option: String, value: Boolean)
    @JvmStatic private external fun nativeProcessKey(keycode: Int, mask: Int): Boolean
    @JvmStatic private external fun nativeSelectCandidate(index: Int): Boolean
    @JvmStatic private external fun nativeClearComposition()
    @JvmStatic private external fun nativeGetCommitAndContextJson(): String
}

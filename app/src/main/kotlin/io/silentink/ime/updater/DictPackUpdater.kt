package io.silentink.ime.updater

import io.silentink.ime.rime.RimeEngine
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.File
import java.io.FileOutputStream
import java.net.URL
import javax.net.ssl.HttpsURLConnection

data class DictSyncProgress(
    val fileName: String,
    val bytesDownloaded: Long,
    val totalBytes: Long,
    val stage: String,
)

data class DictSyncResult(
    val updatedFiles: List<String>,
    val totalBytes: Long,
)

data class DictSyncUiState(
    val progress: DictSyncProgress? = null,
    val lastSuccessMessage: String? = null,
    val lastErrorMessage: String? = null,
)

/**
 * Application-scoped manager so online dictionary sync survives screen rotation,
 * leaving the sub-screen, or switching apps in the background.
 */
class DictSyncSessionManager(private val rimeEngine: RimeEngine) {
    private val scope = CoroutineScope(
        SupervisorJob() +
            Dispatchers.Main.immediate +
            CoroutineExceptionHandler { _, _ -> },
    )
    private val _state = MutableStateFlow(DictSyncUiState())
    val state: StateFlow<DictSyncUiState> = _state.asStateFlow()
    private var activeJob: Job? = null

    fun startSync(
        mirrorPrefix: String,
        onComplete: (String) -> Unit,
    ) {
        if (activeJob?.isActive == true) return
        activeJob = scope.launch {
            _state.value = DictSyncUiState(
                progress = DictSyncProgress("", 0L, -1L, "正在优选最快的开源词库线路…"),
            )
            val res = DictPackUpdater.syncLatestRimeIceDicts(
                sharedDataDir = rimeEngine.getAssetManager().sharedDataDir,
                mirrorPrefix = mirrorPrefix,
                onProgress = { p ->
                    _state.value = _state.value.copy(progress = p)
                },
            )
            res.fold(
                onSuccess = { info ->
                    _state.value = _state.value.copy(
                        progress = DictSyncProgress("", 1L, 1L, "正在重建离线 Bigram 索引…"),
                    )
                    rimeEngine.hotRedeploy()
                    val msg = "已同步 ${info.updatedFiles.size} 个最新雾凇词库（${info.totalBytes / 1024} KB）并重建索引"
                    _state.value = DictSyncUiState(progress = null, lastSuccessMessage = msg)
                    onComplete(msg)
                },
                onFailure = { err ->
                    val detail = err.message?.take(120) ?: "网络连接超时"
                    val msg = "更新词库失败：$detail"
                    _state.value = DictSyncUiState(progress = null, lastErrorMessage = msg)
                    onComplete(msg)
                },
            )
        }
    }
}

/**
 * Isolated HTTPS-only open-source dictionary updater (v2.0.1).
 * Strictly fetches uncensored Rime Ice dictionaries from official iDvel/rime-ice sources
 * with automatic multi-CDN HTTPS failover (jsDelivr Fastly/Global CDN + GitHub Raw + optional user mirror)
 * so mainland China direct networks and VPN environments both succeed reliably.
 */
object DictPackUpdater {

    private const val RIME_ICE_RAW_BASE_URL = "https://raw.githubusercontent.com/iDvel/rime-ice/main/cn_dicts/"
    private const val JSDELIVR_FASTLY_BASE_URL = "https://fastly.jsdelivr.net/gh/iDvel/rime-ice@main/cn_dicts/"
    private const val JSDELIVR_CDN_BASE_URL = "https://cdn.jsdelivr.net/gh/iDvel/rime-ice@main/cn_dicts/"

    private val TARGET_DICTS = listOf("others.dict.yaml", "base.dict.yaml")
    private const val CONNECT_TIMEOUT_MS = 10_000
    private const val READ_TIMEOUT_MS = 45_000

    suspend fun syncLatestRimeIceDicts(
        sharedDataDir: File,
        mirrorPrefix: String = "",
        onProgress: (DictSyncProgress) -> Unit = {},
    ): Result<DictSyncResult> = withContext(Dispatchers.IO) {
        runCatching {
            val cnDir = File(sharedDataDir, "cn_dicts").apply { mkdirs() }
            val cleanMirror = sanitizeMirrorPrefix(mirrorPrefix)
            val updated = ArrayList<String>(TARGET_DICTS.size)
            var totalDownloaded = 0L

            for (fileName in TARGET_DICTS) {
                val candidates = buildCandidateUrls(fileName, cleanMirror)
                val tmpFile = File(cnDir, "$fileName.download.tmp")
                var lastErr: Throwable? = null
                var downloadedBytes = -1L

                try {
                    for ((idx, url) in candidates.withIndex()) {
                        val routeLabel = when {
                            cleanMirror.isNotEmpty() && idx == 0 -> "自定义镜像"
                            url.startsWith(JSDELIVR_FASTLY_BASE_URL) -> "极速线路 1"
                            url.startsWith(JSDELIVR_CDN_BASE_URL) -> "极速线路 2"
                            else -> "GitHub 官方源"
                        }
                        onProgress(DictSyncProgress(fileName, 0L, -1L, "正在通过 $routeLabel 拉取 $fileName…"))
                        try {
                            val bytes = downloadDictFileHttps(url, tmpFile) { dl, total ->
                                onProgress(DictSyncProgress(fileName, dl, total, "正在下载 $fileName ($routeLabel)"))
                            }
                            validateRimeDictYaml(tmpFile, fileName)
                            downloadedBytes = bytes
                            break
                        } catch (t: Throwable) {
                            lastErr = t
                            if (tmpFile.exists()) tmpFile.delete()
                        }
                    }

                    if (downloadedBytes < 0L) {
                        throw (lastErr ?: IllegalStateException("所有词库线路均无法访问"))
                    }

                    val destFile = File(cnDir, fileName)
                    if (destFile.exists()) destFile.delete()
                    if (!tmpFile.renameTo(destFile)) {
                        tmpFile.copyTo(destFile, overwrite = true)
                        tmpFile.delete()
                    }
                    updated.add(fileName)
                    totalDownloaded += downloadedBytes
                } finally {
                    if (tmpFile.exists()) tmpFile.delete()
                }
            }

            DictSyncResult(updatedFiles = updated, totalBytes = totalDownloaded)
        }
    }

    internal fun buildCandidateUrls(fileName: String, cleanMirror: String): List<String> {
        val list = ArrayList<String>(4)
        if (cleanMirror.isNotEmpty()) {
            list.add(cleanMirror + RIME_ICE_RAW_BASE_URL + fileName)
        }
        // jsDelivr CDN mirrors work directly from mainland China (~1s) AND over VPN without extra config
        list.add(JSDELIVR_FASTLY_BASE_URL + fileName)
        list.add(JSDELIVR_CDN_BASE_URL + fileName)
        list.add(RIME_ICE_RAW_BASE_URL + fileName)
        return list
    }

    private fun sanitizeMirrorPrefix(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return ""
        require(trimmed.startsWith("https://")) { "镜像加速地址必须使用 https://" }
        return if (trimmed.endsWith("/")) trimmed else "$trimmed/"
    }

    private fun downloadDictFileHttps(
        urlStr: String,
        destFile: File,
        onBytes: (Long, Long) -> Unit,
    ): Long {
        require(urlStr.startsWith("https://")) { "词库更新仅允许 HTTPS 加密通道" }
        var conn: HttpsURLConnection? = null
        try {
            conn = (URL(urlStr).openConnection() as? HttpsURLConnection)
                ?: error("无法建立 HTTPS 连接")
            conn.requestMethod = "GET"
            conn.connectTimeout = CONNECT_TIMEOUT_MS
            conn.readTimeout = READ_TIMEOUT_MS
            conn.useCaches = false
            conn.instanceFollowRedirects = true
            conn.setRequestProperty("User-Agent", "SilentInk-IME-DictUpdater/2.0")

            val code = conn.responseCode
            require(code == 200) { "HTTP $code" }

            val total = conn.contentLengthLong
            var downloaded = 0L
            val buf = ByteArray(32_768)
            var lastEmit = 0L

            BufferedInputStream(conn.inputStream, 32_768).use { inp ->
                FileOutputStream(destFile).use { out ->
                    while (true) {
                        val read = inp.read(buf)
                        if (read < 0) break
                        out.write(buf, 0, read)
                        downloaded += read
                        val now = System.currentTimeMillis()
                        if (now - lastEmit >= 120L) {
                            lastEmit = now
                            onBytes(downloaded, total)
                        }
                    }
                }
            }
            onBytes(downloaded, total)
            return downloaded
        } finally {
            runCatching { conn?.disconnect() }
        }
    }

    /**
     * Validates a downloaded Rime YAML dictionary.
     * Note: base.dict.yaml has 3,200+ changelog comment lines before the YAML "..." terminator,
     * so we scan the header without a tiny line cutoff and verify actual tab-delimited entries follow.
     */
    internal fun validateRimeDictYaml(file: File, fileName: String) {
        require(file.exists() && file.length() > 1_024L) { "$fileName 下载内容异常过小" }
        var foundYamlEnd = false
        var validEntriesAfterHeader = 0
        var lineCount = 0

        file.bufferedReader(Charsets.UTF_8).use { reader ->
            while (lineCount < 25_000) {
                val raw = reader.readLine() ?: break
                lineCount++
                val line = raw.trim()
                if (lineCount == 1 && (line.startsWith("<!DOCTYPE", ignoreCase = true) || line.startsWith("<html", ignoreCase = true))) {
                    error("$fileName 校验失败：返回了错误网页")
                }
                if (!foundYamlEnd) {
                    if (line == "...") {
                        foundYamlEnd = true
                    }
                } else if (line.isNotEmpty() && !line.startsWith("#")) {
                    val tabIdx = line.indexOf('\t')
                    if (tabIdx > 0 && tabIdx < line.length - 1) {
                        validEntriesAfterHeader++
                        if (validEntriesAfterHeader >= 3) break
                    }
                }
            }
        }
        require(foundYamlEnd && validEntriesAfterHeader >= 3) { "$fileName 校验失败：非有效 Rime YAML 词库格式" }
    }
}

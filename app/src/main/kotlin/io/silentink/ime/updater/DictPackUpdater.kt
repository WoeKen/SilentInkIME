package io.silentink.ime.updater

import kotlinx.coroutines.Dispatchers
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

/**
 * Isolated HTTPS-only open-source dictionary updater (v2.0.0).
 * Strictly fetches uncensored Rime Ice dictionaries from raw.githubusercontent.com/iDvel/rime-ice
 * (optionally via user-configured https:// mirror prefix) so even 100% offline/incognito typing
 * stays current with the latest hotwords, slang, idioms, and phrases.
 */
object DictPackUpdater {

    private const val RIME_ICE_BASE_URL = "https://raw.githubusercontent.com/iDvel/rime-ice/main/cn_dicts/"
    private val TARGET_DICTS = listOf("others.dict.yaml", "base.dict.yaml")
    private const val CONNECT_TIMEOUT_MS = 12_000
    private const val READ_TIMEOUT_MS = 30_000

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
                val rawUrl = RIME_ICE_BASE_URL + fileName
                val finalUrl = if (cleanMirror.isNotEmpty()) cleanMirror + rawUrl else rawUrl
                onProgress(DictSyncProgress(fileName, 0L, -1L, "正在拉取 $fileName…"))

                val tmpFile = File(cnDir, "$fileName.download.tmp")
                try {
                    val bytes = downloadDictFileHttps(finalUrl, tmpFile) { dl, total ->
                        onProgress(DictSyncProgress(fileName, dl, total, "正在下载 $fileName"))
                    }
                    validateRimeDictYaml(tmpFile, fileName)
                    val destFile = File(cnDir, fileName)
                    if (destFile.exists()) destFile.delete()
                    if (!tmpFile.renameTo(destFile)) {
                        tmpFile.copyTo(destFile, overwrite = true)
                        tmpFile.delete()
                    }
                    updated.add(fileName)
                    totalDownloaded += bytes
                } finally {
                    if (tmpFile.exists()) tmpFile.delete()
                }
            }

            DictSyncResult(updatedFiles = updated, totalBytes = totalDownloaded)
        }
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
            require(code == 200) { "拉取词库失败（HTTP $code），可尝试在更新页配置镜像加速前缀" }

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

    private fun validateRimeDictYaml(file: File, fileName: String) {
        require(file.exists() && file.length() > 1_024L) { "$fileName 下载内容异常过小" }
        var foundYamlEnd = false
        file.bufferedReader(Charsets.UTF_8).use { reader ->
            repeat(80) {
                val line = reader.readLine() ?: return@repeat
                if (line.trim() == "...") {
                    foundYamlEnd = true
                    return@repeat
                }
            }
        }
        require(foundYamlEnd) { "$fileName 校验失败：非有效 Rime YAML 词库格式" }
    }
}

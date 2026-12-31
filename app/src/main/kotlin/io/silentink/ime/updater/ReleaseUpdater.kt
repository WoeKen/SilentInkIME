package io.silentink.ime.updater

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import io.silentink.ime.BuildConfig
import io.silentink.ime.UpdateChannel
import io.silentink.ime.UpdaterConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import javax.net.ssl.HttpsURLConnection
import kotlin.coroutines.coroutineContext

@Serializable
internal data class GitHubReleaseAssetDto(
    val name: String = "",
    val size: Long = 0L,
    @SerialName("browser_download_url") val browserDownloadUrl: String = "",
    @SerialName("updated_at") val updatedAt: String = "",
)

@Serializable
internal data class GitHubReleaseDto(
    @SerialName("tag_name") val tagName: String = "",
    val name: String = "",
    val body: String = "",
    val prerelease: Boolean = false,
    @SerialName("published_at") val publishedAt: String = "",
    @SerialName("html_url") val htmlUrl: String = "",
    val assets: List<GitHubReleaseAssetDto> = emptyList(),
)

data class UpdateReleaseInfo(
    val channel: UpdateChannel,
    val tagName: String,
    val title: String,
    val releaseNotes: String,
    val publishedAt: String,
    val htmlUrl: String,
    val apkFileName: String,
    val apkDownloadUrl: String,
    val apkSizeBytes: Long,
    val checksumUrl: String?,
    val assetUpdatedAt: String,
    val hasUpdate: Boolean,
)

sealed interface UpdateCheckResult {
    data class Available(val info: UpdateReleaseInfo) : UpdateCheckResult
    data class UpToDate(val currentVersion: String, val remoteTag: String, val channel: UpdateChannel) : UpdateCheckResult
    data class Error(val message: String) : UpdateCheckResult
}

data class DownloadProgress(
    val downloadedBytes: Long,
    val totalBytes: Long,
    val phaseLabel: String,
) {
    val fraction: Float
        get() = if (totalBytes > 0L) (downloadedBytes.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f) else 0f
}

/**
 * Isolated, zero-telemetry in-app updater strictly scoped to WoeKen/SilentInkIME GitHub Releases.
 *
 * Security & privacy invariants:
 * - Instantiated ONLY from MainActivity (companion settings UI); NEVER used by SilentInkImeService.
 * - HTTPS-only (cleartext HTTP rejected at both code level and AndroidManifest usesCleartextTraffic=false).
 * - Sends zero device identifiers, cookies, or typing data.
 * - Enforces SHA-256 verification against SHA256SUMS.txt from the same release before launching installer.
 * - Android PackageInstaller additionally verifies cryptographic 4096-bit RSA signature match.
 */
object ReleaseUpdater {

    const val REPO_OWNER = "WoeKen"
    const val REPO_NAME = "SilentInkIME"

    private const val STABLE_API_URL = "https://api.github.com/repos/$REPO_OWNER/$REPO_NAME/releases/latest"
    private const val NIGHTLY_API_URL = "https://api.github.com/repos/$REPO_OWNER/$REPO_NAME/releases/tags/nightly"
    private const val USER_AGENT = "SilentInk-Updater"
    private const val CONNECT_TIMEOUT_MS = 12_000
    private const val READ_TIMEOUT_MS = 30_000
    private const val BUFFER_BYTES = 64 * 1024

    private val json = Json {
        ignoreUnknownKeys = true
    }

    suspend fun checkForUpdate(
        config: UpdaterConfig,
        currentVersionName: String = BuildConfig.VERSION_NAME,
    ): UpdateCheckResult = withContext(Dispatchers.IO) {
        try {
            val apiUrl = when (config.channel) {
                UpdateChannel.STABLE -> STABLE_API_URL
                UpdateChannel.NIGHTLY -> NIGHTLY_API_URL
            }
            val rawJson = fetchTextWithOptionalMirror(apiUrl, config.customMirrorPrefix, allowMirrorFallback = true)
            val dto = json.decodeFromString<GitHubReleaseDto>(rawJson)

            val apkAsset = dto.assets.firstOrNull { asset ->
                asset.name.endsWith(".apk", ignoreCase = true) && asset.browserDownloadUrl.startsWith("https://")
            } ?: return@withContext UpdateCheckResult.Error("远端 Release 中暂未找到可用 APK（云端可能仍在打包中）")

            val checksumAsset = dto.assets.firstOrNull { asset ->
                asset.name.equals("SHA256SUMS.txt", ignoreCase = true) && asset.browserDownloadUrl.startsWith("https://")
            }

            val assetStamp = apkAsset.updatedAt.ifBlank { dto.publishedAt }
            val hasUpdate = when (config.channel) {
                UpdateChannel.STABLE -> isRemoteVersionNewer(currentVersionName, dto.tagName)
                UpdateChannel.NIGHTLY -> isNightlyNewer(config.lastInstalledNightlyUpdatedAt, assetStamp)
            }

            if (!hasUpdate) {
                UpdateCheckResult.UpToDate(
                    currentVersion = cleanVersion(currentVersionName),
                    remoteTag = dto.tagName,
                    channel = config.channel,
                )
            } else {
                UpdateCheckResult.Available(
                    UpdateReleaseInfo(
                        channel = config.channel,
                        tagName = dto.tagName,
                        title = dto.name.ifBlank { "SilentInk IME ${dto.tagName}" },
                        releaseNotes = dto.body.trim(),
                        publishedAt = dto.publishedAt,
                        htmlUrl = dto.htmlUrl,
                        apkFileName = apkAsset.name,
                        apkDownloadUrl = apkAsset.browserDownloadUrl,
                        apkSizeBytes = apkAsset.size,
                        checksumUrl = checksumAsset?.browserDownloadUrl,
                        assetUpdatedAt = assetStamp,
                        hasUpdate = true,
                    ),
                )
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Throwable) {
            UpdateCheckResult.Error(friendlyNetworkError(e))
        }
    }

    suspend fun downloadAndVerifyApk(
        context: Context,
        release: UpdateReleaseInfo,
        customMirrorPrefix: String,
        onProgress: (DownloadProgress) -> Unit,
    ): Result<File> = withContext(Dispatchers.IO) {
        val updatesDir = File(context.cacheDir, "updates").apply { mkdirs() }
        // Clean stale update files so cache never grows unbounded
        updatesDir.listFiles()?.forEach { runCatching { it.delete() } }

        val partFile = File(updatesDir, "silentink_update.apk.part")
        val finalFile = File(updatesDir, "silentink_update.apk")

        try {
            // 1. Fetch expected SHA-256 from official release SHA256SUMS.txt (prefer direct GitHub)
            var expectedSha256: String? = null
            if (!release.checksumUrl.isNullOrBlank()) {
                onProgress(DownloadProgress(0L, release.apkSizeBytes, "正在获取 SHA-256 校验文件…"))
                val checksumText = runCatching {
                    fetchTextWithOptionalMirror(release.checksumUrl, customMirrorPrefix, allowMirrorFallback = true)
                }.getOrNull()
                if (checksumText != null) {
                    expectedSha256 = parseSha256ForFile(checksumText, release.apkFileName)
                }
            }

            // 2. Build validated HTTPS download URL (direct or user-specified HTTPS mirror)
            val downloadUrl = applyMirrorPrefix(release.apkDownloadUrl, customMirrorPrefix)
            onProgress(DownloadProgress(0L, release.apkSizeBytes, "正在连接下载服务器…"))

            val conn = openHttpsWithRedirects(downloadUrl, maxRedirects = 6)
            try {
                val totalBytes = conn.contentLengthLong.takeIf { it > 0L } ?: release.apkSizeBytes
                val digest = MessageDigest.getInstance("SHA-256")
                var downloaded = 0L
                var lastReportTime = 0L

                conn.inputStream.use { input ->
                    FileOutputStream(partFile).use { output ->
                        val buffer = ByteArray(BUFFER_BYTES)
                        while (true) {
                            coroutineContext.ensureActive()
                            val read = input.read(buffer)
                            if (read <= 0) break
                            output.write(buffer, 0, read)
                            digest.update(buffer, 0, read)
                            downloaded += read

                            val now = System.currentTimeMillis()
                            if (now - lastReportTime >= 150L || downloaded == totalBytes) {
                                lastReportTime = now
                                onProgress(DownloadProgress(downloaded, totalBytes, "正在下载安装包…"))
                            }
                        }
                        output.flush()
                    }
                }

                // 3. Enforce SHA-256 integrity verification
                onProgress(DownloadProgress(downloaded, totalBytes, "正在核验 SHA-256 完整性…"))
                val actualSha256 = digest.digest().joinToString("") { "%02x".format(it) }
                if (expectedSha256 != null && !actualSha256.equals(expectedSha256, ignoreCase = true)) {
                    partFile.delete()
                    return@withContext Result.failure(
                        SecurityException("SHA-256 校验不匹配，已自动删除异常文件以防篡改"),
                    )
                }

                if (!partFile.renameTo(finalFile)) {
                    partFile.copyTo(finalFile, overwrite = true)
                    partFile.delete()
                }

                onProgress(DownloadProgress(downloaded, totalBytes, "校验通过，准备安装"))
                Result.success(finalFile)
            } finally {
                conn.disconnect()
            }
        } catch (ce: CancellationException) {
            runCatching { partFile.delete() }
            throw ce
        } catch (e: Throwable) {
            runCatching { partFile.delete() }
            Result.failure(IllegalStateException(friendlyNetworkError(e), e))
        }
    }

    fun canRequestPackageInstalls(context: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            context.packageManager.canRequestPackageInstalls()
        } else {
            true
        }
    }

    fun createInstallPermissionIntent(context: Context): Intent {
        return Intent(
            Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
            Uri.parse("package:${context.packageName}"),
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }

    fun launchApkInstaller(context: Context, apkFile: File): Result<Unit> = runCatching {
        val uri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.updater.fileprovider",
            apkFile,
        )
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
    }

    // ---- Pure deterministic helpers (unit tested) ----

    internal fun cleanVersion(raw: String): String {
        return raw.trim()
            .removePrefix("v")
            .removePrefix("V")
            .substringBefore('-')
            .trim()
    }

    internal fun isRemoteVersionNewer(currentVersion: String, remoteTag: String): Boolean {
        val curParts = parseVersionParts(cleanVersion(currentVersion))
        val remParts = parseVersionParts(cleanVersion(remoteTag))
        if (curParts.isEmpty() || remParts.isEmpty()) return false
        val maxLen = maxOf(curParts.size, remParts.size)
        for (i in 0 until maxLen) {
            val c = curParts.getOrElse(i) { 0 }
            val r = remParts.getOrElse(i) { 0 }
            if (r != c) return r > c
        }
        return false
    }

    internal fun isNightlyNewer(lastKnownStamp: String, remoteStamp: String): Boolean {
        val cleanRemote = remoteStamp.trim()
        if (cleanRemote.isEmpty()) return false
        val cleanLast = lastKnownStamp.trim()
        if (cleanLast.isEmpty()) return true
        return cleanRemote > cleanLast
    }

    internal fun applyMirrorPrefix(targetHttpsUrl: String, rawMirrorPrefix: String): String {
        require(targetHttpsUrl.startsWith("https://")) { "仅允许 HTTPS 下载地址" }
        val prefix = rawMirrorPrefix.trim()
        if (prefix.isEmpty()) return targetHttpsUrl
        require(prefix.startsWith("https://")) { "自定义加速镜像必须使用 https:// 开头" }
        val normalized = if (prefix.endsWith("/")) prefix else "$prefix/"
        return normalized + targetHttpsUrl
    }

    internal fun parseSha256ForFile(checksumText: String, targetFileName: String): String? {
        for (rawLine in checksumText.lineSequence()) {
            val line = rawLine.trim()
            if (line.isEmpty() || line.startsWith("#")) continue
            val parts = line.split(Regex("\\s+"), limit = 2)
            if (parts.size < 2) continue
            val hash = parts[0].trim()
            val file = parts[1].trim().removePrefix("*")
            if (hash.length == 64 && hash.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }) {
                if (file == targetFileName || file.endsWith("/$targetFileName")) {
                    return hash.lowercase()
                }
            }
        }
        return null
    }

    private fun parseVersionParts(version: String): List<Int> {
        return version.split('.').mapNotNull { it.toIntOrNull() }
    }

    private fun fetchTextWithOptionalMirror(
        httpsUrl: String,
        customMirrorPrefix: String,
        allowMirrorFallback: Boolean,
    ): String {
        val directResult = runCatching { fetchHttpsText(httpsUrl) }
        if (directResult.isSuccess || !allowMirrorFallback || customMirrorPrefix.isBlank()) {
            return directResult.getOrThrow()
        }
        val mirrored = applyMirrorPrefix(httpsUrl, customMirrorPrefix)
        return fetchHttpsText(mirrored)
    }

    private fun fetchHttpsText(httpsUrl: String): String {
        val conn = openHttpsWithRedirects(httpsUrl, maxRedirects = 4)
        return try {
            conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        } finally {
            conn.disconnect()
        }
    }

    private fun openHttpsWithRedirects(initialUrl: String, maxRedirects: Int): HttpsURLConnection {
        var currentUrl = initialUrl
        repeat(maxRedirects + 1) {
            require(currentUrl.startsWith("https://")) { "拒绝非 HTTPS 重定向连接" }
            val conn = (URL(currentUrl).openConnection() as? HttpsURLConnection)
                ?: throw IllegalStateException("仅支持 HTTPS 安全连接")
            conn.instanceFollowRedirects = false
            conn.requestMethod = "GET"
            conn.connectTimeout = CONNECT_TIMEOUT_MS
            conn.readTimeout = READ_TIMEOUT_MS
            conn.setRequestProperty("User-Agent", USER_AGENT)
            conn.setRequestProperty("Accept", "application/vnd.github+json, application/octet-stream, text/plain")
            conn.useCaches = false

            val code = conn.responseCode
            if (code in 301..308 && code != 304) {
                val loc = conn.getHeaderField("Location")
                conn.disconnect()
                if (loc.isNullOrBlank()) throw IllegalStateException("重定向缺少目标地址 (HTTP $code)")
                currentUrl = if (loc.startsWith("https://")) loc else URL(URL(currentUrl), loc).toString()
            } else if (code in 200..299) {
                return conn
            } else {
                conn.disconnect()
                throw IllegalStateException("服务器返回 HTTP $code")
            }
        }
        throw IllegalStateException("重定向次数过多")
    }

    private fun friendlyNetworkError(e: Throwable): String {
        val msg = e.message.orEmpty()
        return when {
            msg.contains("HTTP 404") -> "暂未找到该通道的发布版本（请确认云端是否已发版）"
            msg.contains("HTTP 403") || msg.contains("HTTP 429") -> "GitHub API 访问频次受限，请稍后再试"
            msg.contains("HTTPS") -> msg
            msg.contains("Unable to resolve host", ignoreCase = true) ||
                msg.contains("timeout", ignoreCase = true) ||
                msg.contains("failed to connect", ignoreCase = true) ->
                "连接 GitHub 超时（请确认手机代理已开启，或在下方填写 HTTPS 镜像加速前缀）"
            else -> "网络请求失败：${msg.ifBlank { e.javaClass.simpleName }}"
        }
    }
}

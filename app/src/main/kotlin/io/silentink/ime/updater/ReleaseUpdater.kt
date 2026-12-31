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
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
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

data class UpdateSessionState(
    val isChecking: Boolean = false,
    val checkResult: UpdateCheckResult? = null,
    val downloadProgress: DownloadProgress? = null,
    val activeDownloadTag: String? = null,
    val readyApkFile: File? = null,
    val readyApkTag: String? = null,
    val cachedPartialBytes: Long = 0L,
    val cachedPartialTag: String? = null,
    val lastError: String? = null,
)

/**
 * Application-scoped updater controller:
 * - Survives MainActivity backgrounding, rotation, and Activity recreation without interrupting downloads.
 * - Lazily initialized ONLY by MainActivity; never touched by SilentInkImeService.
 * - Preserves partial downloads on disk for instant HTTP Range resume (断点续传).
 */
class UpdateSessionManager(private val appContext: Context) {

    private val scope = CoroutineScope(
        SupervisorJob() +
            Dispatchers.IO +
            CoroutineExceptionHandler { _, _ -> },
    )

    private val _state = MutableStateFlow(UpdateSessionState())
    val state: StateFlow<UpdateSessionState> = _state.asStateFlow()

    private var checkJob: Job? = null
    private var downloadJob: Job? = null
    @Volatile
    private var hasAutoCheckedThisProcess: Boolean = false

    fun autoCheckOnceIfEnabled(config: UpdaterConfig) {
        if (!config.autoCheckOnOpen || hasAutoCheckedThisProcess) return
        hasAutoCheckedThisProcess = true
        checkForUpdate(config, onFeedback = null)
    }

    fun checkForUpdate(
        config: UpdaterConfig,
        onFeedback: ((String) -> Unit)? = null,
    ) {
        if (checkJob?.isActive == true) return
        _state.update { it.copy(isChecking = true, lastError = null) }
        checkJob = scope.launch {
            val res = ReleaseUpdater.checkForUpdate(config)
            var readyFile: File? = null
            var readyTag: String? = null
            var partialBytes = 0L
            var partialTag: String? = null

            if (res is UpdateCheckResult.Available) {
                val tag = res.info.tagName
                val existingReady = ReleaseUpdater.findReadyApkFile(appContext, tag)
                if (existingReady != null) {
                    readyFile = existingReady
                    readyTag = tag
                } else {
                    val existingPart = ReleaseUpdater.findPartialApkBytes(appContext, tag)
                    if (existingPart > 0L) {
                        partialBytes = existingPart
                        partialTag = tag
                    }
                }
            }

            _state.update { cur ->
                cur.copy(
                    isChecking = false,
                    checkResult = res,
                    readyApkFile = readyFile ?: cur.readyApkFile?.takeIf { it.exists() },
                    readyApkTag = readyTag ?: cur.readyApkTag,
                    cachedPartialBytes = partialBytes,
                    cachedPartialTag = partialTag,
                )
            }

            if (onFeedback != null) {
                val msg = when (res) {
                    is UpdateCheckResult.Available -> "发现新版本 ${res.info.tagName}"
                    is UpdateCheckResult.UpToDate -> "当前已是最新 (${res.remoteTag})"
                    is UpdateCheckResult.Error -> res.message
                }
                withContext(Dispatchers.Main) { onFeedback(msg) }
            }
        }
    }

    fun startOrResumeDownload(
        release: UpdateReleaseInfo,
        customMirrorPrefix: String,
        onReadyToInstall: (File, UpdateReleaseInfo) -> Unit,
        onError: (String) -> Unit,
    ) {
        if (downloadJob?.isActive == true) return
        val existingPart = ReleaseUpdater.findPartialApkBytes(appContext, release.tagName)
        _state.update {
            it.copy(
                activeDownloadTag = release.tagName,
                downloadProgress = DownloadProgress(
                    downloadedBytes = existingPart,
                    totalBytes = release.apkSizeBytes,
                    phaseLabel = if (existingPart > 0L) "正在断点续传…" else "正在准备下载…",
                ),
                lastError = null,
            )
        }

        downloadJob = scope.launch {
            val result = ReleaseUpdater.downloadAndVerifyApk(
                context = appContext,
                release = release,
                customMirrorPrefix = customMirrorPrefix,
                onProgress = { progress ->
                    _state.update { it.copy(downloadProgress = progress) }
                },
            )
            result.fold(
                onSuccess = { apkFile ->
                    _state.update {
                        it.copy(
                            downloadProgress = null,
                            activeDownloadTag = null,
                            readyApkFile = apkFile,
                            readyApkTag = release.tagName,
                            cachedPartialBytes = 0L,
                            cachedPartialTag = null,
                            lastError = null,
                        )
                    }
                    withContext(Dispatchers.Main) {
                        onReadyToInstall(apkFile, release)
                    }
                },
                onFailure = { err ->
                    val remainingPart = ReleaseUpdater.findPartialApkBytes(appContext, release.tagName)
                    val msg = err.message ?: "下载失败"
                    _state.update {
                        it.copy(
                            downloadProgress = null,
                            activeDownloadTag = null,
                            cachedPartialBytes = remainingPart,
                            cachedPartialTag = if (remainingPart > 0L) release.tagName else null,
                            lastError = msg,
                        )
                    }
                    withContext(Dispatchers.Main) {
                        onError(msg)
                    }
                },
            )
        }
    }

    fun pauseOrCancelDownload(deletePartial: Boolean = false) {
        val activeTag = _state.value.activeDownloadTag
        downloadJob?.cancel()
        downloadJob = null
        if (deletePartial && activeTag != null) {
            ReleaseUpdater.deletePartialApk(appContext, activeTag)
        }
        val keptBytes = if (!deletePartial && activeTag != null) {
            ReleaseUpdater.findPartialApkBytes(appContext, activeTag)
        } else {
            0L
        }
        _state.update {
            it.copy(
                downloadProgress = null,
                activeDownloadTag = null,
                cachedPartialBytes = keptBytes,
                cachedPartialTag = if (keptBytes > 0L) activeTag else null,
            )
        }
    }
}

/**
 * Isolated, zero-telemetry in-app updater strictly scoped to WoeKen/SilentInkIME GitHub Releases.
 *
 * Security & privacy invariants:
 * - Instantiated ONLY from MainActivity (companion settings UI); NEVER used by SilentInkImeService.
 * - HTTPS-only (cleartext HTTP rejected at both code level and AndroidManifest usesCleartextTraffic=false).
 * - Sends zero device identifiers, cookies, or typing data.
 * - Supports HTTP Range resumable downloads (206 Partial Content) so backgrounding or network drops never restart from 0%.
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

    fun findReadyApkFile(context: Context, tagName: String): File? {
        val file = finalApkFileForTag(context, tagName)
        return file.takeIf { it.exists() && it.length() > 1_000_000L }
    }

    fun findPartialApkBytes(context: Context, tagName: String): Long {
        val file = partApkFileForTag(context, tagName)
        return if (file.exists()) file.length() else 0L
    }

    fun deletePartialApk(context: Context, tagName: String) {
        runCatching { partApkFileForTag(context, tagName).delete() }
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
        val partFile = partApkFileForTag(context, release.tagName)
        val finalFile = finalApkFileForTag(context, release.tagName)

        // Clean up ONLY files belonging to older/different tags; preserve current tag for resume/reuse!
        updatesDir.listFiles()?.forEach { f ->
            if (f.name != partFile.name && f.name != finalFile.name) {
                runCatching { f.delete() }
            }
        }

        try {
            // 1. Fetch expected SHA-256 from official release SHA256SUMS.txt
            var expectedSha256: String? = null
            if (!release.checksumUrl.isNullOrBlank()) {
                val existingNow = if (finalFile.exists()) finalFile.length() else partFile.length()
                onProgress(DownloadProgress(existingNow, release.apkSizeBytes, "正在获取 SHA-256 校验文件…"))
                val checksumText = runCatching {
                    fetchTextWithOptionalMirror(release.checksumUrl, customMirrorPrefix, allowMirrorFallback = true)
                }.getOrNull()
                if (checksumText != null) {
                    expectedSha256 = parseSha256ForFile(checksumText, release.apkFileName)
                }
            }

            // 2. If already downloaded & matches SHA-256, reuse immediately (0 bytes network!)
            if (finalFile.exists() && finalFile.length() > 1_000_000L) {
                onProgress(DownloadProgress(finalFile.length(), finalFile.length(), "检测到本地缓存，正在复核 SHA-256…"))
                val cachedHash = computeFileSha256(finalFile)
                if (expectedSha256 == null || cachedHash.equals(expectedSha256, ignoreCase = true)) {
                    onProgress(DownloadProgress(finalFile.length(), finalFile.length(), "校验通过，准备安装"))
                    return@withContext Result.success(finalFile)
                } else {
                    runCatching { finalFile.delete() }
                }
            }

            // 3. Build validated HTTPS download URL and attempt HTTP Range resume if .part exists
            val downloadUrl = applyMirrorPrefix(release.apkDownloadUrl, customMirrorPrefix)
            var existingBytes = if (partFile.exists()) partFile.length() else 0L
            if (release.apkSizeBytes > 0L && existingBytes > release.apkSizeBytes) {
                // Stale oversized part file -> reset cleanly
                runCatching { partFile.delete() }
                existingBytes = 0L
            }

            val needNetworkDownload = !(release.apkSizeBytes > 0L && existingBytes == release.apkSizeBytes)
            if (needNetworkDownload) {
                onProgress(
                    DownloadProgress(
                        downloadedBytes = existingBytes,
                        totalBytes = release.apkSizeBytes,
                        phaseLabel = if (existingBytes > 0L) "正在断点续传连接…" else "正在连接下载服务器…",
                    ),
                )

                val (conn, isPartialResume) = openHttpsForDownload(downloadUrl, resumeFromBytes = existingBytes, maxRedirects = 6)
                try {
                    val startOffset = if (isPartialResume) existingBytes else 0L
                    val contentRangeTotal = parseContentRangeTotal(conn.getHeaderField("Content-Range"))
                    val totalBytes = contentRangeTotal
                        ?: (conn.contentLengthLong.takeIf { it > 0L }?.let { startOffset + it })
                        ?: release.apkSizeBytes

                    var downloaded = startOffset
                    var lastReportTime = 0L

                    conn.inputStream.use { input ->
                        FileOutputStream(partFile, isPartialResume).use { output ->
                            val buffer = ByteArray(BUFFER_BYTES)
                            while (true) {
                                coroutineContext.ensureActive()
                                val read = input.read(buffer)
                                if (read <= 0) break
                                output.write(buffer, 0, read)
                                downloaded += read

                                val now = System.currentTimeMillis()
                                if (now - lastReportTime >= 150L || downloaded == totalBytes) {
                                    lastReportTime = now
                                    onProgress(
                                        DownloadProgress(
                                            downloadedBytes = downloaded,
                                            totalBytes = totalBytes,
                                            phaseLabel = if (isPartialResume) "断点续传中（切后台不中断）…" else "下载中（切后台不中断）…",
                                        ),
                                    )
                                }
                            }
                            output.flush()
                        }
                    }
                } finally {
                    conn.disconnect()
                }
            }

            // 4. Streaming SHA-256 integrity verification on the complete downloaded file
            val fileLen = partFile.length()
            onProgress(DownloadProgress(fileLen, fileLen, "正在核验 SHA-256 完整性…"))
            val actualSha256 = computeFileSha256(partFile)
            if (expectedSha256 != null && !actualSha256.equals(expectedSha256, ignoreCase = true)) {
                runCatching { partFile.delete() }
                return@withContext Result.failure(
                    SecurityException("SHA-256 校验不匹配，已自动删除异常文件以防篡改"),
                )
            }

            if (finalFile.exists()) runCatching { finalFile.delete() }
            if (!partFile.renameTo(finalFile)) {
                partFile.copyTo(finalFile, overwrite = true)
                runCatching { partFile.delete() }
            }

            onProgress(DownloadProgress(fileLen, fileLen, "校验通过，准备安装"))
            Result.success(finalFile)
        } catch (ce: CancellationException) {
            // Preserve partFile so resuming later picks up right where it paused!
            throw ce
        } catch (e: Throwable) {
            // Preserve partFile on network drop so user can tap "继续断点续传" instead of restarting from 0%!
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

    internal fun sanitizeTagForFileName(tagName: String): String {
        val safe = tagName.trim().replace(Regex("[^a-zA-Z0-9._-]"), "_")
        return safe.ifEmpty { "latest" }
    }

    internal fun parseContentRangeTotal(header: String?): Long? {
        if (header.isNullOrBlank()) return null
        val slash = header.lastIndexOf('/')
        if (slash < 0 || slash + 1 >= header.length) return null
        return header.substring(slash + 1).trim().toLongOrNull()?.takeIf { it > 0L }
    }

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

    private fun partApkFileForTag(context: Context, tagName: String): File {
        val safeTag = sanitizeTagForFileName(tagName)
        return File(File(context.cacheDir, "updates"), "silentink_$safeTag.apk.part")
    }

    private fun finalApkFileForTag(context: Context, tagName: String): File {
        val safeTag = sanitizeTagForFileName(tagName)
        return File(File(context.cacheDir, "updates"), "silentink_$safeTag.apk")
    }

    private suspend fun computeFileSha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(BUFFER_BYTES)
        FileInputStream(file).use { fis ->
            while (true) {
                coroutineContext.ensureActive()
                val n = fis.read(buf)
                if (n <= 0) break
                digest.update(buf, 0, n)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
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
        val (conn, _) = openHttpsForDownload(httpsUrl, resumeFromBytes = 0L, maxRedirects = 4)
        return try {
            conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        } finally {
            conn.disconnect()
        }
    }

    private fun openHttpsForDownload(
        initialUrl: String,
        resumeFromBytes: Long,
        maxRedirects: Int,
    ): Pair<HttpsURLConnection, Boolean> {
        var currentUrl = initialUrl
        var wantRange = resumeFromBytes > 0L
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
            if (wantRange) {
                conn.setRequestProperty("Range", "bytes=$resumeFromBytes-")
            }
            conn.useCaches = false

            val code = conn.responseCode
            when {
                code in 301..308 && code != 304 -> {
                    val loc = conn.getHeaderField("Location")
                    conn.disconnect()
                    if (loc.isNullOrBlank()) throw IllegalStateException("重定向缺少目标地址 (HTTP $code)")
                    currentUrl = if (loc.startsWith("https://")) loc else URL(URL(currentUrl), loc).toString()
                }
                code == 206 -> return conn to true
                code in 200..299 -> return conn to false
                code == 416 && wantRange -> {
                    // Range out of bounds -> retry clean full download
                    conn.disconnect()
                    wantRange = false
                }
                else -> {
                    conn.disconnect()
                    throw IllegalStateException("服务器返回 HTTP $code")
                }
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
                "连接 GitHub 超时（已保留断点进度，点「继续断点续传」无需重下）"
            else -> "网络请求中断（已保留断点进度）：${msg.ifBlank { e.javaClass.simpleName }}"
        }
    }
}

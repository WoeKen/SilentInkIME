package io.silentink.ime.rime

import android.content.Context
import android.net.Uri
import io.silentink.ime.privacy.DataShredder
import java.io.File
import java.io.FileOutputStream
import java.util.zip.ZipInputStream

data class DictionaryInventory(
    val bundledSchemasCount: Int,
    val customImportedFiles: List<String>,
    val hasNgramModel: Boolean,
    val totalDictBytes: Long,
)

/**
 * Manages offline Rime dictionaries, custom user schemas, and optional N-gram models.
 * Uses Android SAF (ContentResolver InputStream) for imports — zero external storage permission required.
 * Stores all data strictly under noBackupFilesDir to prevent cloud backup exfiltration.
 */
class LocalAssetManager(private val context: Context) {

    val sharedDataDir: File = File(context.noBackupFilesDir, "rime_shared").apply { mkdirs() }
    val persistentUserDir: File = File(context.noBackupFilesDir, "rime_user").apply { mkdirs() }
    val ephemeralIncognitoDir: File = File(context.cacheDir, "rime_incognito_tmp").apply { mkdirs() }
    val customImportsDir: File = File(sharedDataDir, "custom_imports").apply { mkdirs() }

    /**
     * Copies bundled All-in-One assets/rime/ into sharedDataDir if not yet unpacked.
     */
    fun ensureBundledAssetsExtracted() {
        val marker = File(sharedDataDir, ".assets_v1_ready")
        if (marker.exists()) return
        runCatching {
            copyAssetTree("rime", sharedDataDir)
            marker.writeText("ok")
        }
    }

    /**
     * Imports a local user dictionary or Rime schema file (.yaml, .dict.yaml, .txt, .gram, .zip)
     * via Storage Access Framework URI without needing network or broad storage permissions.
     */
    fun importLocalFile(uri: Uri, displayName: String): Result<String> = runCatching {
        val safeName = displayName.replace(Regex("[^a-zA-Z0-9._-]"), "_")
        val resolver = context.contentResolver
        if (safeName.endsWith(".zip", ignoreCase = true)) {
            var count = 0
            resolver.openInputStream(uri)?.use { raw ->
                ZipInputStream(raw).use { zis ->
                    var entry = zis.nextEntry
                    while (entry != null) {
                        if (!entry.isDirectory) {
                            val cleanName = File(entry.name).name
                            if (isAllowedDictExtension(cleanName)) {
                                val outFile = File(customImportsDir, cleanName)
                                FileOutputStream(outFile).use { fos -> zis.copyTo(fos) }
                                count++
                            }
                        }
                        zis.closeEntry()
                        entry = zis.nextEntry
                    }
                }
            } ?: error("无法读取所选压缩包")
            "已离线导入方案包（共 $count 个词库/配置文件）"
        } else {
            require(isAllowedDictExtension(safeName)) {
                "仅支持 .yaml / .dict.yaml / .txt / .gram / .zip 格式的本地离线词库"
            }
            val outFile = File(customImportsDir, safeName)
            resolver.openInputStream(uri)?.use { input ->
                FileOutputStream(outFile).use { output -> input.copyTo(output) }
            } ?: error("无法打开所选本地文件")
            "已离线导入词库：$safeName"
        }
    }

    fun inspectInventory(): DictionaryInventory {
        val allFiles = sharedDataDir.walkTopDown().filter { it.isFile }.toList()
        val schemas = allFiles.count { it.name.endsWith(".schema.yaml") }
        val customFiles = customImportsDir.listFiles()?.map { it.name }?.sorted().orEmpty()
        val hasGram = allFiles.any { it.name.endsWith(".gram") }
        val bytes = allFiles.sumOf { it.length() }
        return DictionaryInventory(
            bundledSchemasCount = schemas,
            customImportedFiles = customFiles,
            hasNgramModel = hasGram,
            totalDictBytes = bytes,
        )
    }

    fun shredIncognitoWorkspace() {
        DataShredder.shredDirectory(ephemeralIncognitoDir)
        ephemeralIncognitoDir.mkdirs()
    }

    fun shredLearnedUserDb() {
        persistentUserDir.listFiles()?.forEach { file ->
            if (file.name.endsWith(".userdb") || file.name.endsWith(".userdb.txt") || file.name.endsWith(".ldb")) {
                DataShredder.shredFile(file)
            }
        }
        shredIncognitoWorkspace()
    }

    private fun isAllowedDictExtension(name: String): Boolean {
        val lower = name.lowercase()
        return lower.endsWith(".yaml") ||
            lower.endsWith(".txt") ||
            lower.endsWith(".gram") ||
            lower.endsWith(".bin")
    }

    private fun copyAssetTree(assetPath: String, targetDir: File) {
        val children = context.assets.list(assetPath).orEmpty()
        if (children.isEmpty()) {
            // Single asset file
            context.assets.open(assetPath).use { input ->
                FileOutputStream(targetDir).use { output -> input.copyTo(output) }
            }
        } else {
            targetDir.mkdirs()
            for (child in children) {
                if (child == ".gitkeep") continue
                copyAssetTree("$assetPath/$child", File(targetDir, child))
            }
        }
    }
}

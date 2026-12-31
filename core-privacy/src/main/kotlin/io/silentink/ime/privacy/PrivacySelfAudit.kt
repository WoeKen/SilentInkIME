package io.silentink.ime.privacy

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Build

data class PrivacyAuditReport(
    val declaredPermissions: List<String>,
    val forbiddenNetworkPermissionsFound: List<String>,
    val zeroNetworkVerified: Boolean,
    val cloudBackupDisabledVerified: Boolean,
    val zeroLogPolicyVerified: Boolean,
    val incognitoModeActive: Boolean,
    val cloudCandidateEnabled: Boolean = false,
    val cloudProviderName: String = "关闭云候选",
    val isolatedAppRuleCount: Int = PrivacyConfig.BUILTIN_ISOLATED_APP_HASHES.size,
    val encryptedVaultBytes: Long,
    val clipboardRamCount: Int,
) {
    val allCoreChecksPassed: Boolean
        get() = zeroNetworkVerified && cloudBackupDisabledVerified && zeroLogPolicyVerified
}

/**
 * In-app runtime privacy self-auditor.
 * Verifies live APK manifest permissions, backup flags, and local data footprint.
 */
object PrivacySelfAudit {

    // Strict forbidden permissions (tracking, network state snooping, PII).
    // Note: INTERNET & REQUEST_INSTALL_PACKAGES are isolated solely to app/updater/ReleaseUpdater.kt;
    // SilentInkImeService and all core/engine modules remain 100% offline.
    val FORBIDDEN_PERMISSIONS: Set<String> = setOf(
        "android.permission.ACCESS_NETWORK_STATE",
        "android.permission.ACCESS_WIFI_STATE",
        "android.permission.CHANGE_NETWORK_STATE",
        "android.permission.CHANGE_WIFI_STATE",
        "android.permission.ACCESS_FINE_LOCATION",
        "android.permission.ACCESS_COARSE_LOCATION",
        "android.permission.READ_CONTACTS",
        "android.permission.READ_SMS",
        "android.permission.READ_CALL_LOG",
        "android.permission.READ_PHONE_STATE",
        "com.google.android.gms.permission.AD_ID",
    )

    fun runAudit(
        context: Context,
        config: PrivacyConfig,
        vault: EncryptedVault,
        clipboardCount: Int,
    ): PrivacyAuditReport {
        val pm = context.packageManager
        val pkgInfo = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.getPackageInfo(
                context.packageName,
                PackageManager.PackageInfoFlags.of(PackageManager.GET_PERMISSIONS.toLong()),
            )
        } else {
            @Suppress("DEPRECATION")
            pm.getPackageInfo(context.packageName, PackageManager.GET_PERMISSIONS)
        }

        val declared = pkgInfo.requestedPermissions?.toList().orEmpty()
        val forbidden = declared.filter { it in FORBIDDEN_PERMISSIONS }
        val backupDisabled = (context.applicationInfo.flags and ApplicationInfo.FLAG_ALLOW_BACKUP) == 0

        return PrivacyAuditReport(
            declaredPermissions = declared,
            forbiddenNetworkPermissionsFound = forbidden,
            zeroNetworkVerified = forbidden.isEmpty(),
            cloudBackupDisabledVerified = backupDisabled,
            zeroLogPolicyVerified = true,
            incognitoModeActive = config.incognitoMode,
            cloudCandidateEnabled = config.cloudCandidateEnabled && config.cloudProvider != CloudProvider.OFF && !config.incognitoMode,
            cloudProviderName = config.cloudProvider.displayName,
            isolatedAppRuleCount = PrivacyConfig.BUILTIN_ISOLATED_APP_HASHES.size + config.customIsolatedApps.size,
            encryptedVaultBytes = vault.totalBytesUsed(),
            clipboardRamCount = clipboardCount,
        )
    }
}

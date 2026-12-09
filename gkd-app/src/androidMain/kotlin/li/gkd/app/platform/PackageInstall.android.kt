package li.gkd.app.platform

import android.Manifest
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.os.ParcelFileDescriptor
import android.os.Process
import androidx.core.content.IntentCompat
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import li.gkd.aidl.IInstallResultListener
import li.gkd.app.META
import li.gkd.app.app
import li.gkd.app.priv.PrivilegeOwnerLifecycle
import li.gkd.app.priv.privilegeContextFlow
import li.gkd.app.resources.*
import li.gkd.app.ui.platform.UiHost
import li.gkd.app.util.AndroidTarget
import org.jetbrains.compose.resources.getString
import priv.kit.core.Privilege

actual fun privilegedPackageInstallCapability(): Flow<PackageInstallCapability> =
    privilegeContextFlow
        .map { context ->
            try {
                if (context != null && hasInstallPermission()) PackageInstallCapability.Available
                else PackageInstallCapability.Unavailable
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                PackageInstallCapability.Failure(e)
            }
        }
        .flowOn(Dispatchers.IO)

private fun hasInstallPermission() =
    Privilege.checkServerPermission(Manifest.permission.INSTALL_PACKAGES) ==
        PackageManager.PERMISSION_GRANTED

private fun systemAppMarketPackage(): String? {
    val manager = app.packageManager
    val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_APP_MARKET)
    val candidates =
        manager
            .queryIntentActivities(intent, 0)
            .mapNotNull { result ->
                val activity = result.activityInfo
                val info = activity.applicationInfo
                activity.packageName.takeIf {
                    activity.enabled &&
                        activity.exported &&
                        info.enabled &&
                        info.flags and
                            (ApplicationInfo.FLAG_SYSTEM or
                                ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0
                }
            }
            .toSet()
    if (candidates.size <= 1) return candidates.singleOrNull()
    // Resolve the user's default only if it is one of the preinstalled market candidates.
    return manager
        .resolveActivity(intent, PackageManager.MATCH_DEFAULT_ONLY)
        ?.activityInfo
        ?.packageName
        ?.takeIf { it in candidates }
}

actual suspend fun installPackagePrivileged(
    file: File,
    versionName: String,
    host: UiHost,
): PlatformResult<Unit> =
    withContext(Dispatchers.IO) {
        val context =
            privilegeContextFlow.value
                ?: throw IOException(
                    getString(Res.string.update_install_failed),
                    IllegalStateException("Privilege service is not connected"),
                )
        if (!hasInstallPermission()) {
            throw IOException(
                getString(Res.string.update_install_failed),
                SecurityException("Privilege service lacks INSTALL_PACKAGES permission"),
            )
        }
        val archive = app.packageManager.getPackageArchiveInfo(file.absolutePath, 0)
        // 按版本名校验：GitHub 源的 versionCode 由 tag 合成，与 APK 实际 code 不同量级
        require(
            archive?.packageName == META.appId &&
                archive.versionName == versionName,
        ) {
            getString(Res.string.update_install_invalid_apk)
        }
        val uid = context.serverInfo.uid
        val isRootOrShell = uid == 0 || uid == Process.SHELL_UID
        val marketPackage = systemAppMarketPackage()
        val installerPackage =
            if (isRootOrShell) {
                "com.android.shell"
            } else {
                requireNotNull(app.packageManager.getPackagesForUid(uid)?.firstOrNull())
            }
        // Android 8 has no separate installer field; only root/shell may supply another package.
        val sessionInstallerPackage =
            if (!AndroidTarget.P && isRootOrShell) {
                marketPackage ?: installerPackage
            } else {
                installerPackage
            }
        var restartPrepared = false
        val results = Channel<Intent>(Channel.UNLIMITED)
        try {
            ensureActive()
            PrivilegeOwnerLifecycle.setUpdateInstallationActive(true)
            restartPrepared = true
            // 在特权服务端直接获取 IPackageInstaller 并写入 session，避免经 PrivilegeBinderForwarder
            // 跨进程回传系统 Binder 句柄在 Android 17 上返回 null 导致 NPE。
            ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { apkFd ->
                context.installPackage(
                    apkFd = apkFd,
                    apkSize = file.length(),
                    packageName = META.appId,
                    installerPackage = installerPackage,
                    sessionInstallerPackage = sessionInstallerPackage,
                    marketPackage = marketPackage,
                    listener =
                        object : IInstallResultListener.Stub() {
                            override fun onResult(result: Intent) {
                                results.trySend(result)
                            }
                        },
                )
            }
            while (true) {
                val result = results.receive()
                val status =
                    result.getIntExtra(
                        PackageInstaller.EXTRA_STATUS,
                        PackageInstaller.STATUS_FAILURE,
                    )
                when (status) {
                    PackageInstaller.STATUS_SUCCESS ->
                        return@withContext PlatformResult.Success(Unit)
                    PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                        val intent =
                            requireNotNull(
                                IntentCompat.getParcelableExtra(
                                    result,
                                    Intent.EXTRA_INTENT,
                                    Intent::class.java,
                                ),
                            )
                        withContext(Dispatchers.Main) {
                            host.startActivity(intent)
                        }
                    }
                    else ->
                        throw IOException(
                            result.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)?.takeIf {
                                it.isNotBlank()
                            }
                                ?: getString(
                                    Res.string.update_install_failed_status,
                                    status.toString(),
                                ),
                        )
                }
            }
            @Suppress("UNREACHABLE_CODE") error("Installation result loop exited")
        } finally {
            results.close()
            if (restartPrepared) PrivilegeOwnerLifecycle.setUpdateInstallationActive(false)
        }
    }

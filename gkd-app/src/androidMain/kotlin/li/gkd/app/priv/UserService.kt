@file:Suppress("CAST_NEVER_SUCCEEDS")

package li.gkd.app.priv

import android.content.Context
import android.content.Intent
import android.content.IntentSender
import android.content.pm.IPackageManager
import android.content.pm.PackageInstaller
import android.content.pm.PackageInstallerSessionHidden
import android.content.pm.PackageInstallerSessionParamsHidden
import android.content.pm.PackageManagerHidden
import android.graphics.Bitmap
import android.graphics.Rect
import android.os.Binder
import android.os.ParcelFileDescriptor
import android.os.ServiceManager
import android.os.ServiceSpecificException
import android.view.accessibility.IAccessibilityManager
import androidx.annotation.Keep
import li.gkd.aidl.IInstallResultListener
import li.gkd.aidl.ISystemSurfaceListener
import li.gkd.aidl.IUserService
import li.gkd.app.util.AndroidTarget

private const val SCREENSHOT_ERROR_CODE = 1
private const val SYSTEM_SURFACE_LISTENER_ERROR_CODE = 2
private const val INSTALL_RESULT_SENDER_ERROR_CODE = 3
private const val WINDOW_PACKAGE_ERROR_CODE = 4
private const val INSTALL_PACKAGE_ERROR_CODE = 5
private const val MAX_SCREENSHOT_ERROR_LENGTH = 16_384

@Keep
class UserService : IUserService.Stub() {
    private var systemSurfaceListener: PrivilegedSystemSurfaceListener? = null
    private val accessibilityManager by lazy {
        IAccessibilityManager.Stub.asInterface(
            requireNotNull(ServiceManager.getService(Context.ACCESSIBILITY_SERVICE)),
        )
    }

    @Synchronized
    override fun setSystemSurfaceListener(listener: ISystemSurfaceListener?) {
        try {
            systemSurfaceListener?.close()
            systemSurfaceListener = null
            if (listener != null && android.os.Build.VERSION.SDK_INT >= 34) {
                val next = PrivilegedSystemSurfaceListener(listener)
                systemSurfaceListener = next
                next.start()
            }
        } catch (e: Throwable) {
            throw ServiceSpecificException(
                SYSTEM_SURFACE_LISTENER_ERROR_CODE,
                e.stackTraceToString().take(MAX_SCREENSHOT_ERROR_LENGTH),
            )
        }
    }

    override fun takeScreenshot(crop: Rect, rotation: Int): Bitmap? {
        return try {
            CompatScreenshot.captureBySurfaceControl(crop, rotation)
        } catch (e: Throwable) {
            throw ServiceSpecificException(
                SCREENSHOT_ERROR_CODE,
                e.stackTraceToString().take(MAX_SCREENSHOT_ERROR_LENGTH),
            )
        }
    }

    override fun destroy() = setSystemSurfaceListener(null)

    override fun getAccessibilityWindowPackage(windowId: Int, userId: Int): String? {
        return try {
            val listener = synchronized(this) { systemSurfaceListener } ?: return null
            val token = accessibilityManager.getWindowToken(windowId, userId) ?: return null
            listener.windowPackage(token)
        } catch (e: Throwable) {
            if (e is VirtualMachineError || e is ThreadDeath) throw e
            throw ServiceSpecificException(
                WINDOW_PACKAGE_ERROR_CODE,
                e.stackTraceToString().take(MAX_SCREENSHOT_ERROR_LENGTH),
            )
        }
    }

    override fun createInstallResultSender(
        launchIntent: Intent,
        callingPackage: String,
        userId: Int,
        listener: IInstallResultListener,
    ): IntentSender =
        try {
            InstallRestartReceiver(launchIntent, callingPackage, userId, listener).intentSender()
        } catch (e: Throwable) {
            throw ServiceSpecificException(
                INSTALL_RESULT_SENDER_ERROR_CODE,
                e.stackTraceToString().take(MAX_SCREENSHOT_ERROR_LENGTH),
            )
        }

    override fun installPackage(
        apkFd: ParcelFileDescriptor,
        apkSize: Long,
        packageName: String,
        installerPackage: String,
        sessionInstallerPackage: String,
        marketPackage: String?,
        userId: Int,
        launchIntent: Intent,
        listener: IInstallResultListener,
    ) {
        val identity = Binder.clearCallingIdentity()
        try {
            val packageManager =
                IPackageManager.Stub.asInterface(
                    requireNotNull(ServiceManager.getService("package")) {
                        "ServiceManager.getService(package) returned null"
                    },
                )
            val installer =
                requireNotNull(packageManager.packageInstaller) {
                    "IPackageManager.getPackageInstaller() returned null"
                }
            val params =
                PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
                    .apply {
                        setAppPackageName(packageName)
                        setSize(apkSize)
                        val hidden = this as PackageInstallerSessionParamsHidden
                        hidden.installFlags =
                            hidden.installFlags or PackageManagerHidden.INSTALL_REPLACE_EXISTING
                        if (AndroidTarget.P) hidden.installerPackageName = marketPackage
                        if (AndroidTarget.S) {
                            setRequireUserAction(
                                PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED,
                            )
                        }
                    }
            val sessionId =
                if (AndroidTarget.S) {
                    installer.createSession(params, sessionInstallerPackage, null, userId)
                } else {
                    installer.createSession(params, sessionInstallerPackage, userId)
                }
            var committed = false
            try {
                val sessionBinder =
                    requireNotNull(installer.openSession(sessionId)) {
                        "IPackageInstaller.openSession($sessionId) returned null"
                    }
                (PackageInstallerSessionHidden(sessionBinder) as PackageInstaller.Session).use {
                    session ->
                    session.openWrite("base.apk", 0, apkSize).use { output ->
                        ParcelFileDescriptor.AutoCloseInputStream(apkFd).use { input ->
                            val buffer = ByteArray(64 * 1024)
                            while (true) {
                                val count = input.read(buffer)
                                if (count < 0) break
                                output.write(buffer, 0, count)
                            }
                        }
                        session.fsync(output)
                    }
                    val receiver =
                        InstallRestartReceiver(launchIntent, installerPackage, userId, listener)
                            .intentSender()
                    session.commit(receiver)
                    committed = true
                }
            } catch (e: Throwable) {
                if (!committed) {
                    try {
                        installer.abandonSession(sessionId)
                    } catch (cleanup: Exception) {
                        e.addSuppressed(cleanup)
                    }
                }
                throw e
            }
        } catch (e: Throwable) {
            if (e is VirtualMachineError || e is ThreadDeath) throw e
            throw ServiceSpecificException(
                INSTALL_PACKAGE_ERROR_CODE,
                e.stackTraceToString().take(MAX_SCREENSHOT_ERROR_LENGTH),
            )
        } finally {
            try {
                apkFd.close()
            } catch (_: Throwable) {
            }
            Binder.restoreCallingIdentity(identity)
        }
    }
}

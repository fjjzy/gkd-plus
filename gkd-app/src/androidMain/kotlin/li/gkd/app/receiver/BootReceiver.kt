package li.gkd.app.receiver

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import li.gkd.app.appScope
import li.gkd.app.logging.LogUtils
import li.gkd.app.permission.PermissionStates
import li.gkd.app.service.A11yService
import li.gkd.app.service.StatusService
import li.gkd.app.service.fixRestartAutomatorServiceNow
import li.gkd.app.settings.SettingsRepository
import li.gkd.app.util.launchLogged

private const val ACTION_QUICKBOOT_POWERON = "android.intent.action.QUICKBOOT_POWERON"
private val BOOT_RETRY_DELAY = 1500.milliseconds

/**
 * 统一的开机恢复入口（同时覆盖 BOOT_COMPLETED 与 QUICKBOOT_POWERON）。
 * 通过 goAsync 保持广播窗口，并经由 withServiceControl 串行执行，避免与服务启停并发覆盖
 * ENABLED_ACCESSIBILITY_SERVICES，且保证写入 ACCESSIBILITY_ENABLED=1。
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED &&
            intent.action != ACTION_QUICKBOOT_POWERON
        ) {
            return
        }
        val pendingResult = goAsync()
        appScope.launchLogged(Dispatchers.IO) {
            try {
                StatusService.autoStart()
                fixRestartAutomatorServiceNow()
                val current = SettingsRepository.settings.value
                if (
                    current.enableAutomator &&
                        current.useA11y &&
                        !A11yService.isRunning.value &&
                        PermissionStates.writeSecureSettings.updateAndGet()
                ) {
                    // 部分 ROM 刚发出 BOOT_COMPLETED 时无障碍管理器尚未就绪，延迟补试一次
                    delay(BOOT_RETRY_DELAY)
                    if (!A11yService.isRunning.value) {
                        fixRestartAutomatorServiceNow()
                    }
                }
                LogUtils.d("BootReceiver completed: running=${A11yService.isRunning.value}")
            } catch (e: Throwable) {
                LogUtils.d("BootReceiver failed", e)
            } finally {
                pendingResult.finish()
            }
        }
    }
}

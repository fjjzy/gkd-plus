package li.gkd.app.service

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.isActive
import li.gkd.app.appScope
import li.gkd.app.logging.LogUtils
import li.gkd.app.matching.AndroidAutomationSessions
import li.gkd.app.matching.action.performActionBack
import li.gkd.app.matching.action.performActionCollapseShade
import li.gkd.app.resources.*
import li.gkd.app.snapshot.SnapshotCaptureHost
import li.gkd.app.ui.share.launchUi
import li.gkd.app.util.Constants
import li.gkd.app.util.ToastUtils

private const val SHADE_COLLAPSE_SETTLE_DELAY_MS = 350L

class SnapshotTileService : BaseTileService() {
    override val activeFlow = flowOf(false)

    override fun onTileClick() {
        val collapsedByTile = collapseShadeViaTile()
        execSnapshot(collapsedByTile)
    }
}

private fun execSnapshot(collapsedByTile: Boolean) {
    LogUtils.i("SnapshotTileService::onClick collapsedByTile=$collapsedByTile")
    val service = AndroidAutomationSessions.service
    if (service == null) {
        appScope.launchUi(Dispatchers.IO) {
            if (!collapsedByTile) {
                performActionCollapseShade()
            }
            ToastUtils.show(Res.string.service_not_connected.getSync(), forced = true)
        }
        return
    }
    appScope.launchUi(Dispatchers.IO) {
        val oldAppId = AndroidAutomationSessions.getRoot(service)?.packageName?.toString()

        if (oldAppId == null) {
            if (!collapsedByTile) {
                performActionCollapseShade()
            }
            ToastUtils.show(Res.string.snapshot_root_node_failed.getSync(), forced = true)
            return@launchUi
        }

        // 若点磁贴瞬间已被系统 UI 过滤导致 oldAppId 不是 SystemUI，至少等控制中心收起动画完成再截图
        if (oldAppId != Constants.systemUiAppId) {
            if (!collapsedByTile) {
                performActionCollapseShade()
            }
            delay(SHADE_COLLAPSE_SETTLE_DELAY_MS)
            LogUtils.i("SnapshotTileService::eventExecutor.execute (direct)")
            SnapshotCaptureHost.capture(forcedCropStatusBar = true)
            return@launchUi
        }

        val startTime = System.currentTimeMillis()
        fun timeout(): Boolean {
            return System.currentTimeMillis() - startTime > 3000L
        }

        var ok = false
        var fallbackAttempt = 0
        while (isActive) {
            val latestAppId = AndroidAutomationSessions.getRoot(service)?.packageName?.toString()
            if (latestAppId == null) {
                // https://github.com/gkd-kit/gkd/issues/713
                delay(250)
                if (timeout()) {
                    ToastUtils.show(Res.string.snapshot_app_a11y_missing.getSync(), forced = true)
                    break
                }
            } else if (latestAppId != oldAppId && latestAppId != Constants.systemUiAppId) {
                ok = true
                // 根节点切回目标应用通常早于控制中心上滑/模糊退场动画，等待画面稳定后再截屏
                delay(SHADE_COLLAPSE_SETTLE_DELAY_MS)
                LogUtils.i("SnapshotTileService::eventExecutor.execute")
                SnapshotCaptureHost.capture(forcedCropStatusBar = true)
                break
            } else {
                // 首次优先等待 startActivityAndCollapse 生效；若仍停留在控制中心，依次尝试系统收起与返回键
                when (fallbackAttempt) {
                    0 -> if (!collapsedByTile) performActionCollapseShade()
                    1 -> performActionCollapseShade()
                    else -> performActionBack()
                }
                fallbackAttempt++
                delay(400)
                if (timeout()) {
                    ToastUtils.show(
                        Res.string.snapshot_activity_switch_missing.getSync(),
                        forced = true,
                    )
                    break
                }
            }
        }
        if (!ok) {
            performActionCollapseShade()
        }
    }
}

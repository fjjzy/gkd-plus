package li.gkd.app.service

import android.app.PendingIntent
import android.content.Intent
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import li.gkd.app.entry.CollapseShadeActivity
import li.gkd.app.logging.LogUtils
import li.gkd.app.util.AndroidTarget

abstract class BaseTileService : TileService() {
    protected abstract val activeFlow: Flow<Boolean>

    protected abstract fun onTileClick()

    private val serviceScope = MainScope()
    private var listeningJob: Job? = null

    /**
     * 通过系统官方 TileService.startActivityAndCollapse 启动无界面中转 Activity 来收起控制中心。
     * 在 ColorOS / HyperOS 等分离式控制中心上，比 GLOBAL_ACTION_DISMISS_NOTIFICATION_SHADE 和返回键更可靠。
     */
    protected fun collapseShadeViaTile(): Boolean {
        val intent =
            Intent(this, CollapseShadeActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)
            }
        return try {
            if (AndroidTarget.UPSIDE_DOWN_CAKE) {
                val pendingIntent =
                    PendingIntent.getActivity(
                        this,
                        0,
                        intent,
                        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                    )
                startActivityAndCollapse(pendingIntent)
            } else {
                @Suppress("DEPRECATION") startActivityAndCollapse(intent)
            }
            true
        } catch (e: Throwable) {
            LogUtils.d("collapseShadeViaTile failed", e)
            false
        }
    }

    override fun onStartListening() {
        super.onStartListening()
        val timestamp = System.currentTimeMillis()
        if (timestamp - lastA11yFixTime > 3_000L) {
            lastA11yFixTime = timestamp
            fixRestartAutomatorService()
        }
        listeningJob?.cancel()
        listeningJob = serviceScope.launch {
            activeFlow.collect { active ->
                qsTile.state = if (active) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
                qsTile.updateTile()
            }
        }
    }

    override fun onClick() {
        super.onClick()
        StatusService.autoStart()
        onTileClick()
    }

    override fun onStopListening() {
        listeningJob?.cancel()
        listeningJob = null
        super.onStopListening()
    }

    override fun onDestroy() {
        serviceScope.cancel()
        super.onDestroy()
    }
}

private var lastA11yFixTime = 0L

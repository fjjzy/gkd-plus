package li.gkd.app.entry

import android.app.Activity
import android.os.Bundle
import li.gkd.app.util.AndroidTarget

/**
 * 仅供 TileService.startActivityAndCollapse 使用的无界面中转 Activity。
 * 使用独立 taskAffinity + singleInstance + Theme.NoDisplay，避免把 MainActivity 带到前台，
 * 触发系统收起控制中心后立即结束自身。
 */
class CollapseShadeActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        disableTransition()
        finish()
        disableTransition()
    }

    private fun disableTransition() {
        if (AndroidTarget.UPSIDE_DOWN_CAKE) {
            overrideActivityTransition(OVERRIDE_TRANSITION_OPEN, 0, 0)
            overrideActivityTransition(OVERRIDE_TRANSITION_CLOSE, 0, 0)
        } else {
            @Suppress("DEPRECATION") overridePendingTransition(0, 0)
        }
    }
}

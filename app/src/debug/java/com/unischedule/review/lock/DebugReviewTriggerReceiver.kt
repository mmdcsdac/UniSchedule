package com.unischedule.review.lock

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * **仅 debug 包**存在的测试入口：`adb shell am broadcast -a com.unischedule.DEBUG_POST_REVIEW`。
 *
 * 真机上想验证「全屏意图到底能不能盖到锁屏上」时，走 UI 需要先解锁、点进设置、
 * 再熄屏——中间变量太多（进程是否存活、亮屏广播是否投递、设备是否真的锁屏）。
 * 这个广播把变量收敛成一个：调用投递，其余交给系统。
 *
 * 正式包不会包含它：声明在 `app/src/debug/AndroidManifest.xml`，release 合并时不存在。
 */
class DebugReviewTriggerReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val appContext = context.applicationContext
        val pending = goAsync()
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                val canOverlay = ReviewLockNotifier.canUseOverlay(appContext)
                val result = ReviewLockNotifier.post(appContext, forceFullScreen = !canOverlay)
                android.util.Log.i(
                    TAG,
                    "DEBUG 投递=$result locked=${ReviewLockNotifier.isKeyguardLocked(appContext)} " +
                        "canFullScreen=${ReviewLockNotifier.canUseFullScreenIntent(appContext)} " +
                        "overlay=$canOverlay"
                )
                if (result == ReviewLockNotifier.PostResult.POSTED && canOverlay) {
                    val started = runCatching {
                        appContext.startActivity(
                            android.content.Intent(
                                appContext,
                                com.unischedule.ui.review.LockScreenReviewActivity::class.java
                            ).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                        )
                        true
                    }.getOrDefault(false)
                    android.util.Log.i(TAG, "DEBUG 悬浮窗直起整页=$started")
                }
            } finally {
                runCatching { pending.finish() }
            }
        }
    }

    private companion object {
        const val TAG = "DebugReviewTrigger"
    }
}

package com.unischedule.review.lock

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.PowerManager
import android.os.SystemClock
import com.unischedule.review.ReviewRepository
import com.unischedule.review.ReviewSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 亮屏 → 如果还在锁屏，就把复习页直接盖上。
 *
 * ## 为什么用「亮屏」而不是定时
 *
 * 用户的真实动作是「拿起手机 → 屏幕亮 → 看到锁屏」。定时任务（WorkManager 2 小时）
 * 只适合兜底：它到点时手机可能在兜里、可能在用别的 App，弹出的时机完全不自然。
 *
 * 亮屏时判断三件事，全满足才弹：
 *  1. 锁屏复习开关开着（含增强路径）
 *  2. `KeyguardManager.isKeyguardLocked` 为 true —— **没锁屏就不弹**，
 *     否则用户正在用手机时会被整页盖住，那是事故不是功能
 *  3. 今天确实有到期的题（[ReviewLockNotifier.post] 自己会判断，没有就什么都不做）
 *
 * ## 为什么不会一直弹
 *
 * 答完一题，SM-2 就把它排到明天以后；题答完了池子就空了，
 * 亮屏时自然什么都不弹。这是自限的，不需要额外的「今天已经提醒过」状态。
 */
class LockScreenTriggerReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_SCREEN_ON) return

        val appContext = context.applicationContext
        val settings = ReviewSettings(appContext)
        if (!settings.lockReviewEnabled || !settings.lockEnhancedEnabled) {
            android.util.Log.i(TAG, "亮屏：锁屏复习开关未开，跳过")
            return
        }
        // 不再用 isKeyguardLocked 当门禁：真机上（vivo/Android 16）锁屏时它也返回 false，
        // 那道门永远关着。SCREEN_ON 本身就意味着「屏幕刚从关变亮、用户正要看」，
        // 这种情况下整页弹出是符合预期的；没锁屏的机型就是「亮屏即复习」。
        // 查库是 IO，必须借 goAsync 的活跃期；进程可能刚被亮屏广播拉起
        val pending = goAsync()
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                // 开机后先安静一会儿：刚开机 / 刚重启时用户多半是来看别的东西的，
                // 一开机就糊一道题在脸上只会让人想关掉这个功能。
                if (SystemClock.elapsedRealtime() < BOOT_QUIET_MS) {
                    android.util.Log.i(TAG, "亮屏：刚开机，暂不弹复习")
                    return@launch
                }

                // 用户在锁屏页点过「稍后」：这段时间内不再打扰
                val snoozeUntil = ReviewSettings(appContext).lockSnoozeUntil
                if (snoozeUntil > System.currentTimeMillis()) {
                    android.util.Log.i(TAG, "亮屏：处于「稍后」时段，跳过")
                    return@launch
                }

                // 延迟秒数由设置决定（1–10 秒）：想先看一眼时间的人可以调大
                val lockSettings = ReviewSettings(appContext)
                if (lockSettings.lockDelayEnabled) {
                    delay(lockSettings.lockDelaySeconds * 1000L)
                    if (!isScreenOn(appContext)) {
                        android.util.Log.i(TAG, "亮屏：等待期间屏幕已熄灭，不弹")
                        return@launch
                    }
                }

                // 主路径：通知 + fullScreenIntent（系统在锁屏上直接把整页拉起来）。
                // 这台 vivo 的关键开关是「应用权限 → 锁屏显示」，打开之后全屏意图就能生效，
                // 不再需要悬浮窗；在此之前同样的代码会被锁屏窗口压在下面。
                val result = ReviewLockNotifier.post(appContext, forceFullScreen = true)
                if (result != ReviewLockNotifier.PostResult.POSTED) {
                    android.util.Log.i(TAG, "亮屏：没有可投递的题（$result），不弹整页")
                    return@launch
                }

                // 兜底路径：只有「系统明确说全屏意图不可用 + 有悬浮窗权限」时才画卡片，
                // 否则会和整页重复（真机上两道 UI 叠在一起过）。
                if (ReviewLockNotifier.canUseFullScreenIntent(appContext)) {
                    android.util.Log.i(TAG, "亮屏：已走全屏意图")
                    return@launch
                }
                if (!ReviewLockNotifier.canUseOverlay(appContext)) {
                    android.util.Log.i(TAG, "亮屏：全屏意图不可用且无悬浮窗，退化成通知")
                    return@launch
                }

                val state = runCatching {
                    ReviewRepository.of(appContext).lockPromptState(
                        recentIds = ReviewSettings(appContext).recentLockQuestionIds
                    )
                }.getOrNull()
                if (state is LockPromptState.Ready) {
                    withContext(Dispatchers.Main) {
                        LockReviewOverlay.show(appContext, state.prompt)
                    }
                    ReviewSettings(appContext).rememberLockQuestion(state.prompt.questionId)
                    android.util.Log.i(TAG, "亮屏：全屏意图不可用，改用悬浮卡片")
                } else {
                    android.util.Log.i(TAG, "亮屏：没有到期题（$state），不展示悬浮窗")
                }
            } catch (e: Exception) {
                android.util.Log.e(TAG, "亮屏投递锁屏复习失败", e)
            } finally {
                runCatching { pending.finish() }
            }
        }
    }

    private fun isScreenOn(context: Context): Boolean = runCatching {
        (context.getSystemService(Context.POWER_SERVICE) as PowerManager).isInteractive
    }.getOrDefault(false)

    private companion object {
        const val TAG = "LockScreenTrigger"

        /**
         * 亮屏后等多久才弹。
         *
         * 2 秒：只想起看时间/通知的人通常一两秒内就走了，
         * 到点前熄屏或解锁就不会被打扰；真正停在锁屏上的人才会看到题。
         * （4 秒太慢 —— 那 4 秒里用户往往已经解锁，看起来像「解锁后才弹」。）
         */
        const val APPEAR_DELAY_MS = 2_000L

        /** 开机后安静期：刚开机时先不打扰 */
        const val BOOT_QUIET_MS = 3 * 60_000L
    }
}

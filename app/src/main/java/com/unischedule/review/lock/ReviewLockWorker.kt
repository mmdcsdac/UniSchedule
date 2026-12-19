package com.unischedule.review.lock

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.unischedule.UniScheduleApp
import com.unischedule.review.ReviewSettings
import java.util.concurrent.TimeUnit

/**
 * 定期把一条「锁屏复习」通知推到通知栏。
 *
 * ## 为什么用 WorkManager 而不是闹钟
 *
 * 复习提醒是**尽力而为**的低优先级任务：晚十几分钟无所谓，绝不能像上课闹铃那样
 * 抢系统资源、也不能在省电策略下变成「打开 App 才看到」的抱怨源。
 * WorkManager 的周期任务正是这个语义，且项目里已经用了它（[com.unischedule.reminder.ReminderWorker]）。
 *
 * ## 周期为什么是 2 小时
 *
 * WorkManager 的周期任务最小间隔是 15 分钟。取 2 小时是为了「一天 4~6 次提醒」的
 * 节奏 —— 太频繁会让用户直接关掉通知，太少就起不到「随手复习」的作用。
 * 用户没有独立调节这个频率的需求，写死即可，别让设置页再长出一堆开关。
 */
class ReviewLockWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val context = applicationContext
        val settings = ReviewSettings(context)
        if (!settings.lockReviewEnabled) {
            ReviewLockNotifier.cancel(context)
            return Result.success()
        }
        runCatching { ReviewLockNotifier.post(context) }
        return Result.success()
    }

    companion object {
        private const val WORK_NAME = "review_lock_notification"

        /** 幂等注册：重复调用不会叠加多个周期任务 */
        fun ensureScheduled(context: Context) {
            val request = PeriodicWorkRequestBuilder<ReviewLockWorker>(2, TimeUnit.HOURS)
                .setInitialDelay(30, TimeUnit.MINUTES)
                .build()
            runCatching {
                WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                    WORK_NAME,
                    ExistingPeriodicWorkPolicy.KEEP,
                    request
                )
            }
        }

        fun cancel(context: Context) {
            runCatching { WorkManager.getInstance(context).cancelUniqueWork(WORK_NAME) }
        }

        /** 供设置页判断「当前是不是真的开着」——WorkManager 没有同步查询，这里只看设置 */
        fun isEnabled(context: Context): Boolean =
            ReviewSettings(context).lockReviewEnabled && UniScheduleApp.isReady
    }
}

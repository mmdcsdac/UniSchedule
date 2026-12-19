package com.unischedule.reminder

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import java.util.concurrent.TimeUnit

/**
 * 提醒窗口的续命任务。
 *
 * 重排的钩子（导入完成、设置改动、开机、权限恢复、响铃后续期）都靠
 * 「代码记得调用」，总会有一条漏网之鱼 —— 这个周期任务兜底：
 * 每 [REFRESH_HOURS] 小时把未来 7 天的窗口往前推一次。
 *
 * ## 周期为什么从 12 小时压到 6 小时
 *
 * WorkManager 的周期任务在国产 ROM 上会被省电策略大幅延迟甚至冻结，
 * 12 小时的周期实测可能几天都不执行。窗口只有 7 天，一旦周期任务失灵
 * 且用户没打开应用（假期正是如此），第 8 天起就一条闹钟都不剩。
 * 压到 6 小时是把"需要成功的次数"留给容错：只要有一次跑起来，窗口就接上了。
 *
 * **但它仍然只是兜底，不是保证** —— 真正的保证是
 * [ReminderScheduler.rollForward]（响铃即续期，见 [AlarmReceiver]）：
 * 只要用户还在上课、闹钟还在响，窗口就会自己往前走。
 */
class ReminderWorker(
    context: Context,
    params: WorkerParameters
) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result = try {
        ReminderScheduler.reschedule(applicationContext)
        // 待办的空闲提醒依赖课表 —— 课表变了、过了几天，空闲段都会变，
        // 所以跟着这个周期任务一起重算（自定义提醒是定点，重排也无副作用）
        com.unischedule.data.todo.TodoReminderScheduler.reschedule(applicationContext)
        Result.success()
    } catch (e: Exception) {
        Result.retry()
    }

    companion object {
        private const val NAME = "unischedule.reminder.refresh"

        /** 周期。窗口是 7 天，6 小时一轮 → 有 28 次容错机会 */
        private const val REFRESH_HOURS = 6L

        /** 应用启动时调用一次即可（幂等） */
        fun ensureScheduled(context: Context) {
            val request = PeriodicWorkRequestBuilder<ReminderWorker>(REFRESH_HOURS, TimeUnit.HOURS)
                .build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                NAME, ExistingPeriodicWorkPolicy.UPDATE, request
            )
        }
    }
}

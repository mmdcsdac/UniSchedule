package com.unischedule.reminder

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * 系统级"环境变了"→ 重排提醒。
 *
 * 覆盖四种情况，它们都会让已排的闹钟**整体失效**：
 *
 * | action | 为什么必须重排 |
 * | --- | --- |
 * | `BOOT_COMPLETED` | 闹钟不跨重启存活，必须整批重建 |
 * | `MY_PACKAGE_REPLACED` | 应用升级/覆盖安装后系统会清掉闹钟（旧版漏了，升级即失联） |
 * | `TIME_CHANGED` | 用户手动改时间或自动校时，`RTC` 闹钟的绝对时刻已经错位 |
 * | `TIMEZONE_CHANGED` | 时区变了，课表的 `start_time` 语义随之变化 |
 *
 * ## 为什么必须用 goAsync()
 *
 * 旧实现直接 `scope.launch { reschedule() }` 就返回。注释里当时写的是
 * "数据库量级很小，几乎不可能超时"——**但真正的风险不是 10 秒超时**：
 * `onReceive` 一返回，该进程就没有任何活动组件，属于系统可随时回收的
 * 缓存进程。而开机完成那一刻正是系统最忙、内存最紧张的窗口，
 * 进程被回收 → 协程被腰斩 → 最坏情况是 `reschedule()` 刚做完 `cancelAll()`
 * 就死掉：**闹钟被清空，且一条都没重建**。
 *
 * `goAsync()` 会拿到一个 `PendingResult`，它让系统在 `finish()` 之前
 * 把本进程视为"有活跃工作"而不回收。这是 `BroadcastReceiver` 里做异步
 * 工作的标准做法。
 */
class BootCompletedReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action !in HANDLED_ACTIONS) return

        // 广播里带外部输入，虽然这些都是系统保护的 action，
        // 仍然不信任地只把它当"触发信号"，不看任何 extra
        android.util.Log.i(TAG, "环境变化触发重排: ${intent.action}")

        val appContext = context.applicationContext
        val pendingResult = goAsync()
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                val n = ReminderScheduler.reschedule(appContext)
                // 待办的空闲提醒依赖课表，课表/时间/时区一变全部要重算
                runCatching {
                    com.unischedule.data.todo.TodoReminderScheduler.reschedule(appContext)
                }
                android.util.Log.i(TAG, "重排完成（${intent.action}）: $n 条")
            } catch (e: Exception) {
                android.util.Log.w(TAG, "重排失败（${intent.action}）", e)
            } finally {
                // 必须调用，否则系统会一直算着我们还在干活（10 秒后强制回收）
                runCatching { pendingResult.finish() }
            }
        }
    }

    private companion object {
        const val TAG = "BootCompleted"

        /**
         * `ACTION_TIME_CHANGED` 的常量名在 `Intent` 上，
         * `ACTION_TIMEZONE_CHANGED` 也是。放在集合里做 O(1) 判断。
         */
        val HANDLED_ACTIONS = setOf(
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_MY_PACKAGE_REPLACED,
            Intent.ACTION_TIME_CHANGED,
            Intent.ACTION_TIMEZONE_CHANGED
        )
    }
}

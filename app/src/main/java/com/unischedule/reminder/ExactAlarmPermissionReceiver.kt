package com.unischedule.reminder

import android.app.AlarmManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * 精确闹钟权限状态变化 → 立刻重排。
 *
 * ## 为什么必须有这个 Receiver
 *
 * `SCHEDULE_EXACT_ALARM` 被撤销时，**系统会直接取消本应用所有已排的精确闹钟**，
 * 而且不会告诉我们。旧代码没有监听这个广播，于是：
 *
 * ```
 * 用户（或系统自动）撤销精确闹钟权限
 *   → 系统静默清空我们全部闹钟
 *   → 应用毫不知情，账本里还记着"已排 N 条"（设置页显示得还挺健康）
 *   → 闹钟彻底不响，且只有用户下次手动打开应用才会恢复
 * ```
 *
 * 这正是"不打开软件就不响"的一条完整链路，而且最阴险的地方在于
 * **设置页的诊断行会撒谎**（记账里条数还在）。
 *
 * ## 广播的语义（只报"恢复"，不报"撤销"）
 *
 * 系统只在权限**被授予/恢复**时发这个广播；撤销时不发
 * （因为撤销本身就意味着我们不能再排精确闹钟，重排也没用）。
 * 所以这里只处理"恢复了 → 赶快把闹钟排回来"。
 *
 * 另外重排本身是幂等的，即使在没有权限的情况下被触发，也只是
 * 把闹钟降级排成非精确（见 [AlarmSetter]），不会出错。
 */
class ExactAlarmPermissionReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != AlarmManager.ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED) {
            return
        }
        android.util.Log.i(TAG, "精确闹钟权限已恢复，重排全部提醒")

        val appContext = context.applicationContext
        val pendingResult = goAsync()
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                val n = ReminderScheduler.reschedule(appContext)
                // 权限恢复后精确档位应该也回来了，顺手把待办一起排上
                com.unischedule.data.todo.TodoReminderScheduler.reschedule(appContext)
                android.util.Log.i(TAG, "权限恢复后重排完成: $n 条")
            } catch (e: Exception) {
                android.util.Log.w(TAG, "权限恢复后重排失败", e)
            } finally {
                runCatching { pendingResult.finish() }
            }
        }
    }

    private companion object {
        const val TAG = "ExactAlarmPerm"
    }
}

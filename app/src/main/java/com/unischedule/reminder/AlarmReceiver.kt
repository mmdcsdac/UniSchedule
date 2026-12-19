package com.unischedule.reminder

import android.Manifest
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.unischedule.R
import com.unischedule.UniScheduleApp
import com.unischedule.ui.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * 闹钟响了 → 核对 → 发通知 + 起响铃服务 + 顺手续期窗口。
 *
 * ## 响铃前必须核对（本类的核心变更）
 *
 * 排程时把全部内容写进 extras，是因为"响铃时进程多半已被系统杀掉"。
 * 但**只用 extras 响铃正是"假期照响、响的还是旧课"的根因**：
 * 闹钟一旦交给系统就脱离了应用控制，课表变了、课删了、课改期了，
 * 已经排出去的那一声照样会响。
 *
 * 所以现在多了一步：响铃瞬间回查一次数据库，确认
 * 「这节课仍存在、开始时间没变、这节课的提醒仍开着」。判定规则见
 * [ReminderDelivery]（纯 JVM，可单测）。任何一步**判断不了**
 * （数据库打不开、应用单例还没建好）都按"照响"处理 ——
 * 漏报一声比误报一声严重得多。
 *
 * 核对通过后，再调用 [ReminderScheduler.rollForward] 把 7 天窗口往前推，
 * 这样"用户长期不开应用"时窗口也能自己接上。
 */
class AlarmReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        android.util.Log.i(TAG, "闹钟触发 extras=${intent.extras?.keySet()}")

        // 标题缺失说明这不是我们排的闹钟（或者 extras 被系统清了）。
        // 这种 Intent 没有可信内容，直接丢弃。
        if (intent.getStringExtra(EXTRA_TITLE) == null) return

        // 回查数据库是 IO，必须借用 Receiver 的活跃期；直接起野协程会在
        // 进程被回收时腰斩（BootCompletedReceiver 的历史教训）
        val pendingResult = goAsync()
        val appContext = context.applicationContext
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                val decision = verify(appContext, intent)
                if (!ReminderDelivery.shouldRing(decision)) {
                    android.util.Log.i(TAG, "静默丢弃这一声: $decision")
                    return@launch
                }

                // 真的响了 → 立刻续期，把后面的窗口接上
                ReminderScheduler.rollForward(appContext, reason = "响铃后续期")

                deliver(appContext, intent)
            } catch (e: Exception) {
                // 走到这里说明"核对"本身炸了。按"照响"处理，绝不让
                // 异常变成"闹钟莫名其妙不响了"。
                android.util.Log.e(TAG, "核对流程异常，按照响处理", e)
                runCatching { deliver(appContext, intent) }
            } finally {
                runCatching { pendingResult.finish() }
            }
        }
    }

    // ---------------- 核对 ----------------

    /** 回查数据库得出结论。任何异常都归结为"照响" */
    private suspend fun verify(
        context: Context,
        intent: Intent
    ): ReminderDelivery.Decision {
        val eventId = intent.getLongExtra(EXTRA_EVENT_ID, -1L)
        val expectedStart = intent.getLongExtra(EXTRA_START_TIME, 0L)

        // 老版本排下的闹钟（extras 里没有 eventId）无从核对，保持原行为
        if (eventId <= 0L) return ReminderDelivery.Decision.RING

        // 进程刚被闹钟拉起时，Application.onCreate() 可能还没跑完。
        // 用 companion 的 isReady 判断（不能在这里写 ::instance.isInitialized，
        // 那个 backing field 对其它文件不可见，编译期就会报错）。
        if (!UniScheduleApp.isReady) {
            // 无法核对，按照响处理（宁可响错也不能不响）
            return ReminderDelivery.Decision.RING
        }
        val app = UniScheduleApp.instance

        val event = runCatching {
            app.database.scheduleEventDao().getById(eventId)
        }.getOrNull() ?: return ReminderDelivery.Decision.RING

        return ReminderDelivery.evaluate(
            event = event,
            expectedStartTime = expectedStart,
            now = System.currentTimeMillis()
        )
    }

    // ---------------- 投递 ----------------

    /** 通知 + 前台响铃服务。内容只依赖 extras，所以进程被杀也走得通 */
    private fun deliver(context: Context, intent: Intent) {
        val title = intent.getStringExtra(EXTRA_TITLE) ?: return
        val startTime = intent.getLongExtra(EXTRA_START_TIME, 0L)
        val location = intent.getStringExtra(EXTRA_LOCATION)

        val timeText = Instant.ofEpochMilli(startTime)
            .atZone(ZoneId.systemDefault())
            .format(TIME_FMT)

        // 文中要写清「还有多久上课」——它必须与用户设置的提前时间一致。
        // 提前量在排程时算好塞进 extras，这里不重算（重算会因系统时钟漂移而偏差）
        val lead = intent.getIntExtra(EXTRA_LEAD_MINUTES, -1)
        val leadText = when {
            lead < 0 -> null
            lead == 0 -> context.getString(R.string.reminder_lead_now)
            else -> context.getString(R.string.reminder_lead_minutes, lead)
        }
        val body = if (leadText != null) {
            context.getString(
                R.string.reminder_notification_body_lead, timeText, leadText,
                location?.takeIf { it.isNotBlank() }?.let { " · $it" } ?: ""
            )
        } else {
            context.getString(
                R.string.reminder_notification_body, timeText,
                location?.takeIf { it.isNotBlank() }?.let { " · $it" } ?: ""
            )
        }

        // 点通知回主界面课表
        val contentIntent = PendingIntent.getActivity(
            context, 0,
            Intent(context, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        // 全屏响铃：锁屏时直接全屏展示（像系统闹钟）。
        // 没有 USE_FULL_SCREEN_INTENT 权限时系统自动降级为横幅，不报错。
        val ringIntent = PendingIntent.getActivity(
            context, 1,
            Intent(context, com.unischedule.ui.reminder.AlarmRingActivity::class.java)
                .putExtra(EXTRA_TITLE, title)
                .putExtra(EXTRA_START_TIME, startTime)
                .putExtra(EXTRA_LOCATION, location)
                .putExtra(EXTRA_LEAD_MINUTES, lead)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val notification = NotificationCompat.Builder(context, UniScheduleApp.CHANNEL_CLASS_REMINDER)
            .setSmallIcon(R.drawable.ic_nav_timetable)
            .setContentTitle(context.getString(R.string.reminder_notification_title, title))
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setAutoCancel(true)
            .setContentIntent(contentIntent)
            .setFullScreenIntent(ringIntent, true)
            .build()

        // 先把「闹钟确实响了」记进持久存储 —— 设置页的诊断行会展示它。
        // logcat 会被清掉，用户也没法看；落盘后用户可以自己判断
        // 到底是「闹钟没响」还是「响了没声音」。
        prefs(context).edit().putLong(KEY_LAST_FIRE, System.currentTimeMillis()).apply()

        // API 33+ 没授权时 compat 会抛 SecurityException 或静默丢弃，兜住即可
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS)
            == PackageManager.PERMISSION_GRANTED
        ) {
            NotificationManagerCompat.from(context).notify(
                NOTIFICATION_ID, notification
            )
        }

        // 关键：用前台服务**真的把闹铃放出来**。
        // 只发通知的话，全屏页被系统降级时就没有任何声音了（真机踩过）。
        // 从精确闹钟启动前台服务是 Android 12+ 明确允许的豁免场景。
        // **不能静默 catch**：vivo/OriginOS 上若被拦，必须留下证据供诊断。
        try {
            AlarmRingService.start(context, intent)
        } catch (e: Exception) {
            android.util.Log.e(TAG, "启动响铃前台服务被系统拒绝: ${e.javaClass.simpleName}: ${e.message}")
            prefs(context).edit()
                .putString(KEY_LAST_FGS_ERROR, "${e.javaClass.simpleName}: ${e.message}")
                .apply()
        }
    }

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences("alarm_fire_log", Context.MODE_PRIVATE)

    companion object {
        private const val TAG = "AlarmReceiver"

        /** 诊断用：闹钟最近一次触发时刻与前台服务是否被拦（设置页展示） */
        const val KEY_LAST_FIRE = "last_fire_at"
        const val KEY_LAST_FGS_ERROR = "last_fgs_error"

        const val EXTRA_TITLE = "extra_title"
        const val EXTRA_START_TIME = "extra_start_time"
        const val EXTRA_LOCATION = "extra_location"
        const val EXTRA_EVENT_ID = "extra_event_id"

        /** 提前分钟数。用于通知文案「还有 X 分钟上课」 */
        const val EXTRA_LEAD_MINUTES = "extra_lead_minutes"

        /**
         * 课堂提醒通知的固定 id —— 同一条被新提醒覆盖，不堆积。
         *
         * **必须与 [AlarmRingService.NOTIFICATION_ID] 错开**：响铃服务用的是
         * 常驻通知，两边撞 id 会让后到的通知把"正在响铃"那条顶掉，
         * 用户看到的就是"响了一下就没了"。
         */
        const val NOTIFICATION_ID = 1002

        private val TIME_FMT: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm")
    }
}

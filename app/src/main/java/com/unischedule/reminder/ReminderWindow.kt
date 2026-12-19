package com.unischedule.reminder

import android.app.AlarmManager
import android.app.PendingIntent

/**
 * 排程用时间量的纯 JVM 计算。
 *
 * 抽出来的唯一目的是**可单测**：[ReminderScheduler] 里剩下的代码全都直接碰
 * `AlarmManager`，JVM 单测跑不动，于是"`PendingIntent` 身份怎么算""窗口续到哪"
 * 这类最容易写错、又最难从现象反推的东西集中放在这里。
 */
object ReminderWindow {

    /**
     * 课程提醒的 `PendingIntent` 请求码。
     *
     * ## 为什么不再取模
     *
     * 旧实现是 `(eventId % 4096)`，理由是"避免与待办的 5000+ 撞段"。
     * 但 `eventId` 是 Room 的自增主键（[com.unischedule.data.entity.ScheduleEvent.id]），
     * 一学期导入几百上千条、且跨学期累积，**`id % 4096` 必然撞车**（抽屉原理）。
     *
     * 而 `PendingIntent` 的等价性判断**不比较 extras**，只看
     * (requestCode + Intent 的 filterEquals + flags)。两个不同事件落到同一个码，
     * 第二个闹钟会复用并改写同一个 `PendingIntent` 的时刻与内容 ——
     * 净效果是"一节课的闹钟消失，另一节课在错误时间带着错误课名响"。
     * 这正是"原因不明地直接响了"的来源。
     *
     * ## 现在的身份构成（三重，任一维度都不可能撞）
     *
     * 1. 请求码：`eventId` 原值。id 是 Long，但实际不可能超过 Int 上限
     *    （自增主键 + 每学期几百条），越界时钳到 [FALLBACK_REQUEST_CODE]；
     * 2. `Intent.data`：`unischedule://class-reminder/<eventId>`。data 参与
     *    `filterEquals`，是防撞的硬保险；
     * 3. 记账：只取消**本应用真的排过**的那些码（见 [ReminderScheduler] 的注释）。
     */
    fun requestCodeOf(eventId: Long): Int {
        // PendingIntent 的请求码是 Int，且系统约定非负
        if (eventId <= 0L || eventId > Int.MAX_VALUE.toLong()) return FALLBACK_REQUEST_CODE
        return eventId.toInt()
    }

    /**
     * 单个 [ReminderScheduler] 窗口最多排多少条闹钟。
     *
     * 只是为了防止"课表数据异常（例如把整学期按天展开）"时一次发出几千个
     * `setAlarmClock` 把系统闹钟队列打爆。正常课表 7 天内几十条，根本碰不到。
     */
    const val MAX_ALARMS_PER_WINDOW = 512

    /**
     * 参与 `PendingIntent` 等价判断的 data URI。
     *
     * 必须与 [ReminderScheduler.cancelAll] / [ReminderScheduler.buildPendingIntent]
     * 里用的**完全一致**，否则取消会失效（`FLAG_NO_CREATE` 取回 null），
     * 残留闹钟会变成"关了还响"。
     */
    const val CLASS_REMINDER_SCHEME = "unischedule"
    const val CLASS_REMINDER_HOST = "class-reminder"

    fun classReminderUri(eventId: Long): String =
        "$CLASS_REMINDER_SCHEME://$CLASS_REMINDER_HOST/$eventId"

    /** 待办提醒同理，独立 host，永不与课程提醒互相顶掉 */
    const val TODO_REMINDER_HOST = "todo-reminder"

    fun todoReminderUri(todoId: Long): String =
        "$CLASS_REMINDER_SCHEME://$TODO_REMINDER_HOST/$todoId"

    /** eventId 超出 Int 时用的兜底码 —— 只可能出现在数据损坏的场景 */
    const val FALLBACK_REQUEST_CODE = 4095

    /**
     * 排程窗口的天数。
     *
     * 与 [ReminderScheduler.WINDOW_DAYS] 必须一致；这里再放一份是为了让
     * "窗口续期"的逻辑可以纯 JVM 测试，而 [ReminderScheduler] 依赖 Android。
     */
    const val WINDOW_DAYS = 7

    fun windowEnd(now: Long, days: Int = WINDOW_DAYS): Long =
        now + days * 24L * 3600 * 1000
}

/**
 * `AlarmManager` 的排程档位。
 *
 * 集中成一个枚举而不是在调用处写 if/else，是为了让"到底用了哪种档位"
 * 可以被上层记录、并在设置页的诊断里说清楚 —— 用户遇到"不响"时，
 * "被降级成了非精确闹钟"和"根本没排"是两种完全不同的处置方式。
 */
enum class AlarmTier {
    /** `setAlarmClock`：系统真闹钟语义，Doze 下优先级最高，状态栏有闹钟图标 */
    ALARM_CLOCK,

    /** `setExactAndAllowWhileIdle`：精确且能穿透 Doze（每次 Doze 周期限一次） */
    EXACT_ALLOW_IDLE,

    /**
     * `set()`：非精确、**Doze 下根本不投递**，要等维护窗口。
     * 只在系统拒绝全部精确排程时兜底，必须让用户知道。
     */
    INEXACT
}

/**
 * 把闹钟真正交给系统。
 *
 * ## 为什么不能只靠 `canScheduleExactAlarms()` 做判断
 *
 * [AlarmCompat.canScheduleExactAlarms] 在异常时返回 `true`（老版本没有这个概念），
 * 但"权限检查说可以"和"系统真的接受了"之间还有一段距离：国产 ROM、
 * 应用被 force-stop 后、以及 `USE_EXACT_ALARM` 声明但未授予的机型上，
 * `setAlarmClock` / `setExactAndAllowWhileIdle` 都可能直接抛
 * `SecurityException`。旧代码不加 try-catch，一旦抛出就会打断整个重排循环 ——
 * **后面的课一条都排不上**，现象是"只有前几节课响"。
 *
 * 所以这里逐级降级，并且返回**实际生效的档位**供诊断使用。
 */
object AlarmSetter {

    fun schedule(
        alarmManager: AlarmManager,
        spec: ReminderPolicy.ReminderSpec,
        pi: PendingIntent,
        iconIntent: PendingIntent?
    ): AlarmTier {
        // 第一档：系统真闹钟
        runCatching {
            alarmManager.setAlarmClock(
                AlarmManager.AlarmClockInfo(spec.fireAt, iconIntent),
                pi
            )
        }.onSuccess { return AlarmTier.ALARM_CLOCK }

        // 第二档：精确 + 可穿透 Doze。setAlarmClock 被 ROM 拒掉时用它
        runCatching {
            alarmManager.setExactAndAllowWhileIdle(
                AlarmManager.RTC_WAKEUP, spec.fireAt, pi
            )
        }.onSuccess { return AlarmTier.EXACT_ALLOW_IDLE }

        // 第三档：非精确兜底。Doze 下会被推迟到维护窗口 ——
        // 但总比"一条都不排"强，且档位会被记下来给设置页显示
        runCatching {
            alarmManager.set(AlarmManager.RTC_WAKEUP, spec.fireAt, pi)
        }
        return AlarmTier.INEXACT
    }
}

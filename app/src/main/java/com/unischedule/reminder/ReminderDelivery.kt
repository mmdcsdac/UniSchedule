package com.unischedule.reminder

import com.unischedule.data.entity.ScheduleEvent

/**
 * 「闹钟响了，这一声到底该不该真的响出来？」—— 纯 JVM 判定。
 *
 * ## 为什么必须有这一步
 *
 * 闹钟一旦交给 `AlarmManager` 就**脱离了应用的控制**：排程时的课程名、时间、
 * 地点全都冻结在 `Intent` extras 里（[ReminderScheduler.buildPendingIntent]），
 * 而响铃发生在几小时到 7 天之后。这中间课表可能已经变了，但**没有任何机制
 * 去回收已经排出去的闹钟** —— 这就是"假期/停课后照响、响的还是旧课"的根因。
 *
 * 旧版的唯一防线是"每次重排先 cancelAll 再重建"，而重排只在
 * **应用被打开、开机、WorkManager 周期任务**这三个时机发生。
 * 用户放假不打开应用，于是假期前排下的窗口原样生效、到点就响。
 *
 * 所以把最后一道判断放到**响铃的瞬间**：闹钟响起时回查一次数据库，
 * 确认"这节课仍然存在、且开始时间没变"，否则静默丢弃。
 * 这一步同时干掉了另外两类乱响：
 *  - 已删除的课（`deleteById`/`deleteByBatch` 在主代码里根本没有重排钩子）
 *  - `PendingIntent` 撞车后被另一个事件改写内容的闹钟
 *
 * ## 判据为什么是"开始时间是否一致"，而不是"课还在不在"
 *
 * 因为要防的是**改期**：课还在，但从周一 8:00 挪到了周三 14:00。
 * 排程时算出的 `fireAt` 是基于旧时间的，此时必须丢弃、由重排按新时间重建。
 * 只查"在不在"挡不住这种情况。
 */
object ReminderDelivery {

    /** 判定结果。`RING` 之外一律静默丢弃（不打日志、不发通知） */
    enum class Decision {
        /** 正常响铃 */
        RING,

        /** 数据库里已经没有这条事件了（删了课、或换了课表） */
        SKIP_EVENT_GONE,

        /** 事件还在，但开始时间已变（改期了）—— 旧闹钟作废，等重排按新时间重建 */
        SKIP_RESCHEDULED,

        /**
         * 开始时间没变，但用户把这节课的提醒关了、或把它删了。
         *
         * 与 [SKIP_RESCHEDULED] 分开是为了诊断：前者说明"排程后数据变过"，
         * 后者说明"用户明确关掉了还能响"（排程后数据也变过）。
         * 两者都指向"排出去的闹钟没有跟着数据走"这同一个病根。
         */
        SKIP_DISABLED,

        /** 响得太晚，课已经开始，提醒已经没有意义 */
        SKIP_ALREADY_STARTED
    }

    /**
     * 排程时写进 extras 的合法时间容差。
     *
     * `setAlarmClock` 在部分 ROM 上会提前几秒到几十秒投递（系统需要提前唤醒
     * 设备、点亮屏幕）。没有容差就会把"提前一点点的正常投递"误判成改期，
     * 变成"闹钟彻底不响了"——那是比乱响更糟的故障方向。
     */
    const val CLOCK_SKEW_MILLIS = 90_000L

    /**
     * 决定这一声该不该响。
     *
     * @param event 回查数据库拿到的事件；null 表示事件已不存在
     * @param expectedStartTime 排程时写进 extras 的开始时间（= 当时的真相）
     * @param now 当前时刻
     */
    fun evaluate(
        event: ScheduleEvent?,
        expectedStartTime: Long,
        now: Long
    ): Decision {
        if (event == null) return Decision.SKIP_EVENT_GONE

        // 改期判定：容差之外不一致 → 这一声是旧时间点的，作废。
        // 用 abs 是因为两种方向都要防：
        //  - 事件被往后挪（event.startTime > expected）→ 现在响太早
        //  - 事件被往前挪（event.startTime < expected）→ 现在响太晚
        if (kotlin.math.abs(event.startTime - expectedStartTime) > CLOCK_SKEW_MILLIS) {
            return Decision.SKIP_RESCHEDULED
        }

        // 用户在详情弹窗里可以把"这节课提醒"关掉。关掉之后旧闹钟可能还在，
        // 这一条同样在响铃瞬间才拦得住。
        if (!event.reminderEnabled) return Decision.SKIP_DISABLED

        // 课已经开始就不要再叫了（补充提醒、迟到的投递都归这一类）
        if (now >= event.startTime) return Decision.SKIP_ALREADY_STARTED

        return Decision.RING
    }

    /** 只有这一种结果才真的响 */
    fun shouldRing(decision: Decision): Boolean = decision == Decision.RING
}

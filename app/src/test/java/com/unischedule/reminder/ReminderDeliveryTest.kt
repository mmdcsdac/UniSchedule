package com.unischedule.reminder

import com.unischedule.data.entity.ScheduleEvent
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 「这一声该不该响」的判定测试。
 *
 * 历史 bug：闹钟一旦排出去就脱离应用控制，课删了/改期了照样响 ——
 * 现象是「假期/停课后照响，响的还是旧课」。判定逻辑放在响铃瞬间执行，
 * 这里锁住它只在这几种情况下放行。
 */
class ReminderDeliveryTest {

    private val start = 1_700_000_000_000L

    private fun event(
        startTime: Long = start,
        enabled: Boolean = true
    ) = ScheduleEvent(
        id = 42L,
        title = "药理学",
        startTime = startTime,
        endTime = startTime + 90 * 60_000L,
        timeZone = "Asia/Shanghai",
        reminderEnabled = enabled,
        fingerprint = "fp"
    )

    @Test
    fun `课还在且时间没变——正常响`() {
        val decision = ReminderDelivery.evaluate(
            event = event(),
            expectedStartTime = start,
            now = start - 15 * 60_000L
        )
        assertEquals(ReminderDelivery.Decision.RING, decision)
        assertEquals(true, ReminderDelivery.shouldRing(decision))
    }

    @Test
    fun `课已被删除——静默丢弃`() {
        // 这是 B1 的正面用例：deleteById/deleteByBatch 在主代码里没有重排钩子，
        // 删掉的课只能靠响铃瞬间这一道核对拦住
        val decision = ReminderDelivery.evaluate(
            event = null,
            expectedStartTime = start,
            now = start - 15 * 60_000L
        )
        assertEquals(ReminderDelivery.Decision.SKIP_EVENT_GONE, decision)
        assertEquals(false, ReminderDelivery.shouldRing(decision))
    }

    @Test
    fun `课被改期到更晚——旧的这一声作废`() {
        val decision = ReminderDelivery.evaluate(
            event = event(startTime = start + 3 * 3600_000L),
            expectedStartTime = start,
            now = start - 15 * 60_000L
        )
        assertEquals(ReminderDelivery.Decision.SKIP_RESCHEDULED, decision)
    }

    @Test
    fun `课被改期到更早——旧的这一声同样作废`() {
        val decision = ReminderDelivery.evaluate(
            event = event(startTime = start - 3 * 3600_000L),
            expectedStartTime = start,
            now = start - 15 * 60_000L
        )
        assertEquals(ReminderDelivery.Decision.SKIP_RESCHEDULED, decision)
    }

    @Test
    fun `用户把这节课的提醒关了——不再响`() {
        val decision = ReminderDelivery.evaluate(
            event = event(enabled = false),
            expectedStartTime = start,
            now = start - 15 * 60_000L
        )
        assertEquals(ReminderDelivery.Decision.SKIP_DISABLED, decision)
    }

    @Test
    fun `课已经开始——不再响`() {
        val decision = ReminderDelivery.evaluate(
            event = event(),
            expectedStartTime = start,
            now = start
        )
        assertEquals(ReminderDelivery.Decision.SKIP_ALREADY_STARTED, decision)
    }

    /**
     * 容差用例：系统提前一点投递精确闹钟是正常的（要提前唤醒设备、点亮屏幕）。
     *
     * 没有容差就会把"正常提前投递"误判成改期 → 闹钟彻底不响，
     * 那是比乱响更糟的故障方向。
     */
    @Test
    fun `系统提前一点投递不算改期`() {
        val decision = ReminderDelivery.evaluate(
            event = event(startTime = start + ReminderDelivery.CLOCK_SKEW_MILLIS - 1),
            expectedStartTime = start,
            now = start - 15 * 60_000L
        )
        assertEquals(ReminderDelivery.Decision.RING, decision)
    }

    @Test
    fun `超出容差就判为改期`() {
        val decision = ReminderDelivery.evaluate(
            event = event(startTime = start + ReminderDelivery.CLOCK_SKEW_MILLIS + 1),
            expectedStartTime = start,
            now = start - 15 * 60_000L
        )
        assertEquals(ReminderDelivery.Decision.SKIP_RESCHEDULED, decision)
    }
}

package com.unischedule.reminder

import com.unischedule.data.entity.ScheduleEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

/**
 * 提醒策略 —— 锁住「哪些课在什么时刻响」。
 *
 * 时间全部用上海时区构造：上午/下午/晚上三档按当地小时划分，
 * 测试的期望值依赖这一点，必须显式。
 */
class ReminderPolicyTest {

    private val zone = ZoneId.of("Asia/Shanghai")

    private fun epoch(date: LocalDate, hour: Int, minute: Int = 0): Long =
        date.atTime(hour, minute).atZone(zone).toInstant().toEpochMilli()

    private var idCounter = 100L

    private fun event(
        start: Long,
        end: Long = start + 90 * 60_000L,
        title: String = "课",
        enabled: Boolean = true,
        minutesBefore: Int = 15
    ) = ScheduleEvent(
        id = idCounter++,
        title = title,
        startTime = start,
        endTime = end,
        timeZone = "Asia/Shanghai",
        reminderEnabled = enabled,
        reminderMinutesBefore = minutesBefore,
        fingerprint = "t$start"
    )

    private val day = LocalDate.of(2026, 9, 7) // 周一

    /** 全局模式（第一节课/每节课）用统一提前量 [globalLead] */
    private fun compute(
        events: List<ScheduleEvent>,
        mode: ReminderMode,
        globalLead: Int = 15
    ) = ReminderPolicy.compute(
        events, mode,
        leadMinutes = { globalLead },
        zone = zone,
        from = epoch(day, 0),
        to = epoch(day.plusDays(1), 0)
    )

    // ---------------- NONE ----------------

    @Test
    fun `不加闹铃模式输出为空`() {
        assertTrue(
            compute(listOf(event(epoch(day, 8))), ReminderMode.NONE).isEmpty()
        )
    }

    // ---------------- EVERY_CLASS ----------------

    @Test
    fun `每节课模式覆盖全部已启用事件`() {
        val events = listOf(
            event(epoch(day, 8)),
            event(epoch(day, 10)),
            event(epoch(day, 14))
        )
        val specs = compute(events, ReminderMode.EVERY_CLASS)
        assertEquals(3, specs.size)
        // 提前量 = 事件自己的 reminderMinutesBefore（默认 15）
        specs.forEach { spec ->
            val src = events.first { it.id == spec.eventId }
            assertEquals(src.startTime - 15 * 60_000L, spec.fireAt)
        }
    }

    @Test
    fun `关了提醒的事件被跳过`() {
        val specs = compute(
            listOf(event(epoch(day, 8)), event(epoch(day, 10), enabled = false)),
            ReminderMode.EVERY_CLASS
        )
        assertEquals(1, specs.size)
    }

    @Test
    fun `窗口外的事件不排`() {
        val specs = compute(
            listOf(
                event(epoch(day.minusDays(1), 8)),  // 窗口前
                event(epoch(day.plusDays(1), 8))    // 窗口后（== to 边界之外）
            ),
            ReminderMode.EVERY_CLASS
        )
        assertTrue(specs.isEmpty())
    }

    // ---------------- 全局提前量 ----------------

    @Test
    fun `第一节课模式用全局提前量`() {
        val e = event(epoch(day, 8), minutesBefore = 15)
        val spec = compute(listOf(e), ReminderMode.FIRST_OF_SESSION, globalLead = 30).single()
        assertEquals("全局提前时间生效，无视事件自带值", e.startTime - 30 * 60_000L, spec.fireAt)
    }

    @Test
    fun `每节课模式用全局提前量`() {
        val e = event(epoch(day, 8), minutesBefore = 15)
        val spec = compute(listOf(e), ReminderMode.EVERY_CLASS, globalLead = 30).single()
        assertEquals(e.startTime - 30 * 60_000L, spec.fireAt)
    }

    @Test
    fun `自定义模式用每节课自己的提前量`() {
        val early = event(epoch(day, 8), minutesBefore = 45)
        val late = event(epoch(day, 10), minutesBefore = 5)
        val specs = ReminderPolicy.compute(
            listOf(early, late), ReminderMode.CUSTOM,
            leadMinutes = { it.reminderMinutesBefore },
            zone = zone,
            from = epoch(day, 0),
            to = epoch(day.plusDays(1), 0)
        )
        val byId = specs.associateBy { it.eventId }
        assertEquals(early.startTime - 45 * 60_000L, byId.getValue(early.id).fireAt)
        assertEquals(late.startTime - 5 * 60_000L, byId.getValue(late.id).fireAt)
    }

    // ---------------- FIRST_OF_SESSION ----------------

    @Test
    fun `每时段只留最早一条`() {
        val events = listOf(
            event(epoch(day, 8), title = "上午第一节"),
            event(epoch(day, 10), title = "上午第二节"),
            event(epoch(day, 14), title = "下午第一节"),
            event(epoch(day, 16), title = "下午第二节"),
            event(epoch(day, 19), title = "晚上第一节")
        )
        val specs = compute(events, ReminderMode.FIRST_OF_SESSION)
        assertEquals(3, specs.size)
        assertEquals(
            setOf("上午第一节", "下午第一节", "晚上第一节"),
            specs.map { it.title }.toSet()
        )
    }

    @Test
    fun `时段边界：12 点整算下午`() {
        assertEquals(ReminderPolicy.SESSION_AFTERNOON, ReminderPolicy.sessionOf(12))
        assertEquals(ReminderPolicy.SESSION_MORNING, ReminderPolicy.sessionOf(11))
        assertEquals(ReminderPolicy.SESSION_EVENING, ReminderPolicy.sessionOf(18))
        assertEquals(ReminderPolicy.SESSION_AFTERNOON, ReminderPolicy.sessionOf(17))
    }

    @Test
    fun `时段内最早那条被关闭时顺延到下一条`() {
        val events = listOf(
            event(epoch(day, 8), title = "关了的最早课", enabled = false),
            event(epoch(day, 10), title = "顺延的课")
        )
        val spec = compute(events, ReminderMode.FIRST_OF_SESSION).single()
        assertEquals("顺延的课", spec.title)
    }

    @Test
    fun `跨天分组：两天各三个时段`() {
        // 窗口拉到两天，确认「分组键包含日期」——周二的课不会顶掉周一的
        val events = listOf(
            event(epoch(day, 8), title = "周一上午"),
            event(epoch(day.plusDays(1), 8), title = "周二上午")
        )
        val specs = ReminderPolicy.compute(
            events, ReminderMode.FIRST_OF_SESSION,
            leadMinutes = { 15 },
            zone = zone,
            from = epoch(day, 0),
            to = epoch(day.plusDays(2), 0)
        )
        assertEquals(2, specs.size)
    }

    // ---------------- 去重与字段 ----------------

    @Test
    fun `spec 携带通知所需字段`() {
        val e = event(epoch(day, 8), title = "药理学")
        val spec = compute(listOf(e), ReminderMode.EVERY_CLASS).single()
        assertEquals("药理学", spec.title)
        assertEquals(e.startTime, spec.startTime)
        assertEquals(e.id, spec.eventId)
        assertTrue(spec.fireAt < spec.startTime)
    }

    @Test
    fun `同一事件不重复输出`() {
        // 同一事件传两次（防御调用方去重失败），输出只留一条
        val e = event(epoch(day, 8))
        assertEquals(1, compute(listOf(e, e), ReminderMode.EVERY_CLASS).size)
    }
}

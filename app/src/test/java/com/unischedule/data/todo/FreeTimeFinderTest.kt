package com.unischedule.data.todo

import com.unischedule.data.entity.ScheduleEvent
import com.unischedule.data.util.Fingerprint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId

/**
 * 空闲时间提醒的落点。
 *
 * 关键断言：提醒**绝不落在上课时间里**，且短课间不打扰。
 */
class FreeTimeFinderTest {

    private val zone: ZoneId = ZoneId.of("Asia/Shanghai")
    private val day = LocalDate.of(2026, 9, 7) // 周一

    private var idCounter = 1L

    /** 注意 [on] 参数：跨天用例里事件必须落在对应日期上，否则空闲查找会把它当作过去的课 */
    private fun event(
        start: LocalTime,
        end: LocalTime,
        on: LocalDate = day,
        title: String = "课"
    ) = ScheduleEvent(
        id = idCounter++,
        title = title,
        startTime = on.atTime(start).atZone(zone).toInstant().toEpochMilli(),
        endTime = on.atTime(end).atZone(zone).toInstant().toEpochMilli(),
        timeZone = zone.id,
        fingerprint = "fp$idCounter"
    )

    private fun at(time: LocalTime): LocalDateTime = day.atTime(time)

    // ---------------- 基本查找 ----------------

    @Test
    fun `没课的整天 提醒落在窗口起点`() {
        val slot = FreeTimeFinder.firstFreeSlotOn(day, emptyList(), at(LocalTime.of(7, 0)), zone)
        assertEquals(at(LocalTime.of(8, 0)), slot) // 不早于 DAY_START
    }

    @Test
    fun `上课前的空档被选中`() {
        // 第一节 10:10 开始，从 8:00 起有 130 分钟空档
        val slot = FreeTimeFinder.firstFreeSlotOn(
            day, listOf(event(LocalTime.of(10, 10), LocalTime.of(11, 50))),
            at(LocalTime.of(8, 0)), zone
        )
        assertEquals(at(LocalTime.of(8, 0)), slot)
    }

    @Test
    fun `课间空档够长时选课间`() {
        // 8:00-9:40 有课，下一节 10:10 才开始 → 中间 30 分钟
        val slot = FreeTimeFinder.firstFreeSlotOn(
            day,
            listOf(
                event(LocalTime.of(8, 0), LocalTime.of(9, 40)),
                event(LocalTime.of(10, 10), LocalTime.of(11, 50))
            ),
            at(LocalTime.of(8, 0)), zone
        )
        assertEquals("提醒应落在课间空档的起点", at(LocalTime.of(9, 40)), slot)
    }

    @Test
    fun `短课间被跳过 用更长的空档`() {
        // 课间只有 10 分钟（< 20），应跳过，用下午的长空档
        val slot = FreeTimeFinder.firstFreeSlotOn(
            day,
            listOf(
                event(LocalTime.of(8, 0), LocalTime.of(9, 40)),
                event(LocalTime.of(9, 50), LocalTime.of(11, 50)),
                event(LocalTime.of(14, 0), LocalTime.of(15, 40))
            ),
            at(LocalTime.of(8, 0)), zone
        )
        assertEquals("10 分钟的课间太短，不该打扰", at(LocalTime.of(11, 50)), slot)
    }

    @Test
    fun `全天满课且最后一节到窗口结束 返回 null`() {
        val slot = FreeTimeFinder.firstFreeSlotOn(
            day,
            listOf(event(LocalTime.of(8, 0), LocalTime.of(22, 0))),
            at(LocalTime.of(8, 0)), zone
        )
        assertNull(slot)
    }

    @Test
    fun `课后的尾巴太短则不算`() {
        // 最后一节 21:50 结束，到 22:00 只剩 10 分钟
        val slot = FreeTimeFinder.firstFreeSlotOn(
            day,
            listOf(event(LocalTime.of(20, 0), LocalTime.of(21, 50))),
            at(LocalTime.of(20, 0)), zone
        )
        assertNull(slot)
    }

    @Test
    fun `晚于窗口起点时从指定时刻开始找`() {
        val slot = FreeTimeFinder.firstFreeSlotOn(
            day, emptyList(), at(LocalTime.of(15, 30)), zone
        )
        assertEquals("不该把提醒排到过去", at(LocalTime.of(15, 30)), slot)
    }

    @Test
    fun `窗口之外返回 null`() {
        assertNull(
            FreeTimeFinder.firstFreeSlotOn(day, emptyList(), at(LocalTime.of(22, 30)), zone)
        )
    }

    // ---------------- 跨天 ----------------

    @Test
    fun `当天没空就往后找一天`() {
        val tomorrow = day.plusDays(1)
        val slot = FreeTimeFinder.findNextFreeSlot(
            eventsByDate = mapOf(
                day to listOf(event(LocalTime.of(8, 0), LocalTime.of(22, 0), on = day))
            ),
            from = at(LocalTime.of(8, 0)),
            zone = zone
        )
        assertEquals(tomorrow.atTime(FreeTimeFinder.DAY_START), slot)
    }

    @Test
    fun `连续多天满课 在限定天数内找不到就放弃`() {
        val busy = (0..7).associate { offset ->
            val date = day.plusDays(offset.toLong())
            date to listOf(event(LocalTime.of(8, 0), LocalTime.of(22, 0), on = date))
        }
        assertNull(
            FreeTimeFinder.findNextFreeSlot(busy, at(LocalTime.of(8, 0)), zone, maxDaysAhead = 3)
        )
    }

    @Test
    fun `事件跨天时不会算出负的空档`() {
        // 防御性：脏数据里 end < start 时不应崩，也不应产出过去的时刻
        val broken = ScheduleEvent(
            id = 99,
            title = "脏数据",
            startTime = day.atTime(20, 0).atZone(zone).toInstant().toEpochMilli(),
            endTime = day.atTime(9, 0).atZone(zone).toInstant().toEpochMilli(),
            timeZone = zone.id,
            fingerprint = "broken"
        )
        val slot = FreeTimeFinder.firstFreeSlotOn(
            day, listOf(broken), at(LocalTime.of(8, 0)), zone
        )
        // 结果必须是窗口内的合法时刻（不崩、不乱）
        if (slot != null) {
            assertEquals(day, slot.toLocalDate())
        }
    }
}

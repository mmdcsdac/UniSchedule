package com.unischedule.ui.timetable

import com.unischedule.data.entity.ScheduleEvent
import com.unischedule.data.util.Fingerprint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

/**
 * 网格摆放算法。
 *
 * 输入构造刻意只用最小字段 —— 摆放只看 (天, 节次区间, 课名)，
 * 其它字段与算法无关，这也保证测试不依赖无关细节。
 */
class BlockLayoutTest {

    private val zone = ZoneId.of("Asia/Shanghai")

    private var idCounter = 1L

    private fun event(
        title: String,
        day: Int,          // 1=周一 … 7=周日
        startPeriod: Int,  // 1-based
        endPeriod: Int,
        groupTag: String? = null
    ) = ScheduleEvent(
        id = idCounter++,
        title = title,
        startTime = 0L,
        endTime = 0L,
        timeZone = "Asia/Shanghai",
        periodStart = startPeriod,
        periodEnd = endPeriod,
        weekNumber = 1,
        dayOfWeek = day,
        groupTag = groupTag,
        fingerprint = Fingerprint.of(title, 0L, null, groupTag)
    )

    @Test
    fun `不同天互不干扰`() {
        val placed = BlockLayout.layout(
            listOf(
                event("病理学", 1, 1, 2),
                event("药理学", 2, 1, 2)
            ),
            maxPeriod = 12, zone = zone
        )
        assertEquals(2, placed.size)
        placed.forEach { assertEquals(1, it.columnCount) }
    }

    @Test
    fun `同槽位两门课分成两列各占一半`() {
        val placed = BlockLayout.layout(
            listOf(
                event("病理学", 1, 3, 4),
                event("药理学", 1, 3, 4)
            ),
            maxPeriod = 12, zone = zone
        )
        assertEquals(2, placed.size)
        placed.forEach { assertEquals("同槽位两门课，列宽应各半", 2, it.columnCount) }
        // 两列索引必须不同
        assertEquals(2, placed.map { it.columnIndex }.toSet().size)
    }

    @Test
    fun `节次错开不重叠保持整宽`() {
        val placed = BlockLayout.layout(
            listOf(
                event("病理学", 1, 1, 2),
                event("药理学", 1, 3, 4)
            ),
            maxPeriod = 12, zone = zone
        )
        placed.forEach { assertEquals(1, it.columnCount) }
    }

    @Test
    fun `部分重叠只分走重叠段的宽度`() {
        // 病理学 3-4，药理学 4-5：只有第 4 节重叠 → 两列
        val placed = BlockLayout.layout(
            listOf(
                event("病理学", 1, 3, 4),
                event("药理学", 1, 4, 5)
            ),
            maxPeriod = 12, zone = zone
        )
        placed.forEach { assertEquals(2, it.columnCount) }
    }

    @Test
    fun `三块连环重叠`() {
        // A 3-4 / B 4-5 / C 3-5：三块互相都摸得到
        val placed = BlockLayout.layout(
            listOf(
                event("A", 1, 3, 4),
                event("B", 1, 4, 5),
                event("C", 1, 3, 5)
            ),
            maxPeriod = 12, zone = zone
        )
        placed.forEach { assertEquals(3, it.columnCount) }
    }

    @Test
    fun `同课名同槽位合并成一块并带角标数量`() {
        // PBL 11 个组：合并成 1 块，事件数 11
        val events = (1..11).map { event("PBL专题教学（二）", 1, 9, 10, groupTag = "第${it}组") }
        val placed = BlockLayout.layout(events, maxPeriod = 12, zone = zone)
        assertEquals(1, placed.size)
        assertEquals(11, placed.single().block.events.size)
        assertEquals(1, placed.single().columnCount)
    }

    @Test
    fun `同课名不同节次不合并`() {
        val placed = BlockLayout.layout(
            listOf(
                event("病理学", 1, 1, 2),
                event("病理学", 1, 3, 4)
            ),
            maxPeriod = 12, zone = zone
        )
        assertEquals(2, placed.size)
    }

    @Test
    fun `合并只看课名不看分组 —— 不同课名同槽位是两列`() {
        // 体育选课：不同课名同时上
        val placed = BlockLayout.layout(
            listOf(
                event("大三-篮球上", 5, 7, 8),
                event("大三-腰旗橄榄球 上", 5, 7, 8)
            ),
            maxPeriod = 12, zone = zone
        )
        assertEquals(2, placed.size)
        placed.forEach { assertEquals(2, it.columnCount) }
    }

    @Test
    fun `周日的课 dayIndex=6`() {
        val placed = BlockLayout.layout(
            listOf(event("晚自习", 7, 11, 12)),
            maxPeriod = 12, zone = zone
        )
        assertEquals(1, placed.size)
        assertEquals(6, placed.single().block.dayIndex)
    }

    @Test
    fun `缺节次的课按默认作息表反查`() {
        // 08:00-09:40 = 第 1-2 节（DEFAULT 表），无 periodStart/End
        val ev = ScheduleEvent(
            id = idCounter++,
            title = "早课",
            startTime = LocalDate.of(2026, 9, 7).atTime(8, 0).atZone(zone).toInstant().toEpochMilli(),
            endTime = LocalDate.of(2026, 9, 7).atTime(9, 40).atZone(zone).toInstant().toEpochMilli(),
            timeZone = "Asia/Shanghai",
            periodStart = null,
            periodEnd = null,
            weekNumber = 1,
            dayOfWeek = 1,
            fingerprint = Fingerprint.of("早课", 0L, null, null)
        )
        val placed = BlockLayout.layout(listOf(ev), maxPeriod = 12, zone = zone)
        assertEquals(1, placed.size)
        assertEquals(0, placed.single().block.startSlot)
        assertEquals(1, placed.single().block.endSlot)
    }

    @Test
    fun `超出网格节数的事件被丢弃而不是越界`() {
        val placed = BlockLayout.layout(
            listOf(event("超长课", 1, 13, 14)),
            maxPeriod = 12, zone = zone
        )
        // 节次 13 超出 12 节的网格 → 摆不下，丢弃
        assertTrue(placed.isEmpty())
    }

    @Test
    fun `空输入输出空`() {
        assertTrue(BlockLayout.layout(emptyList(), maxPeriod = 12, zone = zone).isEmpty())
    }
}

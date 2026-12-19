package com.unischedule.parser

import com.unischedule.data.entity.PeriodTable
import com.unischedule.data.entity.resolveActivePeriodTable
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

/**
 * 作息表的序列化与「当前生效」解析。
 *
 * 序列化格式是自描述文本（1=08:00-08:45;…），
 * 这段测试锁住格式本身 —— 数据库里已有的数据依赖它不变。
 */
class PeriodTablePersistenceTest {

    private val zone = ZoneId.of("Asia/Shanghai")

    private fun epoch(date: LocalDate): Long =
        date.atStartOfDay(zone).toInstant().toEpochMilli()

    // ---------------- 序列化往返 ----------------

    @Test
    fun `默认表序列化再解析完全一致`() {
        val text = PeriodTimeTable.formatEntries(PeriodTimeTable.DEFAULT.slots)
        val parsed = PeriodTimeTable.parseEntries(text)
        assertEquals(PeriodTimeTable.DEFAULT.slots, parsed)
    }

    @Test
    fun `单节往返`() {
        val text = PeriodTimeTable.formatEntries(mapOf(1 to (LocalTime.of(8, 30) to LocalTime.of(9, 15))))
        assertEquals("1=08:30-09:15", text)
        assertEquals(
            mapOf(1 to (LocalTime.of(8, 30) to LocalTime.of(9, 15))),
            PeriodTimeTable.parseEntries(text)
        )
    }

    @Test
    fun `坏段被跳过而不是整表作废`() {
        val parsed = PeriodTimeTable.parseEntries(
            "1=08:00-08:45;损坏的段;2=08:55-09:40;3=10:10-;4=abc"
        )
        assertEquals(
            mapOf(
                1 to (LocalTime.of(8, 0) to LocalTime.of(8, 45)),
                2 to (LocalTime.of(8, 55) to LocalTime.of(9, 40))
            ),
            parsed
        )
    }

    @Test
    fun `空文本解析为空表`() {
        assert(PeriodTimeTable.parseEntries("").isEmpty())
        assert(PeriodTimeTable.parseEntries(";;").isEmpty())
    }

    // ---------------- 生效解析 ----------------

    private fun table(
        id: Long,
        name: String,
        from: LocalDate? = null,
        to: LocalDate? = null,
        createdAt: Long = id
    ) = PeriodTable(
        id = id,
        name = name,
        effectiveFrom = from?.let { epoch(it) },
        effectiveTo = to?.let { epoch(it) },
        entriesText = "",
        createdAt = createdAt
    )

    private val today = LocalDate.of(2026, 11, 1) // 冬季学期

    @Test
    fun `日期范围内的表生效 含边界当天`() {
        val tables = listOf(
            table(1, "冬季作息", from = today, to = today.plusDays(30))
        )
        assertEquals("冬季作息", resolveActivePeriodTable(tables, epoch(today))?.name)
        // 边界当天（含）仍生效
        assertEquals(
            "冬季作息",
            resolveActivePeriodTable(tables, epoch(today.plusDays(30)))?.name
        )
        // 范围结束后失效
        assertNull(resolveActivePeriodTable(tables, epoch(today.plusDays(31))))
    }

    @Test
    fun `多张范围表时先建立者优先`() {
        val tables = listOf(
            table(2, "后建的", from = today, to = today.plusDays(10), createdAt = 200),
            table(1, "先建的", from = today, to = today.plusDays(10), createdAt = 100)
        )
        assertEquals("先建的", resolveActivePeriodTable(tables, epoch(today))?.name)
    }

    @Test
    fun `范围内没有命中时回退到无范围表`() {
        val tables = listOf(
            table(1, "夏季作息", from = LocalDate.of(2026, 6, 1), to = LocalDate.of(2026, 8, 31)),
            table(2, "常驻作息")
        )
        assertEquals("常驻作息", resolveActivePeriodTable(tables, epoch(today))?.name)
    }

    @Test
    fun `全部不命中返回 null`() {
        val tables = listOf(
            table(1, "夏季作息", from = LocalDate.of(2026, 6, 1), to = LocalDate.of(2026, 8, 31))
        )
        assertNull(resolveActivePeriodTable(tables, epoch(today)))
        assertNull(resolveActivePeriodTable(emptyList(), epoch(today)))
    }
}

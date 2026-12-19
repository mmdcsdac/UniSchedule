package com.unischedule.data.export

import com.unischedule.data.entity.ScheduleEvent
import com.unischedule.data.util.Fingerprint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets
import java.time.LocalDate
import java.time.ZoneId

/**
 * CSV 导出：BOM、表头、数据、特殊字符（逗号在字段内时 OpenCSV 自动加引号）。
 */
class CsvExporterTest {

    private val zone = ZoneId.of("Asia/Shanghai")

    private fun epoch(date: LocalDate, hour: Int, minute: Int = 0): Long =
        date.atTime(hour, minute).atZone(zone).toInstant().toEpochMilli()

    @Test
    fun `开头是 UTF-8 BOM`() {
        val out = ByteArrayOutputStream()
        CsvExporter.write(emptyList(), out, zone)
        val bytes = out.toByteArray()
        assertEquals(0xEF.toByte(), bytes[0])
        assertEquals(0xBB.toByte(), bytes[1])
        assertEquals(0xBF.toByte(), bytes[2])
    }

    @Test
    fun `表头与一行数据`() {
        val event = ScheduleEvent(
            id = 1,
            title = "药理学",
            startTime = epoch(LocalDate.of(2026, 9, 7), 8),
            endTime = epoch(LocalDate.of(2026, 9, 7), 9, 40),
            timeZone = "Asia/Shanghai",
            location = "2号教学楼20小(5层)",
            weekNumber = 1,
            dayOfWeek = 1,
            periodStart = 1,
            periodEnd = 2,
            fingerprint = Fingerprint.of("药理学", 0, null, null)
        )
        val out = ByteArrayOutputStream()
        CsvExporter.write(listOf(event), out, zone)

        val text = out.toString(StandardCharsets.UTF_8.name()).removePrefix("﻿")
        val lines = text.trim().split("\r\n", "\n")
        assertEquals(2, lines.size)
        assertEquals(XlsxExporter.HEADERS.joinToString(",") { "\"$it\"" }, lines[0])
        // OpenCSV 默认把每个字段都用引号包裹
        val cells = lines[1].split(",")
        assertEquals("\"药理学\"", cells[0])
        assertEquals("\"2026-09-07\"", cells[1])
        assertEquals("\"08:00\"", cells[4])
        assertEquals("\"1-2\"", cells[3])
    }

    @Test
    fun `字段内含逗号时被引号包裹`() {
        val event = ScheduleEvent(
            id = 1,
            title = "医学心理学",
            startTime = epoch(LocalDate.of(2026, 9, 7), 8),
            endTime = epoch(LocalDate.of(2026, 9, 7), 9, 40),
            timeZone = "Asia/Shanghai",
            location = "基础医学院,形态楼",
            fingerprint = Fingerprint.of("医学心理学", 0, null, null)
        )
        val out = ByteArrayOutputStream()
        CsvExporter.write(listOf(event), out, zone)
        val text = out.toString(StandardCharsets.UTF_8.name())
        assertTrue(
            "含逗号的字段应被引号包裹",
            text.contains("\"基础医学院,形态楼\"")
        )
    }
}

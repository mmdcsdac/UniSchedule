package com.unischedule.widget

import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

class WidgetPresentationTest {

    private val zone = ZoneId.of("Asia/Shanghai")
    private val now = LocalDate.of(2026, 12, 22).atTime(10, 0).atZone(zone).toInstant().toEpochMilli()

    @Test
    fun `待办截止今天明天与无截止`() {
        val today18 = LocalDate.of(2026, 12, 22).atTime(18, 30).atZone(zone).toInstant().toEpochMilli()
        val tomorrow9 = LocalDate.of(2026, 12, 23).atTime(9, 5).atZone(zone).toInstant().toEpochMilli()
        assertEquals("今天 18:30", WidgetPresentation.todoDueText(today18, now, zone))
        assertEquals("明天 09:05", WidgetPresentation.todoDueText(tomorrow9, now, zone))
        assertEquals("", WidgetPresentation.todoDueText(null, now, zone))
    }

    @Test
    fun `待办跨月显示具体日期`() {
        val later = LocalDate.of(2027, 1, 3).atTime(14, 0).atZone(zone).toInstant().toEpochMilli()
        assertEquals("1月3日 14:00", WidgetPresentation.todoDueText(later, now, zone))
    }

    @Test
    fun `刷题组件文案与日期戳`() {
        assertEquals("18 道待刷", WidgetPresentation.dueHeadline(18))
        assertEquals("今日已清空", WidgetPresentation.dueHeadline(0))
        assertEquals("今日已答 5 次", WidgetPresentation.answeredSubline(5))
        assertEquals("点右侧开始刷题", WidgetPresentation.answeredSubline(0))
        assertEquals("2026-12-22", WidgetPresentation.todayStamp(now, zone))
        assertEquals("2026-12-22T00:00:00", WidgetPresentation.dayStartStamp(now, zone))
    }
}

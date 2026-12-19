package com.unischedule.parser

import com.unischedule.parser.io.TimetableTemplate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 课表模板必须真的能被解析器吃下去。
 *
 * 这份模板会展示在导入向导第一步（并支持复制 / 分享给别人填），
 * 一旦解析规则改了而模板没跟上，用户照着模板填出来的文件反而导不进去 ——
 * 这个测试就是为了让那种情况先在这里变红。
 */
class TimetableTemplateTest {

    private fun reader() = MemoryTableReader.of(
        titles = listOf(TimetableTemplate.HEADERS),
        data = TimetableTemplate.ROWS
    )

    @Test
    fun `模板能解析出全部课程`() {
        val result = UniversalCourseParser().parse(reader())

        assertEquals(3, result.events.size)
        assertTrue("模板不应产生阻断性问题：${result.warnings}", result.warnings.none { it.fatal })
    }

    @Test
    fun `模板里的课程名与日期被正确识别`() {
        val events = UniversalCourseParser().parse(reader()).events

        assertEquals(
            listOf("内科学", "诊断学", "病理学"),
            events.sortedBy { it.startTime }.map { it.title }
        )
        // 2026-09-07 是周一：日期列被正确解析
        assertEquals(1, events.first { it.title == "内科学" }.dayOfWeek)
    }

    @Test
    fun `模板的 CSV 文本与解析器用的行一致`() {
        val lines = TimetableTemplate.csv.trim().lines()
        assertEquals(1 + TimetableTemplate.ROWS.size, lines.size)
        assertEquals(TimetableTemplate.HEADERS.joinToString(","), lines.first())
        assertTrue(TimetableTemplate.FILE_NAME.endsWith(".csv"))
    }
}

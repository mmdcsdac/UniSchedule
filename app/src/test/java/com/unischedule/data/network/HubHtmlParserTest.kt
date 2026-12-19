package com.unischedule.data.network

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 日课表 HTML 解析。
 *
 * fixture 按**真实页面**的结构手写（Element UI 的 el-table：表头在
 * `<table class="el-table__header">`、数据在 `<table class="el-table__body">`
 * 的 `<tr class="el-table__row">` 里，单元格内容包在 `<div class="cell">`，
 * 可能再套一层 `<span>`），字段值取自真实课表。
 *
 * 这个测试的价值在于：学校一旦换前端框架，它会立刻红 ——
 * 而不是等到用户发现「导入 0 条」。
 */
class HubHtmlParserTest {

    private fun cell(text: String, index: Int) =
        """<td rowspan="1" colspan="1" class="el-table_1_column_$index is-center el-table__cell">""" +
            """<div class="cell">$text</div></td>"""

    private fun row(vararg cells: String) =
        """<tr class="el-table__row">${cells.joinToString("")}</tr>"""

    private val headers = listOf(
        "序号", "周次", "日期", "星期", "节次", "起始时间",
        "课程名称", "授课形式", "年级", "课堂名称", "上课地点"
    )

    /** 生成一份结构与真实页面一致的日课表 HTML */
    private fun page(vararg rows: String): String = """
        <div class="el-card__body">
          <div class="el-table el-table--border">
            <div class="el-table__header-wrapper">
              <table cellspacing="0" cellpadding="0" border="0" class="el-table__header">
                <colgroup><col name="el-table_1_column_1" width="50"></colgroup>
                <thead><tr class="table-header-row">
                  ${headers.mapIndexed { i, h ->
                    """<th class="el-table_1_column_${i + 1} is-leaf el-table__cell">""" +
                        """<div class="cell">$h</div></th>"""
                  }.joinToString("")}
                </tr></thead>
              </table>
            </div>
            <div class="el-table__body-wrapper">
              <table cellspacing="0" cellpadding="0" border="0" class="el-table__body">
                <tbody>${rows.joinToString("")}</tbody>
              </table>
            </div>
          </div>
        </div>
    """.trimIndent()

    /** 真实的第一行：2026-9-10 星期四 1-2节 物理诊断学 */
    private val realRow1 = row(
        cell("""<span style="font-weight: bold;">01</span>""", 1),
        cell("<span>第2周 </span>", 2),
        cell("2026-9-10", 3),
        cell("<span>星期四 </span>", 4),
        cell("1-2节", 5),
        cell("08:00", 6),
        cell("物理诊断学", 7),
        cell("", 8),
        cell("2024", 9),
        cell("临床五年一大班,影像,麻醉", 10),
        cell("2号教学楼3大", 11)
    )

    private val realRow2 = row(
        cell("02", 1),
        cell("第2周", 2),
        cell("2026-9-10", 3),
        cell("星期四", 4),
        cell("3-4节", 5),
        cell("10:10", 6),
        cell("全球健康", 7),
        cell("", 8),
        cell("2024", 9),
        cell("影像,麻醉", 10),
        cell("2号教学楼20小", 11)
    )

    // ---------------- 正常解析 ----------------

    @Test
    fun `解析出 11 列表头`() {
        val table = HubHtmlParser.parseDayTable(page(realRow1))!!
        assertEquals(headers, table.headers)
    }

    @Test
    fun `解析出数据行且字段正确`() {
        val table = HubHtmlParser.parseDayTable(page(realRow1, realRow2))!!
        assertEquals(2, table.rows.size)

        val first = table.rows[0]
        assertEquals(11, first.size)
        assertEquals("01", first[0])          // 序号（嵌套 span 也要取到）
        assertEquals("第2周", first[1])
        assertEquals("2026-9-10", first[2])
        assertEquals("星期四", first[3])
        assertEquals("1-2节", first[4])
        assertEquals("08:00", first[5])       // 只有开始时刻，没有结束
        assertEquals("物理诊断学", first[6])
        assertEquals("", first[7])            // 授课形式为空
        assertEquals("2024", first[8])
        assertEquals("临床五年一大班,影像,麻醉", first[9])
        assertEquals("2号教学楼3大", first[10])  // 地点省略了楼层后缀

        assertEquals("全球健康", table.rows[1][6])
    }

    @Test
    fun `空单元格解析为空串而不是丢列`() {
        val table = HubHtmlParser.parseDayTable(page(realRow1))!!
        // 授课形式一列在真实数据里是空的，必须仍占一个位置
        assertEquals(11, table.rows[0].size)
        assertEquals("", table.rows[0][7])
    }

    @Test
    fun `空白与换行被规范化`() {
        val table = HubHtmlParser.parseDayTable(page(realRow1))!!
        assertEquals("第2周", table.rows[0][1]) // 原文是 "第2周 "（带尾空格）
        assertEquals("星期四", table.rows[0][3])
    }

    // ---------------- 边界 ----------------

    @Test
    fun `表格为空时返回空表而不是 null`() {
        val table = HubHtmlParser.parseDayTable(page())!!
        assertEquals(headers, table.headers)
        assertTrue("当天没课时 rows 应为空，但它不是解析失败", table.isEmpty)
    }

    @Test
    fun `页面里没有课表表格时返回 null`() {
        // 未登录会被踹回登录页，那里没有 el-table__body
        assertNull(HubHtmlParser.parseDayTable("<html><body>请登录</body></html>"))
    }

    @Test
    fun `只有表头没有表体时返回 null`() {
        val html = """
            <table class="el-table__header"><thead><tr>
            <th><div class="cell">序号</div></th></tr></thead></table>
        """.trimIndent()
        assertNull(HubHtmlParser.parseDayTable(html))
    }

    @Test
    fun `单元格里的 HTML 实体被正确还原`() {
        val r = row(
            cell("01", 1), cell("第2周", 2), cell("2026-9-10", 3), cell("星期四", 4),
            cell("1-2节", 5), cell("08:00", 6), cell("医学&amp;统计学", 7),
            cell("", 8), cell("2024", 9), cell("A&lt;B", 10), cell("2号楼", 11)
        )
        val table = HubHtmlParser.parseDayTable(page(r))!!
        assertEquals("医学&统计学", table.rows[0][6])
        assertEquals("A<B", table.rows[0][9])
    }

    @Test
    fun `表头里的序号列不参与角色映射但列位保留`() {
        // 序号/年级两列在别名表里没有对应角色，解析器要保留它们，
        // 由 UniversalCourseParser 决定忽不忽略 —— 不能在这里吞掉
        val table = HubHtmlParser.parseDayTable(page(realRow1))!!
        assertEquals("序号", table.headers[0])
        assertEquals("年级", table.headers[8])
        assertEquals("01", table.rows[0][0])
        assertEquals("2024", table.rows[0][8])
    }
}

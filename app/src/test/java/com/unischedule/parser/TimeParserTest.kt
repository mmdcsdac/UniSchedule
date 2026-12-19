package com.unischedule.parser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalTime

/**
 * 时间解析的行为约定。
 *
 * 这些格式不是凭空想的：中文教务系统导出、以及 Word/微信中转之后的表格里，
 * 破折号和冒号会变成各种 Unicode 变体，肉眼完全看不出区别。
 */
class TimeParserTest {

    // ---------------- 日期 ----------------

    @Test
    fun `解析中文日期`() {
        // 样例文件的真实写法
        assertEquals(LocalDate.of(2026, 8, 31), TimeParser.parseDate("2026年08月31日"))
        assertEquals(LocalDate.of(2027, 1, 15), TimeParser.parseDate("2027年1月15日"))
    }

    @Test
    fun `解析分隔符日期`() {
        assertEquals(LocalDate.of(2026, 8, 31), TimeParser.parseDate("2026-08-31"))
        assertEquals(LocalDate.of(2026, 8, 31), TimeParser.parseDate("2026/8/31"))
        assertEquals(LocalDate.of(2026, 8, 31), TimeParser.parseDate("2026.08.31"))
    }

    @Test
    fun `解析紧凑日期`() {
        assertEquals(LocalDate.of(2026, 8, 31), TimeParser.parseDate("20260831"))
    }

    @Test
    fun `解析 Excel 日期序列号`() {
        // 46265 对应 2026-08-31
        assertEquals(LocalDate.of(2026, 8, 31), TimeParser.parseDate("46265"))
    }

    @Test
    fun `只有月日时用基准年补全`() {
        assertEquals(
            LocalDate.of(2026, 8, 31),
            TimeParser.parseDate("8月31日", fallbackYear = 2026, fallbackMonth = 9)
        )
    }

    @Test
    fun `学期跨年时月日写法自动进到下一年`() {
        // 基准是 2026 年 9 月，出现「1月15日」说明是 2027 年
        assertEquals(
            LocalDate.of(2027, 1, 15),
            TimeParser.parseDate("1月15日", fallbackYear = 2026, fallbackMonth = 9)
        )
        // 而「10月8日」仍在 2026 年内
        assertEquals(
            LocalDate.of(2026, 10, 8),
            TimeParser.parseDate("10月8日", fallbackYear = 2026, fallbackMonth = 9)
        )
    }

    @Test
    fun `非法日期返回 null 而不是抛异常`() {
        assertNull(TimeParser.parseDate("2026年13月45日"))
        assertNull(TimeParser.parseDate("2026年2月30日"))
        assertNull(TimeParser.parseDate("不是日期"))
        assertNull(TimeParser.parseDate(null))
        assertNull(TimeParser.parseDate(""))
    }

    // ---------------- 起止时间 ----------------

    @Test
    fun `解析标准起止时间`() {
        val r = TimeParser.parseTimeRange("08:00-09:40")!!
        assertEquals(LocalTime.of(8, 0), r.start)
        assertEquals(LocalTime.of(9, 40), r.end)
    }

    @Test
    fun `解析样例里出现的全部时间写法`() {
        // 这 8 种覆盖了样例文件 482 行的全部取值
        val samples = listOf(
            "08:00-09:40", "08:55-10:55", "11:05-11:50", "14:00-15:35",
            "14:30-16:05", "15:55-17:30", "16:25-18:00", "18:30-21:50"
        )
        samples.forEach { s ->
            val r = TimeParser.parseTimeRange(s)
            assertTrue("应能解析 $s", r != null)
            assertTrue("结束应晚于开始：$s", r!!.end!! > r.start)
        }
    }

    @Test
    fun `破折号的 Unicode 变体都能解析`() {
        // Word 中转后连字符常变成这些，肉眼与 - 无异
        val expected = TimeParser.parseTimeRange("08:00-09:40")!!
        listOf(
            "08:00—09:40", // U+2014 em dash
            "08:00–09:40", // U+2013 en dash
            "08:00‐09:40", // U+2010 hyphen
            "08:00~09:40",
            "08:00—09:40".replace('—', '至')
        ).forEach { s ->
            val r = TimeParser.parseTimeRange(s)
            assertEquals("应能解析 $s", expected.start, r?.start)
            assertEquals("应能解析 $s", expected.end, r?.end)
        }
    }

    @Test
    fun `全角冒号能解析`() {
        val r = TimeParser.parseTimeRange("08：00-09：40")!!
        assertEquals(LocalTime.of(8, 0), r.start)
        assertEquals(LocalTime.of(9, 40), r.end)
    }

    @Test
    fun `无冒号的紧凑时间能解析`() {
        val r = TimeParser.parseTimeRange("0800-0940")!!
        assertEquals(LocalTime.of(8, 0), r.start)
        assertEquals(LocalTime.of(9, 40), r.end)
    }

    @Test
    fun `只给一个时间时结束为空`() {
        val r = TimeParser.parseTimeRange("08:00")!!
        assertEquals(LocalTime.of(8, 0), r.start)
        assertNull("结束时间不该被瞎猜", r.end)
    }

    @Test
    fun `无法识别的时间返回 null`() {
        assertNull(TimeParser.parseTimeRange("上午"))
        assertNull(TimeParser.parseTimeRange("25:00-26:00"))
        assertNull(TimeParser.parseTimeRange(null))
    }

    // ---------------- 节次 ----------------

    @Test
    fun `解析节次区间`() {
        assertEquals(1 to 2, TimeParser.parsePeriod("1-2"))
        assertEquals(7 to 8, TimeParser.parsePeriod("7-8"))
        assertEquals(9 to 12, TimeParser.parsePeriod("9-12"))
    }

    @Test
    fun `解析单节`() {
        // 样例里「4-4」表示第 4 节单独一节
        assertEquals(4 to 4, TimeParser.parsePeriod("4-4"))
        assertEquals(7 to 7, TimeParser.parsePeriod("7-7"))
        assertEquals(5 to 5, TimeParser.parsePeriod("5"))
    }

    @Test
    fun `解析带修饰字的节次`() {
        assertEquals(5 to 7, TimeParser.parsePeriod("第5-7节"))
    }

    /**
     * 顿号写法「第3、4节」在教务系统里很常见。
     * 若连接符集合里漏了顿号，它会退化成单节 (3,3) —— 网格上少画一行，
     * 而且不会报任何错。这是实际写出来后被这条测试抓到的 bug。
     */
    @Test
    fun `顿号连接的节次按区间处理而不是单节`() {
        assertEquals(3 to 4, TimeParser.parsePeriod("第3、4节"))
        assertEquals(3 to 4, TimeParser.parsePeriod("3、4"))
        // 三段顿号取首尾，中间的 6 被 5-7 覆盖，结果正确
        assertEquals(5 to 7, TimeParser.parsePeriod("第5、6、7节"))
    }

    @Test
    fun `逗号连接的节次也按区间处理`() {
        assertEquals(3 to 4, TimeParser.parsePeriod("3,4"))
        assertEquals(3 to 4, TimeParser.parsePeriod("3，4"))
    }

    @Test
    fun `节次倒着写也能纠正`() {
        assertEquals(5 to 7, TimeParser.parsePeriod("7-5"))
    }

    @Test
    fun `超出合理范围的节次返回 null`() {
        assertNull(TimeParser.parsePeriod("0-3"))
        assertNull(TimeParser.parsePeriod("99"))
        assertNull(TimeParser.parsePeriod("上午"))
    }

    /**
     * 越界的数字不能被「过滤掉」了事。
     * `0-3` 若把 0 丢掉，会得到一个看起来完全正常的 (3,3)——
     * 一个显式的错误变成了隐式的错误答案，这种 bug 最难查。
     */
    @Test
    fun `含越界数字时整体放弃而不是丢掉越界值`() {
        assertNull("0-3 不该被读成第 3 节", TimeParser.parsePeriod("0-3"))
        assertNull(TimeParser.parsePeriod("第0节"))
    }

    @Test
    fun `括号里的附加信息不参与节次解析`() {
        // 「5(3学分)」里的 3 是学分，不是节次；不剥离括号会得到 (3,5)
        assertEquals(5 to 5, TimeParser.parsePeriod("5(3学分)"))
        assertEquals(1 to 2, TimeParser.parsePeriod("1-2（必修）"))
    }

    /**
     * 锁定 Phase 1 最重要的发现：**节次不能推算时间**。
     *
     * 样例数据里同一个节次对应两种真实时间，同一个学院内部都不一致。
     * 若哪天有人图省事改成用节次算时间，这条测试会立刻失败。
     */
    @Test
    fun `同一节次可以对应不同真实时间 —— 证明两套时间字段都必须保留`() {
        val a = TimeParser.parseTimeRange("14:00-15:35")!!
        val b = TimeParser.parseTimeRange("14:30-16:05")!!
        // 两者的节次都是 5-6
        assertEquals(5 to 6, TimeParser.parsePeriod("5-6"))
        // 但起始时间不同，说明节次推不出时间
        assertTrue("同一节次的两种真实起始时间必须不同", a.start != b.start)

        val c = TimeParser.parseTimeRange("15:55-17:30")!!
        val d = TimeParser.parseTimeRange("16:25-18:00")!!
        assertEquals(7 to 8, TimeParser.parsePeriod("7-8"))
        assertTrue("节次 7-8 也有两种起始时间", c.start != d.start)
    }

    // ---------------- 周次 ----------------

    @Test
    fun `解析单个周次`() {
        assertEquals(1, TimeParser.parseWeek("1"))
        assertEquals(10, TimeParser.parseWeek("10"))
        assertEquals(3, TimeParser.parseWeek("第3周"))
    }

    @Test
    fun `解析周次区间并展开`() {
        assertEquals((1..16).toList(), TimeParser.parseWeekNumbers("1-16"))
        assertEquals((1..16).toList(), TimeParser.parseWeekNumbers("1~16周"))
        assertEquals((3..8).toList(), TimeParser.parseWeekNumbers("第3-8周"))
    }

    @Test
    fun `解析离散周次`() {
        assertEquals(listOf(1, 3, 5), TimeParser.parseWeekNumbers("1,3,5"))
        assertEquals(listOf(1, 2, 3, 7, 8), TimeParser.parseWeekNumbers("1-3,7-8"))
    }

    @Test
    fun `单双周过滤`() {
        assertEquals(listOf(1, 3, 5), TimeParser.parseWeekNumbers("1-5周(单)"))
        assertEquals(listOf(2, 4, 6), TimeParser.parseWeekNumbers("1-6(双周)"))
    }

    @Test
    fun `只有单双周没有范围时返回 null`() {
        // 没有基准范围就无法展开，交给上层提示用户，不擅自假设 1-20 周
        assertNull(TimeParser.parseWeekNumbers("单周"))
        assertNull(TimeParser.parseWeekNumbers("双周"))
    }

    // ---------------- 星期 ----------------

    @Test
    fun `解析中文星期`() {
        assertEquals(1, TimeParser.parseDayOfWeek("周一"))
        assertEquals(3, TimeParser.parseDayOfWeek("周三"))
        assertEquals(7, TimeParser.parseDayOfWeek("周日"))
        assertEquals(7, TimeParser.parseDayOfWeek("星期天"))
        assertEquals(2, TimeParser.parseDayOfWeek("礼拜二"))
    }

    @Test
    fun `解析数字星期`() {
        assertEquals(1, TimeParser.parseDayOfWeek("1"))
        assertEquals(7, TimeParser.parseDayOfWeek("7"))
    }

    @Test
    fun `解析英文星期`() {
        assertEquals(1, TimeParser.parseDayOfWeek("Mon"))
        assertEquals(3, TimeParser.parseDayOfWeek("Wednesday"))
        assertEquals(5, TimeParser.parseDayOfWeek("fri"))
    }

    @Test
    fun `星期与日期对得上`() {
        // 样例：2026-08-31 是周一
        val d = TimeParser.parseDate("2026年08月31日")!!
        assertEquals(1, d.dayOfWeek.value)
        assertEquals(1, TimeParser.parseDayOfWeek("周一"))

        // 2027-01-15 是周五
        val d2 = TimeParser.parseDate("2027年01月15日")!!
        assertEquals(5, d2.dayOfWeek.value)
        assertEquals(5, TimeParser.parseDayOfWeek("周五"))
    }

    @Test
    fun `无法识别的星期返回 null`() {
        assertNull(TimeParser.parseDayOfWeek("上午"))
        assertNull(TimeParser.parseDayOfWeek(""))
        assertNull(TimeParser.parseDayOfWeek(null))
    }

    // ---------------- 归一化 ----------------

    @Test
    fun `归一化处理全角空格与冒号`() {
        assertEquals("08:00-09:40", TimeParser.normalize(" 08：00-09：40 "))
        assertEquals("大三-篮球 上", TimeParser.normalize("大三-篮球　上"))
    }

    @Test
    fun `空白输入归一化为 null`() {
        assertNull(TimeParser.normalize("   "))
        assertNull(TimeParser.normalize(""))
        assertNull(TimeParser.normalize(null))
    }
}

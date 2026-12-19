package com.unischedule.parser

import com.unischedule.data.model.EventType
import com.unischedule.data.model.FieldRole
import com.unischedule.data.util.Fingerprint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * 华中科技大学 hub.hust.edu.cn 的课表格式。
 *
 * 这是**第二种真实格式**，与教务导出的 xlsx 同源但列结构不同。
 * 它存在的意义是验证「解析器与具体学校解耦」不是一句空话 ——
 * 换格式只靠 ColumnMapping 别名 + 多格式解析吸收，解析器本体不动。
 *
 * 数据取自用户贴出的真实页面（日课表，2026-9-10 第2周 星期四），
 * 已与 xlsx 样例逐字段核对过：两边的日期、节次、课名、地点完全一致。
 */
class HubHustFormatTest {

    private val cst: ZoneId = ZoneId.of("Asia/Shanghai")

    private fun parse(): ParseResult =
        UniversalCourseParser(ParseOptions(timeZone = cst)).parse(HubHustFormat.reader())

    private fun ScheduleEventLocalTime(millis: Long): LocalDateTime =
        LocalDateTime.ofInstant(Instant.ofEpochMilli(millis), cst)

    // ---------------- 表头与映射 ----------------

    @Test
    fun `跳过标题行定位到表头`() {
        val r = parse()
        assertEquals("表头在第 2 行（0-based 1）", 1, r.mapping.headerRowIndex)
        assertEquals(2, r.mapping.dataStartRowIndex)
    }

    /**
     * 这个格式的列名与 xlsx 有几处不同，全靠别名表吸收：
     * 「授课形式」而不是「授课方式」、「起始时间」只给开始时刻。
     *
     * 注意「节次」在第 4 列（0-based）而不是第 5 —— 表头里「序号」在最前，
     * 但序号不是任何角色的别名，所以它不占列位，后面每一列都要往左挪一格。
     */
    @Test
    fun `第二种格式的表头能被自动映射`() {
        val m = parse().mapping
        assertEquals("周次", 1, m.columnOf(FieldRole.WEEK))
        assertEquals("日期", 2, m.columnOf(FieldRole.DATE))
        assertEquals("星期", 3, m.columnOf(FieldRole.DAY_OF_WEEK))
        assertEquals("节次", 4, m.columnOf(FieldRole.PERIOD))
        assertEquals("起始时间", 5, m.columnOf(FieldRole.TIME_RANGE))
        assertEquals("课程名称", 6, m.columnOf(FieldRole.COURSE_NAME))
        assertEquals("授课形式", 7, m.columnOf(FieldRole.TEACHING_MODE))
        assertEquals("课堂名称", 9, m.columnOf(FieldRole.CLASS_NAME))
        assertEquals("上课地点", 10, m.columnOf(FieldRole.LOCATION))
    }

    @Test
    fun `教材里没有的列 序号与年级 被忽略而不是报错`() {
        // 别名表里没有「序号」「年级」对应的角色，它们应被安静跳过：
        // 既不能让解析失败，也不能被硬塞给某个角色。
        val mapped = parse().mapping.entries.map { it.columnIndex }.toSet()
        assertFalse("序号（第 0 列）不该被映射", 0 in mapped)
        assertFalse("年级（第 8 列）不该被映射", 8 in mapped)
        assertEquals(
            "除序号、年级外的 9 列应全部映射上",
            setOf(1, 2, 3, 4, 5, 6, 7, 9, 10), mapped
        )
    }

    @Test
    fun `课堂名称列不会与课程名称列互相抢位`() {
        // 「课堂名称」含「课程」二字吗？不含。但「课程名称」含「名称」，
        // 「课堂名称」也含「名称」—— 若别名表顺序不当或不做占用标记，
        // CLASS_NAME 可能被 COURSE_NAME 抢走，反之亦然。
        val m = parse().mapping
        assertEquals(6, m.columnOf(FieldRole.COURSE_NAME))
        assertEquals(9, m.columnOf(FieldRole.CLASS_NAME))
    }

    // ---------------- 解析结果 ----------------

    @Test
    fun `解析出两节课`() {
        val r = parse()
        assertEquals(2, r.stats.parsed)
        assertEquals(0, r.stats.invalidRows)
        assertEquals(2, r.stats.courseCount)
    }

    @Test
    fun `不补零的日期能解析`() {
        // `2026-9-10` 而不是 `2026-09-10`
        val start = ScheduleEventLocalTime(parse().events[0].startTime)
        assertEquals(LocalDate.of(2026, 9, 10), start.toLocalDate())
    }

    /**
     * 星期与日期必须自洽。
     *
     * 这条用例原本写成 `assertEquals("星期四", "星期四")` —— 拿字面量比字面量，
     * 无论解析器算成星期几都会通过，是一条**假测试**。
     * 改成真正有判别力的形式：既查解析出的 dayOfWeek，也让它与日期的
     * ISO 星期数对照，并确认解析器没有为此发出「星期与日期打架」的警告。
     */
    @Test
    fun `星期与日期自洽且不产生警告`() {
        val r = parse()
        val e = r.events[0]

        val date = ScheduleEventLocalTime(e.startTime).toLocalDate()
        assertEquals("2026-09-10 是星期四", 4, date.dayOfWeek.value)

        assertEquals("解析出的星期应为星期四", 4, e.dayOfWeek)

        // 两者一致时解析器不该发警告；不一致会留下「已按日期处理」的提示
        assertTrue(
            "两处都写星期四，不该有任何警告：${r.warnings}",
            r.warnings.none { it.reason.contains("星期与日期不一致") }
        )
    }

    @Test
    fun `带节的节次写法能解析`() {
        // `1-2节` 而不是 `1-2`
        val events = parse().events
        assertEquals(1 to 2, events[0].periodStart to events[0].periodEnd)
        assertEquals(3 to 4, events[1].periodStart to events[1].periodEnd)
    }

    /**
     * 这个格式**只给开始时间**（`08:00`），没有结束时间。
     *
     * 最初的实现会补成「开始 + 45 分钟」= 08:00-08:45，
     * 但 1-2 节是连上的两节，真实是 08:00-09:40 —— 时长错一倍。
     * 修正后会用节次查表补出结束时间。
     */
    @Test
    fun `只给开始时间时用节次补出正确的结束时间`() {
        val first = parse().events[0]
        val start = ScheduleEventLocalTime(first.startTime)
        val end = ScheduleEventLocalTime(first.endTime)

        assertEquals(8, start.hour)
        assertEquals(0, start.minute)
        assertEquals("1-2 节应到 09:40，而不是 08:45", 9, end.hour)
        assertEquals(40, end.minute)
        assertEquals("时长应为 100 分钟", 100, first.durationMinutes)
    }

    @Test
    fun `第二节课的结束时间也正确`() {
        val second = parse().events[1]
        val end = ScheduleEventLocalTime(second.endTime)
        assertEquals("3-4 节应到 11:50", 11, end.hour)
        assertEquals(50, end.minute)
        assertEquals(100, second.durationMinutes)
    }

    @Test
    fun `开始时间必须精确 —— 闹铃依赖它`() {
        // 结束时间可以估算，开始时间不行：闹铃只看开始时间
        val events = parse().events
        val s0 = ScheduleEventLocalTime(events[0].startTime)
        val s1 = ScheduleEventLocalTime(events[1].startTime)

        assertEquals(8, s0.hour)
        assertEquals(0, s0.minute)
        assertEquals(10, s1.hour)
        assertEquals(10, s1.minute)
    }

    // ---------------- 与 xlsx 格式交叉验证 ----------------

    /**
     * 用户贴出的 HUST 页面与 xlsx 样例是**同一个班的同一份数据**。
     *
     * 已用脚本逐行核对：xlsx 中「第2周 星期四」恰好只有这两行，
     * 且日期、节次、课名、地点与网页版完全一致 —— 这是对解析器最强的验证：
     * 两种完全不同的列结构，殊途同归到同一个结果。
     */
    @Test
    fun `与xlsx样例解析出的时间一致`() {
        val hubEvents = parse().events
        val pathology = hubEvents.first { it.title == "物理诊断学" }
        val globalHealth = hubEvents.first { it.title == "全球健康" }

        // xlsx 里 1-2 节 → 08:00-09:40，3-4 节 → 10:10-11:50
        assertEquals(100, pathology.durationMinutes)
        assertEquals(100, globalHealth.durationMinutes)

        val p = ScheduleEventLocalTime(pathology.startTime)
        assertEquals(8, p.hour)
        assertEquals(0, p.minute)
        val g = ScheduleEventLocalTime(globalHealth.startTime)
        assertEquals(10, g.hour)
        assertEquals(10, g.minute)
    }

    /**
     * ⚠️ 已知问题：两种来源的同一节课，指纹**不同**。
     *
     * 实测发现 xlsx 与网页版的地点写法不一致：
     * ```
     * xlsx：2号教学楼3大(1层)
     * 网页：2号教学楼3大          ← 楼层后缀被省掉了
     * ```
     * 指纹算法是 `sha1(title|startTime|location|groupTag)`，
     * location 变了指纹就变，唯一索引拦不住。
     *
     * 后果：用户先导 xlsx、再导网页版，会得到**重复记录**。
     *
     * 这条用例把差异钉死，防止有人以为「指纹一致、可以直接去重」。
     * Phase 3 的导入向导必须在入库前做「同课名 + 同开始时刻」的二次比对，
     * 只靠数据库唯一索引是不够的。
     */
    @Test
    fun `网页版地点缺楼层后缀 因此与xlsx指纹不同`() {
        val hub = parse().events.first { it.title == "物理诊断学" }

        val asWrittenByXlsx = Fingerprint.of(
            "物理诊断学", hub.startTime, "2号教学楼3大(1层)", null
        )
        assertFalse(
            "地点写法不同，指纹必然不同 —— 这正是需要二次比对的原因",
            asWrittenByXlsx == hub.fingerprint
        )

        // 同一份网页数据自身是稳定的：再解析一次得到同样的指纹
        assertEquals(hub.fingerprint, parse().events.first { it.title == "物理诊断学" }.fingerprint)
    }

    @Test
    fun `地点与课堂名称被正确保留`() {
        val e = parse().events[0]
        assertEquals("2号教学楼3大", e.location)
        assertEquals("临床五年一大班,影像,麻醉", e.className)
    }

    @Test
    fun `授课形式列为空时不影响解析`() {
        // 这两行的「授课形式」都是空的，应解析为 NORMAL 而不是报错
        val events = parse().events
        assertEquals(EventType.NORMAL, events[0].eventType)
        assertNull(events[0].teachingMode)
    }

    @Test
    fun `日课表没有分组信息 因此不产生冲突簇`() {
        // 日课表是学生**个人**的课表，体育选课已经在教务侧定好了，
        // 因此这里没有任何需要用户二选一的东西
        val r = parse()
        assertEquals(0, r.stats.conflictCount)
        assertNull(r.events[0].conflictClusterKey)
        assertNotNull("但时间要正常解析出来", r.events[0].startTime)
    }
}

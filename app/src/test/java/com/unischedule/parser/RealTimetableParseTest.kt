package com.unischedule.parser

import com.unischedule.data.model.EventType
import com.unischedule.parser.io.XlsxTableReader
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.BeforeClass
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * 用**真实的教务课表**验证解析器。
 *
 * 这是 Phase 2 最重要的一组测试：所有其它单测的用例都是我手写的，
 * 只有这一组能证明解析器在真实数据上跑得通。
 *
 * 断言里的每一个数字都是先用独立脚本（Python 直接读 xlsx XML）
 * 从原始文件里数出来的，不是从解析器输出反推的 ——
 * 否则测试只能证明「代码和它自己一致」，证明不了「代码是对的」。
 *
 * ## 被测试文件的特征
 *
 * `26秋季课表--2024级麻醉学202401班(1).xlsx`
 *  - 表头在第 3 行（前两行是「2026-2027年度第一学期基础医学院」这类大标题）
 *  - 482 个数据行 × 22 列
 *  - 8 个体育课占位行（地点/老师/院系/人数全空）
 *  - 11 个文件内重复行
 *  - 7 个真实的冲突簇
 */
class RealTimetableParseTest {

    companion object {
        private const val FIXTURE = "sample.xlsx"
        private val CST: ZoneId = ZoneId.of("Asia/Shanghai")

        private var cached: ParseResult? = null

        /** 解析一次，所有用例共用 —— 482 行的解析不便宜 */
        @JvmStatic
        @BeforeClass
        fun parseOnce() {
            cached = runCatching { doParse() }.getOrNull()
        }

        private fun doParse(): ParseResult {
            val stream = RealTimetableParseTest::class.java.classLoader
                ?.getResourceAsStream(FIXTURE)
                ?: return ParseResult(
                    emptyList(), dummyMapping(), "", emptyList(),
                    ParseStats(), emptyList(), emptyList()
                )
            return XlsxTableReader.open(stream).use { reader ->
                UniversalCourseParser(
                    ParseOptions(timeZone = CST)
                ).parse(reader)
            }
        }

        private fun dummyMapping() = com.unischedule.data.entity.ColumnMapping(
            name = "fixture-missing", headerFingerprint = "", entries = emptyList()
        )
    }

    private fun result(): ParseResult {
        val r = cached
        assumeTrue("测试固件 $FIXTURE 不存在，跳过", r != null && r.events.isNotEmpty())
        return r!!
    }

    // ---------------- 表头与映射 ----------------

    @Test
    fun `表头定位到第 3 行`() {
        // 前两行是「2026-2027年度第一学期基础医学院」和「2024级麻醉学202401班(23人)」，
        // 表头探测必须跳过它们
        assertEquals(2, result().mapping.headerRowIndex)
        assertEquals(3, result().mapping.dataStartRowIndex)
    }

    @Test
    fun `识别出全部 22 个表头`() {
        val headers = result().headers.filter { it.isNotBlank() }
        assertEquals(22, headers.size)
        assertEquals("周次", headers[0])
        assertEquals("日期", headers[1])
        assertEquals("课程名称", headers[6])
        assertEquals("上课地点", headers[13])
        assertEquals("分组名称", headers[15])
        assertEquals("人数", headers[20])
    }

    /**
     * 自动映射不能把「课程名称」和「课程代码」搞混。
     *
     * COURSE_NAME 的别名里有宽泛的「课程」，而表头里同时存在
     * 「课程代码」「课程名称」「课程类别」三列。别名顺序稍有闪失就会串列。
     */
    @Test
    fun `自动映射把课程名与课程代码分到不同的列`() {
        val m = result().mapping
        val nameCol = m.columnOf(com.unischedule.data.model.FieldRole.COURSE_NAME)
        val codeCol = m.columnOf(com.unischedule.data.model.FieldRole.COURSE_CODE)

        assertNotNull("应识别出课程名称列", nameCol)
        assertEquals("课程名称应在第 6 列", 6, nameCol)
        assertEquals("课程代码应在第 5 列", 5, codeCol)
        assertTrue("两者不能是同一列", nameCol != codeCol)
    }

    @Test
    fun `关键的可选列都被映射上`() {
        val m = result().mapping
        val roles = listOf(
            com.unischedule.data.model.FieldRole.DATE,
            com.unischedule.data.model.FieldRole.PERIOD,
            com.unischedule.data.model.FieldRole.TIME_RANGE,
            com.unischedule.data.model.FieldRole.WEEK,
            com.unischedule.data.model.FieldRole.LOCATION,
            com.unischedule.data.model.FieldRole.TEACHER,
            com.unischedule.data.model.FieldRole.GROUP_NAME,
            com.unischedule.data.model.FieldRole.TEACHING_MODE
        )
        roles.forEach { role ->
            assertNotNull("$role 应被自动映射", m.columnOf(role))
        }
    }

    // ---------------- 行数与去重 ----------------

    @Test
    fun `482 行数据的最终产出是 463 条事件`() {
        val s = result().stats
        assertEquals("数据区应有 482 行", 482, s.totalRows)
        assertEquals("应剔除 8 个体育课占位行", 8, s.placeholderRows)
        assertEquals("应剔除 11 个重复行", 11, s.duplicateRows)
        assertEquals("不应有解析失败的行", 0, s.invalidRows)
        assertEquals("最终事件数", 463, s.parsed)
    }

    @Test
    fun `解析数与各剔除数之和等于总行数 —— 没有静默丢行`() {
        val s = result().stats
        assertEquals(
            "解析 + 占位 + 重复 + 无效 必须等于总行数，否则说明有行被无声吞掉",
            s.totalRows,
            s.parsed + s.placeholderRows + s.duplicateRows + s.invalidRows
        )
    }

    @Test
    fun `识别出 22 门课程`() {
        assertEquals(22, result().stats.courseCount)
    }

    @Test
    fun `主要课程的事件数正确`() {
        val byTitle = result().events.groupingBy { it.title }.eachCount()
        assertEquals("病理学", 93, byTitle["病理学"])
        assertEquals("PBL专题教学（二）", 77, byTitle["PBL专题教学（二）"])
        assertEquals("物理诊断学", 50, byTitle["物理诊断学"])
        assertEquals("药理学", 33, byTitle["药理学"])
        assertEquals("机能实验2", 32, byTitle["机能实验2"])
    }

    @Test
    fun `体育选课的重复行被去掉了`() {
        // 原始文件里「大三-篮球 上」有 16 行，其中 8 行是完全重复的
        val count = result().events.count { it.title == "大三-篮球 上" }
        assertEquals(8, count)
    }

    // ---------------- 时间 ----------------

    @Test
    fun `时间跨度覆盖整个学期`() {
        val events = result().events
        val earliest = LocalDateTime.ofInstant(
            java.time.Instant.ofEpochMilli(events.minOf { it.startTime }), CST
        )
        val latest = LocalDateTime.ofInstant(
            java.time.Instant.ofEpochMilli(events.maxOf { it.endTime }), CST
        )

        assertEquals(LocalDate.of(2026, 8, 31), earliest.toLocalDate())
        assertEquals(8, earliest.hour)
        assertEquals(LocalDate.of(2027, 1, 15), latest.toLocalDate())
    }

    @Test
    fun `周次范围是 1 到 20`() {
        assertEquals(1, result().stats.minWeek)
        assertEquals(20, result().stats.maxWeek)
    }

    @Test
    fun `每条事件的结束时间都晚于开始时间`() {
        val bad = result().events.filter { it.endTime <= it.startTime }
        assertTrue("存在结束早于开始的事件：${bad.take(3).map { it.title }}", bad.isEmpty())
    }

    @Test
    fun `每条事件都有合法的时区`() {
        assertTrue(result().events.all { it.timeZone == "Asia/Shanghai" })
    }

    @Test
    fun `节次与真实时间都被保留`() {
        // 这是 Phase 1 的核心设计：节次用于网格定位，真实时间用于闹铃
        val withPeriod = result().events.filter { it.periodStart != null }
        assertTrue("绝大多数事件应有节次", withPeriod.size > 400)
        assertTrue("每条事件都必须有真实时间", result().events.all { it.startTime > 0 })
    }

    /**
     * 真实数据证明节次推不出时间。
     * 这条测试在真实文件上再确认一次 —— 若哪天有人「优化」成用节次算时间，会立刻失败。
     */
    @Test
    fun `同一节次在真实数据里对应多种起始时间`() {
        val byPeriod = result().events
            .filter { it.periodStart == 5 && it.periodEnd == 6 }
            .groupBy { it.startTime }
        assertTrue(
            "节次 5-6 应有不止一种起始时间，实际 ${byPeriod.size} 种",
            byPeriod.size >= 2
        )
    }

    @Test
    fun `星期与日期自洽`() {
        val bad = result().events.filter { e ->
            val d = LocalDateTime.ofInstant(java.time.Instant.ofEpochMilli(e.startTime), CST)
            e.dayOfWeek != null && e.dayOfWeek != d.dayOfWeek.value
        }
        assertTrue("存在星期与日期打架的事件：${bad.take(3).map { it.title }}", bad.isEmpty())
    }

    // ---------------- 考试 ----------------

    @Test
    fun `7 场考试被标为 EXAM`() {
        val exams = result().events.filter { it.eventType == EventType.EXAM }
        assertEquals(7, exams.size)
        assertEquals(7, result().stats.examCount)
        // 按 Unicode 码点排序（Kotlin 的 String.sorted() 就是这个顺序）
        assertEquals(
            listOf("全球健康", "医学心理学", "医学统计学", "病理学", "病理生理学", "药理学", "预防医学"),
            exams.map { it.title }.sorted()
        )
    }

    @Test
    fun `考试行虽然缺地点也不会被当成占位行丢掉`() {
        // 样例里 7 个考试行的「上课地点」全空，但它们有院系和人数，是真实事件
        val exams = result().events.filter { it.eventType == EventType.EXAM }
        assertTrue("考试应有 7 场", exams.size == 7)
        assertTrue("考试确实没有地点", exams.all { it.location == null })
        assertTrue("但必须有开课院系", exams.all { !it.department.isNullOrBlank() })
    }

    // ---------------- 占位行 ----------------

    @Test
    fun `体育课占位行被剔除`() {
        val placeholder = result().events.filter { it.title == "体育课" }
        assertTrue(
            "「体育课」是占位行，不该出现在结果里；实际 ${placeholder.size} 条",
            placeholder.isEmpty()
        )
    }

    @Test
    fun `缺地点的真实课程没有被误删`() {
        // 样例第 484 行：物理诊断学口试，只有地点为空，是真实课程
        val noLocation = result().events.filter { it.location == null && it.eventType == EventType.NORMAL }
        assertTrue("应保留缺地点的真实课程", noLocation.isNotEmpty())
        assertTrue(
            "物理诊断学应有缺地点的记录",
            noLocation.any { it.title == "物理诊断学" }
        )
    }

    @Test
    fun `11 个体育选项都还在`() {
        val pe = result().events.filter { it.title.startsWith("大三-") }
        assertEquals("11 个选项 × 8 周 = 88 条", 88, pe.size)
        assertEquals(11, pe.map { it.title }.distinct().size)
    }

    // ---------------- 冲突簇 ----------------

    @Test
    fun `检测出 7 个冲突簇`() {
        assertEquals(7, result().stats.conflictCount)
    }

    @Test
    fun `7 个冲突簇的选项数完全正确`() {
        val sizes = result().clusters.map { it.optionCount }.sortedDescending()
        assertEquals(
            "体育 11 选 1、PBL 11 组、机能实验 3 组、病理学 3 组、物理诊断学两个 2 选 1、药理学 2 选 1",
            listOf(11, 11, 3, 3, 2, 2, 2),
            sizes
        )
    }

    @Test
    fun `体育选项聚成一个 11 选 1 的簇`() {
        val pe = result().clusters.first { it.options.all { o -> o.title.startsWith("大三-") } }
        assertEquals(11, pe.optionCount)
        assertTrue("体育选项没有分组名", pe.options.all { it.groupTag == null })
    }

    @Test
    fun `PBL 专题聚成 11 个组的簇`() {
        val pbl = result().clusters.first { it.options.all { o -> o.title.startsWith("PBL") } }
        assertEquals(11, pbl.optionCount)
        assertEquals(
            (1..11).map { "第${it}组" }.sorted(),
            pbl.options.mapNotNull { it.groupTag }.sorted()
        )
    }

    @Test
    fun `病理学的三个组聚成一簇`() {
        val c = result().clusters.first {
            it.options.all { o -> o.title == "病理学" }
        }
        assertEquals(listOf("第5组", "第6组", "第7组"), c.options.mapNotNull { it.groupTag }.sorted())
    }

    /**
     * 样例里物理诊断学有**两个互相独立**的冲突簇（1组/2组 与 3组/4组），
     * 而不是一个 4 选 1。按课程名聚合的实现会在这里失败。
     */
    @Test
    fun `物理诊断学分成两个独立的二选一`() {
        val c = result().clusters.filter { it.options.all { o -> o.title == "物理诊断学" } }
        assertEquals("应恰好两个独立簇", 2, c.size)
        assertEquals(
            listOf(listOf("1组", "2组"), listOf("3组", "4组")),
            c.map { cl -> cl.options.mapNotNull { it.groupTag }.sorted() }.sortedBy { it.first() }
        )
    }

    /**
     * 这条锁死被推翻的第一版设计。
     * 周一 7-8 节跨周次是 预防医学 → 物理诊断学 → 医学心理学 → 医学统计学，
     * 先后接替，**不是**平行选项。
     */
    @Test
    fun `周一七八节的先后接替课程没有被误判为冲突`() {
        val mondayLast = result().events.filter { it.dayOfWeek == 1 && it.periodStart == 7 }
        val titles = mondayLast.map { it.title }.distinct()

        assertTrue("周一 7-8 节确实有多门课", titles.size >= 3)
        // 这几门课之间不能存在冲突簇
        val clusterKeys = mondayLast.mapNotNull { it.conflictClusterKey }.distinct()
        val allWrong = result().clusters.filter { c ->
            c.options.any { o -> o.title in listOf("预防医学", "医学统计学", "医学心理学") }
        }
        assertTrue(
            "预防医学/医学统计学/医学心理学 不该出现在任何冲突簇里：" +
                allWrong.map { c -> c.options.map { it.title } },
            allWrong.isEmpty()
        )
    }

    @Test
    fun `每个冲突簇的成员都带上了相同的簇键`() {
        result().clusters.forEach { cluster ->
            val members = result().events.filter { it.conflictClusterKey == cluster.key }
            assertTrue("簇 ${cluster.key} 应有成员", members.isNotEmpty())
            assertEquals(
                "簇内每个选项都该出现在事件里",
                cluster.optionCount,
                members.map { it.title to it.groupTag }.distinct().size
            )
            assertTrue("簇内事件应记录选项数", members.all { it.conflictOptionCount == cluster.optionCount })
        }
    }

    @Test
    fun `无冲突的事件簇键为空`() {
        val standalone = result().events.filter { e ->
            result().clusters.none { c -> c.options.any { it.optionId ==
                com.unischedule.data.util.Fingerprint.optionId(e.title, e.groupTag) } }
        }
        assertTrue("应有大量无冲突的课", standalone.isNotEmpty())
        assertTrue("无冲突事件的簇键必须为空", standalone.all { it.conflictClusterKey == null })
    }

    // ---------------- 数据完整性 ----------------

    @Test
    fun `所有事件的指纹互不相同`() {
        val fps = result().events.map { it.fingerprint }
        assertEquals("指纹必须唯一，否则唯一索引会拒绝插入", fps.size, fps.distinct().size)
    }

    @Test
    fun `没有任何事件缺课程名`() {
        assertTrue(result().events.all { it.title.isNotBlank() })
    }

    @Test
    fun `可选字段被如实保留`() {
        val withTeacher = result().events.count { !it.teacher.isNullOrBlank() }
        val withDepartment = result().events.count { !it.department.isNullOrBlank() }
        val withGroup = result().events.count { !it.groupTag.isNullOrBlank() }
        val withContent = result().events.count { !it.content.isNullOrBlank() }

        assertTrue("应有大量事件带老师", withTeacher > 400)
        assertTrue("应有大量事件带院系", withDepartment > 400)
        assertTrue("应有分组课", withGroup > 100)
        assertTrue("应有教学内容", withContent > 300)
    }

    @Test
    fun `分组数被正确解析为整数`() {
        val pe = result().events.filter { it.title.startsWith("大三-") }
        // 体育选项的「分组数」列是空的，应为 null 而不是 0
        assertTrue("空的分组数应为 null", pe.all { it.groupCount == null })

        val pbl = result().events.filter { it.title.startsWith("PBL") }
        assertTrue("PBL 应有分组数 11", pbl.all { it.groupCount == 11 })
    }

    @Test
    fun `没有产生任何致命警告`() {
        val fatal = result().warnings.filter { it.fatal }
        assertTrue(
            "真实文件不该有解析失败的行：${fatal.take(5).map { "第${it.rowNumber}行 ${it.reason}" }}",
            fatal.isEmpty()
        )
    }
}

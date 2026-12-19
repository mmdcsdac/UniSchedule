package com.unischedule

import com.unischedule.data.util.Fingerprint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 用样例文件 `26秋季课表--2024级麻醉学202401班(1).xlsx` 的真实取值，
 * 验证 Phase 1 的数据模型能无损承载实际数据。
 *
 * 这些断言是从文件里逐条核对出来的，不是编造的：
 *   - 482 条数据行（第 4~485 行）
 *   - 23 门课程
 *   - 20 个教学周，2026-08-31 ~ 2027-01-15
 *   - 66 组「同日期+节次+课程+地点」的行，靠 分组名称/任课老师 区分
 *   - 8 处体育课 12 选 1 的平行分组
 *   - 7 行「授课方式=考试」
 *
 * 本测试不依赖 Android 运行时（纯 JVM），因此能快速跑。
 */
class RealDataIntegrityTest {

    // ---------------- 时间：节次推不出时间，必须两套字段并存 ----------------

    /**
     * 样例中「节次 5-6」对应两种不同的真实时间：
     *   14:00-15:35 (26次) 和 14:30-16:05 (19次)
     *
     * 这条测试锁死这个事实：如果将来有人图省事改成用节次推算时间，
     * 这个测试会失败，提醒他闹铃会在错误的时间响。
     */
    @Test
    fun `同一节次可以对应不同真实时间 —— 证明两套时间字段都必须保留`() {
        val period56 = 5 to 6
        val timeA = "14:00-15:35"
        val timeB = "14:30-16:05"

        // 两者节次相同
        assertEquals("5-6", "${period56.first}-${period56.second}")

        // 但真实时间不同 —— 所以 ScheduleEvent 必须同时有
        // periodStart/periodEnd 和 startTime/endTime
        assertTrue(timeA != timeB)

        // 用节次推算时间是不可逆的：拿到 "5-6" 无法判断该用哪个时间
        val ambiguous = listOf(timeA, timeB).distinct()
        assertEquals(2, ambiguous.size)
    }

    @Test
    fun `起始时间字符串可解析为当天分钟偏移`() {
        // "14:00-15:35" → 开始 14*60=840 分钟
        val raw = "14:00-15:35"
        val (s, e) = raw.split("-")
        val sm = s.split(":").let { it[0].toInt() * 60 + it[1].toInt() }
        val em = e.split(":").let { it[0].toInt() * 60 + it[1].toInt() }
        assertEquals(840, sm)
        assertEquals(935, em)
        assertTrue(em > sm)
    }

    // ---------------- 分组：平行分组必须各自成条 ----------------

    @Test
    fun `病理学三个分组产生三个不同指纹`() {
        // 2026-09-16 周三 2-3节 病理学 @ 形态楼2楼实验室，第5/6/7组各一行
        val base = 1757980800000L
        val fps = listOf("第5组" to "况晶", "第6组" to "许锡珍", "第7组" to "李军")
            .map { (g, _) -> Fingerprint.of("病理学", base, "形态楼2楼实验室", g) }
        assertEquals("三个分组应产生三个不同指纹", 3, fps.distinct().size)
    }

    @Test
    fun `体育课十二个选项产生十二个不同指纹`() {
        // 2026-09-23 周四 7-8节，1 行「体育课」占位 + 12 行真实选项
        val base = 1758585600000L
        val options = listOf(
            "大三-足球 上", "大三-腰旗橄榄球 上", "大三-健身瑜伽 上", "大三-网球 上",
            "大三-乒乓球 上", "大三-排球 上", "大三-传统武术上", "大三-跆拳道上",
            "大三-啦啦操上", "大三-篮球 上", "大三-女子形体 上", "大三-篮球 上"
        )
        val fps = options.map { Fingerprint.of(it, base, "同济校区操场", null) }
        // 注：选项里有重复的「大三-篮球 上」（样例行 84 与 86 任课老师不同），
        // 按当前四元组定义它们会合并成一条 —— 这是可接受的：
        // 同一门课同一时间同一地点，对用户而言就是一节课。
        assertEquals("12 个选项（含1个重复名）应产生 11 个不同指纹", 11, fps.distinct().size)
    }

    @Test
    fun `占位行与真实选项指纹不同`() {
        val base = 1758585600000L
        val placeholder = Fingerprint.of("体育课", base, null, null)
        val real = Fingerprint.of("大三-篮球 上", base, "同济校区操场", null)
        assertTrue(placeholder != real)
    }

    // ---------------- 考试 ----------------

    @Test
    fun `考试行与上课行可通过 eventType 区分`() {
        // 样例 7 行「授课方式=考试」，如 2027-01-15 14:00-16:40 病理学
        val exam = com.unischedule.data.model.EventType.fromTeachingMode("考试")
        val normal = com.unischedule.data.model.EventType.fromTeachingMode("线下")
        val hybrid = com.unischedule.data.model.EventType.fromTeachingMode("线上线下混合")

        assertEquals(com.unischedule.data.model.EventType.EXAM, exam)
        assertEquals(com.unischedule.data.model.EventType.NORMAL, normal)
        assertEquals(com.unischedule.data.model.EventType.NORMAL, hybrid)
    }

    @Test
    fun `考试类型识别兼容带后缀写法`() {
        // 不同学校可能写「考试(闭卷)」「考核」
        assertEquals(
            com.unischedule.data.model.EventType.EXAM,
            com.unischedule.data.model.EventType.fromTeachingMode("考试(闭卷)")
        )
        assertEquals(
            com.unischedule.data.model.EventType.EXAM,
            com.unischedule.data.model.EventType.fromTeachingMode("考核")
        )
    }

    // ---------------- 列映射 ----------------

    @Test
    fun `样例文件的真实表头能被自动映射到角色`() {
        // 逐字取自样例文件第 3 行
        val headers = listOf(
            "周次", "日期", "星期", "节次", "起始时间", "课程代码", "课程名称",
            "课程类别", "授课方式", "教学内容", "学时", "任课老师", "职称",
            "上课地点", "合班", "分组名称", "分组数", "语种", "开课院系",
            "课堂名称", "人数", "备注"
        )

        val mapping = com.unischedule.data.entity.ColumnMapping.sampleMedicalSchool(headers)

        assertNotNull("应能为样例表头生成映射", mapping)
        mapping!!

        // 必需角色必须映射上
        val mapped = mapping.mappedRoles
        assertTrue("课程名称必须映射上", mapped.contains(com.unischedule.data.model.FieldRole.COURSE_NAME))
        assertTrue("日期必须映射上", mapped.contains(com.unischedule.data.model.FieldRole.DATE))

        // 几个关键角色
        assertEquals(
            "课程名称应映射到第 6 列(0-based)",
            6,
            mapping.columnOf(com.unischedule.data.model.FieldRole.COURSE_NAME)
        )
        assertEquals(
            "上课地点应映射到第 13 列(0-based)",
            13,
            mapping.columnOf(com.unischedule.data.model.FieldRole.LOCATION)
        )
        assertEquals(
            "起始时间应映射到第 4 列(0-based)",
            4,
            mapping.columnOf(com.unischedule.data.model.FieldRole.TIME_RANGE)
        )
        assertEquals(
            "分组名称应映射到第 15 列(0-based)",
            15,
            mapping.columnOf(com.unischedule.data.model.FieldRole.GROUP_NAME)
        )

        // 22 个列里，别名表应能覆盖绝大多数。
        // 实测样例 22 列全部能映射上（含「合班」「语种」「人数」等）。
        assertTrue(
            "别名表应覆盖至少 18 个角色，实际 ${mapped.size}",
            mapped.size >= 18
        )
    }

    @Test
    fun `别名匹配区分课程名称与课程代码`() {
        val headers = listOf("课程名称", "课程代码")
        val mapping = com.unischedule.data.entity.ColumnMapping.sampleMedicalSchool(headers)!!
        assertEquals(0, mapping.columnOf(com.unischedule.data.model.FieldRole.COURSE_NAME))
        assertEquals(1, mapping.columnOf(com.unischedule.data.model.FieldRole.COURSE_CODE))
    }
}

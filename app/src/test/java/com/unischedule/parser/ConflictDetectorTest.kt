package com.unischedule.parser

import com.unischedule.data.entity.ScheduleEvent
import com.unischedule.data.util.Fingerprint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 共现冲突检测的行为约定。
 *
 * 用例全部来自样例文件的真实排布，尤其是那几个**看起来像冲突其实不是**的场景 ——
 * 它们是第一版「槽位法」设计被推翻的原因。
 */
class ConflictDetectorTest {

    private val tz = "Asia/Shanghai"

    /** 2026-08-31 08:00 CST，样例第 1 周周一第 1-2 节 */
    private val w1Mon = 1788134400000L
    private val hour = 3_600_000L
    private val day = 86_400_000L
    private val week = 7 * day

    private fun ev(
        title: String,
        start: Long,
        durationMin: Long = 95,
        group: String? = null,
        location: String? = "2号教学楼20小(5层)"
    ) = ScheduleEvent(
        fingerprint = Fingerprint.of(title, start, location, group),
        title = title,
        startTime = start,
        endTime = start + durationMin * 60_000L,
        timeZone = tz,
        location = location,
        groupTag = group
    )

    // ---------------- 真冲突 ----------------

    @Test
    fun `同时段的分组课被判为冲突`() {
        // 样例：病理学第5/6/7组在周三2-3节同时开课
        val events = listOf("第5组", "第6组", "第7组").map {
            ev("病理学", w1Mon, group = it)
        }
        val clusters = ConflictDetector.detect(events)

        assertEquals(1, clusters.size)
        assertEquals(3, clusters[0].optionCount)
        assertEquals(
            listOf("第5组", "第6组", "第7组"),
            clusters[0].options.map { it.groupTag }
        )
    }

    @Test
    fun `无分组名的平行选项靠课名区分`() {
        // 样例：体育选课 11 个选项全都没有分组名
        val options = listOf(
            "大三-篮球 上", "大三-足球 上", "大三-网球 上", "大三-排球 上",
            "大三-乒乓球 上", "大三-跆拳道上", "大三-传统武术上", "大三-啦啦操上",
            "大三-健身瑜伽 上", "大三-女子形体 上", "大三-腰旗橄榄球 上"
        )
        val events = options.map { ev(it, w1Mon, location = "同济校区操场") }
        val clusters = ConflictDetector.detect(events)

        assertEquals(1, clusters.size)
        assertEquals(11, clusters[0].optionCount)
        assertEquals(options.sorted(), clusters[0].options.map { it.title }.sorted())
    }

    @Test
    fun `只有部分时段重叠也算冲突`() {
        // A: 14:00-15:35, B: 14:30-16:05 —— 错开半小时，但确实撞上了
        val a = ev("A", w1Mon, durationMin = 95)
        val b = ev("B", w1Mon + 30 * 60_000L, durationMin = 95)
        val clusters = ConflictDetector.detect(listOf(a, b))

        assertEquals("错开半小时仍然是冲突", 1, clusters.size)
        assertEquals(2, clusters[0].optionCount)
    }

    @Test
    fun `传递性把三个选项连成一个簇`() {
        // A与B重叠、B与C重叠，但A与C不重叠 —— 并查集应把它们合成一个簇
        val a = ev("A", w1Mon, durationMin = 60)
        val b = ev("B", w1Mon + 30 * 60_000L, durationMin = 60)
        val c = ev("C", w1Mon + 60 * 60_000L, durationMin = 60)
        val clusters = ConflictDetector.detect(listOf(a, b, c))

        assertEquals(1, clusters.size)
        assertEquals(3, clusters[0].optionCount)
    }

    // ---------------- 假冲突（关键回归） ----------------

    /**
     * 这条测试锁死被推翻的第一版设计。
     *
     * 样例「周一 7-8 节」跨周次依次是：
     * 预防医学(1周) → 物理诊断学(2-3周) → 医学心理学(4周) → 医学统计学(5,7周)
     *
     * 它们**从不同时出现**，是先后接替，学生全都要上。
     * 若按 (星期, 节次) 槽位判定，会逼用户在这几门里「选一个」，直接丢数据。
     */
    @Test
    fun `先后接替的课程不是冲突`() {
        val events = listOf(
            ev("预防医学", w1Mon),
            ev("物理诊断学", w1Mon + week),
            ev("医学心理学", w1Mon + 3 * week),
            ev("医学统计学", w1Mon + 4 * week)
        )
        val clusters = ConflictDetector.detect(events)

        assertEquals("先后接替的课不该产生任何冲突簇", 0, clusters.size)
    }

    @Test
    fun `同一门课的不同周次不是冲突`() {
        val events = (0 until 16).map { ev("病理学", w1Mon + it * week, group = "第5组") }
        assertEquals(0, ConflictDetector.detect(events).size)
    }

    @Test
    fun `同一时段的不同课程名但不是平行选项时……无法自动区分，交由用户判断`() {
        // 说明：仅凭数据无法区分「两门都要上的课撞了」和「两选一的平行课」。
        // 检测器一律判为冲突簇，由 Phase 3 让用户确认。
        // 这是刻意的设计：宁可多问一句，也不静默丢掉一门课。
        val events = listOf(ev("高等数学", w1Mon), ev("大学物理", w1Mon))
        assertEquals(1, ConflictDetector.detect(events).size)
    }

    @Test
    fun `时间完全错开时无冲突`() {
        val a = ev("A", w1Mon, durationMin = 45)
        val b = ev("B", w1Mon + 2 * hour, durationMin = 45)
        assertEquals(0, ConflictDetector.detect(listOf(a, b)).size)
    }

    @Test
    fun `首尾相接不算冲突`() {
        // A: 08:00-09:40, B: 09:40-11:20 —— 半开区间 [start, end)，边界相接不重叠
        val a = ev("A", w1Mon, durationMin = 100)
        val b = ev("B", w1Mon + 100 * 60_000L, durationMin = 100)
        assertEquals(0, ConflictDetector.detect(listOf(a, b)).size)
    }

    @Test
    fun `单个选项不构成冲突`() {
        assertEquals(0, ConflictDetector.detect(listOf(ev("病理学", w1Mon, group = "第5组"))).size)
    }

    @Test
    fun `空列表不报错`() {
        assertEquals(0, ConflictDetector.detect(emptyList()).size)
    }

    // ---------------- 同一个课程名可以有多个独立簇 ----------------

    /**
     * 样例里「物理诊断学」有两个**互相独立**的簇：1组/2组 和 3组/4组。
     * 它们在完全不同的时间上课，是两组分开的二分选择。
     *
     * 若按课程名粗暴聚合，会变成一个 4 选 1，那是错的。
     */
    @Test
    fun `同名课程可以形成多个互相独立的簇`() {
        val events = listOf(
            // 第一组冲突：1组 vs 2组，在第 1 周
            ev("物理诊断学", w1Mon, group = "1组"),
            ev("物理诊断学", w1Mon, group = "2组"),
            // 第二组冲突：3组 vs 4组，在第 3 周，与上面完全不重叠
            ev("物理诊断学", w1Mon + 2 * week, group = "3组"),
            ev("物理诊断学", w1Mon + 2 * week, group = "4组")
        )
        val clusters = ConflictDetector.detect(events)

        assertEquals("应识别为两个独立簇", 2, clusters.size)
        clusters.forEach { assertEquals(2, it.optionCount) }
        val allGroups = clusters.flatMap { c -> c.options.mapNotNull { it.groupTag } }.sorted()
        assertEquals(listOf("1组", "2组", "3组", "4组"), allGroups)
    }

    // ---------------- 簇键稳定性 ----------------

    @Test
    fun `同一组选项每次检测得到相同的簇键`() {
        val events = listOf("第5组", "第6组", "第7组").map { ev("病理学", w1Mon, group = it) }
        val first = ConflictDetector.detect(events).single().key
        val second = ConflictDetector.detect(events.reversed()).single().key

        assertEquals("簇键不能受输入顺序影响", first, second)
        assertTrue("簇键应非空", first.isNotEmpty())
    }

    @Test
    fun `不同簇的键不同`() {
        val pathology = listOf("第5组", "第6组", "第7组").map { ev("病理学", w1Mon, group = it) }
        val pharmacology = listOf("第1组", "第2组").map { ev("药理学", w1Mon, group = it) }

        val k1 = ConflictDetector.detect(pathology).single().key
        val k2 = ConflictDetector.detect(pharmacology).single().key
        assertTrue("不同选项集合必须有不同的键", k1 != k2)
    }

    // ---------------- 回写事件 ----------------

    @Test
    fun `回写簇键后每个事件都带上了所属簇`() {
        val events = listOf("第5组", "第6组", "第7组").map { ev("病理学", w1Mon, group = it) }
        val clusters = ConflictDetector.detect(events)
        val applied = ConflictDetector.applyClusters(events, clusters)

        val key = clusters.single().key
        applied.forEach { e ->
            assertEquals(key, e.conflictClusterKey)
            assertEquals(3, e.conflictOptionCount)
        }
    }

    @Test
    fun `无冲突的事件簇键保持为空`() {
        val events = listOf(ev("病理学", w1Mon, group = "第5组"))
        val applied = ConflictDetector.applyClusters(events, ConflictDetector.detect(events))

        assertNull(applied.single().conflictClusterKey)
    }

    @Test
    fun `无冲突时回写是原样返回`() {
        val events = listOf(ev("A", w1Mon), ev("B", w1Mon + 5 * hour))
        val applied = ConflictDetector.applyClusters(events, emptyList())
        assertEquals(events, applied)
    }

    // ---------------- 选项摘要 ----------------

    @Test
    fun `选项摘要带上足够用户辨认的信息`() {
        val events = listOf(
            ev("病理学", w1Mon, group = "第5组", location = "形态楼2楼实验室"),
            ev("病理学", w1Mon + week, group = "第5组", location = "形态楼2楼实验室"),
            ev("病理学", w1Mon, group = "第6组", location = "形态楼3楼实验室")
        )
        val cluster = ConflictDetector.detect(events).single()
        val g5 = cluster.options.first { it.groupTag == "第5组" }

        assertEquals("病理学", g5.title)
        assertEquals(2, g5.eventCount)
        assertEquals(w1Mon, g5.firstStart)
        assertEquals("形态楼2楼实验室", g5.location)
    }

    @Test
    fun `簇按选项数降序排列`() {
        val events = listOf(
            ev("药理学", w1Mon, group = "第1组"),
            ev("药理学", w1Mon, group = "第2组"),
            ev("PBL", w1Mon + 3 * day, group = "第1组"),
            ev("PBL", w1Mon + 3 * day, group = "第2组"),
            ev("PBL", w1Mon + 3 * day, group = "第3组")
        )
        val clusters = ConflictDetector.detect(events)
        assertEquals(3, clusters[0].optionCount)
        assertEquals(2, clusters[1].optionCount)
    }
}

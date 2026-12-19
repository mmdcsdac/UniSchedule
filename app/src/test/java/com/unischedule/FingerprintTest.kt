package com.unischedule

import com.unischedule.data.util.Fingerprint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 指纹去重的行为约定。
 *
 * 用例全部来自样例文件 `26秋季课表--2024级麻醉学202401班(1).xlsx` 的真实数据。
 */
class FingerprintTest {

    private val t0 = 1756598400000L // 2026-08-31 08:00 CST

    @Test
    fun `相同四元组产生相同指纹`() {
        val a = Fingerprint.of("药理学", t0, "2号教学楼20小(5层)", null)
        val b = Fingerprint.of("药理学", t0, "2号教学楼20小(5层)", null)
        assertEquals(a, b)
    }

    @Test
    fun `分组不同的同一时段课程不被合并`() {
        // 样例：病理学 @ 形态楼2楼实验室 周三2-3节，第5/6/7组三行
        val g5 = Fingerprint.of("病理学", t0, "形态楼2楼实验室", "第5组")
        val g6 = Fingerprint.of("病理学", t0, "形态楼2楼实验室", "第6组")
        val g7 = Fingerprint.of("病理学", t0, "形态楼2楼实验室", "第7组")
        assertNotEquals(g5, g6)
        assertNotEquals(g6, g7)
        assertNotEquals(g5, g7)
    }

    @Test
    fun `去掉分组会把三组错误合并 —— 证明 groupTag 不可省`() {
        val withTag = Fingerprint.of("病理学", t0, "形态楼2楼实验室", "第5组")
        val withoutTag = Fingerprint.of("病理学", t0, "形态楼2楼实验室", null)
        assertNotEquals(withTag, withoutTag)
    }

    @Test
    fun `地点不同产生不同指纹`() {
        // 样例：体育课在「同济校区操场」和「同济体育馆」都有
        val playground = Fingerprint.of("大三-篮球 上", t0, "同济校区操场", null)
        val gym = Fingerprint.of("大三-篮球 上", t0, "同济体育馆", null)
        assertNotEquals(playground, gym)
    }

    @Test
    fun `时间不同产生不同指纹`() {
        val w1 = Fingerprint.of("药理学", t0, "2号教学楼20小(5层)", null)
        val w2 = Fingerprint.of("药理学", t0 + 7 * 24 * 3600_000L, "2号教学楼20小(5层)", null)
        assertNotEquals(w1, w2)
    }

    @Test
    fun `null 与空串地点视为等价`() {
        val a = Fingerprint.of("体育课", t0, null, null)
        val b = Fingerprint.of("体育课", t0, "", null)
        assertEquals(a, b)
    }

    @Test
    fun `多余空白不影响指纹`() {
        // 样例里存在「大三-篮球 上」这类含空格的课名
        val a = Fingerprint.of("大三-篮球 上", t0, "同济校区操场", null)
        val b = Fingerprint.of("大三-篮球  上", t0, " 同济校区操场 ", null)
        assertEquals(a, b)
    }

    @Test
    fun `全角空格被归一化`() {
        val a = Fingerprint.of("大三-篮球 上", t0, null, null)
        val b = Fingerprint.of("大三-篮球　上", t0, null, null) // 全角空格
        assertEquals(a, b)
    }

    @Test
    fun `指纹是 40 位 sha1 十六进制`() {
        val fp = Fingerprint.of("药理学", t0, "2号教学楼20小(5层)", null)
        assertEquals(40, fp.length)
        assertTrue(fp.matches(Regex("[0-9a-f]{40}")))
    }

    // ---------------- 选项标识 ----------------

    @Test
    fun `选项标识用课名加分组名，忽略地点`() {
        // 病理学第5组，无论在哪上课都是同一个选项
        val a = Fingerprint.optionId("病理学", "第5组")
        val b = Fingerprint.optionId("病理学", "第5组")
        assertEquals(a, b)
    }

    @Test
    fun `同课名不同分组是不同的选项`() {
        assertNotEquals(
            Fingerprint.optionId("病理学", "第5组"),
            Fingerprint.optionId("病理学", "第6组")
        )
    }

    @Test
    fun `体育课靠课名区分选项`() {
        // 体育选课的 11 个选项没有分组名，全凭课名区分
        val basketball = Fingerprint.optionId("大三-篮球 上", null)
        val football = Fingerprint.optionId("大三-足球 上", null)
        assertNotEquals(basketball, football)
        assertEquals("大三-篮球 上|", basketball)
    }

    @Test
    fun `选项标识归一化空白`() {
        assertEquals(
            Fingerprint.optionId("大三-篮球 上", null),
            Fingerprint.optionId("大三-篮球  上", "  ")
        )
    }

    // ---------------- 冲突簇键 ----------------

    @Test
    fun `冲突簇键与选项传入顺序无关`() {
        val opts = listOf(
            Fingerprint.optionId("病理学", "第5组"),
            Fingerprint.optionId("病理学", "第6组"),
            Fingerprint.optionId("病理学", "第7组")
        )
        assertEquals(
            Fingerprint.conflictClusterKey(opts),
            Fingerprint.conflictClusterKey(opts.reversed())
        )
    }

    @Test
    fun `不同选项集合产生不同簇键`() {
        val pathology = listOf(
            Fingerprint.optionId("病理学", "第5组"),
            Fingerprint.optionId("病理学", "第6组"),
            Fingerprint.optionId("病理学", "第7组")
        )
        val pe = listOf(
            Fingerprint.optionId("大三-篮球 上", null),
            Fingerprint.optionId("大三-足球 上", null)
        )
        assertNotEquals(
            Fingerprint.conflictClusterKey(pathology),
            Fingerprint.conflictClusterKey(pe)
        )
    }

    @Test
    fun `少于两个选项不构成冲突簇`() {
        assertEquals("", Fingerprint.conflictClusterKey(emptyList()))
        assertEquals("", Fingerprint.conflictClusterKey(listOf(Fingerprint.optionId("病理学", "第5组"))))
    }

    /**
     * 这条测试锁死 Phase 1 的一个设计教训：
     *
     * 「周一 7-8 节」跨周次依次是 预防医学→物理诊断学→医学心理学→医学统计学，
     * 它们从不同时出现，是先后接替，**不是**平行选项。
     * 若用 (星期,节次) 当槽位判定冲突，会逼用户在这 5 门都要上的课里选一个。
     *
     * 所以簇键必须由「共现」推导，且先后接替的课有不同的选项标识。
     */
    @Test
    fun `先后接替的课程是不同的选项，不会被误判为冲突`() {
        val ids = listOf("预防医学", "物理诊断学", "医学心理学", "医学统计学")
            .map { Fingerprint.optionId(it, null) }
        assertEquals("4 门课应产生 4 个不同选项", 4, ids.distinct().size)
    }

    // ---------------- 表头指纹 ----------------

    @Test
    fun `表头顺序变化不影响表头指纹`() {
        val a = Fingerprint.headerFingerprint(listOf("周次", "日期", "课程名称", "上课地点"))
        val b = Fingerprint.headerFingerprint(listOf("上课地点", "课程名称", "日期", "周次"))
        assertEquals(a, b)
    }

    @Test
    fun `表头指纹忽略大小写与空白`() {
        val a = Fingerprint.headerFingerprint(listOf("Week", "Date", "Course"))
        val b = Fingerprint.headerFingerprint(listOf(" week ", "DATE", "course"))
        assertEquals(a, b)
    }

    @Test
    fun `表头指纹忽略空列`() {
        val a = Fingerprint.headerFingerprint(listOf("周次", "日期", "", "  "))
        val b = Fingerprint.headerFingerprint(listOf("周次", "日期"))
        assertEquals(a, b)
    }

    @Test
    fun `表头不同则指纹不同`() {
        val a = Fingerprint.headerFingerprint(listOf("周次", "日期", "课程名称"))
        val b = Fingerprint.headerFingerprint(listOf("周次", "日期", "科目"))
        assertNotEquals(a, b)
    }
}

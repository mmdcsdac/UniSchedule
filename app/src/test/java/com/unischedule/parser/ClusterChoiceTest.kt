package com.unischedule.parser

import com.unischedule.data.entity.ScheduleEvent
import com.unischedule.data.util.Fingerprint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 分组选择的过滤逻辑。
 *
 * 这组测试锁住的是一个真实踩过的坑：过滤函数曾经自己去读
 * 「当前向导状态」，而入库时状态已经从 Ready 变成了 Importing，
 * 于是取到空表 —— 用户看到的是「一条都没导入，463 条全被算作
 * 按分组选择排除」。真机跑真实文件时才暴露出来。
 *
 * 现在过滤是纯函数，输入明确，这类错误编译期就写不出来。
 */
class ClusterChoiceTest {

    private fun event(
        title: String,
        start: Long,
        end: Long = start + 45 * 60_000,
        groupTag: String? = null,
        clusterKey: String? = null
    ) = ScheduleEvent(
        title = title,
        startTime = start,
        endTime = end,
        timeZone = "Asia/Shanghai",
        groupTag = groupTag,
        conflictClusterKey = clusterKey,
        // 指纹只用于入库去重，与本次过滤无关，给个占位即可
        fingerprint = Fingerprint.of(title, start, null, groupTag)
    )

    @Test
    fun `不属于任何冲突簇的事件永远保留`() {
        val events = listOf(
            event("病理学", 1000),
            event("药理学", 2000)
        )
        // 即使传进来一个空的选择表，普通课程也不该被过滤掉
        assertEquals(2, events.filterByClusterChoices(emptyMap()).size)
    }

    @Test
    fun `没做过选择的簇默认全部保留`() {
        val events = listOf(
            event("病理学", 1000, groupTag = "第5组", clusterKey = "c1"),
            event("病理学", 1000, groupTag = "第6组", clusterKey = "c1"),
            event("病理学", 1000, groupTag = "第7组", clusterKey = "c1")
        )
        // 选择表里没有 c1 —— 说明用户没动过这个簇
        assertEquals(3, events.filterByClusterChoices(emptyMap()).size)
    }

    @Test
    fun `选了只导入某组时只留下那一组`() {
        val events = listOf(
            event("病理学", 1000, groupTag = "第5组", clusterKey = "c1"),
            event("病理学", 1000, groupTag = "第6组", clusterKey = "c1"),
            event("病理学", 1000, groupTag = "第7组", clusterKey = "c1")
        )
        val kept = events.filterByClusterChoices(
            mapOf("c1" to ClusterChoice.OnlyOne(Fingerprint.optionId("病理学", "第6组")))
        )
        assertEquals(1, kept.size)
        assertEquals("第6组", kept.single().groupTag)
    }

    @Test
    fun `选择都不导入时该簇被清空`() {
        val events = listOf(
            event("病理学", 1000, groupTag = "第5组", clusterKey = "c1"),
            event("体育", 2000, groupTag = "第1组", clusterKey = "c1")
        )
        assertTrue(
            events.filterByClusterChoices(mapOf("c1" to ClusterChoice.ImportNone)).isEmpty()
        )
    }

    @Test
    fun `显式选择全部导入等价于默认`() {
        val events = listOf(
            event("病理学", 1000, groupTag = "第5组", clusterKey = "c1"),
            event("病理学", 1000, groupTag = "第6组", clusterKey = "c1")
        )
        assertEquals(
            events.size,
            events.filterByClusterChoices(mapOf("c1" to ClusterChoice.ImportAll)).size
        )
    }

    @Test
    fun `多个簇各自独立生效`() {
        val events = listOf(
            event("普通课", 500),
            event("病理学", 1000, groupTag = "第5组", clusterKey = "c1"),
            event("病理学", 1000, groupTag = "第6组", clusterKey = "c1"),
            event("机能实验2", 2000, groupTag = "第2组", clusterKey = "c2"),
            event("机能实验2", 2000, groupTag = "第3组", clusterKey = "c2")
        )
        val kept = events.filterByClusterChoices(
            mapOf(
                "c1" to ClusterChoice.OnlyOne(Fingerprint.optionId("病理学", "第6组")),
                "c2" to ClusterChoice.ImportAll
            )
        )
        // 普通课 + 病理学第6组 + 机能实验两组
        assertEquals(4, kept.size)
        assertTrue(kept.any { it.title == "普通课" })
        assertTrue(kept.none { it.groupTag == "第5组" })
    }

    @Test
    fun `无分组名的平行选项靠课名区分`() {
        // 体育选课就是这种：没有分组名，11 个选项全靠课名区分
        val events = listOf(
            event("大三-篮球上", 1000, groupTag = null, clusterKey = "sport"),
            event("大三-腰旗橄榄球 上", 1000, groupTag = null, clusterKey = "sport")
        )
        val kept = events.filterByClusterChoices(
            mapOf("sport" to ClusterChoice.OnlyOne(Fingerprint.optionId("大三-篮球上", null)))
        )
        assertEquals(1, kept.size)
        assertEquals("大三-篮球上", kept.single().title)
    }

    @Test
    fun `过滤只减不增 —— 结果条数不会超过输入`() {
        val events = (1..50).map {
            event("课$it", it * 1000L, groupTag = "第${it % 3}组", clusterKey = "c${it % 5}")
        }
        val kept = events.filterByClusterChoices(
            mapOf("c0" to ClusterChoice.ImportNone, "c1" to ClusterChoice.ImportAll)
        )
        assertTrue("过滤后不该变多", kept.size <= events.size)
        assertTrue("被清空的簇不该留下东西", kept.none { it.conflictClusterKey == "c0" })
    }
}

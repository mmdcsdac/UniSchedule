package com.unischedule.review.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** 资料差异化呈现的纯逻辑测试（JVM，零 Android 依赖） */
class ResourcePresentationTest {

    @Test
    fun `kind映射覆盖课件词条速记考点自查与只读`() {
        assertEquals(ResourcePresentation.Kind.LECTURE, ResourcePresentation.kindOf("lecture"))
        assertEquals(ResourcePresentation.Kind.TERM, ResourcePresentation.kindOf("term"))
        assertEquals(ResourcePresentation.Kind.LINKED, ResourcePresentation.kindOf("memory"))
        assertEquals(ResourcePresentation.Kind.LINKED, ResourcePresentation.kindOf("exam_focus"))
        assertEquals(ResourcePresentation.Kind.RECALL, ResourcePresentation.kindOf("selftest"))
        assertEquals(ResourcePresentation.Kind.RECALL, ResourcePresentation.kindOf("preview"))
        assertEquals(ResourcePresentation.Kind.READ_ONLY, ResourcePresentation.kindOf("excerpt"))
        assertEquals(ResourcePresentation.Kind.READ_ONLY, ResourcePresentation.kindOf(null))
    }

    @Test
    fun `目录与自查问答解析容错`() {
        assertEquals(listOf("第一节", "第二节"), ResourcePresentation.outline("[\"第一节\",\"第二节\"]"))
        assertEquals(emptyList<String>(), ResourcePresentation.outline("坏JSON"))

        val recalls = ResourcePresentation.recall(
            "[{\"q\":\"问题1\",\"a\":\"答案1\"},{\"question\":\"问题2\",\"answer\":\"答案2\"}]"
        )
        assertEquals(2, recalls.size)
        assertEquals("问题1" to "答案1", recalls[0].question to recalls[0].answer)
        assertEquals("问题2" to "答案2", recalls[1].question to recalls[1].answer)
        assertEquals(emptyList<String>(), ResourcePresentation.recall("{}"))
        assertEquals(emptyList<String>(), ResourcePresentation.recall(null))
    }

    @Test
    fun `双语词条标题已含英文不重复`() {
        assertEquals("炎症 · Inflammation", ResourcePresentation.displayTitle("炎症", "Inflammation"))
        assertEquals("炎症 Inflammation", ResourcePresentation.displayTitle("炎症 Inflammation", "Inflammation"))
        assertEquals("炎症Inflammation", ResourcePresentation.displayTitle("炎症Inflammation", "inflammation"))
        assertEquals("炎症", ResourcePresentation.displayTitle("炎症", null))
    }

    @Test
    fun `课件翻页只在同套课件内按页码走`() {
        val pages = listOf(
            ResourcePresentation.Page("p2", "课件A", 2),
            ResourcePresentation.Page("p1", "课件A", 1),
            ResourcePresentation.Page("p3", "课件A", 3),
            ResourcePresentation.Page("other", "课件B", 1),
            ResourcePresentation.Page("noPage", "课件A", null)
        )
        assertEquals(null to "p2", ResourcePresentation.pageNeighbors("p1", "课件A", pages))
        assertEquals("p1" to "p3", ResourcePresentation.pageNeighbors("p2", "课件A", pages))
        assertEquals("p2" to null, ResourcePresentation.pageNeighbors("p3", "课件A", pages))
        assertEquals(null to null, ResourcePresentation.pageNeighbors("noPage", "课件A", pages))
    }

    @Test
    fun `大图按2的幂降采样_小图不降`() {
        assertEquals(2, ResourcePresentation.sampleSize(4000, 3000, 1000, 800))
        assertEquals(1, ResourcePresentation.sampleSize(200, 200, 1000, 800))
        assertEquals(1, ResourcePresentation.sampleSize(0, 0, 100, 100))
    }
}

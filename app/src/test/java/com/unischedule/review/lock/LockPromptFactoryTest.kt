package com.unischedule.review.lock

import com.unischedule.review.model.QuestionType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 锁屏「二选一」题面构造。
 *
 * 重点：单选必须「正确项 + 干扰项」且位置随机；多选退化成判断题；
 * 知识卡不能进锁屏（点哪个都不对）。
 */
class LockPromptFactoryTest {

    private fun build(
        type: QuestionType,
        options: List<String>,
        answer: Set<String>,
        seed: Long = 7L
    ) = LockPromptFactory.build(
        questionId = "q1",
        type = type,
        course = "内科学",
        stem = "题干",
        options = options,
        answer = answer,
        seed = seed
    )

    @Test
    fun `单选生成两个不同选项 且其中一个是对的`() {
        val prompt = build(
            QuestionType.SINGLE,
            listOf("甲", "乙", "丙", "丁"),
            setOf("乙")
        )
        assertNotNull(prompt)
        val p = prompt!!
        assertTrue(p.optionA != p.optionB)
        assertEquals("乙", p.correctText)
        // 只有一个正确答案
        assertTrue(p.isCorrect(p.correctIndex))
        assertTrue(!p.isCorrect(1 - p.correctIndex))
        assertTrue(p.optionA == "乙" || p.optionB == "乙")
    }

    @Test
    fun `单选的正确项位置随机 不同种子会换边`() {
        val sides = (0L..200L).map { seed ->
            build(QuestionType.SINGLE, listOf("对", "错1", "错2"), setOf("对"), seed)!!.correctIndex
        }.toSet()
        // 20 个种子里应当两边都出现过（否则说明位置被写死）
        assertEquals(setOf(0, 1), sides)
    }

    @Test
    fun `同样的种子得到同样的题面`() {
        val a = build(QuestionType.SINGLE, listOf("甲", "乙", "丙"), setOf("甲"), 99L)!!
        val b = build(QuestionType.SINGLE, listOf("甲", "乙", "丙"), setOf("甲"), 99L)!!
        assertEquals(a, b)
    }

    @Test
    fun `多选退化成判断题 选项是 属于 与 不属于`() {
        val prompt = build(
            QuestionType.MULTIPLE,
            listOf("甲", "乙", "丙"),
            setOf("甲", "丙")
        )
        assertNotNull(prompt)
        val p = prompt!!
        assertEquals(LockPromptFactory.JUDGE_TRUE, p.optionA)
        assertEquals(LockPromptFactory.JUDGE_FALSE, p.optionB)
        assertTrue(p.stem.contains("是否属于本题的正确答案"))
        // 判「属于」= 0，判「不属于」= 1
        assertTrue(p.correctIndex == 0 || p.correctIndex == 1)
    }

    @Test
    fun `多选判断题的正确答案随抽中的选项变化`() {
        // 三个选项里两个正确、一个错误：不同种子会抽到不同选项，两种结论都要能出现
        val results = (0L..200L).map { seed ->
            build(QuestionType.MULTIPLE, listOf("甲", "乙", "丙"), setOf("甲", "乙"), seed)!!.correctIndex
        }.toSet()
        assertEquals(setOf(0, 1), results)
    }

    @Test
    fun `知识卡不进锁屏`() {
        assertNull(build(QuestionType.CARD, emptyList(), emptySet()))
    }

    @Test
    fun `选项不足两个时不生成题面`() {
        assertNull(build(QuestionType.SINGLE, listOf("只有一个"), setOf("只有一个")))
    }

    @Test
    fun `答案与选项对不上时不生成题面`() {
        assertNull(build(QuestionType.SINGLE, listOf("甲", "乙"), setOf("不在选项里")))
    }
}

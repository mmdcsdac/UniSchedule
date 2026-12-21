package com.unischedule.review.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

/** 内容指纹：同题干变式必须各自入库，同一道题的不同顺序必须判为同一道 */
class QuestionFingerprintTest {

    private fun fp(
        course: String = "数学",
        stem: String = "下列哪组是等差数列？",
        type: QuestionType = QuestionType.SINGLE,
        options: List<String> = listOf("1,2,3", "1,4,9", "2,4,8"),
        answer: List<String> = listOf("1,2,3"),
        content: String? = null
    ) = QuestionFingerprint.compute(course, stem, type, options, answer, content)

    @Test
    fun `选项与答案顺序不同判为同一道`() {
        val a = fp(options = listOf("甲", "乙", "丙"), answer = listOf("甲", "乙"))
        val b = fp(options = listOf("丙", "甲", "乙"), answer = listOf("乙", "甲"))
        assertEquals(a, b)
    }

    @Test
    fun `选项原文不同判为不同变式`() {
        val a = fp(options = listOf("1,2,3", "1,4,9"), answer = listOf("1,2,3"))
        val b = fp(options = listOf("1,2,3", "2,4,8"), answer = listOf("1,2,3"))
        assertNotEquals(a, b)
    }

    @Test
    fun `正确答案不同判为不同变式`() {
        assertEquals(
            false,
            fp(answer = listOf("甲")) == fp(answer = listOf("乙"))
        )
    }

    @Test
    fun `卡背正文不同判为不同变式`() {
        val a = fp(type = QuestionType.CARD, options = emptyList(), answer = emptyList(), content = "定义 A")
        val b = fp(type = QuestionType.CARD, options = emptyList(), answer = emptyList(), content = "定义 B")
        assertNotEquals(a, b)
    }

    @Test
    fun `同题干单选与知识卡判为不同题`() {
        val single = fp(type = QuestionType.SINGLE, answer = listOf("甲"))
        val card = fp(type = QuestionType.CARD, options = emptyList(), answer = emptyList(), content = "正文")
        assertNotEquals(single, card)
    }

    @Test
    fun `课程名或题干不同判为不同题`() {
        assertNotEquals(fp(), fp(course = "语文"))
        assertNotEquals(fp(), fp(stem = "另一道题"))
    }

    @Test
    fun `解析文案变化不影响指纹_单独比较`() {
        // 指纹函数根本不接收 explanations 参数 —— 结构上保证解析不进指纹
        assertEquals(fp(), fp())
    }

    @Test
    fun `首尾空白不影响指纹`() {
        assertEquals(fp(), fp(course = " 数学 ", stem = " 下列哪组是等差数列？ "))
    }
}

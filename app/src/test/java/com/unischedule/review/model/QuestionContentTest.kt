package com.unischedule.review.model

import com.unischedule.data.entity.ReviewQuestion
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 题目实体上的 JSON 字段读取。
 *
 * 这层是「存储格式」与「界面/算法」之间的胶水，最怕两件事：
 *  - 单选答案存的是裸字符串，被当成 JSON 去解析 → 永远读不出答案
 *  - 解析表的 key 是选项原文，键对不上 → 解析区整片空白
 */
class QuestionContentTest {

    private fun question(
        type: String,
        options: String? = null,
        answer: String? = null,
        explanations: String? = null,
        tags: String? = null
    ) = ReviewQuestion(
        id = "q1",
        packId = "p1",
        course = "内科学",
        type = type,
        stem = "题干",
        options = options,
        answer = answer,
        optionExplanations = explanations,
        content = null,
        tip = null,
        tags = tags,
        difficulty = 1,
        contentHash = "hash",
        nextReviewAt = "2026-11-09"
    )

    @Test
    fun `单选答案是裸字符串 不是 JSON`() {
        val q = question("single_choice", answer = "肌红蛋白")
        assertEquals(listOf("肌红蛋白"), QuestionContent.answers(q))
    }

    @Test
    fun `多选答案是 JSON 数组`() {
        val q = question("multiple_choice", answer = """["甲","丙"]""")
        assertEquals(listOf("甲", "丙"), QuestionContent.answers(q))
    }

    @Test
    fun `知识卡没有答案`() {
        val q = question("knowledge_card")
        assertTrue(QuestionContent.answers(q).isEmpty())
        assertEquals(QuestionType.CARD, QuestionContent.type(q))
    }

    @Test
    fun `type 非法时按单选兜底 不抛异常`() {
        val q = question("weird_type", answer = "甲")
        assertEquals(QuestionType.SINGLE, QuestionContent.type(q))
    }

    @Test
    fun `选项与解析按原文对齐`() {
        val q = question(
            "single_choice",
            options = """["甲","乙"]""",
            answer = "乙",
            explanations = """{"甲":"解析甲","乙":"解析乙"}"""
        )
        assertEquals(listOf("甲", "乙"), QuestionContent.options(q))
        assertEquals("解析乙", QuestionContent.explanations(q)["乙"])
    }

    @Test
    fun `标签解码`() {
        val q = question("single_choice", tags = """["心血管","标志物"]""")
        assertEquals(listOf("心血管", "标志物"), QuestionContent.tags(q))
    }

    @Test
    fun `坏 JSON 返回空集合 而不是崩溃`() {
        val q = question("multiple_choice", options = "{不是数组", answer = "][", explanations = "null", tags = "x")
        assertTrue(QuestionContent.options(q).isEmpty())
        assertTrue(QuestionContent.answers(q).isEmpty())
        assertTrue(QuestionContent.explanations(q).isEmpty())
        assertTrue(QuestionContent.tags(q).isEmpty())
    }
}

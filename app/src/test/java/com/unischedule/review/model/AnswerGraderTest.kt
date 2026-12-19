package com.unischedule.review.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 判分。
 *
 * 重点：多选「部分正确按错误处理」，但要能分出选对 / 漏选 / 蒙对。
 */
class AnswerGraderTest {

    private val options = listOf("甲", "乙", "丙", "丁")

    @Test
    fun `单选选对`() {
        val result = AnswerGrader.grade(QuestionType.SINGLE, listOf("乙"), listOf("乙"))
        assertTrue(result.correct)
        assertEquals(listOf("乙"), result.selectedCorrect)
        assertTrue(result.selectedWrong.isEmpty())
        assertTrue(result.missed.isEmpty())
    }

    @Test
    fun `单选选错`() {
        val result = AnswerGrader.grade(QuestionType.SINGLE, listOf("乙"), listOf("甲"))
        assertFalse(result.correct)
        assertEquals(listOf("甲"), result.selectedWrong)
        assertEquals(listOf("乙"), result.missed)
    }

    @Test
    fun `单选空选 判错`() {
        val result = AnswerGrader.grade(QuestionType.SINGLE, listOf("乙"), emptyList())
        assertFalse(result.correct)
        assertEquals(listOf("乙"), result.missed)
    }

    @Test
    fun `多选完全匹配 判对`() {
        val result = AnswerGrader.grade(QuestionType.MULTIPLE, listOf("甲", "丙"), listOf("丙", "甲"))
        assertTrue(result.correct)
        assertEquals(2, result.selectedCorrect.size)
        assertFalse(result.partiallyCorrect)
    }

    @Test
    fun `多选漏选 判错 但标出漏了哪个`() {
        val result = AnswerGrader.grade(QuestionType.MULTIPLE, listOf("甲", "丙"), listOf("甲"))
        assertFalse(result.correct)
        assertEquals(listOf("甲"), result.selectedCorrect)
        assertEquals(listOf("丙"), result.missed)
        assertTrue(result.partiallyCorrect)
    }

    @Test
    fun `多选多选了 判错 但标出多选的是哪个`() {
        val result = AnswerGrader.grade(QuestionType.MULTIPLE, listOf("甲", "丙"), listOf("甲", "丙", "丁"))
        assertFalse(result.correct)
        assertEquals(listOf("丁"), result.selectedWrong)
        assertTrue(result.missed.isEmpty())
    }

    @Test
    fun `多选漏一个又多选一个 判错`() {
        val result = AnswerGrader.grade(QuestionType.MULTIPLE, listOf("甲", "丙"), listOf("甲", "乙"))
        assertFalse(result.correct)
        assertEquals(listOf("乙"), result.selectedWrong)
        assertEquals(listOf("丙"), result.missed)
    }

    @Test
    fun `知识卡没有对错`() {
        val result = AnswerGrader.grade(QuestionType.CARD, emptyList(), emptyList())
        assertTrue(result.correct)
        assertTrue(result.correctOptions.isEmpty())
    }

    @Test
    fun `正确项按原始顺序列出 不受用户点选顺序影响`() {
        val result = AnswerGrader.grade(QuestionType.MULTIPLE, listOf("甲", "丙"), listOf("丙", "甲"))
        assertEquals(listOf("甲", "丙"), result.correctOptions)
    }

    @Test
    fun `选项原文重复时按集合比较 不会因为重复而误判`() {
        // 重复选项在导入期就被拒了（见 QuestionPackParserTest），
        // 这里只保证判分本身按集合比较、不会因重复项而崩或算出负数
        val result = AnswerGrader.grade(QuestionType.MULTIPLE, listOf("甲", "甲"), listOf("甲"))
        assertTrue(result.correct)
        assertEquals(2, result.correctOptions.size)
    }
}

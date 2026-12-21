package com.unischedule.review.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 知识卡「计算类 / 记忆类」分类与填空改写的规则锁定。
 * 规则直接决定 UI 上出现「算对了 / 算错了」还是「记住了 / 还不熟」，必须可回归。
 */
class CardPresentationTest {

    @Test
    fun `计算题tag判为计算类且题干原样保留`() {
        val stem = "小讲堂共 8 排，第 1 排 12 座，求最后一排座位数。"
        val p = CardPresenter.build(stem, "15 座。12 + 7 × 3 = 33", listOf("计算题"))
        assertEquals(CardKind.CALC, p.kind)
        assertEquals(stem, p.prompt)
        assertEquals("15 座。12 + 7 × 3 = 33", p.answer)
    }

    @Test
    fun `填空题tag判为计算类`() {
        val p = CardPresenter.build(
            "公差为 ____。", "3。间隔有 4 个", listOf("填空题", "公差反求")
        )
        assertEquals(CardKind.CALC, p.kind)
        assertEquals("公差为 ____。", p.prompt)
        assertEquals("3。间隔有 4 个", p.answer)
    }

    @Test
    fun `缺少tag时题干横线兜底判为计算类`() {
        val p = CardPresenter.build("前 6 项之和为 ____。", "57", emptyList())
        assertEquals(CardKind.CALC, p.kind)
    }

    @Test
    fun `名词解释判为记忆类并把名词挖空`() {
        val p = CardPresenter.build(
            "公差（common difference）",
            "公差是等差数列中后一项减前一项的固定差。",
            listOf("重点名词")
        )
        assertEquals(CardKind.MEMORY, p.kind)
        assertEquals("____是等差数列中后一项减前一项的固定差。", p.prompt)
        assertEquals("公差是等差数列中后一项减前一项的固定差。", p.answer)
    }

    @Test
    fun `定义题正文不含名词时题干原样作为填空提示`() {
        val p = CardPresenter.build(
            "等差数列（arithmetic sequence）",
            "从第 2 项起，每项减前一项都得同一个常数。",
            listOf("名词解释")
        )
        assertEquals(CardKind.MEMORY, p.kind)
        assertEquals("等差数列（arithmetic sequence）：____", p.prompt)
    }

    @Test
    fun `简答题归为记忆类而非计算类`() {
        val p = CardPresenter.build(
            "为什么不能用 5 + 10 × 2？", "从第 1 到第 10 只有 9 个间隔。", listOf("简答题")
        )
        assertEquals(CardKind.MEMORY, p.kind)
    }

    @Test
    fun `正文为空时用题干兜底避免空白验证页`() {
        val p = CardPresenter.build("某定义", null, listOf("重点名词"))
        assertEquals("某定义", p.answer)
        assertEquals("某定义", p.prompt)
    }

    @Test
    fun `只在定义内挖空不挖出处避免验证前剧透`() {
        val p = CardPresenter.build(
            "等差数列（arithmetic sequence）",
            "从第 2 项起，每项减前一项都得同一个常数。\n\n出处 · 示例教材 · 等差数列 第 1 页",
            listOf("重点名词")
        )
        assertEquals(CardKind.MEMORY, p.kind)
        // 定义里没有该名词，回退到题干；关键是出处整段不能出现在填空提示里
        assertEquals("等差数列（arithmetic sequence）：____", p.prompt)
        assertTrue(!p.prompt.contains("出处"))
    }

    @Test
    fun `题干中文名词不在正文时改用括号内英文术语挖空`() {
        val p = CardPresenter.build(
            "首项（first term）",
            "first term 排在第一个位置的数，记作 a₁。",
            listOf("重点名词")
        )
        assertEquals(CardKind.MEMORY, p.kind)
        assertEquals("____ 排在第一个位置的数，记作 a₁。", p.prompt)
    }

    @Test
    fun `题干问什么是时挖正文定义主语`() {
        val p = CardPresenter.build(
            "什么是等差数列？",
            "等差数列是从第 2 项起，每项减前一项都得同一个常数的数列。",
            listOf("简答题")
        )
        assertEquals("____是从第 2 项起，每项减前一项都得同一个常数的数列。", p.prompt)
    }

    @Test
    fun `应用题tag判为计算类`() {
        val p = CardPresenter.build("求总容量", "216 座", listOf("应用题"))
        assertEquals(CardKind.CALC, p.kind)
    }
}

package com.unischedule.review.markdown

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LiteMarkdownTest {

    @Test
    fun `行内公式原样保留不被加粗解析吃掉`() {
        val src = "相邻两项的差固定，${'$'}d=a_{n+1}-a_n${'$'}。加粗 **重点** 保留。"
        val out = LiteMarkdown.render(src)
        assertTrue(out.contains("d=a_{n+1}-a_n"))
        assertTrue(out.contains("重点"))
        assertFalse(out.contains("**"))
    }

    @Test
    fun `独立公式块原样保留`() {
        val src = "推导：\n${'$'}${'$'}\nS_n = \\frac{n(a_1+a_n)}{2}\n${'$'}${'$'}\n结束"
        val out = LiteMarkdown.render(src)
        assertTrue(out.contains("S_n = \\frac{n(a_1+a_n)}{2}"))
        assertTrue(out.contains("推导"))
    }

    @Test
    fun `表格分隔行转换且内容保留`() {
        val src = "| 章节 | 要点 |\n|---|---|\n| 第1章 | 等差 |"
        val out = LiteMarkdown.render(src)
        assertTrue(out.contains("章节"))
        assertTrue(out.contains("等差"))
        assertTrue(out.contains("────────────"))
        assertFalse(out.contains("|---|---|"))
    }

    @Test
    fun `标题与列表渲染`() {
        val src = "# 大标题\n## 小标题\n- 第一点\n* 第二点"
        val out = LiteMarkdown.render(src)
        assertTrue(out.contains("大标题"))
        assertTrue(out.contains("• 第一点"))
        assertTrue(out.contains("• 第二点"))
        assertFalse(out.contains("##"))
    }

    @Test
    fun `远程链接不含URL_防注入`() {
        val src = "见 [课件](https://evil.example.com/x) 和 ![图](http://remote/p.png)"
        val out = LiteMarkdown.render(src)
        assertTrue(out.contains("课件"))
        assertTrue(out.contains("图"))
        assertFalse("不应保留远程 URL", out.contains("http"))
    }

    @Test
    fun `代码块内容不被Markdown改写`() {
        val src = "```\n**原文** ${'$'}x${'$'}\n```"
        val out = LiteMarkdown.render(src)
        assertTrue(out.contains("**原文** ${'$'}x${'$'}"))
    }

    @Test
    fun `提取行内公式`() {
        assertEquals(
            listOf("a+b", "c^2"),
            LiteMarkdown.extractInlineMath("公式 ${'$'}a+b${'$'} 与 ${'$'}c^2${'$'}")
        )
    }
}

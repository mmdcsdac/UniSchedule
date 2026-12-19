package com.unischedule.review.importer

import com.unischedule.review.model.QuestionType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 模板即文档，文档即模板。
 *
 * 这个测试保证 `PackTemplate.full` 一定是一个**能被真实解析器接受**的题库：
 * 三种题型各一道、0 道不合格、0 道重复。谁改了校验规则却忘了改模板（或反过来），
 * 这里会先红。
 */
class PackTemplateTest {

    @Test
    fun `完整模板能被真实解析器全部接受`() {
        val parsed = QuestionPackParser.parse(PackTemplate.full)

        assertEquals("模板里应当有 3 道题", 3, parsed.totalCount)
        assertEquals("模板不该有不合格的题：${parsed.invalid.map { it.reasons }}", 0, parsed.invalid.size)
        assertEquals(0, parsed.duplicatesInFile.size)
        assertEquals(3, parsed.valid.size)
        assertEquals("我的题库", parsed.meta.packName)
        assertEquals("my_pack_2026", parsed.meta.packId)
    }

    @Test
    fun `模板覆盖三种题型`() {
        val types = QuestionPackParser.parse(PackTemplate.full).valid.map { it.type }.toSet()
        assertEquals(setOf(QuestionType.SINGLE, QuestionType.MULTIPLE, QuestionType.CARD), types)
    }

    @Test
    fun `页面展示用的最小示例也能被接受`() {
        val parsed = QuestionPackParser.parse(PackTemplate.preview)
        assertEquals(0, parsed.invalid.size)
        assertEquals(1, parsed.valid.size)
        assertEquals(QuestionType.SINGLE, parsed.valid.single().type)
    }

    @Test
    fun `模板文件名带后缀`() {
        assertTrue(PackTemplate.FILE_NAME.endsWith(".json"))
    }
}

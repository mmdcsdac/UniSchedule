package com.unischedule.review.json

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 极简 JSON 解析器。
 *
 * 它是题库解析的地基，所以这里把「AI 输出里真会遇到的写法」都跑一遍：
 * 转义、中文、嵌套、数字、以及各种坏输入。
 */
class LiteJsonTest {

    @Test
    fun `解析嵌套对象与数组`() {
        val value = LiteJson.parse(
            """{"a":1,"b":[true,false,null,"x"],"c":{"d":"中文"}}"""
        ) as Map<*, *>

        assertEquals(1L, (value["a"] as Double).toLong())
        val b = value["b"] as List<*>
        assertEquals(true, b[0])
        assertEquals(false, b[1])
        assertNull(b[2])
        assertEquals("x", b[3])
        assertEquals("中文", (value["c"] as Map<*, *>)["d"])
    }

    @Test
    fun `解析字符串转义`() {
        val value = LiteJson.parse("""{"s":"引号\" 反斜杠\\ 换行\n 制表\t unicode\u4e2d"}""") as Map<*, *>
        assertEquals("引号\" 反斜杠\\ 换行\n 制表\t unicode中", value["s"])
    }

    @Test
    fun `序列化后再解析 内容不丢`() {
        val original = mapOf(
            "name" to "病理学",
            "options" to listOf("甲", "乙\"丙"),
            "explain" to mapOf("甲" to "a\nb", "乙\"丙" to "c"),
            "flag" to true,
            "count" to 3
        )
        val json = LiteJson.stringify(original)
        val parsed = LiteJson.parse(json) as Map<*, *>

        assertEquals("病理学", parsed["name"])
        assertEquals(listOf("甲", "乙\"丙"), parsed["options"])
        assertEquals(mapOf("甲" to "a\nb", "乙\"丙" to "c"), parsed["explain"])
        assertEquals(true, parsed["flag"])
        assertEquals(3.0, parsed["count"] as Double, 1e-9)
    }

    @Test
    fun `整数不会输出成浮点`() {
        assertEquals("""{"n":3}""", LiteJson.stringify(mapOf("n" to 3)))
        assertEquals("""{"n":3.5}""", LiteJson.stringify(mapOf("n" to 3.5)))
    }

    @Test
    fun `空对象与空数组`() {
        assertEquals(emptyMap<String, Any?>(), LiteJson.parse("{}"))
        assertEquals(emptyList<Any?>(), LiteJson.parse("[]"))
    }

    @Test
    fun `多余内容报错`() {
        val e = runCatching { LiteJson.parse("""{"a":1} 后面还有字""") }.exceptionOrNull()
        assertTrue(e is LiteJson.JsonException)
    }

    @Test
    fun `未闭合的字符串报错`() {
        val e = runCatching { LiteJson.parse("""{"a":"没闭合}""") }.exceptionOrNull()
        assertTrue(e is LiteJson.JsonException)
    }

    @Test
    fun `对象缺冒号报错`() {
        val e = runCatching { LiteJson.parse("""{"a" 1}""") }.exceptionOrNull()
        assertTrue(e is LiteJson.JsonException)
    }

    @Test
    fun `数组少逗号报错`() {
        val e = runCatching { LiteJson.parse("""[1 2]""") }.exceptionOrNull()
        assertTrue(e is LiteJson.JsonException)
    }

    @Test
    fun `字符串数组编解码`() {
        val encoded = LiteJson.encodeNullableList(listOf("甲", "乙"))
        assertEquals(listOf("甲", "乙"), LiteJson.decodeListOrEmpty(encoded))
    }

    @Test
    fun `空数组编码为 null 读取回空列表`() {
        assertNull(LiteJson.encodeNullableList(emptyList()))
        assertNull(LiteJson.encodeNullableList(null))
        assertTrue(LiteJson.decodeListOrEmpty(null).isEmpty())
        assertTrue(LiteJson.decodeListOrEmpty("坏数据").isEmpty())
    }

    @Test
    fun `对象编解码`() {
        val map = mapOf("甲" to "解析一", "乙" to "解析二")
        val encoded = LiteJson.encodeNullableMap(map)
        assertEquals(map, LiteJson.decodeMapOrEmpty(encoded))
        assertTrue(LiteJson.decodeMapOrEmpty(null).isEmpty())
    }

    @Test
    fun `id 是数字时按文本读取`() {
        val obj = LiteJson.parse("""{"id":12345}""") as Map<*, *>
        assertEquals("12345", LiteJson.stringOrNull(obj["id"]))
    }
}

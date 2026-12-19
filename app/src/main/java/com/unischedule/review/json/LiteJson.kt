package com.unischedule.review.json

/**
 * 极简 JSON 解析 / 序列化 —— **纯 Kotlin，零 Android 依赖**。
 *
 * ## 为什么不用 org.json
 *
 * 项目里 [com.unischedule.data.db.Converters] 用的是平台自带 `org.json`，但那是
 * **运行时**代码。单元测试跑在 JVM 上，`android.jar` 里的 `org.json` 全是空桩
 * （`unitTests.isReturnDefaultValues = true` 时更糟：不抛异常，直接返回 null/0）。
 * 题库解析是最需要单测的部分（校验规则一堆边界），
 * 所以这里自己实现一个只够用的解析器，测试里能跑真代码。
 *
 * ## 支持范围
 *
 * 完整 JSON 语法（对象 / 数组 / 字符串含 `\uXXXX` 转义 / 数字 / true/false/null）。
 * 不支持：注释、尾随逗号、NaN/Infinity —— 这些本来就不是合法 JSON，
 * 遇到直接报 [JsonException]，让用户在导入预览里看到「文件不是合法 JSON」。
 *
 * 数字一律解析成 [Double]（题库里只有 difficulty 一个数字字段，没必要区分 Int/Long）。
 */
object LiteJson {

    class JsonException(message: String) : Exception(message)

    // ==================== 解析 ====================

    fun parse(text: String): Any? {
        val p = Parser(text)
        p.skipWhitespace()
        val value = p.readValue()
        p.skipWhitespace()
        if (!p.atEnd()) {
            throw JsonException("JSON 结束后还有多余内容（位置 ${p.pos}）")
        }
        return value
    }

    private class Parser(private val s: String) {
        var pos = 0

        fun atEnd(): Boolean = pos >= s.length

        fun skipWhitespace() {
            while (pos < s.length) {
                when (s[pos]) {
                    ' ', '\t', '\n', '\r' -> pos++
                    else -> return
                }
            }
        }

        fun readValue(): Any? {
            if (atEnd()) throw JsonException("JSON 意外结束")
            return when (val c = s[pos]) {
                '{' -> readObject()
                '[' -> readArray()
                '"' -> readString()
                't' -> readLiteral("true", true)
                'f' -> readLiteral("false", false)
                'n' -> readLiteral("null", null)
                '-', in '0'..'9' -> readNumber()
                else -> throw JsonException("非法字符 '$c'（位置 $pos）")
            }
        }

        private fun readLiteral(word: String, value: Any?): Any? {
            if (!s.startsWith(word, pos)) {
                throw JsonException("非法字面量（位置 $pos）")
            }
            pos += word.length
            return value
        }

        private fun readObject(): Map<String, Any?> {
            expect('{')
            val map = LinkedHashMap<String, Any?>()
            skipWhitespace()
            if (peek() == '}') { pos++; return map }
            while (true) {
                skipWhitespace()
                if (peek() != '"') throw JsonException("对象的键必须是字符串（位置 $pos）")
                val key = readString()
                skipWhitespace()
                expect(':')
                skipWhitespace()
                map[key] = readValue()
                skipWhitespace()
                when (peek()) {
                    ',' -> pos++
                    '}' -> { pos++; return map }
                    else -> throw JsonException("对象缺少 , 或 }（位置 $pos）")
                }
            }
        }

        private fun readArray(): List<Any?> {
            expect('[')
            val list = ArrayList<Any?>()
            skipWhitespace()
            if (peek() == ']') { pos++; return list }
            while (true) {
                skipWhitespace()
                list.add(readValue())
                skipWhitespace()
                when (peek()) {
                    ',' -> pos++
                    ']' -> { pos++; return list }
                    else -> throw JsonException("数组缺少 , 或 ]（位置 $pos）")
                }
            }
        }

        private fun readString(): String {
            expect('"')
            val sb = StringBuilder()
            while (true) {
                if (atEnd()) throw JsonException("字符串未闭合")
                when (val c = s[pos++]) {
                    '"' -> return sb.toString()
                    '\\' -> {
                        if (atEnd()) throw JsonException("转义未完成")
                        when (val e = s[pos++]) {
                            '"' -> sb.append('"')
                            '\\' -> sb.append('\\')
                            '/' -> sb.append('/')
                            'b' -> sb.append('\b')
                            'f' -> sb.append('\u000C')
                            'n' -> sb.append('\n')
                            'r' -> sb.append('\r')
                            't' -> sb.append('\t')
                            'u' -> {
                                if (pos + 4 > s.length) throw JsonException("\\u 转义不完整")
                                val hex = s.substring(pos, pos + 4)
                                val code = hex.toIntOrNull(16)
                                    ?: throw JsonException("\\u 转义非法: $hex")
                                sb.append(code.toChar())
                                pos += 4
                            }
                            else -> throw JsonException("未知转义 \\$e")
                        }
                    }
                    else -> sb.append(c)
                }
            }
        }

        private fun readNumber(): Double {
            val start = pos
            if (peek() == '-') pos++
            while (!atEnd() && (s[pos].isDigit() || s[pos] in ".eE+-")) pos++
            val raw = s.substring(start, pos)
            return raw.toDoubleOrNull() ?: throw JsonException("非法数字: $raw")
        }

        private fun peek(): Char = if (pos < s.length) s[pos] else '\u0000'

        private fun expect(c: Char) {
            if (atEnd() || s[pos] != c) throw JsonException("期望 '$c'（位置 $pos）")
            pos++
        }
    }

    // ==================== 序列化 ====================

    fun stringify(value: Any?): String = StringBuilder().also { write(it, value) }.toString()

    private fun write(sb: StringBuilder, value: Any?) {
        when (value) {
            null -> sb.append("null")
            is String -> writeString(sb, value)
            is Boolean -> sb.append(if (value) "true" else "false")
            is Int, is Long, is Short, is Byte -> sb.append(value.toString())
            is Double -> sb.append(if (value == value.toLong().toDouble()) value.toLong().toString() else value.toString())
            is Float -> sb.append(value.toString())
            is Number -> sb.append(value.toString())
            is Map<*, *> -> {
                sb.append('{')
                var first = true
                value.forEach { (k, v) ->
                    if (!first) sb.append(',')
                    first = false
                    writeString(sb, k.toString())
                    sb.append(':')
                    write(sb, v)
                }
                sb.append('}')
            }
            is Iterable<*> -> {
                sb.append('[')
                var first = true
                value.forEach { item ->
                    if (!first) sb.append(',')
                    first = false
                    write(sb, item)
                }
                sb.append(']')
            }
            else -> writeString(sb, value.toString())
        }
    }

    private fun writeString(sb: StringBuilder, s: String) {
        sb.append('"')
        for (c in s) {
            when (c) {
                '"' -> sb.append("\\\"")
                '\\' -> sb.append("\\\\")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                '\b' -> sb.append("\\b")
                '\u000C' -> sb.append("\\f")
                else ->
                    if (c < ' ') sb.append("\\u").append("%04x".format(c.code))
                    else sb.append(c)
            }
        }
        sb.append('"')
    }

    // ==================== 便捷读取 ====================

    @Suppress("UNCHECKED_CAST")
    fun asObjectOrNull(value: Any?): Map<String, Any?>? = value as? Map<String, Any?>

    @Suppress("UNCHECKED_CAST")
    fun asArrayOrNull(value: Any?): List<Any?>? = value as? List<Any?>

    /** 取字符串；数字/布尔会转成文本（AI 生成的 JSON 里 id 有时是数字） */
    fun stringOrNull(value: Any?): String? = when (value) {
        null -> null
        is String -> value
        is Number -> if (value is Double && value == value.toLong().toDouble()) {
            value.toLong().toString()
        } else {
            value.toString()
        }
        is Boolean -> value.toString()
        else -> null
    }

    /** 取字符串数组，忽略非字符串项 */
    fun stringListOrNull(value: Any?): List<String>? {
        val arr = asArrayOrNull(value) ?: return null
        return arr.mapNotNull { stringOrNull(it) }
    }

    /** 编码字符串数组，null 或空数组返回 null（让数据库列保持 NULL 语义） */
    fun encodeNullableList(list: List<String>?): String? =
        if (list.isNullOrEmpty()) null else stringify(list)

    fun decodeListOrEmpty(json: String?): List<String> {
        if (json.isNullOrBlank()) return emptyList()
        return runCatching { stringListOrNull(parse(json)) ?: emptyList() }
            .getOrDefault(emptyList())
    }

    fun encodeNullableMap(map: Map<String, String>?): String? =
        if (map.isNullOrEmpty()) null else stringify(map)

    fun decodeMapOrEmpty(json: String?): Map<String, String> {
        if (json.isNullOrBlank()) return emptyMap()
        val obj = runCatching { asObjectOrNull(parse(json)) }.getOrNull() ?: return emptyMap()
        val out = LinkedHashMap<String, String>()
        obj.forEach { (k, v) -> out[k] = stringOrNull(v).orEmpty() }
        return out
    }
}

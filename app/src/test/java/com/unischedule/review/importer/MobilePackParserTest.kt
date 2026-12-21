package com.unischedule.review.importer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * 学习包解析与安全核验的单测。
 *
 * 样本从工程内 app/src/test/resources/study-agent/ 加载，不依赖开发机临时目录。
 * manifest 则在内存里构造——这样测试既覆盖真实数据形状，又能精确制造坏输入。
 */
class MobilePackParserTest {

    private fun fixture(name: String): String =
        requireNotNull(javaClass.getResourceAsStream("/study-agent/$name")) {
            "缺少测试样本 $name"
        }.use { it.readBytes().toString(Charsets.UTF_8) }

    private val questionsRaw by lazy { fixture("questions-v3.json") }
    private val resourcesRaw by lazy { fixture("resources-preview.json") }

    /** 从真实 questions.json 提取 id → content_hash 所需的题干/课程 */
    private fun questionIds(): Set<String> {
        val root = com.unischedule.review.json.LiteJson.asObjectOrNull(
            com.unischedule.review.json.LiteJson.parse(questionsRaw)
        )!!
        val arr = com.unischedule.review.json.LiteJson.asArrayOrNull(root["questions"])!!
        return arr.mapNotNull { q ->
            com.unischedule.review.json.LiteJson.asObjectOrNull(q)?.let { o ->
                com.unischedule.review.json.LiteJson.stringOrNull(o["id"])
            }
        }.toSet()
    }

    @Test
    fun `解析真实resources_19条阅读_18条关联`() {
        val parsed = MobilePackParser.parseResources(resourcesRaw, questionIds())
        assertEquals(19, parsed.items.size)
        assertEquals(18, parsed.questionLinks.size)
        assertEquals(
            setOf("lecture", "term", "memory", "exam_focus", "textbook",
                "preview", "selftest", "note", "excerpt"),
            parsed.items.map { it.kind }.toSet()
        )
        assertTrue("精讲应带页码与图片", parsed.items.any { it.page != null && it.asset != null })
        assertTrue("应保留行内公式", parsed.items.any { it.bodyMd.contains("$") })
    }

    @Test
    fun `未归章填待归章_不留空`() {
        // 造一条没有 chapter 的最小条目
        val json = """{"items":[{"id":"x","body_md":"正文"}],"question_links":[]}"""
        val parsed = MobilePackParser.parseResources(json, emptySet())
        assertEquals("待归章", parsed.items[0].chapter)
    }

    @Test
    fun `related_ids悬空被拒`() {
        val json = """{"items":[{"id":"x","body_md":"正文","related_ids":["ghost"]}],"question_links":[]}"""
        try {
            MobilePackParser.parseResources(json, emptySet())
            fail("应拒绝悬空关联")
        } catch (e: com.unischedule.review.model.PackFormatException) {
            assertTrue(e.message!!.contains("related_ids"))
        }
    }

    @Test
    fun `question_links指向不存在题目被拒`() {
        val json = """{"items":[],"question_links":[{"question_id":"nope"}]}"""
        try {
            MobilePackParser.parseResources(json, setOf("ap_01"))
            fail("应拒绝不存在的题目")
        } catch (e: com.unischedule.review.model.PackFormatException) {
            assertTrue(e.message!!.contains("不存在的题目"))
        }
    }

    @Test
    fun `manifest校验格式版本与修订号`() {
        val good = manifestJson()
        val bytes = mapOf(
            "resources.json" to resourcesRaw.toByteArray(Charsets.UTF_8),
            "questions.json" to questionsRaw.toByteArray(Charsets.UTF_8)
        )
        val paths = bytes.keys + "manifest.json"
        val m = MobilePackParser.parseManifest(good, bytes, paths)
        assertEquals("sa_demo_ap_v1", m.packId)
        assertEquals(1, m.revision)
        assertEquals(2, m.files.size)
    }

    @Test
    fun `manifest哈希不符被拒`() {
        val good = manifestJson()
        // 篡改必须保持字节数不变，否则先命中「字节数不符」而不是哈希校验
        val tampered = resourcesRaw.toByteArray(Charsets.UTF_8).also { it[0] = (it[0].toInt() xor 1).toByte() }
        val bytes = mapOf(
            "resources.json" to tampered,
            "questions.json" to questionsRaw.toByteArray(Charsets.UTF_8)
        )
        try {
            MobilePackParser.parseManifest(good, bytes, bytes.keys + "manifest.json")
            fail("应拒绝哈希不符")
        } catch (e: com.unischedule.review.model.PackFormatException) {
            assertTrue(e.message!!.contains("校验和不符"))
        }
    }

    @Test
    fun `manifest拒绝路径穿越`() {
        val evil = manifestJson().replace("\"questions.json\"", "\"../questions.json\"")
        try {
            MobilePackParser.parseManifest(evil, emptyMap(), setOf("manifest.json"))
            fail("应拒绝路径穿越")
        } catch (e: com.unischedule.review.model.PackFormatException) {
            assertTrue(e.message!!.contains("路径穿越"))
        }
    }

    @Test
    fun `manifest拒绝未知主版本`() {
        val evil = manifestJson().replace("\"format_version\":1", "\"format_version\":2")
        try {
            MobilePackParser.parseManifest(evil, emptyMap(), setOf("manifest.json"))
            fail("应拒绝未知版本")
        } catch (e: com.unischedule.review.model.PackFormatException) {
            assertTrue(e.message!!.contains("不支持的包格式版本"))
        }
    }

    @Test
    fun `sha256计算正确`() {
        assertEquals(
            "b9059a2514c2fa05e237799d15b67c682ea904575744e5d68fa296e48025c886",
            MobilePackParser.sha256(questionsRaw.toByteArray(Charsets.UTF_8))
        )
    }

    /** 按真实样本字节构造一个自洽的 manifest */
    private fun manifestJson(): String {
        val q = questionsRaw.toByteArray(Charsets.UTF_8)
        val r = resourcesRaw.toByteArray(Charsets.UTF_8)
        return buildString {
            append("{\"format\":\"study-agent-mobile\",\"format_version\":1,")
            append("\"pack_id\":\"sa_demo_ap_v1\",\"revision\":1,\"files\":[")
            append("{\"path\":\"questions.json\",\"bytes\":${q.size},\"sha256\":\"${MobilePackParser.sha256(q)}\"},")
            append("{\"path\":\"resources.json\",\"bytes\":${r.size},\"sha256\":\"${MobilePackParser.sha256(r)}\"}")
            append("]}")
        }
    }
}

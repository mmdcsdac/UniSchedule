package com.unischedule.review.importer

import com.unischedule.review.json.LiteJson
import com.unischedule.review.model.PackFormatException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * 端到端：直接吃真实 mobile-preview-v1.zip 字节，跑
 * 解压 → manifest 核验 → 题目/资源解析 → 增量决策 全链路。
 *
 * 样本从工程内 app/src/test/resources/study-agent/ 加载，不依赖开发机临时目录。
 * 对应验收表第 1~3 条：18 题（2 单选/1 多选/15 卡）、19 阅读、3 图、18 关联，
 * 以及「已做几题后导入 ZIP 不清空进度」。
 */
class MobilePackEndToEndTest {

    private fun fixture(name: String): ByteArray =
        requireNotNull(javaClass.getResourceAsStream("/study-agent/$name")) {
            "缺少测试样本 $name"
        }.use { it.readBytes() }

    @Test
    fun `真实学习包全链路_18题19资源3图`() {
        val bytes = fixture("mobile-preview-v1.zip")

        val unzipped = MobilePackReader.unzip(bytes)
        assertEquals(6, unzipped.paths.size) // manifest + 5 files
        assertTrue(unzipped.files.containsKey("questions.json"))
        assertTrue(unzipped.files.containsKey("resources.json"))
        assertEquals(3, unzipped.files.keys.count { it.startsWith("assets/") })

        val parsed = MobilePackReader.parse(unzipped)
        assertEquals("sa_demo_ap_v1", parsed.manifest.packId)
        assertEquals(1, parsed.manifest.revision)
        assertNotNull(parsed.questionsJson)
        assertEquals(19, parsed.resources.items.size)
        assertEquals(18, parsed.resources.questionLinks.size)
        assertEquals(3, parsed.assets.size)

        // questions.json 与独立 V3 逐字节一致的形状（顶层 schema_version=3）
        val qRoot = LiteJson.asObjectOrNull(LiteJson.parse(parsed.questionsJson!!))!!
        assertEquals(3.0, (qRoot["schema_version"] as Number).toDouble(), 0.0)
        val qArr = LiteJson.asArrayOrNull(qRoot["questions"])!!
        assertEquals(18, qArr.size)
    }

    @Test
    fun `真实题库跑原解析器_18全接_3种题型`() {
        val unzipped = MobilePackReader.unzip(fixture("mobile-preview-v1.zip"))
        val parsed = MobilePackReader.parse(unzipped)
        val result = QuestionPackParser.parse(parsed.questionsJson!!)

        assertEquals(18, result.totalCount)
        assertEquals(18, result.valid.size)
        assertEquals(0, result.invalid.size)
        assertEquals(0, result.duplicatesInFile.size)
        assertEquals("数学示例课", result.meta.packName.contains("等差数列").let { result.valid.first().course })
        assertEquals(2, result.valid.count { it.type == com.unischedule.review.model.QuestionType.SINGLE })
        assertEquals(1, result.valid.count { it.type == com.unischedule.review.model.QuestionType.MULTIPLE })
        assertEquals(15, result.valid.count { it.type == com.unischedule.review.model.QuestionType.CARD })
    }

    @Test
    fun `篡改一个图片字节_哈希不符整体退回`() {
        val unzipped = MobilePackReader.unzip(fixture("mobile-preview-v1.zip"))
        val bad = unzipped.files.toMutableMap()
        val png = bad["assets/slide-1.png"]!!.copyOf()
        png[10] = (png[10].toInt() xor 1).toByte()
        bad["assets/slide-1.png"] = png

        try {
            MobilePackParser.parseManifest(unzipped.manifestRaw, bad, unzipped.paths)
            fail("单字节篡改应被 sha256 抓到")
        } catch (e: PackFormatException) {
            assertTrue(e.message!!.contains("校验和不符"))
        }
    }

    @Test
    fun `阅读样本_表格公式与隐藏答案可渲染_关联可导航`() {
        val unzipped = MobilePackReader.unzip(fixture("mobile-preview-v1.zip"))
        val parsed = MobilePackReader.parse(unzipped)
        val byId = parsed.resources.items.associateBy { it.id }

        // mem：表格 + 行内公式
        val mem = byId["mem"]!!
        val memRendered = com.unischedule.review.markdown.LiteMarkdown.render(mem.bodyMd)
        assertTrue("表格内容应保留", memRendered.contains("逐个验差"))
        assertTrue("行内公式应渲染为可读文本", memRendered.contains("aₙ=a₁+(n-1)d"))

        // table：表格 + 独立公式
        val table = byId["table"]!!
        val tableRendered = com.unischedule.review.markdown.LiteMarkdown.render(table.bodyMd)
        assertTrue("公式应渲染为可读文本", tableRendered.contains("aₙ=12+(n-1)×3"))

        // retry：隐藏答案在 answer_md，正文里不应泄露
        val retry = byId["retry"]!!
        assertTrue("自测正文应是留白题", retry.bodyMd.contains("____"))
        assertNotNull("自测答案应单独存", retry.answerMd)
        assertTrue(retry.answerMd!!.contains("7 次"))

        // 三张课件页图都在资产里
        assertEquals(3, parsed.assets.size)
        assertTrue(parsed.assets.values.all { it.size > 1000 })

        // 关联跳转：ap_01 → p1；card_t2 → t2 → p1
        val linkAp01 = parsed.resources.questionLinks.first { it.questionId == "ap_01" }
        assertTrue(linkAp01.resourceIds.contains("p1"))
        val t2 = byId["t2"]!!
        assertTrue("t2 应能跳回精讲 p1", t2.relatedIds.contains("p1"))
    }

    @Test
    fun `先JSON后ZIP_进度保留_资源增量挂接`() {
        val unzipped = MobilePackReader.unzip(fixture("mobile-preview-v1.zip"))
        val parsed = MobilePackReader.parse(unzipped)
        val questionResult = QuestionPackParser.parse(parsed.questionsJson!!)
        val hashById = questionResult.valid.associate { it.id to it.contentHash }

        // 模拟：JSON 已先导入全部 18 题，用户做过几题（调度状态在库里，此处只验决策不碰它）
        val existing = MobileImportPlanner.ExistingState(
            packId = parsed.manifest.packId,
            storedRevision = -1, // 只导过 JSON，没有包修订记录
            mappedIds = emptyMap(),
            localQuestionIds = questionResult.valid.map { it.id }.toSet(),
            localContentHashes = hashById.values.toSet(),
            existingHashById = hashById,
            existingResourceIds = emptySet()
        )

        val plan = MobileImportPlanner.plan(
            questionsJson = parsed.questionsJson,
            resources = parsed.resources,
            manifest = parsed.manifest,
            existing = existing,
            questionIdToHash = hashById
        )

        assertEquals(0, plan.insertCount)              // 18 题全部复用，不重复入库
        assertEquals(18, plan.reuseCount)
        assertEquals(19, plan.resourceInsertCount)     // 19 条阅读全部新增
        assertEquals(18, plan.questionLinks.size)
        assertEquals(0, plan.conflictCount)
    }
}

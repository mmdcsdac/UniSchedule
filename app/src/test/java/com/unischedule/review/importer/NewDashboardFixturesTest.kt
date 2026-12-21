package com.unischedule.review.importer

import com.unischedule.review.model.QuestionType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 看板首版交接包（UniSchedule-Interop.zip）的实际导出样本。
 *
 * 期望值来自对方 README 的预览数字与包内 manifest，不套用旧交接样例的固定条数。
 * 样本放在 app/src/test/resources/study-agent/，不依赖开发机目录。
 */
class NewDashboardFixturesTest {

    private fun fixture(name: String): ByteArray =
        requireNotNull(javaClass.getResourceAsStream("/study-agent/$name")) {
            "缺少测试样本 $name"
        }.use { it.readBytes() }

    private fun parsePack(name: String): MobilePackParser.ParsedMobilePack =
        MobilePackReader.parse(MobilePackReader.unzip(fixture(name)))

    @Test
    fun `看板JSON样本_32题_2单选30自评卡`() {
        val parsed = QuestionPackParser.parse(
            fixture("StudyAgent-Math.json").toString(Charsets.UTF_8)
        )
        assertEquals(32, parsed.totalCount)
        assertTrue(parsed.invalid.isEmpty())
        assertTrue(parsed.duplicatesInFile.isEmpty())
        assertEquals(2, parsed.valid.count { it.type == QuestionType.SINGLE })
        assertEquals(30, parsed.valid.count { it.type == QuestionType.CARD })
    }

    @Test
    fun `看板ZIP样本_17题20资源3图17关联`() {
        val parsed = parsePack("StudyAgent-Math.zip")
        assertNotNull(parsed.questionsJson)

        val v3 = QuestionPackParser.parse(parsed.questionsJson!!)
        assertEquals(17, v3.valid.size)
        assertEquals(2, v3.valid.count { it.type == QuestionType.SINGLE })
        assertEquals(15, v3.valid.count { it.type == QuestionType.CARD })
        assertEquals(20, parsed.resources.items.size)
        assertEquals(3, parsed.assets.size)
        assertEquals(17, parsed.resources.questionLinks.size)

        // 关联记录允许没有目标：这是看板侧的真实行为，不能当成坏包拒绝。
        val ids = parsed.resources.questionLinks.map { it.questionId }.toSet()
        assertTrue(ids.isNotEmpty())
    }

    @Test
    fun `纯阅读包only_零题3资源3图revision为2`() {
        val parsed = parsePack("reading/only.zip")
        assertNull(parsed.questionsJson)
        assertEquals(2, parsed.manifest.revision)
        assertEquals(3, parsed.resources.items.size)
        assertEquals(3, parsed.assets.size)
        assertTrue(parsed.resources.questionLinks.isEmpty())

        // 无题时资源必须能独立读完，不能因为缺题库就抛异常。
        assertTrue(parsed.resources.items.any { it.bodyMd.isNotBlank() })
    }

    @Test
    fun `兼容包compat_一张回顾卡_与纯阅读包同packId`() {
        val compat = parsePack("reading/compat.zip")
        val only = parsePack("reading/only.zip")
        assertEquals(compat.manifest.packId, only.manifest.packId)
        assertNotNull(compat.questionsJson)
        val v3 = QuestionPackParser.parse(compat.questionsJson!!)
        assertEquals(1, v3.valid.size)
        assertEquals(1, v3.valid.count { it.type == QuestionType.CARD })
        assertEquals(3, compat.resources.items.size)
    }

    @Test
    fun `纯阅读包与兼容包的外层清单都通过核验`() {
        for (name in listOf("reading/compat.zip", "reading/only.zip")) {
            val unzipped = MobilePackReader.unzip(fixture(name))
            // parse 内部会按 manifest 逐条核验 bytes 与 sha256，能走到这里就是核验通过。
            val parsed = MobilePackReader.parse(unzipped)
            assertTrue(parsed.assets.keys.all { it.startsWith("assets/") })
            assertEquals(3, parsed.assets.size)
        }
    }
}

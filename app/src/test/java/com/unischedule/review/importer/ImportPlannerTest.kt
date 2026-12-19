package com.unischedule.review.importer

import com.unischedule.review.model.DuplicateInDb
import com.unischedule.review.model.PackMeta
import com.unischedule.review.model.ParsedPack
import com.unischedule.review.model.QuestionDraft
import com.unischedule.review.model.QuestionType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 导入去重：id 优先、content_hash 兜底。
 *
 * 「AI 重新生成同一份题但换了 id」是最常见的情形，所以按 hash 判重必须有。
 */
class ImportPlannerTest {

    private val meta = PackMeta("p1", "测试包", null, null)

    private fun draft(id: String, hash: String, stem: String = "题干") = QuestionDraft(
        id = id,
        course = "内科学",
        type = QuestionType.SINGLE,
        stem = stem,
        options = listOf("A", "B"),
        answer = listOf("A"),
        explanations = mapOf("A" to "a", "B" to "b"),
        content = null,
        tip = null,
        tags = emptyList(),
        difficulty = 1,
        contentHash = hash
    )

    private fun parsed(vararg drafts: QuestionDraft, invalidCount: Int = 0) = ParsedPack(
        meta = meta,
        valid = drafts.toList(),
        invalid = (1..invalidCount).map {
            com.unischedule.review.model.InvalidQuestion(it, "bad$it", listOf("错误"))
        },
        duplicatesInFile = emptyList(),
        totalCount = drafts.size + invalidCount
    )

    @Test
    fun `全都不重复 全部进入待写入`() {
        val plan = ImportPlanner.plan(
            parsed(draft("q1", "h1"), draft("q2", "h2")),
            existingIds = emptySet(),
            existingHashes = emptySet()
        )

        assertEquals(2, plan.toInsert.size)
        assertEquals(0, plan.duplicateCount)
        assertEquals(2, plan.validCount)
        assertTrue(plan.canImport)
    }

    @Test
    fun `id 已存在 判为重复且原因优先是 ID`() {
        val plan = ImportPlanner.plan(
            parsed(draft("q1", "h1")),
            existingIds = setOf("q1"),
            existingHashes = setOf("h1")
        )

        assertEquals(0, plan.toInsert.size)
        assertEquals(DuplicateInDb.MatchBy.ID, plan.duplicatesInDb.single().matchedBy)
    }

    @Test
    fun `id 变了但 content_hash 相同 也判为重复`() {
        val plan = ImportPlanner.plan(
            parsed(draft("q_new", "h_same")),
            existingIds = emptySet(),
            existingHashes = setOf("h_same")
        )

        assertEquals(0, plan.toInsert.size)
        assertEquals(DuplicateInDb.MatchBy.CONTENT_HASH, plan.duplicatesInDb.single().matchedBy)
    }

    @Test
    fun `不合格的题不参与去重也不写入`() {
        val plan = ImportPlanner.plan(
            parsed(draft("q1", "h1"), invalidCount = 2),
            existingIds = emptySet(),
            existingHashes = emptySet()
        )

        assertEquals(1, plan.toInsert.size)
        assertEquals(2, plan.invalid.size)
        assertEquals(3, plan.totalCount)
    }

    @Test
    fun `一道能写的都没有时 canImport 为 false`() {
        val plan = ImportPlanner.plan(
            parsed(draft("q1", "h1")),
            existingIds = setOf("q1"),
            existingHashes = emptySet()
        )
        assertTrue(!plan.canImport)
    }
}

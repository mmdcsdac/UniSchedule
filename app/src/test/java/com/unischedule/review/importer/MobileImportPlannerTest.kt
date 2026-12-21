package com.unischedule.review.importer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 增量导入决策单测：重点是「进度保留」的四条不变量。 */
class MobileImportPlannerTest {

    private fun manifest(rev: Int) = MobilePackParser.Manifest(
        packId = "sa_demo_ap_v1", revision = rev,
        files = emptyList()
    )

    private fun resources(ids: List<String>) = MobilePackParser.Resources(
        items = ids.map { id ->
            MobilePackParser.ResourceDraft(
                id = id, kind = "lecture", course = "数学示例课", chapter = "第1章",
                title = id, bodyMd = "正文 $id", sourceLabel = "课件",
                page = 1, asset = null, outline = emptyList(),
                relatedIds = emptyList(), english = null, answerMd = null,
                recall = emptyList()
            )
        },
        questionLinks = emptyList()
    )

    private fun existing(
        storedRev: Int = -1,
        mapped: Map<String, String> = emptyMap(),
        localIds: Set<String> = emptySet(),
        hashes: Set<String> = emptySet(),
        hashById: Map<String, String> = emptyMap(),
        fingerprintById: Map<String, String> = emptyMap(),
        resourceIds: Set<String> = emptySet()
    ) = MobileImportPlanner.ExistingState(
        packId = "sa_demo_ap_v1", storedRevision = storedRev,
        mappedIds = mapped, localQuestionIds = localIds,
        localContentHashes = hashes, existingHashById = hashById,
        existingFingerprintById = fingerprintById,
        existingResourceIds = resourceIds
    )

    @Test
    fun `空库首次导入_题目全新增`() {
        val plan = MobileImportPlanner.plan(
            questionsJson = "{}", resources = resources(listOf("p1")),
            manifest = manifest(1), existing = existing(),
            questionIdToHash = mapOf("ap_01" to "h1", "ap_02" to "h2")
        )
        assertFalse(plan.rejectDowngrade)
        assertEquals(2, plan.insertCount)
        assertEquals(0, plan.reuseCount)
        assertEquals(1, plan.resourceInsertCount)
    }

    @Test
    fun `先JSON后ZIP_题目按id复用且资源新增`() {
        // JSON 已导入 ap_01；ZIP 带同 id 题目 + 新资源
        val plan = MobileImportPlanner.plan(
            questionsJson = "{}", resources = resources(listOf("p1", "p2")),
            manifest = manifest(1),
            existing = existing(localIds = setOf("ap_01"), hashById = mapOf("ap_01" to "h1")),
            questionIdToHash = mapOf("ap_01" to "h1", "ap_02" to "h2")
        )
        assertEquals(1, plan.insertCount)   // ap_02 新增
        assertEquals(1, plan.reuseCount)    // ap_01 复用
        assertEquals(2, plan.resourceInsertCount)
        assertEquals(
            MobileImportPlanner.QuestionAction.REUSE_BY_ID,
            plan.questions.first { it.externalId == "ap_01" }.action
        )
    }

    @Test
    fun `同包同版本重复导入_幂等零新增`() {
        val plan = MobileImportPlanner.plan(
            questionsJson = "{}", resources = resources(listOf("p1")),
            manifest = manifest(1),
            existing = existing(
                storedRev = 1,
                mapped = mapOf("ap_01" to "ap_01"),
                resourceIds = setOf("p1")
            ),
            questionIdToHash = mapOf("ap_01" to "h1")
        )
        assertEquals(0, plan.insertCount)
        assertEquals(0, plan.resourceInsertCount)
        assertEquals(1, plan.resourceSkipCount)
    }

    @Test
    fun `高修订号_更新资源但题目不重写`() {
        val plan = MobileImportPlanner.plan(
            questionsJson = "{}", resources = resources(listOf("p1", "p2")),
            manifest = manifest(2),
            existing = existing(
                storedRev = 1,
                mapped = mapOf("ap_01" to "ap_01"),
                hashById = mapOf("ap_01" to "h1"),
                resourceIds = setOf("p1")
            ),
            questionIdToHash = mapOf("ap_01" to "h1")
        )
        assertEquals(0, plan.insertCount)          // 题目一律不重写
        assertEquals(1, plan.resourceUpdateCount)  // p1 更新讲义
        assertEquals(1, plan.resourceInsertCount)  // p2 新增
    }

    @Test
    fun `低修订号_整包拒绝倒灌`() {
        val plan = MobileImportPlanner.plan(
            questionsJson = "{}", resources = resources(listOf("p1")),
            manifest = manifest(1),
            existing = existing(storedRev = 3, resourceIds = setOf("p1")),
            questionIdToHash = mapOf("ap_01" to "h1")
        )
        assertTrue(plan.rejectDowngrade)
        assertTrue(plan.questions.isEmpty())
        assertTrue(plan.resources.isEmpty())
        assertTrue(plan.skipReasons[0].contains("拒绝旧版本倒灌"))
    }

    @Test
    fun `题干内容哈希变化_标记冲突`() {
        val plan = MobileImportPlanner.plan(
            questionsJson = "{}", resources = resources(emptyList()),
            manifest = manifest(2),
            existing = existing(
                storedRev = 1,
                localIds = setOf("ap_01"),
                hashById = mapOf("ap_01" to "old_hash")
            ),
            questionIdToHash = mapOf("ap_01" to "new_hash")
        )
        assertEquals(1, plan.conflictCount)
        assertTrue(plan.skipReasons[0].contains("与库内版本不同"))
    }

    @Test
    fun `完整指纹变化_标记冲突且文案说明是指纹`() {
        val plan = MobileImportPlanner.plan(
            questionsJson = "{}", resources = resources(emptyList()),
            manifest = manifest(2),
            existing = existing(
                storedRev = 1,
                localIds = setOf("ap_01"),
                fingerprintById = mapOf("ap_01" to "fp_old")
            ),
            questionIdToHash = mapOf("ap_01" to "fp_new")
        )
        assertEquals(1, plan.conflictCount)
        assertTrue(plan.skipReasons[0].contains("内容指纹"))
    }

    @Test
    fun `同题干不同指纹_视为不同题不冲突`() {
        val plan = MobileImportPlanner.plan(
            questionsJson = "{}", resources = resources(emptyList()),
            manifest = manifest(2),
            existing = existing(
                storedRev = 1,
                localIds = setOf("ap_01"),
                fingerprintById = mapOf("ap_01" to "fp_a")
            ),
            questionIdToHash = mapOf("ap_01" to "fp_a", "ap_02" to "fp_b")
        )
        // ap_01 指纹相同→复用不冲突；ap_02 是新变式→新增
        assertEquals(0, plan.conflictCount)
        assertEquals(1, plan.insertCount)
    }

    @Test
    fun `只收到子集不删除其他资源`() {
        // 库里有 p1,p2,p3，包里只有 p1 —— p2/p3 不出现在决策里，
        // 由调用方「只按 plan 写、不做全量替换」保证保留
        val plan = MobileImportPlanner.plan(
            questionsJson = null, resources = resources(listOf("p1")),
            manifest = manifest(1),
            existing = existing(storedRev = 1, resourceIds = setOf("p1", "p2", "p3")),
            questionIdToHash = emptyMap()
        )
        assertEquals(1, plan.resources.size)
        assertEquals("p1", plan.resources[0].draft.id)
        assertEquals(MobileImportPlanner.ResourcePlan.Action.SKIP, plan.resources[0].action)
    }

    @Test
    fun `导入反馈_新增复用资源跳过分开统计`() {
        val plan = MobileImportPlanner.plan(
            questionsJson = "{}",
            resources = resources(listOf("p1", "p2", "p3")),
            manifest = manifest(2),
            existing = existing(
                storedRev = 1,
                mapped = mapOf("ap_01" to "ap_01"),
                hashById = mapOf("ap_01" to "h1"),
                resourceIds = setOf("p1") // p1 更新、p2/p3 新增
            ),
            questionIdToHash = mapOf("ap_01" to "h1", "ap_02" to "h2")
        )
        // 反馈要能分开列：新增题 1、复用题 1、资源新增 2、资源更新 1、跳过 0
        assertEquals(1, plan.insertCount)
        assertEquals(1, plan.reuseCount)
        assertEquals(2, plan.resourceInsertCount)
        assertEquals(1, plan.resourceUpdateCount)
        assertEquals(0, plan.resourceSkipCount)
        assertEquals(0, plan.conflictCount)
    }

    @Test
    fun `外部id映射命中_复用本地题id`() {
        // 外部 ap_01 之前被去重映射到本地 q_local
        val plan = MobileImportPlanner.plan(
            questionsJson = "{}", resources = resources(emptyList()),
            manifest = manifest(1),
            existing = existing(mapped = mapOf("ap_01" to "q_local")),
            questionIdToHash = mapOf("ap_01" to "h1")
        )
        assertEquals("q_local", plan.questions[0].localId)
        assertEquals(
            MobileImportPlanner.QuestionAction.REUSE_BY_EXTERNAL_ID,
            plan.questions[0].action
        )
    }
}

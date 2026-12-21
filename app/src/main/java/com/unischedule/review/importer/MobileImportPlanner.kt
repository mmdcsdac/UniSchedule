package com.unischedule.review.importer

import com.unischedule.review.model.PackFormatException

/**
 * 完整学习包的**增量导入决策**（纯 JVM，可单测）。
 *
 * 输入「包里的新内容」+「库里已有的状态」，输出「哪些题要新增、哪些资源要写、
 * 哪些映射要挂、哪些要跳过」。所有调度字段由调用方保证不写 ——
 * 本类只产出**内容字段**的决策，天然不会碰 next_review_at / repetitions /
 * ease_factor / interval_days（验收表第 3 条）。
 *
 * 三条铁律（README 第 6 节第 3 条）：
 *  1. 相同 revision 相同内容重复导入 → 幂等，零新增零更新
 *  2. 更高 revision → 更新讲义/解析/资源，但保留调度与作答流水
 *  3. 更低 revision → 拒绝倒灌；只收到子集不代表删除其他内容
 */
object MobileImportPlanner {

    data class ExistingState(
        val packId: String,
        /** 库里最后落地的 revision；-1 表示这个包从没导入过 */
        val storedRevision: Int,
        /** 库里已建立的「外部 id → 本地题 id」映射 */
        val mappedIds: Map<String, String>,
        /** 库里已有题目的 id（JSON 先导进来时按 id 命中） */
        val localQuestionIds: Set<String>,
        /** 库里已有题目的 content_hash（题干一致但 id 换了时命中） */
        val localContentHashes: Set<String>,
        /** 库里每个本地题 id → 旧 content_hash（老题兜底比对用） */
        val existingHashById: Map<String, String>,
        /**
         * 库里每个本地题 id → 完整内容指纹。v7 老题没有指纹（不在表里），
         * 此时回退用 [existingHashById] 的旧 content_hash 比对。
         */
        val existingFingerprintById: Map<String, String> = emptyMap(),
        /** 库里已落地的资源 id */
        val existingResourceIds: Set<String>
    )

    /** 一道题的落点 */
    enum class QuestionAction { INSERT, REUSE_BY_EXTERNAL_ID, REUSE_BY_ID, REUSE_BY_HASH }

    data class QuestionPlan(
        val externalId: String,
        val localId: String,
        val contentHash: String,
        val action: QuestionAction,
        /** 题干或正确答案实质变化 → 需要预览冲突，不能静默覆盖 */
        val hasMaterialChange: Boolean
    )

    data class ResourcePlan(
        val draft: MobilePackParser.ResourceDraft,
        val action: Action
    ) {
        enum class Action { INSERT, UPDATE, SKIP }
    }

    data class Plan(
        val packId: String,
        val incomingRevision: Int,
        val storedRevision: Int,
        /** 旧版本倒灌时整体拒绝 */
        val rejectDowngrade: Boolean,
        val questions: List<QuestionPlan>,
        val resources: List<ResourcePlan>,
        val questionLinks: List<MobilePackParser.QuestionLinkDraft>,
        /** 新增的「外部id → 本地题id」映射: (externalId, localId, contentHash) */
        val newExternalIdMappings: List<Triple<String, String, String>>,
        val skipReasons: List<String>
    ) {
        val insertCount: Int get() = questions.count { it.action == QuestionAction.INSERT }
        val reuseCount: Int get() = questions.size - insertCount
        val resourceInsertCount: Int get() = resources.count { it.action == ResourcePlan.Action.INSERT }
        val resourceUpdateCount: Int get() = resources.count { it.action == ResourcePlan.Action.UPDATE }
        val resourceSkipCount: Int get() = resources.count { it.action == ResourcePlan.Action.SKIP }
        val conflictCount: Int get() = questions.count { it.hasMaterialChange }
    }

    /**
     * @param questionIdToHash 包内每道题的 id → content_hash（来自 questions.json）
     * @param questionsJson 为 null 表示纯阅读包（无题目）
     */
    fun plan(
        questionsJson: String?,
        resources: MobilePackParser.Resources,
        manifest: MobilePackParser.Manifest,
        existing: ExistingState,
        questionIdToHash: Map<String, String>
    ): Plan {
        val packId = manifest.packId
        val rev = manifest.revision
        val stored = existing.storedRevision

        if (stored > rev) {
            // 旧版本倒灌：整包拒绝，一条都不写
            return Plan(
                packId = packId, incomingRevision = rev, storedRevision = stored,
                rejectDowngrade = true, questions = emptyList(), resources = emptyList(),
                questionLinks = emptyList(), newExternalIdMappings = emptyList(),
                skipReasons = listOf("包修订号 $rev 低于库内 $stored，拒绝旧版本倒灌（内容一条不写）")
            )
        }

        val skipReasons = ArrayList<String>()
        val questions = ArrayList<QuestionPlan>()
        val mappings = ArrayList<Triple<String, String, String>>()

        if (questionsJson != null) {
            for ((externalId, hash) in questionIdToHash) {
                val (localId, action) = when {
                    externalId in existing.mappedIds ->
                        existing.mappedIds.getValue(externalId) to QuestionAction.REUSE_BY_EXTERNAL_ID

                    externalId in existing.localQuestionIds ->
                        externalId to QuestionAction.REUSE_BY_ID

                    hash in existing.localContentHashes -> {
                        val hit = existing.existingHashById.entries
                            .firstOrNull { it.value == hash }?.key ?: externalId
                        hit to QuestionAction.REUSE_BY_HASH
                    }

                    else -> externalId to QuestionAction.INSERT
                }

                // 实质变化：按完整指纹判（type/选项/答案/卡背任一不同都是变式），
                // 不拿旧答案自动判新题。v7 老题没指纹时回退旧 content_hash。
                val storedFp = existing.existingFingerprintById[localId]
                val storedHash = storedFp ?: existing.existingHashById[localId]
                val changed = storedHash != null && storedHash != hash
                if (changed) {
                    val kind = if (storedFp != null) "内容指纹" else "题干哈希（老题）"
                    skipReasons += "题目 $externalId $kind 与库内版本不同（$storedHash → $hash），需用户确认"
                }

                questions += QuestionPlan(externalId, localId, hash, action, changed)
                mappings += Triple(externalId, localId, hash)
            }
        }

        // 资源：同 id 存在时 revision 更高才更新，相同就跳过（幂等）。
        // 注意「只收到子集」不删除库里其他资源 —— 这里只对本次包内条目做决策。
        val resourcePlans = resources.items.map { draft ->
            val action = when {
                draft.id !in existing.existingResourceIds -> ResourcePlan.Action.INSERT
                rev > stored -> ResourcePlan.Action.UPDATE
                else -> ResourcePlan.Action.SKIP
            }
            ResourcePlan(draft, action)
        }

        return Plan(
            packId = packId, incomingRevision = rev, storedRevision = stored,
            rejectDowngrade = false, questions = questions, resources = resourcePlans,
            questionLinks = resources.questionLinks, newExternalIdMappings = mappings,
            skipReasons = skipReasons
        )
    }

    /**
     * 纯阅读包（无 questions.json）的规划：只处理资源，题目与关联都必须为空。
     */
    fun planReadingOnly(
        resources: MobilePackParser.Resources,
        manifest: MobilePackParser.Manifest,
        existing: ExistingState
    ): Plan {
        if (resources.questionLinks.isNotEmpty()) {
            throw PackFormatException("纯阅读包不应带 question_links")
        }
        return plan(null, resources, manifest, existing, emptyMap())
    }

    /** 资源落点判定独立出来，便于单测单独验证幂等与高版本更新 */
    fun resourceAction(
        resourceId: String,
        existingResourceIds: Set<String>,
        storedRevision: Int,
        incomingRevision: Int
    ): ResourcePlan.Action = when {
        resourceId !in existingResourceIds -> ResourcePlan.Action.INSERT
        incomingRevision > storedRevision -> ResourcePlan.Action.UPDATE
        else -> ResourcePlan.Action.SKIP
    }
}

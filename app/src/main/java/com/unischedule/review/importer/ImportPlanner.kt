package com.unischedule.review.importer

import com.unischedule.review.model.DuplicateInDb
import com.unischedule.review.model.ImportPlan
import com.unischedule.review.model.ParsedPack
import com.unischedule.review.model.QuestionDraft

/**
 * 把「解析结果」和「数据库里已有什么」合成一份导入计划。
 *
 * 纯函数：数据库那边只负责把两个集合查出来传进来，这里不碰 Room，
 * 于是「重复题到底怎么判」可以在 JVM 单测里逐个确认。
 */
object ImportPlanner {

    /**
     * @param existingIds   数据库里已存在的题目 id
     * @param existingHashes 数据库里已存在的 content_hash
     *
     * 需求写的是「优先用 id 比对，无 id 时用 content_hash」。实际实现里
     * **两样都会查**：AI 重新生成同样内容时往往换了 id，只按 id 判会漏。
     * 命中 id 优先报「id 重复」，否则报「题干重复」。
     */
    fun plan(
        parsed: ParsedPack,
        existingIds: Set<String>,
        existingHashes: Set<String>
    ): ImportPlan {
        val duplicates = ArrayList<DuplicateInDb>()
        val toInsert = ArrayList<QuestionDraft>(parsed.valid.size)

        for (draft in parsed.valid) {
            when {
                draft.id in existingIds ->
                    duplicates += DuplicateInDb(draft, DuplicateInDb.MatchBy.ID)

                draft.contentHash in existingHashes ->
                    duplicates += DuplicateInDb(draft, DuplicateInDb.MatchBy.CONTENT_HASH)

                else -> toInsert += draft
            }
        }

        return ImportPlan(
            meta = parsed.meta,
            totalCount = parsed.totalCount,
            validCount = parsed.valid.size,
            invalid = parsed.invalid,
            duplicatesInFile = parsed.duplicatesInFile,
            duplicatesInDb = duplicates,
            toInsert = toInsert
        )
    }
}

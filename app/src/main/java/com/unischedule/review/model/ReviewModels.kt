package com.unischedule.review.model

import com.unischedule.review.json.LiteJson

/**
 * 题型。
 *
 * [wire] 是 JSON / 数据库里存的字面量，**不要**用 enum 的 name 存 ——
 * 一旦以后想改名，历史数据会全部读不出来。
 */
enum class QuestionType(val wire: String, val label: String) {
    SINGLE("single_choice", "单选题"),
    MULTIPLE("multiple_choice", "多选题"),
    CARD("knowledge_card", "知识卡");

    val needsAnswer: Boolean get() = this != CARD

    companion object {
        fun fromWire(value: String?): QuestionType? {
            val v = value?.trim() ?: return null
            return entries.firstOrNull { it.wire == v }
        }
    }
}

/**
 * 解析并校验通过的一道题（还没入库）。
 *
 * 与实体 [com.unischedule.data.entity.ReviewQuestion] 的区别：这里是「导入前」的形状，
 * 选项/答案都是**结构化列表**，方便校验与单测断言；入库时才编码成 JSON 字符串。
 */
data class QuestionDraft(
    val id: String,
    val course: String,
    val type: QuestionType,
    val stem: String,
    /** 原始选项顺序。知识卡为空 */
    val options: List<String>,
    /** 正确答案原文。单选 1 项，多选 ≥2 项，知识卡为空 */
    val answer: List<String>,
    /** 选项原文 → 逐项解析。知识卡为空 */
    val explanations: Map<String, String>,
    val content: String?,
    val tip: String?,
    val tags: List<String>,
    val difficulty: Int,
    /** sha1(course + NUL + stem)。保留旧算法：老题 ID 由它派生，改了会破坏历史映射 */
    val contentHash: String,
    /**
     * 完整内容指纹（type + 选项集合 + 答案集合 + 卡背正文）。
     * 去重与冲突检测用它；旧 contentHash 只保留兼容用途。
     * @see QuestionFingerprint
     */
    val fingerprint: String = contentHash,
    /** 知识体系：章节名（可选） */
    val chapter: String? = null,
    /** 知识体系：第几课时，从 1 开始（可选；null = 不参与「学过没学过」的边界判断） */
    val lessonIndex: Int? = null,
    /** 整题的整体解释（可选，解析区单独一块） */
    val overallExplanation: String? = null,
    /** 总解析 · 名词解释：词条 → 定义（可选） */
    val terms: Map<String, String> = emptyMap(),
    /** 总解析 · 系统性原理：一段完整讲解（可选） */
    val principle: String? = null
) {
    val isCard: Boolean get() = type == QuestionType.CARD

    /** 答案集合，判分时用 */
    val answerSet: Set<String> get() = answer.toSet()
}

/** 题包元信息。JSON 里没给 pack_id 时由解析器按内容算一个稳定 id */
data class PackMeta(
    val packId: String,
    val packName: String,
    val author: String?,
    val createdAt: String?
)

/** 一道不合格的题：题号（1 起）+ 原因，直接展示在导入预览里 */
data class InvalidQuestion(
    val index: Int,
    val id: String?,
    val reasons: List<String>
)

/**
 * 文件内部就重复的题（与数据库里的重复分开统计：
 * 前者说明 AI 生成时重复了，后者说明这份包以前导入过）。
 */
data class DuplicateEntry(
    val index: Int,
    val id: String?,
    val reason: String
)

/** 解析结果：合法题 + 错误题 + 文件内重复题 */
data class ParsedPack(
    val meta: PackMeta,
    val valid: List<QuestionDraft>,
    val invalid: List<InvalidQuestion>,
    val duplicatesInFile: List<DuplicateEntry>,
    /** 文件里 questions 数组的总长度（= valid + invalid + duplicatesInFile） */
    val totalCount: Int
) {
    val packName: String get() = meta.packName
}

/** 题包格式层面的致命错误（整份文件不可用，不是单题问题） */
class PackFormatException(message: String) : Exception(message)

/**
 * 与数据库里已有题目的重复判定结果。
 *
 * 需求：优先用 id 比对，无 id 时用 content_hash 比对。
 * 实际实现里**两者都查**：AI 重新生成时经常「题干一字不差但换了 id」，
 * 只按 id 判会漏掉这种重复。
 */
data class DuplicateInDb(
    val draft: QuestionDraft,
    val matchedBy: MatchBy
) {
    enum class MatchBy { ID, CONTENT_HASH }
}

/**
 * 导入计划：预览页显示的东西 + 真正写库要用的东西。
 * 由 [com.unischedule.review.importer.ImportPlanner] 生成，纯数据。
 */
data class ImportPlan(
    val meta: PackMeta,
    val totalCount: Int,
    val validCount: Int,
    val invalid: List<InvalidQuestion>,
    val duplicatesInFile: List<DuplicateEntry>,
    val duplicatesInDb: List<DuplicateInDb>,
    /** 真正会写入的题（合法 且 不重复） */
    val toInsert: List<QuestionDraft>
) {
    val duplicateCount: Int get() = duplicatesInFile.size + duplicatesInDb.size
    val canImport: Boolean get() = toInsert.isNotEmpty()
}

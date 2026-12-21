package com.unischedule.data.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * 一道题（单选题 / 多选题 / 知识卡）。
 *
 * ## JSON 字段为什么存字符串
 *
 * [options] / [answer] / [optionExplanations] / [tags] 在 SQLite 里都是 JSON 文本：
 *  - 选项是**有序**的（打乱前的原始顺序），需要保序 → 数组
 *  - 解析按 **选项原文** 映射（`option_explanations` 的 key 就是选项原文）
 * 若拆成 options 子表，一次练习要查 N 张表，而题目本身很小（KB 级），
 * 存 JSON 反而简单。解析一律走 [com.unischedule.review.json.LiteJson]，
 * 它是纯 Kotlin 实现，可以在 JVM 单测里直接跑（org.json 在单测里是空桩）。
 *
 * ## 调度状态为什么放在题目表上
 *
 * 需求给的表结构里 `questions` 没有 `next_review_at`，但调度规则要求
 * 「今天 ≥ next_review_at 才加基础分」。若只靠 `answer_records` 里最近一条记录，
 * **没做过的新题就永远排不出来**。因此这里在题目上保留一份**当前**调度状态：
 *  - [answerRecords] 是历史流水（每答一次一行，含当时的 SM-2 快照）
 *  - 本表的 [repetitions] / [easeFactor] / [intervalDays] / [nextReviewAt] 是权威当前值
 * 两者在同一个事务里一起写，不会不一致。
 */
@Entity(
    tableName = "review_question",
    indices = [
        // 全局去重：fingerprint = sha1(type + 选项集合 + 答案集合 + 卡背 + 课程 + 题干)。
        // 旧 content_hash 只覆盖课程+题干，同题干变式会被挡在门外 —— 改用完整指纹。
        // 可空且允许多 NULL：v7 老行的指纹留空，升级时零数据改动。
        Index(value = ["fingerprint"], unique = true),
        Index(value = ["content_hash"]),
        Index(value = ["pack_id"]),
        Index(value = ["course"]),
        // 调度按「今天 ≥ next_review_at」筛待出题池
        Index(value = ["next_review_at"])
    ],
    foreignKeys = [
        ForeignKey(
            entity = ReviewPack::class,
            parentColumns = ["pack_id"],
            childColumns = ["pack_id"],
            onDelete = ForeignKey.CASCADE
        )
    ]
)
data class ReviewQuestion(

    /** 题目 id。JSON 没给时由 content_hash 派生，保证「同一道题永远同一个 id」 */
    @PrimaryKey
    @ColumnInfo(name = "id")
    val id: String,

    @ColumnInfo(name = "pack_id")
    val packId: String,

    /** 课程名。与课程表 [ScheduleEvent.title] 按名称关联（不新建重复表） */
    @ColumnInfo(name = "course")
    val course: String,

    /** single_choice / multiple_choice / knowledge_card，见 [com.unischedule.review.model.QuestionType] */
    @ColumnInfo(name = "type")
    val type: String,

    /** 题干。知识卡也用它当标题 */
    @ColumnInfo(name = "stem")
    val stem: String,

    /** JSON 数组字符串；知识卡为 null */
    @ColumnInfo(name = "options")
    val options: String? = null,

    /**
     * 正确答案。
     *  - 单选：选项原文
     *  - 多选：JSON 数组字符串（按原始选项顺序）
     *  - 知识卡：null
     */
    @ColumnInfo(name = "answer")
    val answer: String? = null,

    /** JSON 对象字符串 `{"选项原文": "解析"}`；知识卡为 null */
    @ColumnInfo(name = "option_explanations")
    val optionExplanations: String? = null,

    /** 仅知识卡使用的正文 */
    @ColumnInfo(name = "content")
    val content: String? = null,

    /**
     * 知识体系：章节名（可选）。
     * 与 [lessonIndex] 一起用来判断「这题学过了没有」。
     */
    @ColumnInfo(name = "chapter")
    val chapter: String? = null,

    /**
     * 知识体系：第几课时（可选，从 1 开始）。
     *
     * 出题边界用它比较：只有 `lessonIndex <= 已学 + 提前量 + 1` 的题才会进入练习序列。
     * 为 null 表示题库没标课时 → 视为随时可出（兼容老题库）。
     */
    @ColumnInfo(name = "lesson_index")
    val lessonIndex: Int? = null,

    /**
     * 整题的整体解释（可选）。
     *
     * 与逐项解析 [optionExplanations] 互补：逐项解释「每个选项为什么对/错」，
     * 整体解释讲「这道题考的知识链、易混点、临床联系」，在解析区下方单独展示。
     */
    @ColumnInfo(name = "overall_explanation")
    val overallExplanation: String? = null,

    /**
     * 总解析 · 名词解释（可选）。JSON 对象字符串 `{"P 波":"..."}`。
     * 与 [overallExplanation]（一句话总结）分工不同：这里是**可查的词条**。
     */
    @ColumnInfo(name = "terms")
    val terms: String? = null,

    /**
     * 总解析 · 系统性原理（可选）。
     * 一段完整讲解：机制、因果链、临床意义 —— 不是「记一下」这种提示。
     */
    @ColumnInfo(name = "principle")
    val principle: String? = null,

    /** 记忆点 / 补充说明，可能为空 */
    @ColumnInfo(name = "tip")
    val tip: String? = null,

    /** JSON 数组字符串，可为空 */
    @ColumnInfo(name = "tags")
    val tags: String? = null,

    /** 1~5，AI 标注的难度；仅用于同分时的排序倾向 */
    @ColumnInfo(name = "difficulty")
    val difficulty: Int = 1,

    /** sha1(course + NUL + stem)，老去重键，保留兼容；新导入判定用 [fingerprint] */
    @ColumnInfo(name = "content_hash")
    val contentHash: String,

    /**
     * 完整内容指纹（type + 选项集合 + 答案集合 + 卡背正文 + 课程 + 题干）。
     * 唯一索引落在这一列；v7 升级的老行为 NULL，允许共存（SQLite 唯一索引不约束 NULL）。
     */
    @ColumnInfo(name = "fingerprint")
    val fingerprint: String? = null,

    // ---------------- 当前调度状态 ----------------

    /**
     * 下次复习日期，"yyyy-MM-dd"。
     * 新导入的题 = 导入当天（需求 4：「新导入题目全部进入待出题池」）。
     */
    @ColumnInfo(name = "next_review_at")
    val nextReviewAt: String,

    @ColumnInfo(name = "repetitions")
    val repetitions: Int = 0,

    @ColumnInfo(name = "ease_factor")
    val easeFactor: Double = 2.5,

    @ColumnInfo(name = "interval_days")
    val intervalDays: Int = 0,

    /** 入库时刻 epoch millis（仅展示排序用） */
    @ColumnInfo(name = "imported_at")
    val importedAt: Long = System.currentTimeMillis()
)

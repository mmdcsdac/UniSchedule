package com.unischedule.review.model

import com.unischedule.data.entity.ReviewQuestion
import com.unischedule.review.json.LiteJson
import com.unischedule.review.schedule.ShuffledOptions

/**
 * 题目实体上的 JSON 字段读取。
 *
 * 集中放一处，避免每个界面各自 `JSONArray(...)` + try/catch ——
 * 一处解析失败只影响一屏，而不是到处崩。
 */
object QuestionContent {

    fun type(question: ReviewQuestion): QuestionType =
        QuestionType.fromWire(question.type) ?: QuestionType.SINGLE

    fun options(question: ReviewQuestion): List<String> =
        LiteJson.decodeListOrEmpty(question.options)

    /**
     * 正确答案原文。
     *
     * 存储格式按题型区分（需求指定）：
     *  - 单选：**选项原文**（不加引号的裸字符串）
     *  - 多选：JSON 数组字符串
     * 所以这里按题型分支，而不是先试 JSON —— 选项原文恰好形如 `"A"` 时也不会误判。
     */
    fun answers(question: ReviewQuestion): List<String> {
        val raw = question.answer ?: return emptyList()
        return when (type(question)) {
            QuestionType.MULTIPLE -> LiteJson.decodeListOrEmpty(raw)
            QuestionType.SINGLE -> listOf(raw)
            QuestionType.CARD -> emptyList()
        }
    }

    fun answerSet(question: ReviewQuestion): Set<String> = answers(question).toSet()

    fun explanations(question: ReviewQuestion): Map<String, String> =
        LiteJson.decodeMapOrEmpty(question.optionExplanations)

    /** 总解析 · 名词解释（词条 → 定义）；空表示没有 */
    fun terms(question: ReviewQuestion): Map<String, String> =
        LiteJson.decodeMapOrEmpty(question.terms)

    fun tags(question: ReviewQuestion): List<String> =
        LiteJson.decodeListOrEmpty(question.tags)
}

/**
 * 练习序列里的一屏。
 *
 * [shuffled] 为 null 表示知识卡（不洗牌、无选项）。
 */
data class ReviewSessionItem(
    val question: ReviewQuestion,
    val type: QuestionType,
    /** 原始选项顺序（解析区要用它找回选项原文） */
    val originalOptions: List<String>,
    val shuffled: ShuffledOptions?,
    val correctAnswers: List<String>
) {
    val isCard: Boolean get() = type == QuestionType.CARD

    /**
     * 知识卡的作答形态：验证前显示什么、验证后显示什么。
     * 非知识卡不会被 Adapter 读取，但给个安全默认值避免调用方判空。
     */
    val cardPresentation: CardPresentation
        get() = CardPresenter.build(
            stem = question.stem,
            content = question.content,
            tags = QuestionContent.tags(question)
        )

    /** 展示顺序下的选项（知识卡为空） */
    val presentedOptions: List<String> get() = shuffled?.presented ?: originalOptions

    val seed: Long? get() = shuffled?.seed

    /** 解析区按展示顺序遍历时，取该展示项对应的原文解析 */
    fun explanationAt(presentedIndex: Int): String {
        val option = presentedOptions.getOrNull(presentedIndex) ?: return ""
        return if (isCard) "" else QuestionContent.explanations(question)[option].orEmpty()
    }
}

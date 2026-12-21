package com.unischedule.review.model

import java.security.MessageDigest

/**
 * 题目的**内容指纹**：判断两道题是不是同一道题的完整依据。
 *
 * 为什么要替换旧的 `sha1(course + NUL + stem)`：
 * 旧键只看课程名和题干，选项不同、正确答案不同、卡背正文不同的题会撞同一个键，
 * 被全局唯一索引挡在门外 —— 同题干的多道变式永远进不了库。看板审阅清单要求
 * 「先比较 type、选项、标准答案和卡片正文；答案顺序按选项原文集合核对」，
 * 本类就是这条规则的实现。
 *
 * 设计要点：
 * - **选项按原文集合排序**：展示时选项会被打乱，顺序不是题目身份的一部分。
 * - **答案按原文集合排序**：多选答案以集合判定（AnswerGrader 也是集合比较），
 *   导出顺序不同不算变式。
 * - **解析文案不进指纹**：清单要求「解析文案单独比较」。改解析不算题意变化，
 *   由导入规划器单独标记，不在这里混进去。
 * - type 进指纹：同一段文字作为单选和作为知识卡是两道题。
 *
 * 纯 JVM、零 Android 依赖，可直接单测。
 */
object QuestionFingerprint {

    private const val FIELD_SEP = "\u0000"
    private const val ITEM_SEP = "\u0001"

    /**
     * @param course 课程名（首尾空白忽略）
     * @param stem 题干（首尾空白忽略）
     * @param type 题型，用 wire 值（single_choice / multiple_choice / knowledge_card）
     * @param options 选项原文集合，顺序无关
     * @param answer 正确答案原文集合，顺序无关
     * @param content 知识卡正文；选择题传 null
     */
    fun compute(
        course: String,
        stem: String,
        type: QuestionType,
        options: List<String>,
        answer: List<String>,
        content: String?
    ): String {
        val payload = listOf(
            course.trim(),
            stem.trim(),
            type.wire,
            options.map { it.trim() }.distinct().sorted().joinToString(ITEM_SEP),
            answer.map { it.trim() }.distinct().sorted().joinToString(ITEM_SEP),
            content?.trim().orEmpty()
        ).joinToString(FIELD_SEP)
        return sha1(payload)
    }

    private fun sha1(input: String): String =
        MessageDigest.getInstance("SHA-1")
            .digest(input.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
}

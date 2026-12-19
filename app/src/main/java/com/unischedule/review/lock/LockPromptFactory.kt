package com.unischedule.review.lock

import com.unischedule.review.model.QuestionType
import kotlin.random.Random

/**
 * 锁屏通知里的一屏题目：**题干 + 两个按钮**。
 *
 * RemoteViews 的能力很有限（不能放 ViewPager2、不能滚太长），所以锁屏基础路径
 * 一律压缩成「二选一」：
 *  - 单选 → 正确答案 + 一个干扰项
 *  - 多选 → 判断题（挑一个选项问「是不是正确答案之一」）
 *  - 知识卡 → 不进锁屏（没有可点的答案，点哪个都不对）
 */
data class LockPrompt(
    val questionId: String,
    val course: String,
    val stem: String,
    val optionA: String,
    val optionB: String,
    /** 0 = 选 A 算对，1 = 选 B 算对 */
    val correctIndex: Int,
    val seed: Long
) {
    val correctText: String get() = if (correctIndex == 0) optionA else optionB

    fun isCorrect(choice: Int): Boolean = choice == correctIndex
}

/**
 * 锁屏二选一题面的构造（纯函数，可单测）。
 */
object LockPromptFactory {

    const val JUDGE_TRUE = "属于答案"
    const val JUDGE_FALSE = "不属于答案"

    /**
     * @param options 原始选项
     * @param answer  正确答案原文集合
     * @param seed    决定「哪个选项当干扰项 / 判断题挑哪一项 / A B 谁在前」
     */
    fun build(
        questionId: String,
        type: QuestionType,
        course: String,
        stem: String,
        options: List<String>,
        answer: Set<String>,
        seed: Long
    ): LockPrompt? {
        if (type == QuestionType.CARD) return null
        if (options.isEmpty() || answer.isEmpty()) return null

        val random = Random(seed)

        if (type == QuestionType.SINGLE) {
            // 只有一个选项时凑不出「二选一」，宁可不进锁屏也不要出一道点什么都对的题
            if (options.size < 2) return null
            val correct = options.firstOrNull { it in answer } ?: return null
            val distractors = options.filter { it != correct }
            if (distractors.isEmpty()) return null
            val wrong = distractors[random.nextInt(distractors.size)]
            // 正确项放 A 还是 B 也随机，否则用户永远点第一个
            val correctFirst = random.nextBoolean()
            return LockPrompt(
                questionId = questionId,
                course = course,
                stem = stem,
                optionA = if (correctFirst) correct else wrong,
                optionB = if (correctFirst) wrong else correct,
                correctIndex = if (correctFirst) 0 else 1,
                seed = seed
            )
        }

        // 多选 → 判断题：随机拿一个选项，问它是否属于正确答案
        val pick = options[random.nextInt(options.size)]
        val isInAnswer = pick in answer
        val prefix = "判断：「$pick」是否属于本题的正确答案？\n\n$stem"
        return LockPrompt(
            questionId = questionId,
            course = course,
            stem = prefix,
            optionA = JUDGE_TRUE,
            optionB = JUDGE_FALSE,
            correctIndex = if (isInAnswer) 0 else 1,
            seed = seed
        )
    }
}

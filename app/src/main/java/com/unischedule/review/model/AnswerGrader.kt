package com.unischedule.review.model

/**
 * 判分结果 —— 解析区的展示数据全靠它。
 *
 * 需求要求「多选部分正确按错误处理，但在解析中标注哪些选对、哪些漏选、哪些多选」，
 * 所以不能只返回一个 Boolean，必须把四类集合都拆出来。
 */
data class GradeResult(
    val correct: Boolean,
    /** 正确选项原文（按原始顺序） */
    val correctOptions: List<String>,
    /** 用户选对的 */
    val selectedCorrect: List<String>,
    /** 用户选错的（选中了但不对） */
    val selectedWrong: List<String>,
    /** 漏选的正确项 */
    val missed: List<String>
) {
    /** 多选且错、但至少选对了一个 —— 用于文案「部分正确」 */
    val partiallyCorrect: Boolean
        get() = !correct && selectedCorrect.isNotEmpty()

    companion object {
        /** 知识卡专用：没有对错，只有「看过」 */
        val CARD: GradeResult = GradeResult(
            correct = true,
            correctOptions = emptyList(),
            selectedCorrect = emptyList(),
            selectedWrong = emptyList(),
            missed = emptyList()
        )
    }
}

/**
 * 判分器（纯函数，可直接单测）。
 *
 * 入参全部是**原始选项原文**，不是展示位置 —— 展示层负责把
 * 「用户点的是第几个」映射回原文（见 [com.unischedule.review.schedule.OptionShuffler]），
 * 这样判分与随机化彻底解耦，两边可以分别测。
 */
object AnswerGrader {

    fun grade(
        type: QuestionType,
        correctOptions: List<String>,
        selected: Collection<String>
    ): GradeResult {
        if (type == QuestionType.CARD) return GradeResult.CARD

        val selectedSet = selected.toSet()
        val correctSet = correctOptions.toSet()

        val selectedCorrect = correctOptions.filter { it in selectedSet }
        val selectedWrong = selectedSet.filter { it !in correctSet }
        // 漏选按原始顺序列出，展示时不会跳来跳去
        val missed = correctOptions.filter { it !in selectedSet }

        // 单选：必须且只能选一个，且就是答案
        // 多选：集合完全相等才算对（多选一项、漏选一项都算错）
        val correct = when (type) {
            QuestionType.SINGLE -> selectedSet.size == 1 && selectedSet == correctSet
            QuestionType.MULTIPLE -> selectedSet == correctSet
            QuestionType.CARD -> true
        }

        return GradeResult(
            correct = correct,
            correctOptions = correctOptions,
            selectedCorrect = selectedCorrect,
            selectedWrong = selectedWrong,
            missed = missed
        )
    }
}

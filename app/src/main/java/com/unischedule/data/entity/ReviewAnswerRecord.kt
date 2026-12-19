package com.unischedule.data.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * 一次作答流水。
 *
 * ## 为什么每答一次就插一行（而不是 update 同一行）
 *
 * 统计要看「今日做题数 / 近 7 天趋势 / 连续打卡」，这些**必须**有历史；
 * 只保留每题最新状态就永远算不出趋势。同时每行带上当时的 SM-2 快照
 * （[repetitions] / [easeFactor] / [intervalDays] / [nextReviewAt]），
 * 便于事后复盘算法是否按预期演进。
 *
 * **本题的当前状态以 `review_question` 上的同名字段为准**（见 [ReviewQuestion] 的说明）。
 *
 * ## 题目被删了这条记录也不删
 *
 * 删除题库包时 `review_question` 会级联删除，但本表**刻意没有外键**：
 * 历史正确率是用户的学习记录，不该因为他删了一个旧题包就凭空蒸发。
 * 代价是可能出现「孤儿记录」，统计时必须 `JOIN` 现有题目才计入
 * 「已掌握题数」（需求 8 明确要求：标记题目失效，不计入已掌握）。
 */
@Entity(
    tableName = "review_answer_record",
    indices = [
        Index(value = ["question_id"]),
        Index(value = ["answered_at"]),
        Index(value = ["course"])
    ]
)
data class ReviewAnswerRecord(

    @PrimaryKey(autoGenerate = true)
    @ColumnInfo(name = "id")
    val id: Long = 0,

    /**
     * 对应的题目 id。**不设外键**（见类注释）。
     * 判「是否孤儿」用 `questions.id IN (...)`。
     */
    @ColumnInfo(name = "question_id")
    val questionId: String,

    /**
     * 作答时的课程名。
     *
     * 冗余存一份是为了题目删除后**仍能按课程统计正确率**；
     * 已掌握题数则必须是「题目还在」才算。
     */
    @ColumnInfo(name = "course")
    val course: String,

    /**
     * 用户的答案（均为 JSON，便于多选）：
     *  - 单选 / 判断："[\"选项原文\"]"
     *  - 多选："[\"A\",\"C\"]"（**原始选项**，不是展示位置）
     *  - 知识卡：null（只记「看过」）
     */
    @ColumnInfo(name = "user_answer")
    val userAnswer: String? = null,

    @ColumnInfo(name = "is_correct")
    val isCorrect: Boolean,

    /**
     * 作答时刻，本地时间 "yyyy-MM-dd'T'HH:mm:ss"。
     *
     * 存本地时间而不是 UTC：打卡 / 今日做题数 / 7 天趋势全都按**本地日期**分桶，
     * 存 UTC 反而要在每条记录上做时区换算，且在夏令时/时区变更后会算错日期。
     */
    @ColumnInfo(name = "answered_at")
    val answeredAt: String,

    @ColumnInfo(name = "repetitions")
    val repetitions: Int = 0,

    @ColumnInfo(name = "ease_factor")
    val easeFactor: Double = 2.5,

    @ColumnInfo(name = "interval_days")
    val intervalDays: Int = 0,

    @ColumnInfo(name = "next_review_at")
    val nextReviewAt: String,

    /**
     * 本次展示用的洗牌种子。
     * 开启「固定洗牌种子」后同题每次都是同一顺序；留档便于复现争议题。
     */
    @ColumnInfo(name = "shuffle_seed")
    val shuffleSeed: Long? = null,

    /**
     * 来源：in_app / lock_basic / lock_enhanced。
     * 统计时**合并计算**（需求 7），此列只用于诊断。
     */
    @ColumnInfo(name = "source")
    val source: String = SOURCE_IN_APP
) {
    companion object {
        const val SOURCE_IN_APP = "in_app"
        const val SOURCE_LOCK_BASIC = "lock_basic"
        const val SOURCE_LOCK_ENHANCED = "lock_enhanced"
    }
}

package com.unischedule.data.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index

/**
 * 题目 → 学习资源的映射（来自 resources.json 的 question_links[]）。
 *
 * 每条题目恰好一条映射；resourceIdsJson 可为空数组（题目没有关联阅读内容）。
 * 存在意义：题后解析区的「查看相关精讲」按钮靠这张表找到资源 id，
 * 再由 resources 表反查正文与课件页图。
 *
 * 题与资源各自独立：删题不影响资源（资源还能在资料目录里读），
 * 删包则两者一起 CASCADE 删除。故 questionId 外键 ON DELETE CASCADE，
 * 而 resourceIdsJson 存的是包内字符串 id 数组，不做外键（避免删资源时要同步改 JSON）。
 */
@Entity(
    tableName = "review_question_resource",
    primaryKeys = ["question_id", "pack_id"],
    indices = [
        Index(value = ["pack_id"]),
        Index(value = ["pack_id", "chapter"])
    ],
    foreignKeys = [
        ForeignKey(
            entity = ReviewQuestion::class,
            parentColumns = ["id"],
            childColumns = ["question_id"],
            onDelete = ForeignKey.CASCADE
        ),
        ForeignKey(
            entity = ReviewPack::class,
            parentColumns = ["pack_id"],
            childColumns = ["pack_id"],
            onDelete = ForeignKey.CASCADE
        )
    ]
)
data class ReviewQuestionResource(
    /** 本地题目 id（等于 V3 的 id，或按内容哈希派生的 q_xxx） */
    @ColumnInfo(name = "question_id")
    val questionId: String,

    /** 所属题包 id */
    @ColumnInfo(name = "pack_id")
    val packId: String,

    /** 关联资源 id 数组的 JSON（指向同包 review_resource.id），可空数组 */
    @ColumnInfo(name = "resource_ids_json")
    val resourceIdsJson: String,

    /** 章节名，供资料目录分组展示 */
    @ColumnInfo(name = "chapter")
    val chapter: String,

    /** 来源：original / derived / adapted / ai_generated */
    @ColumnInfo(name = "origin")
    val origin: String,

    /** 答案来源：source / authored / ai_reference / none */
    @ColumnInfo(name = "answer_source")
    val answerSource: String,

    /** 电脑端原题型（choice 等），保留原文供展示 */
    @ColumnInfo(name = "original_type")
    val originalType: String,

    /** 来源标签，例如「示例习题 · 第 1 题」 */
    @ColumnInfo(name = "source_label")
    val sourceLabel: String,

    /** 原书完整答案（可能含公式/解析），可选 */
    @ColumnInfo(name = "original_answer")
    val originalAnswer: String? = null,

    /** 该映射来自哪个包修订号 */
    @ColumnInfo(name = "revision")
    val revision: Int
)

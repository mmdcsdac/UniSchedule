package com.unischedule.data.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index

/**
 * 外部 ID → 本地题 ID 的映射（跨包同题识别）。
 *
 * 解决的场景：用户先导入独立 V3 JSON，再导入同一个 pack_id 的完整 ZIP。
 * ZIP 里的 questions.json 与 JSON 逐字节一致，按 id / content_hash 命中本地已有题，
 * 但题后关联要挂到**本地实际题 id** 上。这张表把「包内外部 id」和「本地题 id」钉住，
 * 重复导入、子集导入都能定位到同一道题，不重复入库。
 *
 * 复合主键 (pack_id, external_id)：同一个外部 id 在不同包里可以各有一份映射。
 */
@Entity(
    tableName = "review_external_id",
    primaryKeys = ["pack_id", "external_id"],
    indices = [
        Index(value = ["local_question_id"]),
        Index(value = ["source_id"])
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
data class ReviewExternalId(
    /** 所属题包 id */
    @ColumnInfo(name = "pack_id")
    val packId: String,

    /** 包内对象的公开 id（V3 的 question.id），稳定不随时间/下标变化 */
    @ColumnInfo(name = "external_id")
    val externalId: String,

    /** 本地 review_question.id，映射的实际落点 */
    @ColumnInfo(name = "local_question_id")
    val localQuestionId: String,

    /** 跨包识别同一题的来源 id（内容哈希），可空 */
    @ColumnInfo(name = "source_id")
    val sourceId: String? = null,

    /** 该题的 content_hash，用于「正确答案/题干实质变化」冲突检测 */
    @ColumnInfo(name = "content_hash")
    val contentHash: String,

    /** 最后一次导入的包修订号 */
    @ColumnInfo(name = "revision")
    val revision: Int
)

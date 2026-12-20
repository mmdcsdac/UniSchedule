package com.unischedule.data.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index

/**
 * 一条「学习资源」（阅读内容），来自 Study Agent 完整学习包 resources.json 的 items[]。
 *
 * 与题目的关系：**资源只用于阅读，永远不进 SM-2 调度**。
 * 只有 review_question 里的题才进练习；资源通过 [ReviewQuestionResource] 挂到题上，
 * 供题后「查看相关精讲」跳转。
 *
 * 主键刻意用 (pack_id, id) 复合键：README 约定 id 只在包内唯一，
 * 不同包都可能出现 "p1" 这种短 id，单列主键会互相覆盖。
 */
@Entity(
    tableName = "review_resource",
    primaryKeys = ["pack_id", "id"],
    indices = [
        Index(value = ["pack_id"]),
        Index(value = ["pack_id", "chapter"])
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
data class ReviewResource(
    /** 包内条目 id（对应 JSON 的 id，只在包内唯一） */
    @ColumnInfo(name = "id")
    val id: String,

    /** 所属题包 id（对应 manifest.json 的 pack_id） */
    @ColumnInfo(name = "pack_id")
    val packId: String,

    /** 条目类型：lecture / term / memory / exam_focus / textbook / preview / selftest / note / excerpt 等 */
    @ColumnInfo(name = "kind")
    val kind: String,

    /** 课程名，与题目共用同一课程名做关联 */
    @ColumnInfo(name = "course")
    val course: String,

    /** 可读章节名；未归章的行由解析器填入「待归章」而非留 null */
    @ColumnInfo(name = "chapter")
    val chapter: String,

    /** 标题 */
    @ColumnInfo(name = "title")
    val title: String,

    /** 正文（UTF-8 Markdown，可含行内 $...$ 与独立 $$...$$ 公式） */
    @ColumnInfo(name = "body_md")
    val bodyMd: String,

    /** 来源标签，例如「示例课件第 1 页」 */
    @ColumnInfo(name = "source_label")
    val sourceLabel: String,

    /** 从 1 起的页码，可选 */
    @ColumnInfo(name = "page")
    val page: Int? = null,

    /** 包内相对图片路径（assets/xxx.png），可选 */
    @ColumnInfo(name = "asset")
    val asset: String? = null,

    /** 目录字符串数组的 JSON，可选 */
    @ColumnInfo(name = "outline_json")
    val outlineJson: String? = null,

    /** 同包关联条目 id 数组的 JSON，点击才导航，允许相互引用 */
    @ColumnInfo(name = "related_ids_json")
    val relatedIdsJson: String,

    /** 英文名（双语词条用），可选 */
    @ColumnInfo(name = "english")
    val english: String? = null,

    /** 回忆题答案文本（selftest 遮住答案用），可选 */
    @ColumnInfo(name = "answer_md")
    val answerMd: String? = null,

    /** 预习自查 {q,a} 数组的 JSON，可选 */
    @ColumnInfo(name = "recall_json")
    val recallJson: String? = null,

    /** 该条目来自哪个包修订号，用于高 revision 更新判定 */
    @ColumnInfo(name = "revision")
    val revision: Int,

    /** 入库时刻 epoch millis */
    @ColumnInfo(name = "imported_at")
    val importedAt: Long = System.currentTimeMillis()
)

package com.unischedule.data.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey

/**
 * 一个「AI 生成的题库包」。
 *
 * 题库导入是本功能**唯一**的数据入口（完全离线），所以每个包都记录
 * 「谁生成的、什么时候生成的、什么时候导进来的」，用户在题库管理页看到
 * 这几项就能判断这份题该不该删。
 *
 * ## 为什么 pack_name 不唯一
 *
 * 同一份题可能被用户重复导入（AI 又生成了一次）。真正决定去重的是
 * [ReviewQuestion.contentHash]，不是包名 —— 这里只做展示。
 */
@Entity(tableName = "review_pack")
data class ReviewPack(

    /**
     * 包标识。JSON 里给了就用它（便于多个包共用同一 id 时一眼看出冲突），
     * 没给就用「导入时刻 + 包名」算出来，见 [com.unischedule.review.importer.QuestionPackParser]。
     */
    @PrimaryKey
    @ColumnInfo(name = "pack_id")
    val packId: String,

    @ColumnInfo(name = "pack_name")
    val packName: String,

    /** 生成该题包的 AI / 作者，可能为空 */
    @ColumnInfo(name = "author")
    val author: String? = null,

    /** 题包本身的生成日期（原样保留 JSON 里的字符串，不强行解析） */
    @ColumnInfo(name = "created_at")
    val createdAt: String? = null,

    /** 导入时刻，"yyyy-MM-dd HH:mm" —— 只用于展示，不参与任何计算 */
    @ColumnInfo(name = "imported_at")
    val importedAt: String,

    /**
     * 实际入库的题目数。
     *
     * **冗余存储是有意的**：包列表要显示题数，若每次都用
     * `SELECT COUNT(*)` 子查询，列表滚动时会反复扫全表。
     * 删除包时整包一起删，这个数字不会失真。
     */
    @ColumnInfo(name = "question_count")
    val questionCount: Int
)

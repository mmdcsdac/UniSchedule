package com.unischedule.data.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index

/**
 * 题包的修订记录：同一个 pack_id 可能被多次导入（JSON 先到、ZIP 后到、
 * 或者对方升级了 revision 重发）。这张表记住每个包最后落地的修订号，
 * 用来做增量判定的「高版本更新 / 同版本幂等 / 旧版本拒绝倒灌」。
 *
 * 一个 pack_id 一行。revision 单调递增，只升不降。
 */
@Entity(
    tableName = "review_pack_revision",
    primaryKeys = ["pack_id"],
    foreignKeys = [
        ForeignKey(
            entity = ReviewPack::class,
            parentColumns = ["pack_id"],
            childColumns = ["pack_id"],
            onDelete = ForeignKey.CASCADE
        )
    ]
)
data class ReviewPackRevision(
    /** 题包 id；独立 JSON 与完整 ZIP 的 pack_id 相同即为同一个包 */
    @ColumnInfo(name = "pack_id")
    val packId: String,

    /** 最后导入的包格式修订号（manifest.json 的 revision），JSON 视为 0 */
    @ColumnInfo(name = "revision")
    val revision: Int,

    /** 该包已落地的学习资源条数 */
    @ColumnInfo(name = "resource_count")
    val resourceCount: Int,

    /** 该包已落地的本地图片数 */
    @ColumnInfo(name = "asset_count")
    val assetCount: Int,

    /** 最后一次导入时刻 epoch millis */
    @ColumnInfo(name = "imported_at")
    val importedAt: Long = System.currentTimeMillis()
)

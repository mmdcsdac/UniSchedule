package com.unischedule.data.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * 学校常用网站书签（Phase 8 的 WebView 导航）。
 *
 * 放在 Phase 1 一起建表，是为了让数据库一次定型、避免后续迁移。
 */
@Entity(
    tableName = "bookmark",
    indices = [
        Index(value = ["sort_order"]),
        Index(value = ["category"])
    ]
)
data class Bookmark(

    @PrimaryKey(autoGenerate = true)
    @ColumnInfo(name = "id")
    val id: Long = 0,

    /** 显示名称，如「教务系统」「图书馆」 */
    @ColumnInfo(name = "title")
    val title: String,

    /** 完整 URL */
    @ColumnInfo(name = "url")
    val url: String,

    /** 分类，如「教务」「生活」「院系」。null = 未分类 */
    @ColumnInfo(name = "category")
    val category: String? = null,

    /** 图标：内置 drawable 名，或 favicon 的缓存文件路径 */
    @ColumnInfo(name = "icon")
    val icon: String? = null,

    /** 用户自定义的图标底色（ARGB） */
    @ColumnInfo(name = "color")
    val color: Int? = null,

    /** 排序权重，小的在前 */
    @ColumnInfo(name = "sort_order")
    val sortOrder: Int = 0,

    /** 是否置顶 */
    @ColumnInfo(name = "pinned")
    val pinned: Boolean = false,

    /**
     * 注入的登录后 JS。
     * 部分教务系统需要自动填充学号，Phase 8 可在这里存用户脚本。
     */
    @ColumnInfo(name = "inject_js")
    val injectJs: String? = null,

    /** 是否需要 WebView 启用桌面版 UA（很多老教务系统对移动端适配很差） */
    @ColumnInfo(name = "desktop_mode")
    val desktopMode: Boolean = false,

    /** 打开次数，用于自动排序 */
    @ColumnInfo(name = "visit_count")
    val visitCount: Int = 0,

    @ColumnInfo(name = "last_visited_at")
    val lastVisitedAt: Long? = null,

    @ColumnInfo(name = "created_at")
    val createdAt: Long = System.currentTimeMillis()
)

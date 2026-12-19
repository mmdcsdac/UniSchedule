package com.unischedule.data.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import com.unischedule.data.model.FieldRole

/**
 * 列映射配置 —— 「解析器与具体学校解耦」的落点。
 *
 * 解析器不认识「上课地点」这四个字，只认识 [FieldRole.LOCATION]。
 * 任何学校、任何表头写法，都通过本表映射过去。
 *
 * ## 存储形式
 *
 * [entries] 存 JSON 数组：`[{"role":"COURSE_NAME","header":"课程名称"}, ...]`
 * 之所以不建「一行一角色」的关联表，是因为这份映射永远是整体读写的
 * （导入时一次性载入、用户改完一次性保存），拆表只会徒增 join。
 * 用 Room 的 TypeConverter 做 JSON 转换。
 *
 * ## 三级查找顺序（Phase 2/3 实现）
 *
 * 1. 表头指纹完全匹配 → 直接用，用户零操作
 * 2. 内置别名表模糊匹配 → 预填给用户确认（见 [defaultAliases]）
 * 3. 全失败 → 让用户在 Phase 3 手工指定
 */
@Entity(
    tableName = "column_mapping",
    indices = [Index("header_fingerprint")]
)
data class ColumnMapping(

    @PrimaryKey(autoGenerate = true)
    @ColumnInfo(name = "id")
    val id: Long = 0,

    /** 用户起的名字，如「华中科技大学同济医学院」 */
    @ColumnInfo(name = "name")
    val name: String,

    /**
     * 表头指纹 sha1（排序后拼接，列顺序变了也能认出）。
     * 用于「这份文件以前导入过」的快速匹配。
     */
    @ColumnInfo(name = "header_fingerprint")
    val headerFingerprint: String,

    /** 表头行号（0-based）。样例文件是第 3 行 → 2 */
    @ColumnInfo(name = "header_row_index")
    val headerRowIndex: Int = 0,

    /** 数据起始行号（0-based）。样例文件是第 4 行 → 3 */
    @ColumnInfo(name = "data_start_row_index")
    val dataStartRowIndex: Int = 1,

    /** 角色 → 列索引的映射。序列化为 JSON */
    @ColumnInfo(name = "entries")
    val entries: List<ColumnEntry>,

    /**
     * 格式类型：FLAT_TABLE（扁平明细，样例文件）或 GRID_TABLE（网格课表）。
     * 两种布局的解析策略完全不同。
     */
    @ColumnInfo(name = "layout")
    val layout: String = LAYOUT_FLAT,

    /** 是否内置预设（内置的不可删除，只能复制后修改） */
    @ColumnInfo(name = "is_builtin")
    val isBuiltin: Boolean = false,

    /** 最近一次使用时间，用于在 Phase 3 里置顶推荐 */
    @ColumnInfo(name = "last_used_at")
    val lastUsedAt: Long? = null,

    @ColumnInfo(name = "created_at")
    val createdAt: Long = System.currentTimeMillis()
) {
    /** 取某角色对应的列索引，未映射返回 null */
    fun columnOf(role: FieldRole): Int? =
        entries.firstOrNull { it.role == role }?.columnIndex

    /** 已映射的角色集合 */
    val mappedRoles: Set<FieldRole>
        get() = entries.map { it.role }.toSet()

    companion object {
        const val LAYOUT_FLAT = "FLAT_TABLE"
        const val LAYOUT_GRID = "GRID_TABLE"

        /**
         * 内置表头别名表。
         *
         * 只做「预填」不做「定论」：匹配上了也在 Phase 3 展示给用户确认，
         * 因为不同学校的表头差异很大，猜错了用户能改。
         *
         * 顺序有意义：靠前的别名优先匹配。例如「课程名称」必须排在「课程」前面，
         * 否则「课程代码」会被「课程」这个宽泛别名抢走。
         */
        val defaultAliases: Map<FieldRole, List<String>> = mapOf(
            FieldRole.DATE to listOf("日期", "上课日期", "date", "年月日"),
            FieldRole.DAY_OF_WEEK to listOf("星期", "周几", "星期几", "weekday", "day"),
            FieldRole.PERIOD to listOf("节次", "节", "课节", "period", "节数"),
            FieldRole.TIME_RANGE to listOf(
                "起始时间", "上课时间", "时间", "节次时间", "time", "时间段", "起止时间"
            ),
            FieldRole.WEEK to listOf("周次", "教学周", "周数", "week", "周"),

            FieldRole.COURSE_NAME to listOf(
                "课程名称", "课程名", "科目", "课程", "course", "name"
            ),
            FieldRole.COURSE_CODE to listOf("课程代码", "课程编号", "课号", "code"),
            FieldRole.COURSE_CATEGORY to listOf("课程类别", "课程类型", "类别", "性质"),
            FieldRole.TEACHING_MODE to listOf("授课方式", "教学方式", "授课形式", "方式"),
            FieldRole.CONTENT to listOf("教学内容", "授课内容", "内容", "章节"),

            FieldRole.TEACHER to listOf(
                "任课老师", "任课教师", "授课教师", "教师", "老师", "teacher"
            ),
            FieldRole.TEACHER_TITLE to listOf("职称", "教师职称"),

            FieldRole.LOCATION to listOf(
                "上课地点", "上课教室", "教室", "地点", "location", "room"
            ),

            FieldRole.GROUP_NAME to listOf(
                "分组名称", "分组", "组名", "教学班", "group"
            ),
            FieldRole.GROUP_COUNT to listOf("分组数", "组数"),
            FieldRole.CLASS_GROUP to listOf("合班", "合班信息", "班级"),

            FieldRole.CREDIT_HOURS to listOf("学时", "学分", "课时"),
            FieldRole.LANGUAGE to listOf("语种", "语言"),
            FieldRole.DEPARTMENT to listOf("开课院系", "院系", "开课单位", "学院"),
            FieldRole.CLASS_NAME to listOf("课堂名称", "教学班名称", "课堂"),
            FieldRole.STUDENT_COUNT to listOf("人数", "学生人数", "选课人数"),
            FieldRole.REMARK to listOf("备注", "说明", "note", "remark")
        )

        /**
         * 为样例文件（26秋季课表）预置的映射。
         *
         * 表头实测为：
         * 周次|日期|星期|节次|起始时间|课程代码|课程名称|课程类别|授课方式|教学内容|
         * 学时|任课老师|职称|上课地点|合班|分组名称|分组数|语种|开课院系|课堂名称|人数|备注
         */
        fun sampleMedicalSchool(headers: List<String>): ColumnMapping? {
            val index = headers.withIndex().associate { (i, h) -> h.trim() to i }
            val entries = defaultAliases.keys.mapNotNull { role ->
                val col = defaultAliases[role]
                    ?.firstNotNullOfOrNull { alias -> index[alias] }
                    ?: return@mapNotNull null
                ColumnEntry(role, col)
            }
            if (entries.none { it.role == FieldRole.COURSE_NAME }) return null
            return ColumnMapping(
                name = "医学类院校通用（扁平明细表）",
                headerFingerprint = com.unischedule.data.util.Fingerprint
                    .headerFingerprint(headers),
                headerRowIndex = 2,
                dataStartRowIndex = 3,
                entries = entries,
                layout = LAYOUT_FLAT,
                isBuiltin = true
            )
        }
    }
}

/**
 * 单条「角色 → 列」映射。
 *
 * 同时存 [sourceHeader] 原文，是为了用户改了表头后能提示
 * 「原来的『上课地点』列找不到了」，而不是静默丢数据。
 */
data class ColumnEntry(
    val role: FieldRole,

    /** 列索引（0-based） */
    val columnIndex: Int,

    /** 解析该列时使用的表头原文，便于诊断 */
    val sourceHeader: String? = null
)

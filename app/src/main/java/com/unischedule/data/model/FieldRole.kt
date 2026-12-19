package com.unischedule.data.model

/**
 * 导入时「表头列」扮演的语义角色。
 *
 * 这是整个解析层与学校解耦的核心：解析器不认识「上课地点」这四个字，
 * 只认识 [LOCATION]。任何学校的表头别名都通过 ColumnMapping 映射到这些角色上。
 *
 * 只有 [COURSE_NAME] 和 [DATE] 是必需的（没有课名或没有日期就无法建事件），
 * 其余全部可选——不同学校的表头差别很大，缺列必须能降级运行。
 */
enum class FieldRole(val displayName: String, val required: Boolean) {

    // ---------- 时间（必需：至少要能定位到某一刻） ----------
    /** 日期，如「2026年08月31日」。扁平明细表必需 */
    DATE("日期", true),

    /** 星期，如「周一」 */
    DAY_OF_WEEK("星期", false),

    /** 节次，如「5-7」。用于 Phase 4 网格纵向定位 */
    PERIOD("节次", false),

    /** 起止时间，如「14:00-15:35」。**权威时间来源**，闹铃/日历导出必需 */
    TIME_RANGE("起止时间", false),

    /** 周次，如 1..20 */
    WEEK("周次", false),

    // ---------- 课程主体 ----------
    /** 课程名称，如「病理学」 */
    COURSE_NAME("课程名称", true),

    /** 课程代码，如「BMS0544」 */
    COURSE_CODE("课程代码", false),

    /** 课程类别：理论 / 小课 / 实验 */
    COURSE_CATEGORY("课程类别", false),

    /** 授课方式：线下 / 线上线下混合 / 考试 */
    TEACHING_MODE("授课方式", false),

    /** 教学内容，如「绪论、药物效应动力学」 */
    CONTENT("教学内容", false),

    // ---------- 人员 ----------
    /** 任课老师 */
    TEACHER("任课老师", false),

    /** 职称 */
    TEACHER_TITLE("职称", false),

    // ---------- 地点 ----------
    /** 上课地点 */
    LOCATION("上课地点", false),

    // ---------- 分组（去重键与筛选面板的基础） ----------
    /** 分组名称，如「第6组」。**参与指纹去重** */
    GROUP_NAME("分组名称", false),

    /** 分组总数，如 11 */
    GROUP_COUNT("分组数", false),

    /** 合班信息 */
    CLASS_GROUP("合班", false),

    // ---------- 其它元数据 ----------
    /** 学时 */
    CREDIT_HOURS("学时", false),

    /** 语种 */
    LANGUAGE("语种", false),

    /** 开课院系 */
    DEPARTMENT("开课院系", false),

    /** 课堂名称 */
    CLASS_NAME("课堂名称", false),

    /** 人数 */
    STUDENT_COUNT("人数", false),

    /** 备注 */
    REMARK("备注", false);

    companion object {
        fun fromName(name: String?): FieldRole? =
            entries.firstOrNull { it.name.equals(name, ignoreCase = true) }
    }
}

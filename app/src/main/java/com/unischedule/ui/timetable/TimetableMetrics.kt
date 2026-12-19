package com.unischedule.ui.timetable

import android.content.res.Resources

/**
 * 表头与网格共用的列宽计算。
 *
 * 表头（[WeekHeaderView]）与网格（[TimetableGridView]）是两个 View，
 * 但它们的列必须**逐像素对齐**。把列宽公式抽成纯函数，
 * 两个 View 用同一份输入（View 宽度）就必然得到同一份结果，
 * 不会出现「各算各的、差 1px」的错位。
 */
data class TimetableMetrics(
    /** 左侧节次列宽（px） */
    val timeColWidth: Float,
    /** 每个天的列宽（px） */
    val dayColWidth: Float,
    /** 表头高（px） */
    val headerHeight: Float,
    /** 一节课的行高（px） */
    val rowHeight: Float,
    /**
     * 网格内容总宽（px）＝节次列 + 7 天列。
     *
     * 正常情况下**等于屏幕宽度**（7 天均分铺满，一页看完）；
     * 只有极窄屏或超大字号触到 [TimetableMetrics.MIN_DAY_COL_DP] 时
     * 才会大于屏幕，由外层横向滑动兜底。
     */
    val contentWidth: Float
) {

    companion object {

        const val DAY_COUNT = 7

        /**
         * 天列的**最低**宽度。
         *
         * 刻意压得很低（44dp）：默认行为是把 7 天**均分铺满一屏**，
         * 一周的内容一页看完、不靠左右滑。只有屏幕极窄或系统字号极大时
         * 才会碰到这个下限 —— 那时才允许横向滑动兜底。
         */
        private const val MIN_DAY_COL_DP = 44f

        /**
         * 由 View 可用宽度算出全部尺寸。
         *
         * 列宽 = 可用宽度均分给 7 天（**这是默认路径：一屏放下整周**），
         * 低于 [MIN_DAY_COL_DP] 时才钳到下限、由外层横向滑动兜底。
         * 行高固定 [rowHeight]：纵向放不下就上下滑。
         * 表头与网格两个 View 都调用本函数，列必然对齐。
         */
        fun compute(res: Resources, availableWidthPx: Float): TimetableMetrics {
            val density = res.displayMetrics.density
            val timeColW = 40f * density
            val headerH = 56f * density
            val rowH = 64f * density
            val dayColW = ((availableWidthPx - timeColW) / DAY_COUNT)
                .coerceAtLeast(MIN_DAY_COL_DP * density)
            return TimetableMetrics(
                timeColWidth = timeColW,
                dayColWidth = dayColW,
                headerHeight = headerH,
                rowHeight = rowH,
                contentWidth = timeColW + dayColW * DAY_COUNT
            )
        }
    }
}

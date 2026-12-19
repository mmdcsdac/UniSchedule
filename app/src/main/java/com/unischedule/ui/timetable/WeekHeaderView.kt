package com.unischedule.ui.timetable

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.util.AttributeSet
import android.view.View
import com.unischedule.R
import java.time.LocalDate
import java.time.ZoneId

/**
 * 周视图的固定表头：左上角空白角 + 7 列（星期 + 日期）。
 *
 * 与 [TimetableGridView] 分开成两个 View，各画各的 ——
 * 列宽统一由 [TimetableMetrics.compute] 算出，天然对齐。
 * 今天是高亮色（星期、日期同色 + 下方小圆点）。
 */
class WeekHeaderView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private val weekdayLabels: List<String> =
        context.getString(R.string.weekday_names).split(",")

    private val paintWeekday = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        textSize = 12f * resources.displayMetrics.scaledDensity
        typeface = android.graphics.Typeface.DEFAULT_BOLD
    }

    private val paintDate = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        textSize = 10f * resources.displayMetrics.scaledDensity
    }

    private val paintDot = Paint(Paint.ANTI_ALIAS_FLAG)

    // 颜色一律从主题解析，不写死 —— Phase 8 深色模式改主题即可，View 零改动
    private val colorOnSurface = resolveColor(
        context, com.google.android.material.R.attr.colorOnSurface
    )
    private val colorVariant = resolveColor(
        context, com.google.android.material.R.attr.colorOnSurfaceVariant
    )
    private var colorPrimary = resolveColor(context, com.google.android.material.R.attr.colorPrimary)

    /** 用户给表头设了背景色时，文字色按背景明度自动取黑或白 */
    private var customOnColor: Int? = null

    /**
     * 表头背景色由外部设置时一并算好文字色。
     *
     * 不算的话，深色模式下用户挑个亮黄背景，浅灰文字就几乎看不见了 ——
     * 与其禁止用户选某些颜色，不如自动配一个能读的文字色。
     */
    fun setHeaderBackground(color: Int?) {
        customOnColor = color?.let { if (luminance(it) > 0.6f) Color.BLACK else Color.WHITE }
        invalidate()
    }

    private fun luminance(color: Int): Float {
        val r = (color shr 16) and 0xFF
        val g = (color shr 8) and 0xFF
        val b = color and 0xFF
        return (0.299f * r + 0.587f * g + 0.114f * b) / 255f
    }

    /**
     * 由 [com.unischedule.ui.theme.ThemeApplier] 注入用户配色。
     *
     * 自绘 View 不参与主题 overlay，强调色只能显式设置 ——
     * 不设置时保持主题默认色。
     */
    fun setAccentColor(color: Int) {
        if (colorPrimary != color) {
            colorPrimary = color
            invalidate()
        }
    }

    private var metrics = TimetableMetrics(0f, 0f, 0f, 0f, 0f)
    private var dates: List<LocalDate> = emptyList()
    private var today: LocalDate? = null

    /** 设置当前展示周（周一的 epoch millis） */
    fun setWeek(weekMonday: Long, zone: ZoneId) {
        val monday = WeekMath.mondayDate(weekMonday, zone)
        dates = (0 until TimetableMetrics.DAY_COUNT).map { monday.plusDays(it.toLong()) }
        today = LocalDate.now(zone)
        invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        metrics = TimetableMetrics.compute(resources, width.toFloat())
        // 宽度取内容宽（与网格一致，横向滑动时表头跟着走）；
        // 高度固定，网格的节数在这里不参与
        setMeasuredDimension(
            metrics.contentWidth.toInt(),
            (56f * resources.displayMetrics.density).toInt()
        )
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (dates.isEmpty()) return

        val centerY = metrics.headerHeight / 2
        val weekdayY = centerY - 4f * resources.displayMetrics.density
        val dateY = centerY + 14f * resources.displayMetrics.density
        val dotY = metrics.headerHeight - 8f * resources.displayMetrics.density

        dates.forEachIndexed { i, date ->
            val cx = metrics.timeColWidth + (i + 0.5f) * metrics.dayColWidth
            val isToday = date == today
            val on = customOnColor
            paintWeekday.color = when {
                on != null -> on
                isToday -> colorPrimary
                else -> colorOnSurface
            }
            paintDate.color = when {
                on != null -> on
                isToday -> colorPrimary
                else -> colorVariant
            }
            canvas.drawText(weekdayLabels.getOrElse(i) { "" }, cx, weekdayY, paintWeekday)
            canvas.drawText("${date.monthValue}/${date.dayOfMonth}", cx, dateY, paintDate)
            if (isToday) {
                paintDot.color = colorPrimary
                canvas.drawCircle(cx, dotY, 3f * resources.displayMetrics.density, paintDot)
            }
        }
    }

    private fun resolveColor(context: Context, attr: Int): Int {
        val tv = android.util.TypedValue()
        return if (context.theme.resolveAttribute(attr, tv, true)) {
            tv.data
        } else {
            Color.GRAY
        }
    }
}

package com.unischedule.ui.review

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.util.AttributeSet
import android.view.View
import com.unischedule.R
import com.unischedule.review.stats.DayCount
import com.unischedule.review.util.ReviewDates
import com.unischedule.ui.theme.ThemeApplier
import kotlin.math.max

/**
 * 近 7 天做题量折线图 —— Canvas 自绘。
 *
 * ## 为什么不用图表库
 *
 * 需求明确「不要为大图引入重依赖」。这里只需要一条折线 + 7 个日期标签 + 数值，
 * MPAndroidChart 之类的库会带进来几 MB 的 dex 和一堆无用 API。
 * 自绘 80 行就够，还能直接适配用户的强调色（[ThemeApplier.accentOf]）。
 *
 * ## 数据结构
 *
 * 传入的 [DayCount] 必须已经补齐空日（统计层 [com.unischedule.review.stats.ReviewStatsCalculator]
 * 保证返回 7 天连续的项），所以这里不再处理缺日。
 */
class ReviewTrendChartView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private var data: List<DayCount> = emptyList()

    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(2.5f)
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }

    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(1f)
    }

    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = sp(10f)
    }

    private val valuePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = sp(11f)
    }

    private val accent: Int = ThemeApplier.accentOf(context)
    private val labelColor: Int = resolveColor(
        com.google.android.material.R.attr.colorOnSurfaceVariant, Color.GRAY
    )
    private val surfaceColor: Int = resolveColor(
        com.google.android.material.R.attr.colorSurface, Color.WHITE
    )

    /** 边距：左侧留给数值、底部留给日期 */
    private val padLeft = dp(8f)
    private val padRight = dp(8f)
    private val padTop = dp(18f)
    private val padBottom = dp(20f)

    fun setData(rows: List<DayCount>) {
        data = rows
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)

        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val chartLeft = padLeft
        val chartRight = w - padRight
        val chartTop = padTop
        val chartBottom = h - padBottom

        // 背景网格：3 条横线，最底下那条当基线
        gridPaint.color = withAlpha(labelColor, 0.15f)
        for (i in 0..2) {
            val y = chartTop + (chartBottom - chartTop) * i / 2f
            canvas.drawLine(chartLeft, y, chartRight, y, gridPaint)
        }

        if (data.isEmpty()) {
            textPaint.color = labelColor
            val text = context.getString(R.string.review_no_data)
            canvas.drawText(text, chartLeft, (chartTop + chartBottom) / 2f, textPaint)
            return
        }

        val maxCount = max(1, data.maxOf { it.count })
        val stepX = if (data.size > 1) (chartRight - chartLeft) / (data.size - 1) else 0f

        // 7 天一条记录都没有时，不要画一条贴着底部的直线（看着像「有数据但都是 0」），
        // 直接给一句说明，日期标签仍然保留
        if (data.all { it.count == 0 }) {
            textPaint.color = labelColor
            val text = context.getString(R.string.review_no_data)
            val tw = textPaint.measureText(text)
            canvas.drawText(
                text,
                (chartLeft + chartRight - tw) / 2f,
                (chartTop + chartBottom) / 2f,
                textPaint
            )
            data.forEachIndexed { index, day ->
                val label = ReviewDates.shortLabel(day.date)
                val lw = textPaint.measureText(label)
                canvas.drawText(
                    label,
                    chartLeft + stepX * index - lw / 2f,
                    chartBottom + dp(14f),
                    textPaint
                )
            }
            return
        }

        // 折线
        val path = Path()
        val points = ArrayList<Pair<Float, Float>>(data.size)
        data.forEachIndexed { index, day ->
            val x = chartLeft + stepX * index
            // 注意坐标原点在左上：做题多的日子应该更高，所以 y 要反过来算
            val ratio = day.count.toFloat() / maxCount
            val y = chartBottom - (chartBottom - chartTop) * ratio
            points += x to y
            if (index == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }

        linePaint.color = accent
        canvas.drawPath(path, linePaint)

        // 点 + 数值 + 日期
        dotPaint.color = accent
        textPaint.color = labelColor
        valuePaint.color = accent

        points.forEachIndexed { index, (x, y) ->
            canvas.drawCircle(x, y, dp(3f), dotPaint)
            // 点在底部时把背景色垫一下，避免圆点被网格线穿过去看着像脏点
            canvas.drawCircle(x, y, dp(1.4f), dotPaint.apply { color = surfaceColor })
            dotPaint.color = accent

            val count = data[index].count
            if (count > 0) {
                val text = count.toString()
                val tw = valuePaint.measureText(text)
                canvas.drawText(text, x - tw / 2f, y - dp(7f), valuePaint)
            }

            val label = ReviewDates.shortLabel(data[index].date)
            val lw = textPaint.measureText(label)
            canvas.drawText(label, x - lw / 2f, chartBottom + dp(14f), textPaint)
        }
    }

    private fun dp(value: Float): Float = value * resources.displayMetrics.density

    private fun sp(value: Float): Float = value * resources.displayMetrics.scaledDensity

    private fun resolveColor(attr: Int, fallback: Int): Int {
        val typed = context.obtainStyledAttributes(intArrayOf(attr))
        return try {
            typed.getColor(0, fallback)
        } finally {
            typed.recycle()
        }
    }

    private fun withAlpha(color: Int, alpha: Float): Int =
        (color and 0x00FFFFFF) or ((alpha.coerceIn(0f, 1f) * 255).toInt() shl 24)
}

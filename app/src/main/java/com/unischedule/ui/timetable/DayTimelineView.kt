package com.unischedule.ui.timetable

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.text.TextPaint
import android.text.TextUtils
import android.util.AttributeSet
import android.util.TypedValue
import android.view.MotionEvent
import android.view.View
import com.unischedule.data.entity.ScheduleEvent
import com.unischedule.data.model.EventType
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * 日视图：一屏一天，纵向是**真实时间轴**，时间上重叠的课并排显示。
 *
 * 与周视图的分工：
 *  - 周视图回答「这周整体什么节奏」—— 7 天铺满一屏，按节次摆格
 *  - 日视图回答「今天几点到几点在哪上课」—— 按真实时间摆，
 *    能看出单节课时长，也能把真正撞时间的课并排摆开
 *
 * 高度由时间跨度决定（1 小时 = [HOUR_HEIGHT_DP]），外层套 ScrollView 纵向滚动。
 */
class DayTimelineView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    /** 点某个块，把该块的全部事件回调出去（平行班会一次给多条） */
    var onBlockClick: ((List<ScheduleEvent>) -> Unit)? = null

    private var placed: List<DayLayout.Placed> = emptyList()
    private var range: DayLayout.TimeRange? = null
    private var zone: ZoneId = ZoneId.systemDefault()

    private val density = resources.displayMetrics.density
    private val scaledDensity = resources.displayMetrics.scaledDensity

    private val gutterWidth = 48f * density
    private val padTop = 8f * density
    private val padBottom = 8f * density

    private val hourHeight = HOUR_HEIGHT_DP * density

    init {
        isClickable = true
    }

    // ---- 画笔 ----
    private val paintBg = Paint().apply {
        color = resolveColor(com.google.android.material.R.attr.colorSurface)
    }
    private val paintGridLine = Paint().apply {
        color = resolveColor(com.google.android.material.R.attr.colorOutlineVariant)
        strokeWidth = 1f * density
    }
    private val paintHourText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = resolveColor(com.google.android.material.R.attr.colorOnSurfaceVariant)
        textAlign = Paint.Align.RIGHT
        textSize = 11f * scaledDensity
    }
    private val paintTitle = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.DEFAULT_BOLD
    }
    private val paintSub = TextPaint(Paint.ANTI_ALIAS_FLAG)
    private val paintExamBorder = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.5f * density
        color = resolveColor(com.google.android.material.R.attr.colorError)
    }
    private val paintEmpty = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = resolveColor(com.google.android.material.R.attr.colorOnSurfaceVariant)
        textAlign = Paint.Align.CENTER
        textSize = 14f * scaledDensity
    }
    private val paintNow = Paint().apply {
        color = resolveColor(com.google.android.material.R.attr.colorError)
        strokeWidth = 1.5f * density
    }

    private val blockRect = RectF()

    /** 深色模式：课程块有两套配色表 */
    private val nightMode: Boolean =
        (resources.configuration.uiMode and
            android.content.res.Configuration.UI_MODE_NIGHT_MASK) ==
            android.content.res.Configuration.UI_MODE_NIGHT_YES

    fun setDay(events: List<ScheduleEvent>, zone: ZoneId) {
        this.zone = zone
        this.placed = DayLayout.layout(events)
        this.range = DayLayout.timeRange(events)
        requestLayout()
        invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        val contentHeight = when (val r = range) {
            null -> (200 * density).toInt()
            else -> (padTop + hoursOf(r) * hourHeight + padBottom).toInt()
        }
        setMeasuredDimension(width, maxOf(contentHeight, MeasureSpec.getSize(heightMeasureSpec)))
    }

    private fun hoursOf(r: DayLayout.TimeRange): Float =
        r.durationMillis / 3_600_000f

    /** 时间 → 纵向位置 */
    private fun yOf(millis: Long): Float {
        val r = range ?: return 0f
        val fraction = (millis - r.start).toFloat() / r.durationMillis
        return padTop + fraction * hoursOf(r) * hourHeight
    }

    private var backgroundStore: TimetableBackgroundStore? = null

    fun setBackgroundStore(store: TimetableBackgroundStore) {
        backgroundStore = store
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), paintBg)
        backgroundStore?.let { store ->
            TimetableBackgroundPainter.draw(
                canvas, context, store, width.toFloat(), height.toFloat(), nightMode
            )
        }

        val r = range
        if (r == null) {
            canvas.drawText(
                context.getString(com.unischedule.R.string.day_view_empty),
                width / 2f, height / 2f, paintEmpty
            )
            return
        }

        drawHourLines(canvas, r)
        drawNowLine(canvas, r)
        placed.forEach { drawBlock(canvas, it) }
    }

    private fun drawHourLines(canvas: Canvas, r: DayLayout.TimeRange) {
        val startHour = Instant.ofEpochMilli(r.start).atZone(zone).hour
        val hours = hoursOf(r).toInt()
        for (i in 0..hours) {
            val y = padTop + i * hourHeight
            canvas.drawLine(gutterWidth, y, width.toFloat(), y, paintGridLine)
            val hour = (startHour + i) % 24
            val offset = (paintHourText.fontMetrics.descent + paintHourText.fontMetrics.ascent) / 2f
            canvas.drawText(
                "%02d:00".format(hour),
                gutterWidth - 8f * density, y - offset, paintHourText
            )
        }
    }

    /** 今天的「现在」横线，一眼看出进行到哪了 */
    private fun drawNowLine(canvas: Canvas, r: DayLayout.TimeRange) {
        val now = System.currentTimeMillis()
        if (now < r.start || now > r.end) return
        val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
        val rangeDay = Instant.ofEpochMilli(r.start).atZone(zone).toLocalDate()
        if (today != rangeDay) return

        val y = yOf(now)
        canvas.drawLine(gutterWidth, y, width.toFloat(), y, paintNow)
    }

    private fun drawBlock(canvas: Canvas, item: DayLayout.Placed) {
        val block = item.block
        val first = block.events.first()

        val margin = 1.5f * density
        val available = width - gutterWidth
        val colWidth = available / item.columnCount
        val left = gutterWidth + item.columnIndex * colWidth + margin
        val right = left + colWidth - 2 * margin
        val top = yOf(block.startTime) + margin
        val bottom = yOf(block.endTime) - margin
        if (bottom - top < 2f) return

        val entry = first.colorOverride?.let { CoursePalette.forOverride(it) }
            ?: CoursePalette.forTitle(first.title, dark = nightMode)

        blockRect.set(left, top, right, bottom)
        val radius = 6f * density
        canvas.drawRoundRect(blockRect, radius, radius, Paint().apply { color = entry.background })

        // 字号随块宽自适应（并排的块窄，字号要小）
        val widthDp = colWidth / density
        paintTitle.textSize = (if (widthDp >= 150f) 14f else 12f) * scaledDensity
        paintSub.textSize = (if (widthDp >= 150f) 11f else 9.5f) * scaledDensity
        paintTitle.color = entry.foreground
        paintSub.color = entry.foreground

        canvas.save()
        canvas.clipRect(blockRect)

        val textLeft = left + 6f * density
        val maxWidth = (right - 6f * density) - textLeft
        val tm = paintTitle.fontMetrics
        var baseline = top + 4f * density - tm.ascent

        // 课名：最多两行
        var text = first.title
        for (line in 0 until 2) {
            if (text.isEmpty()) break
            val drawn = if (line == 1) {
                TextUtils.ellipsize(text, paintTitle, maxWidth, TextUtils.TruncateAt.END).toString()
            } else {
                val fit = paintTitle.breakText(text, true, maxWidth, null)
                if (fit <= 0) break
                text.take(fit)
            }
            canvas.drawText(drawn, textLeft, baseline, paintTitle)
            text = text.drop(drawn.length).trimStart()
            baseline += (tm.descent - tm.ascent) * 1.05f
        }

        // 时间行：日视图里时间比地点更重要（用户问的是「几点到几点」）
        val sm = paintSub.fontMetrics
        val timeText = "${fmt(block.startTime)}–${fmt(block.endTime)}"
        if (baseline + sm.descent <= bottom - 3f * density) {
            canvas.drawText(
                TextUtils.ellipsize(timeText, paintSub, maxWidth, TextUtils.TruncateAt.END).toString(),
                textLeft, baseline, paintSub
            )
            baseline += (sm.descent - sm.ascent) * 1.1f
        }

        // 地点 / 平行班数量
        val sub = when {
            block.events.size > 1 -> context.getString(
                com.unischedule.R.string.day_view_parallel, block.events.size
            )
            !first.location.isNullOrBlank() -> first.location
            else -> null
        }
        if (sub != null && baseline + sm.descent <= bottom - 3f * density) {
            canvas.drawText(
                TextUtils.ellipsize(sub, paintSub, maxWidth, TextUtils.TruncateAt.END).toString(),
                textLeft, baseline, paintSub
            )
        }
        canvas.restore()

        if (first.eventType == EventType.EXAM) {
            canvas.drawRoundRect(blockRect, radius, radius, paintExamBorder)
        }
    }

    private fun fmt(millis: Long): String =
        Instant.ofEpochMilli(millis).atZone(zone).format(TIME_FMT)

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_UP) {
            val hit = placed.firstOrNull { p ->
                val available = width - gutterWidth
                val colWidth = available / p.columnCount
                val left = gutterWidth + p.columnIndex * colWidth
                val right = left + colWidth
                event.x >= left && event.x <= right &&
                    event.y >= yOf(p.block.startTime) && event.y <= yOf(p.block.endTime)
            }
            if (hit != null) {
                onBlockClick?.invoke(hit.block.events)
                performClick()
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }

    private fun resolveColor(attr: Int): Int {
        val tv = TypedValue()
        return if (context.theme.resolveAttribute(attr, tv, true)) tv.data else Color.GRAY
    }

    private companion object {
        const val HOUR_HEIGHT_DP = 64f
        val TIME_FMT: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm")
    }
}

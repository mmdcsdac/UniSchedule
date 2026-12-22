package com.unischedule.ui.timetable

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PathEffect
import android.graphics.DashPathEffect
import android.graphics.RectF
import android.graphics.Typeface
import android.text.TextUtils
import android.util.AttributeSet
import android.util.TypedValue
import android.view.MotionEvent
import android.view.View
import com.unischedule.data.entity.ScheduleEvent
import com.unischedule.data.model.EventType

/**
 * 课表网格：左侧节次列 + 7 天 × N 节的课程块。
 *
 * 一屏画全周（行高自适应），整周课程不用滚动就能看全 ——
 * 这是 hustoday 类课表 App 的默认形态。
 *
 * 点击命中：按 (x, y) 反推出 (天, 节次)，找覆盖该槽位的块，
 * 把块内**全部**事件（合并的平行班）回调出去。
 * 只回调、不弹窗 —— 弹窗是 Fragment 的事，View 保持哑巴。
 */
class TimetableGridView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    /** 点击某个 (天, 节次) 槽位，携带该槽位上的全部事件（空则 null） */
    var onSlotClick: ((dayIndex: Int, slot: Int, events: List<ScheduleEvent>) -> Unit)? = null

    private var blocks: List<BlockLayout.PlacedBlock> = emptyList()
    private var periodCount: Int = BlockLayout.MAX_PERIOD
    /** 只设了截止时间的待办：在对应日期时刻画一条虚线 */
    private var deadlineMarkers: List<TodoTimetableOverlay.DeadlineMarker> = emptyList()

    fun setDeadlineMarkers(markers: List<TodoTimetableOverlay.DeadlineMarker>) {
        deadlineMarkers = markers
        invalidate()
    }

    init {
        // 必须可点击：不可点击的 View 对 ACTION_DOWN 返回 false，
        // 后续的 ACTION_UP 根本不会派发到这里，点击命中形同虚设。
        isClickable = true
    }

    private val density = resources.displayMetrics.density
    private val scaledDensity = resources.displayMetrics.scaledDensity

    /** 深色模式开关：课程块配色有两套表，按当前 uiMode 选 */
    private val nightMode: Boolean =
        (resources.configuration.uiMode and
            android.content.res.Configuration.UI_MODE_NIGHT_MASK) ==
            android.content.res.Configuration.UI_MODE_NIGHT_YES

    private var metrics = TimetableMetrics(0f, 0f, 0f, 0f, 0f)

    // ---- 画笔 ----
    private val paintBg = Paint().apply {
        color = resolveColor(com.google.android.material.R.attr.colorSurface)
    }
    private val paintGridLine = Paint().apply {
        color = resolveColor(com.google.android.material.R.attr.colorOutlineVariant)
        strokeWidth = 1f * density
    }
    private val paintGridLineStrong = Paint().apply {
        // 上午/下午/晚上的分界线加粗一点，帮助快速定位
        color = resolveColor(com.google.android.material.R.attr.colorOutline)
        strokeWidth = 1.5f * density
    }
    private val paintPeriodNumber = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = resolveColor(com.google.android.material.R.attr.colorOnSurfaceVariant)
        textAlign = Paint.Align.CENTER
        textSize = 11f * scaledDensity
    }
    // TextPaint 而不是 Paint：TextUtils.ellipsize 只收 TextPaint
    private val paintTitle = android.text.TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.DEFAULT_BOLD
        textSize = 13f * scaledDensity
    }
    private val paintLocation = android.text.TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = 10f * scaledDensity
    }
    private val paintBadgeBg = Paint(Paint.ANTI_ALIAS_FLAG)
    private val paintBadgeText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textAlign = Paint.Align.CENTER
        textSize = 9f * scaledDensity
        typeface = Typeface.DEFAULT_BOLD
    }
    private val paintExamBorder = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.5f * density
        color = resolveColor(com.google.android.material.R.attr.colorError)
    }
    private val paintDeadline = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFE5484D.toInt()
        style = Paint.Style.STROKE
        strokeWidth = 2f * density
        pathEffect = DashPathEffect(floatArrayOf(6f * density, 4f * density), 0f)
    }
    private val paintDeadlineBg = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xEAE5484D.toInt()
    }
    private val paintDeadlineText = android.text.TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = 9f * scaledDensity
        typeface = Typeface.DEFAULT_BOLD
    }
    private val paintEmptyHint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = resolveColor(com.google.android.material.R.attr.colorOnSurfaceVariant)
        textAlign = Paint.Align.CENTER
        textSize = 14f * scaledDensity
    }

    private val blockRect = RectF()

    /** 更新一周的数据。传空列表显示空网格 */
    fun setData(blocks: List<BlockLayout.PlacedBlock>, periodCount: Int) {
        this.blocks = blocks
        this.periodCount = periodCount.coerceIn(4, BlockLayout.MAX_PERIOD)
        requestLayout()
        invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        metrics = TimetableMetrics.compute(resources, width.toFloat())

        // 行高固定：放不下就交给外层滚动容器（上下滑）。
        // 外层给了确定高度且比内容高时填满（留白好过截断）。
        val contentHeight = (metrics.headerHeight + metrics.rowHeight * periodCount).toInt()
        val measuredHeight = when (MeasureSpec.getMode(heightMeasureSpec)) {
            MeasureSpec.EXACTLY -> maxOf(contentHeight, MeasureSpec.getSize(heightMeasureSpec))
            else -> contentHeight
        }
        // 宽度一律取内容宽：列宽低于下限时内容比屏幕宽，由外层横向滑动
        setMeasuredDimension(metrics.contentWidth.toInt(), measuredHeight)
    }

    /** 用户设的课表底色/底图。null 时按主题默认 */
    private var backgroundStore: TimetableBackgroundStore? = null

    /** 由 Fragment 注入（View 不方便自己拿 prefs 的生命周期） */
    fun setBackgroundStore(store: TimetableBackgroundStore) {
        backgroundStore = store
        // 分割线颜色也在这个 store 里，一并取出来
        themeGridLine = paintGridLine.color
        themeGridLineStrong = paintGridLineStrong.color
        applyGridLineColors(store)
        invalidate()
    }

    /** 主题默认的线色，用户清除自定义时回退到这里 */
    private var themeGridLine: Int = paintGridLine.color
    private var themeGridLineStrong: Int = paintGridLineStrong.color

    private fun applyGridLineColors(store: TimetableBackgroundStore) {
        val custom = store.gridLineColor
        if (custom == null) {
            paintGridLine.color = themeGridLine
            paintGridLineStrong.color = themeGridLineStrong
        } else {
            // 用户选一条线色，强线用同色加深一点，保持「上午/下午分界更明显」的层次
            paintGridLine.color = custom
            paintGridLineStrong.color = darken(custom, 0.22f)
        }
    }

    private fun darken(color: Int, amount: Float): Int {
        val hsl = com.unischedule.ui.theme.AccentDerivation.toHsl(color)
        return com.unischedule.ui.theme.AccentDerivation.fromHsl(
            hsl[0], hsl[1], (hsl[2] - amount).coerceAtLeast(0f)
        )
    }

    override fun onDraw(canvas: Canvas) {
        // 先铺主题底色，再让用户的自定义底色/底图覆盖上去
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), paintBg)
        backgroundStore?.let { store ->
            TimetableBackgroundPainter.draw(
                canvas, context, store, width.toFloat(), height.toFloat(), nightMode
            )
        }

        drawGridLines(canvas)
        drawPeriodNumbers(canvas)

        if (blocks.isEmpty()) {
            val empty = context.getString(com.unischedule.R.string.timetable_no_course_this_week)
            canvas.drawText(
                empty,
                metrics.timeColWidth + 3.5f * metrics.dayColWidth,
                metrics.headerHeight + metrics.rowHeight * periodCount / 2f,
                paintEmptyHint
            )
        } else {
            blocks.forEach { drawBlock(canvas, it) }
        }
        // 截止线画在课程块之上，即使本周没课也要能看见
        drawDeadlines(canvas)
    }

    private fun drawDeadlines(canvas: Canvas) {
        deadlineMarkers.forEach { marker ->
            if (marker.dayIndex !in 0 until TimetableMetrics.DAY_COUNT ||
                marker.slotIndex !in 0 until periodCount
            ) return@forEach
            val margin = 2f * density
            val left = metrics.timeColWidth + marker.dayIndex * metrics.dayColWidth + margin
            val right = metrics.timeColWidth + (marker.dayIndex + 1) * metrics.dayColWidth - margin
            val y = metrics.headerHeight +
                (marker.slotIndex + marker.fraction.coerceIn(0f, 1f)) * metrics.rowHeight
            canvas.drawLine(left, y, right, y, paintDeadline)

            // 右端小标签，避免文字叠在课程名上
            val label = marker.label
            val textW = paintDeadlineText.measureText(label)
            val pad = 3f * density
            val boxW = textW + pad * 2
            val boxH = paintDeadlineText.fontMetrics.run { descent - ascent } + pad
            val boxRight = right
            val boxLeft = (boxRight - boxW).coerceAtLeast(left)
            val boxTop = (y - boxH).coerceAtLeast(metrics.headerHeight)
            canvas.drawRoundRect(
                boxLeft, boxTop, boxRight, boxTop + boxH, 3f * density, 3f * density,
                paintDeadlineBg
            )
            val baseline = boxTop + pad - paintDeadlineText.fontMetrics.ascent
            canvas.drawText(label, boxLeft + pad, baseline, paintDeadlineText)
        }
    }

    private fun drawGridLines(canvas: Canvas) {
        // 竖向：时间列右缘 + 每天右缘
        for (i in 0..TimetableMetrics.DAY_COUNT) {
            val x = metrics.timeColWidth + i * metrics.dayColWidth
            canvas.drawLine(x, 0f, x, height.toFloat(), paintGridLine)
        }
        // 横向：表头下缘 + 每节课下缘
        canvas.drawLine(0f, metrics.headerHeight, width.toFloat(), metrics.headerHeight, paintGridLineStrong)
        for (s in 0..periodCount) {
            val y = metrics.headerHeight + s * metrics.rowHeight
            val paint = if (s == 4 || s == 8) paintGridLineStrong else paintGridLine
            canvas.drawLine(0f, y, width.toFloat(), y, paint)
        }
    }

    private fun drawPeriodNumbers(canvas: Canvas) {
        for (s in 1..periodCount) {
            val y = metrics.headerHeight + (s - 0.5f) * metrics.rowHeight
            // 让数字在行内垂直居中：加半个字高的偏移
            val offset = (paintPeriodNumber.fontMetrics.descent + paintPeriodNumber.fontMetrics.ascent) / 2f
            canvas.drawText(s.toString(), metrics.timeColWidth / 2f, y - offset, paintPeriodNumber)
        }
    }

    private fun drawBlock(canvas: Canvas, placed: BlockLayout.PlacedBlock) {
        val b = placed.block
        val first = b.events.first()

        // 列宽按重叠数平分，边距让块之间留出呼吸缝
        val margin = 1.5f * density
        val colW = metrics.dayColWidth / placed.columnCount
        val left = metrics.timeColWidth + b.dayIndex * metrics.dayColWidth +
            placed.columnIndex * colW + margin
        val right = left + colW - 2 * margin
        val top = metrics.headerHeight + b.startSlot * metrics.rowHeight + margin
        val bottom = metrics.headerHeight + (b.endSlot + 1) * metrics.rowHeight - margin

        val entry = first.colorOverride?.let { CoursePalette.forOverride(it) }
            ?: CoursePalette.forTitle(first.title, dark = nightMode)

        blockRect.set(left, top, right, bottom)
        val radius = 6f * density
        canvas.drawRoundRect(blockRect, radius, radius, Paint().apply { color = entry.background })

        paintTitle.color = entry.foreground
        paintLocation.color = entry.foreground

        // 文字一律裁剪在色块内：即使换行估算有偏差，也绝不画出块外
        canvas.save()
        canvas.clipRect(blockRect)

        val textLeft = left + 6f * density
        val textRight = right - 6f * density
        val maxTextWidth = textRight - textLeft

        // 字号按**块的实际宽度**自适应：一屏放下整周后列很窄，
        // 固定字号会溢出；并排的块还要再除以列数。
        // 字号必须在量字体前定好，所以放在这里统一算。
        val blockWidthDp = colW / density
        val titleSp: Float
        val subSp: Float
        when {
            blockWidthDp >= 52f -> { titleSp = 12.5f; subSp = 10f }
            blockWidthDp >= 42f -> { titleSp = 11f; subSp = 8.5f }
            blockWidthDp >= 34f -> { titleSp = 10f; subSp = 7.5f }
            else -> { titleSp = 9f; subSp = 7f }
        }
        paintTitle.textSize = titleSp * scaledDensity
        paintLocation.textSize = subSp * scaledDensity

        // 行高与基线一律从字体度量算，不能拿固定 dp 猜 ——
        // 拿基线当文字顶用（top+8dp）会让字形上半部分被裁掉，真机上踩过。
        val titleMetrics = paintTitle.fontMetrics
        val subMetrics = paintLocation.fontMetrics
        val titleLine = (titleMetrics.descent - titleMetrics.ascent) * 1.03f
        val subLine = (subMetrics.descent - subMetrics.ascent) * 1.08f
        val padTop = 3f * density
        val padBottom = 3f * density
        val innerHeight = (bottom - top) - padTop - padBottom

        // 地点需要的行数：一行放得下就一行；放不下且块够高（≥2 行）就折两行，
        // 实在不行才省略号 —— 地点是「在哪上课」，比课名更不该被截
        val location = first.location?.takeIf { it.isNotBlank() }
        val blockTall = (bottom - top) >= 2f * metrics.rowHeight
        val locLines = when {
            location == null -> 0
            paintLocation.measureText(location) <= maxTextWidth -> 1
            blockTall -> 2
            else -> 1
        }
        val wantSubLines = locLines +
            (if (!first.teacher.isNullOrBlank()) 1 else 0)
        val titleMaxLines = (
            (innerHeight - wantSubLines * subLine) / titleLine
        ).toInt().coerceIn(1, 2)

        // 基线起点：文字顶 = top + padTop
        var baseline = top + padTop - titleMetrics.ascent

        // 课名：按宽度折行；最后一行放不下就省略号收尾
        var text = first.title
        for (line in 0 until titleMaxLines) {
            if (text.isEmpty()) break
            val drawn = if (line == titleMaxLines - 1) {
                // 最后一行：放得下原样，放不下自动加省略号
                TextUtils.ellipsize(
                    text, paintTitle, maxTextWidth, TextUtils.TruncateAt.END
                ).toString()
            } else {
                val fit = paintTitle.breakText(text, true, maxTextWidth, null)
                if (fit <= 0) break
                text.take(fit)
            }
            canvas.drawText(drawn, textLeft, baseline, paintTitle)
            text = text.drop(drawn.length).trimStart()
            baseline += titleLine
        }

        // 地点：按预算折行，完整放得下才画（含下伸部）
        if (location != null) {
            if (locLines == 2) {
                val firstLine = paintLocation.breakText(location, true, maxTextWidth, null)
                if (firstLine > 0 &&
                    baseline + subMetrics.descent <= bottom - padBottom
                ) {
                    canvas.drawText(location.take(firstLine), textLeft, baseline, paintLocation)
                    baseline += subLine
                    val rest = location.drop(firstLine).trimStart()
                    if (rest.isNotEmpty() &&
                        baseline + subMetrics.descent <= bottom - padBottom
                    ) {
                        val secondLine = TextUtils.ellipsize(
                            rest, paintLocation, maxTextWidth, TextUtils.TruncateAt.END
                        ).toString()
                        canvas.drawText(secondLine, textLeft, baseline, paintLocation)
                        baseline += subLine
                    }
                } else if (baseline + subMetrics.descent <= bottom - padBottom) {
                    // 两行预算没成立（极少见：标题吃超了）——退回一行省略号，比不显示强
                    val loc = TextUtils.ellipsize(
                        location, paintLocation, maxTextWidth, TextUtils.TruncateAt.END
                    ).toString()
                    canvas.drawText(loc, textLeft, baseline, paintLocation)
                    baseline += subLine
                }
            } else if (baseline + subMetrics.descent <= bottom - padBottom) {
                val loc = TextUtils.ellipsize(
                    location, paintLocation, maxTextWidth, TextUtils.TruncateAt.END
                ).toString()
                canvas.drawText(loc, textLeft, baseline, paintLocation)
                baseline += subLine
            }
        }

        // 老师：剩余空间完整放得下才画
        if (!first.teacher.isNullOrBlank() &&
            baseline + subMetrics.descent <= bottom - padBottom
        ) {
            val teacher = TextUtils.ellipsize(
                first.teacher, paintLocation, maxTextWidth, TextUtils.TruncateAt.END
            ).toString()
            canvas.drawText(teacher, textLeft, baseline, paintLocation)
        }

        canvas.restore()

        // 合并角标：平行班数量，如「×11」
        if (b.events.size > 1) {
            drawBadge(canvas, "×${b.events.size}", right - 14f * density, top + 14f * density)
        } else if (first.eventType == EventType.EXAM) {
            drawBadge(canvas, "考", right - 12f * density, top + 12f * density)
        }

        // 考试块加一圈描边，一眼区别于普通课
        if (first.eventType == EventType.EXAM) {
            canvas.drawRoundRect(blockRect, radius, radius, paintExamBorder)
        }
    }

    private fun drawBadge(canvas: Canvas, text: String, cx: Float, cy: Float) {
        val r = 9f * density
        paintBadgeBg.color = 0xCC1A1C1E.toInt()
        canvas.drawCircle(cx, cy, r, paintBadgeBg)
        val offset = (paintBadgeText.fontMetrics.descent + paintBadgeText.fontMetrics.ascent) / 2f
        canvas.drawText(text, cx, cy - offset, paintBadgeText)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_UP && blocks.isNotEmpty()) {
            val x = event.x - metrics.timeColWidth
            val y = event.y - metrics.headerHeight
            if (x >= 0 && y >= 0) {
                val day = (x / metrics.dayColWidth).toInt()
                val slot = (y / metrics.rowHeight).toInt()
                if (day in 0 until TimetableMetrics.DAY_COUNT && slot in 0 until periodCount) {
                    val hit = blocks
                        .filter { it.block.dayIndex == day &&
                            it.block.startSlot <= slot && slot <= it.block.endSlot }
                        .flatMap { it.block.events }
                        .distinctBy { it.id }
                    if (hit.isNotEmpty()) {
                        onSlotClick?.invoke(day, slot, hit)
                        performClick()
                        return true
                    }
                }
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
}

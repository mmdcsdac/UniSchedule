package com.unischedule.ui.theme

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import android.widget.LinearLayout
import androidx.appcompat.app.AlertDialog

/**
 * 自研 HSV 取色器。
 *
 * 刻意不引第三方取色库：构建环境离线，而取色器的核心逻辑
 * （色相条 + 饱和度/明度面板 + 拖动取点）不过百来行 ——
 * 引一个依赖反而更难维护。
 *
 * 交互与 PhotoShop 一致：上条选色相，下方方块选饱和度（横）与明度（纵）。
 */
object ColorPickerDialog {

    /**
     * @param initial 初始颜色
     * @param onPicked 点「确定」时回调选中色；取消不回调
     */
    fun show(context: Context, initial: Int, onPicked: (Int) -> Unit) {
        val hueBar = HueBarView(context)
        val svPanel = SvPanelView(context)
        val preview = View(context)

        // 取色器的手感以 HSV 为准（不是 HSL）：V=0 是纯黑，S=0 是纯白
        val hsv = FloatArray(3)
        Color.colorToHSV(initial, hsv)
        hueBar.hue = hsv[0]
        svPanel.hue = hsv[0]
        svPanel.saturation = hsv[1]
        svPanel.value = hsv[2]

        val density = context.resources.displayMetrics.density
        val pad = (20 * density).toInt()

        fun currentColor(): Int =
            Color.HSVToColor(floatArrayOf(hueBar.hue, svPanel.saturation, svPanel.value))

        fun refresh() {
            svPanel.hue = hueBar.hue
            preview.setBackgroundColor(currentColor())
        }
        hueBar.onChanged = { refresh() }
        svPanel.onChanged = { refresh() }

        val container = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, 0)
            addView(
                preview,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, (48 * density).toInt()
                )
            )
            addView(
                hueBar,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, (28 * density).toInt()
                ).apply { topMargin = (16 * density).toInt() }
            )
            addView(
                svPanel,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, (180 * density).toInt()
                ).apply { topMargin = (12 * density).toInt() }
            )
        }
        refresh()

        AlertDialog.Builder(context)
            .setTitle(com.unischedule.R.string.theme_custom_title)
            .setView(container)
            .setPositiveButton(com.unischedule.R.string.action_confirm) { _, _ ->
                onPicked(currentColor())
            }
            .setNegativeButton(com.unischedule.R.string.action_cancel, null)
            .show()
    }
}

/** 色相条：水平渐变 + 可拖动游标 */
private class HueBarView @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null
) : View(context, attrs) {

    var hue: Float = 0f
        set(value) {
            field = value.coerceIn(0f, 360f)
            invalidate()
        }

    var onChanged: (() -> Unit)? = null

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val marker = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 3f * resources.displayMetrics.density
        color = Color.WHITE
    }

    private val rect = RectF()
    private val corner = 6f * resources.displayMetrics.density

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        rect.set(0f, 0f, w.toFloat(), h.toFloat())
        val colors = IntArray(7) { i ->
            Color.HSVToColor(floatArrayOf(i * 60f, 1f, 1f))
        }
        paint.shader = LinearGradient(
            0f, 0f, w.toFloat(), 0f, colors, null, Shader.TileMode.CLAMP
        )
    }

    override fun onDraw(canvas: Canvas) {
        canvas.drawRoundRect(rect, corner, corner, paint)
        val x = (hue / 360f) * width
        canvas.drawLine(x, 0f, x, height.toFloat(), marker)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN ||
            event.actionMasked == MotionEvent.ACTION_MOVE
        ) {
            hue = (event.x / width) * 360f
            onChanged?.invoke()
            return true
        }
        return super.onTouchEvent(event)
    }
}

/** 饱和度（横）× 明度（纵）面板 */
private class SvPanelView @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null
) : View(context, attrs) {

    var hue: Float = 0f
        set(value) {
            field = value
            rebuildShader()
            invalidate()
        }

    var saturation: Float = 1f
        set(value) {
            field = value.coerceIn(0f, 1f)
            invalidate()
        }

    var value: Float = 1f
        set(value) {
            field = value.coerceIn(0f, 1f)
            invalidate()
        }

    var onChanged: (() -> Unit)? = null

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val marker = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 3f * resources.displayMetrics.density
        color = Color.WHITE
    }

    private val rect = RectF()
    private val corner = 6f * resources.displayMetrics.density

    /**
     * 两层叠加：底层是白→纯色相的水平渐变（饱和度），
     * 上层是透明→黑的垂直渐变（明度）。这是 HSV 面板的标准画法。
     */
    private fun rebuildShader() {
        val pure = Color.HSVToColor(floatArrayOf(hue, 1f, 1f))
        val satShader = LinearGradient(
            0f, 0f, width.toFloat(), 0f,
            Color.WHITE, pure, Shader.TileMode.CLAMP
        )
        paint.shader = satShader
    }

    private val valuePaint = Paint(Paint.ANTI_ALIAS_FLAG)

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        rect.set(0f, 0f, w.toFloat(), h.toFloat())
        rebuildShader()
        valuePaint.shader = LinearGradient(
            0f, 0f, 0f, h.toFloat(),
            Color.TRANSPARENT, Color.BLACK, Shader.TileMode.CLAMP
        )
    }

    override fun onDraw(canvas: Canvas) {
        canvas.drawRoundRect(rect, corner, corner, paint)
        canvas.drawRoundRect(rect, corner, corner, valuePaint)
        val x = saturation * width
        val y = (1f - value) * height
        canvas.drawCircle(x, y, 7f * resources.displayMetrics.density, marker)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN ||
            event.actionMasked == MotionEvent.ACTION_MOVE
        ) {
            saturation = event.x / width
            value = 1f - (event.y / height)
            onChanged?.invoke()
            return true
        }
        return super.onTouchEvent(event)
    }
}

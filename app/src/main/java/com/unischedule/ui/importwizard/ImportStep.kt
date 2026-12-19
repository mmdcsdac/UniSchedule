package com.unischedule.ui.importwizard

import android.content.Context
import android.util.AttributeSet
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.unischedule.R

/**
 * 导入向导的四个步骤。
 *
 * 顺序即 [ordinal]，Activity 用它决定「下一步」去哪、以及步骤条的填充位置。
 */
enum class ImportStep(val titleRes: Int, val subtitleRes: Int) {
    PICK_FILE(R.string.step_pick_file, R.string.step_pick_file_hint),
    MAPPING(R.string.step_mapping, R.string.step_mapping_hint),
    PREVIEW(R.string.step_preview, R.string.step_preview_hint),
    RESULT(R.string.step_result, R.string.step_result_hint);

    /** 上一步。第一步没有上一步，返回 null */
    val previous: ImportStep? get() = entries.getOrNull(ordinal - 1)

    /** 下一步。最后一步没有下一步，返回 null */
    val next: ImportStep? get() = entries.getOrNull(ordinal + 1)

    val isLast: Boolean get() = next == null
}

/**
 * 顶部步骤条。
 *
 * 刻意用**代码构建**而不是 XML：四个步骤的圆圈与文字完全同构，
 * 写四份 XML 只会带来「改了一处忘了另一处」的风险。
 *
 * 这里不用 ViewPager2 承载步骤页。向导的页面**不应该能滑动切换** ——
 * 用户滑到一半松手、或者在第 2 步不小心滑到第 3 步，都会让
 * 「上一步/下一步」的按钮状态与当前页对不上。改用 Fragment 显式替换，
 * 页面切换只由按钮驱动，状态永远确定。
 */
class StepIndicatorView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : LinearLayout(context, attrs, defStyleAttr) {

    private val circles = mutableListOf<TextView>()
    private val labels = mutableListOf<TextView>()

    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(0, dp(12), 0, dp(12))

        ImportStep.entries.forEachIndexed { index, step ->
            if (index > 0) addView(makeConnector())
            addView(makeStepColumn(step))
        }
    }

    private fun makeStepColumn(step: ImportStep): LinearLayout =
        LinearLayout(context).apply {
            orientation = VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            layoutParams = LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f)

            val circle = TextView(context).apply {
                text = (step.ordinal + 1).toString()
                gravity = Gravity.CENTER
                setTextColor(ContextCompat.getColor(context, R.color.white))
                textSize = 14f
                layoutParams = LayoutParams(dp(28), dp(28))
            }
            addView(circle)
            circles += circle

            val label = TextView(context).apply {
                text = context.getString(step.titleRes)
                gravity = Gravity.CENTER
                textSize = 11f
                setPadding(0, dp(4), 0, 0)
            }
            addView(label)
            labels += label
        }

    /** 步骤之间的细横线，纯装饰 */
    private fun makeConnector(): android.view.View =
        android.view.View(context).apply {
            layoutParams = LayoutParams(dp(16), dp(2)).apply {
                gravity = Gravity.CENTER_VERTICAL
                bottomMargin = dp(18)
            }
            setBackgroundColor(ContextCompat.getColor(context, R.color.brand_outline))
        }

    /**
     * 更新到当前步骤。
     *
     * 三种视觉状态：
     *  - 已完成（序号 < current）：实心淡色
     *  - 当前（序号 == current）：实心主色
     *  - 未到（序号 > current）：空心描边
     */
    fun render(current: ImportStep) {
        ImportStep.entries.forEachIndexed { index, step ->
            val circle = circles.getOrNull(index) ?: return@forEachIndexed
            val label = labels.getOrNull(index) ?: return@forEachIndexed

            val done = index < current.ordinal
            val active = index == current.ordinal

            circle.setBackgroundResource(
                when {
                    active -> R.drawable.bg_step_circle_active
                    done -> R.drawable.bg_step_circle_done
                    else -> R.drawable.bg_step_circle_todo
                }
            )
            circle.setTextColor(
                ContextCompat.getColor(
                    context,
                    if (active || done) R.color.white else R.color.brand_on_surface_variant
                )
            )
            label.setTextColor(
                ContextCompat.getColor(
                    context,
                    if (active) R.color.brand_primary else R.color.brand_on_surface_variant
                )
            )
            label.text = context.getString(step.titleRes)
        }
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()
}

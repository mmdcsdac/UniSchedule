package com.unischedule.ui.theme

import android.app.Activity
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.view.View
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.RadioButton
import androidx.core.content.ContextCompat
import com.google.android.material.bottomnavigation.BottomNavigationView
import com.google.android.material.button.MaterialButton
import com.google.android.material.floatingactionbutton.FloatingActionButton
import com.google.android.material.progressindicator.LinearProgressIndicator
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.materialswitch.MaterialSwitch
import com.unischedule.R

/**
 * 把用户配色应用到界面上。
 *
 * ## 为什么不用主题 overlay
 *
 * Android 的 `Theme.applyStyle()` 只接受**资源 id**，没法在运行时生成一套
 * 任意颜色的 overlay。要让「自由取色」真正生效，只能程序化着色。
 * 好在需要着色的元素是有限且明确的：工具栏、FAB、底部导航、实心按钮、
 * 进度条、开关，以及两个自绘 View（表头、课表网格）。
 *
 * ## 遍历时机
 *
 * 必须在 `setContentView` **之后**调用 —— 它要遍历已经建好的视图树。
 * 之后动态添加的视图（如设置页代码构建的 CheckBox）不在树上，
 * 由各自页面在构建时直接取 [ThemeStore.accent] 着色。
 */
object ThemeApplier {

    /**
     * @param activity 已 setContentView 的 Activity
     */
    fun apply(activity: Activity) {
        val store = ThemeStore(activity)
        val dark = ThemeStore.isNight(activity)
        val accent = store.accent(activity, dark)
        val root = activity.findViewById<View>(android.R.id.content) ?: return
        tintTree(root, accent)
    }

    /** 供页面代码构建控件时直接取当前强调色 */
    fun accentOf(context: android.content.Context): Int =
        ThemeStore(context).accent(context)

    private fun tintTree(view: View, accent: Int) {
        when (view) {
            is MaterialToolbar -> {
                view.setBackgroundColor(accent)
                view.setTitleTextColor(Color.WHITE)
                // 返回箭头等导航图标在深色强调色上必须是白的
                view.navigationIcon?.let {
                    androidx.core.graphics.drawable.DrawableCompat.setTint(it, Color.WHITE)
                }
            }

            is FloatingActionButton -> {
                view.backgroundTintList = ColorStateList.valueOf(accent)
                view.imageTintList = ColorStateList.valueOf(Color.WHITE)
            }

            is BottomNavigationView -> {
                val unchecked = ContextCompat.getColor(view.context, R.color.brand_on_surface_variant)
                view.itemIconTintList = checkedStateList(accent, unchecked)
                view.itemTextColor = checkedStateList(accent, unchecked)
                view.itemActiveIndicatorColor = ColorStateList.valueOf(
                    withAlpha(accent, 0.16f)
                )
            }

            is MaterialButton -> {
                // 只染「实心」按钮：TextButton / OutlinedButton 的背景是透明的，
                // 给它们上色会变成一整块色块，与设计意图相反
                val current = view.backgroundTintList?.defaultColor
                if (current != null && Color.alpha(current) > 0) {
                    view.backgroundTintList = ColorStateList.valueOf(accent)
                    view.setTextColor(Color.WHITE)
                    view.icon?.let {
                        androidx.core.graphics.drawable.DrawableCompat.setTint(it, Color.WHITE)
                    }
                }
            }

            is MaterialSwitch -> {
                view.thumbTintList = checkedStateList(accent, Color.LTGRAY)
                view.trackTintList = checkedStateList(withAlpha(accent, 0.5f), Color.LTGRAY)
            }

            is CheckBox, is RadioButton -> {
                (view as android.widget.CompoundButton).buttonTintList =
                    checkedStateList(accent, Color.LTGRAY)
            }

            is LinearProgressIndicator -> {
                view.setIndicatorColor(accent)
            }

            // 自绘 View 不读主题属性，强调色要显式传进去
            is com.unischedule.ui.timetable.WeekHeaderView -> view.setAccentColor(accent)

            // 旧式 ProgressBar 在提醒/导入页出现过
            is android.widget.ProgressBar -> {
                view.indeterminateTintList = ColorStateList.valueOf(accent)
            }
        }

        if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                tintTree(view.getChildAt(i), accent)
            }
        }
    }

    private fun checkedStateList(checked: Int, unchecked: Int): ColorStateList =
        ColorStateList(
            arrayOf(
                intArrayOf(android.R.attr.state_checked),
                intArrayOf(-android.R.attr.state_checked)
            ),
            intArrayOf(checked, unchecked)
        )

    private fun withAlpha(color: Int, alpha: Float): Int =
        (color and 0x00FFFFFF) or ((alpha.coerceIn(0f, 1f) * 255).toInt() shl 24)
}

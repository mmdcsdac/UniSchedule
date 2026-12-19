package com.unischedule.ui.importwizard

import android.content.Context
import android.util.AttributeSet
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.google.android.material.button.MaterialButton
import com.unischedule.R

/**
 * 向导的「进行中 / 出错」状态页。
 *
 * 刻意做成**占满内容区的一等状态**，而不是转圈的遮罩层或弹窗：
 *  - 遮罩层：解析几百行 xlsx 要几秒，期间用户能点到底下的控件，
 *    点了「下一步」而数据还没准备好，就会出现状态错乱。
 *  - 弹窗：错误弹窗被随手关掉后，底下是一片空白，用户不知道该干嘛。
 *
 * 出错时保留 [detail]（异常的 message）默认收起 —— 普通用户看不懂
 * 「java.io.FileNotFoundException」，但反馈问题时它是最有用的信息。
 */
class WizardStatusView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : LinearLayout(context, attrs, defStyleAttr) {

    private val progress = ProgressBar(context).apply {
        layoutParams = LayoutParams(dp(40), dp(40))
    }

    private val title = TextView(context).apply {
        gravity = Gravity.CENTER
        textSize = 16f
        setTextColor(ContextCompat.getColor(context, R.color.brand_on_surface))
        setPadding(0, dp(16), 0, 0)
    }

    private val detail = TextView(context).apply {
        gravity = Gravity.CENTER
        textSize = 12f
        setTextColor(ContextCompat.getColor(context, R.color.brand_on_surface_variant))
        setPadding(dp(24), dp(8), dp(24), 0)
        visibility = GONE
    }

    private val retry = MaterialButton(context).apply {
        text = context.getString(R.string.action_retry)
        visibility = GONE
        layoutParams = LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT)
            .apply { topMargin = dp(16) }
    }

    init {
        orientation = VERTICAL
        gravity = Gravity.CENTER
        visibility = GONE
        addView(progress)
        addView(title)
        addView(detail)
        addView(retry)

        // 长按展开技术详情：普通用户不会去长按，需要反馈问题的人一按就有。
        // 比放一个「查看详情」按钮更省地方，也不会诱导用户去点。
        setOnLongClickListener {
            toggleDetail()
            true
        }
    }

    fun showLoading(message: String) {
        progress.visibility = VISIBLE
        title.text = message
        detail.visibility = GONE
        retry.visibility = GONE
        visibility = VISIBLE
    }

    /**
     * [onRetry] 为 null 时不显示重试按钮 —— 比如「文件已失效」，
     * 重试多少次都一样，此刻该做的是回第一步重新选文件。
     */
    fun showError(message: String, detailText: String?, onRetry: (() -> Unit)?) {
        progress.visibility = GONE
        title.text = message
        detail.text = detailText
        detail.visibility = if (detailText.isNullOrBlank()) GONE else VISIBLE
        retry.visibility = if (onRetry == null) GONE else VISIBLE
        retry.setOnClickListener { onRetry?.invoke() }
        visibility = VISIBLE
    }

    /** 让调用方在事后收回重试按钮（如文件源已失效，重试无意义）*/
    fun hideRetry() {
        retry.visibility = GONE
    }

    /** 详情默认收起，长按展开 —— 需要它的人自然会来找 */
    fun toggleDetail() {
        if (detail.text.isNullOrBlank()) return
        detail.visibility = if (detail.visibility == VISIBLE) GONE else VISIBLE
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()
}

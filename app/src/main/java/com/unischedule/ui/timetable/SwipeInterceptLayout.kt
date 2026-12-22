package com.unischedule.ui.timetable

import android.animation.TimeInterpolator
import android.content.Context
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.animation.DecelerateInterpolator
import android.widget.LinearLayout
import kotlin.math.abs

/**
 * 只拦截**横向滑动**的容器，并把内容整块平滑平移后切周。
 *
 * ## 为什么不用「滑动超过 72dp 立刻切周」
 *
 * 旧实现松手就换数据，没有过渡，视觉上像闪了一下。现在手指拖动时内容
 * 跟着手指平移（带阻尼），松手达阈值后：旧页滑出 → 回调切周 → 新页从另一侧滑入，
 * 整块课表 UI 连续移动，观感接近 ViewPager 的整页切换。
 *
 * ## 为什么不用 GestureDetector
 *
 * 只用位移判方向就够了，而 `GestureDetector.SimpleOnGestureListener.onFling`
 * 的参数空值标注在各 API 版本间不一致，覆写签名容易踩坑（试过，编译不过）。
 *
 * ## 纵向滚动共存
 *
 * 手指按下时先不拦；等到移动距离超过 touchSlop、**且横向明显大于纵向**时
 * 才宣布「这是横滑」，从子 View 手里接管；否则一路放行，纵向滚动照常。
 */
class SwipeInterceptLayout @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : LinearLayout(context, attrs, defStyleAttr) {

    /** 左滑（手指从右往左）后的切周回调 */
    var onSwipeLeft: (() -> Unit)? = null

    /** 右滑（手指从左往右）后的切周回调 */
    var onSwipeRight: (() -> Unit)? = null

    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop

    /** 判定为翻页的横向位移（约 72dp，一次正常的滑动） */
    private val swipeThreshold = 72f * resources.displayMetrics.density

    /** 拖动时的阻尼系数：手指移 100px，内容移 75px */
    private val dragDamping = 0.75f

    private val interpolator: TimeInterpolator = DecelerateInterpolator()

    private var slideTarget: View? = null
    private var animating = false

    private var downX = 0f
    private var downY = 0f
    private var downTime = 0L
    private var horizontalDecided = false
    private var isHorizontal = false

    /** 指定要跟着手指平移的内容 View（通常是表头+网格的容器，导航条保持固定） */
    fun setSlideTarget(view: View?) {
        slideTarget = view
    }

    /** 供「上一周 / 下一周」按钮调用，让按钮切周也走同一套平滑动画 */
    fun animateSwitch(toLeft: Boolean, onSwitched: () -> Unit) {
        if (animating) return
        runSwitch(toLeft, onSwitched)
    }

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        if (animating) return true
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = ev.x
                downY = ev.y
                downTime = ev.eventTime
                horizontalDecided = false
                isHorizontal = false
            }

            MotionEvent.ACTION_MOVE -> {
                if (!horizontalDecided) {
                    val dx = abs(ev.x - downX)
                    val dy = abs(ev.y - downY)
                    if (dx > touchSlop) {
                        // 横向明显占优才算横滑；否则交给子 View 纵向滚
                        isHorizontal = dx > dy * 1.5f
                        horizontalDecided = true
                    }
                }
                if (isHorizontal) return true
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                horizontalDecided = false
                isHorizontal = false
            }
        }
        return false
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = event.x
                downY = event.y
                downTime = event.eventTime
                return true
            }

            MotionEvent.ACTION_MOVE -> {
                if (isHorizontal) {
                    val dx = event.x - downX
                    // 跟上手指，但限制在屏宽以内，避免拖出空白
                    val limit = (slideTarget?.width ?: width).toFloat() * 0.9f
                    slideTarget?.translationX = (dx * dragDamping).coerceIn(-limit, limit)
                }
                return true
            }

            MotionEvent.ACTION_UP -> {
                val dx = event.x - downX
                val elapsed = (event.eventTime - downTime).coerceAtLeast(1L)
                val fastFling = abs(dx) > touchSlop * 2 && abs(dx) * 1000f / elapsed > 0.45f
                val shouldSwitch = isHorizontal && (abs(dx) >= swipeThreshold || fastFling)
                if (shouldSwitch) {
                    val toLeft = dx < 0
                    runSwitch(toLeft) {
                        if (toLeft) onSwipeLeft?.invoke() else onSwipeRight?.invoke()
                    }
                } else {
                    rebound()
                }
                isHorizontal = false
                horizontalDecided = false
                return true
            }

            MotionEvent.ACTION_CANCEL -> {
                rebound()
                isHorizontal = false
                horizontalDecided = false
                return true
            }
        }
        return true
    }

    /** 旧页滑出 → 执行切周 → 新页从另一侧滑入 */
    private fun runSwitch(toLeft: Boolean, onSwitched: () -> Unit) {
        val target = slideTarget
        if (target == null) {
            onSwitched()
            return
        }
        animating = true
        target.animate().cancel()
        val distance = (target.width.takeIf { it > 0 } ?: width).toFloat().coerceAtLeast(1f)
        val outX = if (toLeft) -distance else distance
        target.animate()
            .translationX(outX)
            .setDuration(160)
            .setInterpolator(interpolator)
            .withEndAction {
                onSwitched()
                // 数据已换成新周：从反方向滑入到位
                target.translationX = -outX
                target.animate()
                    .translationX(0f)
                    .setDuration(190)
                    .setInterpolator(interpolator)
                    .withEndAction { animating = false }
                    .start()
            }
            .start()
    }

    /** 未达阈值：平滑弹回原位 */
    private fun rebound() {
        val target = slideTarget ?: return
        target.animate().cancel()
        target.animate()
            .translationX(0f)
            .setDuration(150)
            .setInterpolator(interpolator)
            .withEndAction { animating = false }
            .start()
    }
}

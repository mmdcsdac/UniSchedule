package com.unischedule.ui.timetable

import android.content.Context
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.widget.LinearLayout
import kotlin.math.abs

/**
 * 只拦截**横向滑动**的容器。
 *
 * ## 为什么不能直接用 setOnTouchListener
 *
 * `View.dispatchTouchEvent` 会先问 OnTouchListener；它一旦返回 true，
 * 事件就被消费，子 View（纵向滚动的 ScrollView、课表网格）再也收不到 ——
 * 结果是「能翻周了，但课表滚不动了」。
 *
 * ## 正确做法：在 onInterceptTouchEvent 里**有选择地**拦截
 *
 * 手指按下时先不拦；等到移动距离超过 touchSlop、**且横向明显大于纵向**时
 * 才宣布「这是横滑」，从子 View 手里接管；否则一路放行，纵向滚动照常。
 * 这是「横滑翻页 + 纵向滚动」共存的唯一可靠写法。
 *
 * ## 为什么不用 GestureDetector
 *
 * 只用位移判方向就够了，而 `GestureDetector.SimpleOnGestureListener.onFling`
 * 的参数空值标注在各 API 版本间不一致，覆写签名容易踩坑（试过，编译不过）。
 * 少一个依赖，逻辑也更好读。
 */
class SwipeInterceptLayout @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : LinearLayout(context, attrs, defStyleAttr) {

    /** 左滑（手指从右往左）*/
    var onSwipeLeft: (() -> Unit)? = null

    /** 右滑（手指从左往右）*/
    var onSwipeRight: (() -> Unit)? = null

    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop

    /** 判定为翻页的横向位移（约 72dp，一次正常的滑动） */
    private val swipeThreshold = 72f * resources.displayMetrics.density

    private var downX = 0f
    private var downY = 0f
    private var horizontalDecided = false
    private var isHorizontal = false

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = ev.x
                downY = ev.y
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
            MotionEvent.ACTION_UP -> {
                val dx = event.x - downX
                if (isHorizontal && abs(dx) >= swipeThreshold) {
                    if (dx < 0) onSwipeLeft?.invoke() else onSwipeRight?.invoke()
                }
                isHorizontal = false
                horizontalDecided = false
                return true
            }

            MotionEvent.ACTION_CANCEL -> {
                isHorizontal = false
                horizontalDecided = false
                return true
            }
        }
        return true
    }
}

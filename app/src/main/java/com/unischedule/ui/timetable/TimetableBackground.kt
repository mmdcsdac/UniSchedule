package com.unischedule.ui.timetable

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.net.Uri
import java.io.File

/**
 * 课表底色的持久化。
 *
 * 三种模式：跟随主题（默认）/ 纯色 / 图片。
 * 图片存 SAF 的 Uri 字符串 —— 选图时已经 takePersistableUriPermission，
 * 重启后仍然可读（不能存路径，分区存储下路径会失效）。
 */
class TimetableBackgroundStore(context: Context) {

    private val prefs = context.applicationContext
        .getSharedPreferences("timetable_background", Context.MODE_PRIVATE)

    enum class Mode { THEME, SOLID, IMAGE }

    var mode: Mode
        get() = runCatching {
            Mode.valueOf(prefs.getString(KEY_MODE, null) ?: Mode.THEME.name)
        }.getOrDefault(Mode.THEME)
        set(value) = prefs.edit().putString(KEY_MODE, value.name).apply()

    /** 自定义纯色（ARGB）。未设置返回 null */
    var solidColor: Int?
        get() = prefs.getInt(KEY_COLOR, 0).takeIf { it != 0 }
        set(value) = prefs.edit().putInt(KEY_COLOR, value ?: 0).apply()

    /** 底图 Uri 字符串 */
    var imageUri: String?
        get() = prefs.getString(KEY_IMAGE, null)?.takeIf { it.isNotBlank() }
        set(value) = prefs.edit().putString(KEY_IMAGE, value).apply()

    /** 表头（日期/周数那一行）背景色。null = 跟随主题 */
    var headerColor: Int?
        get() = prefs.getInt(KEY_HEADER, 0).takeIf { it != 0 }
        set(value) = prefs.edit().putInt(KEY_HEADER, value ?: 0).apply()

    /** 表格分割线颜色。null = 跟随主题 */
    var gridLineColor: Int?
        get() = prefs.getInt(KEY_GRID, 0).takeIf { it != 0 }
        set(value) = prefs.edit().putInt(KEY_GRID, value ?: 0).apply()

    private companion object {
        const val KEY_MODE = "mode"
        const val KEY_COLOR = "solid_color"
        const val KEY_IMAGE = "image_uri"
        const val KEY_HEADER = "header_color"
        const val KEY_GRID = "grid_line_color"
    }
}

/**
 * 把用户设的底色/底图画到课表上。
 *
 * ## 为什么图片要盖一层半透明蒙版
 *
 * 课表上的文字（课名、地点）是深色或浅色的纯色，直接压在照片上多半看不清。
 * 蒙版把图片压暗/压亮到一个可读的区间，同时保留图片的观感。
 * 蒙版颜色跟着明暗模式走：浅色模式压白，深色模式压黑。
 *
 * ## 位图缓存
 *
 * 解码一次就缓存住 —— onDraw 每帧都解码会让滚动卡成幻灯片。
 * 缓存按 Uri 失效：换图或清除时自动重解。
 */
object TimetableBackgroundPainter {

    private var cachedUri: String? = null
    private var cachedBitmap: Bitmap? = null

    private val bitmapPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val solidPaint = Paint()
    private val scrimPaint = Paint()
    private val srcRect = Rect()
    private val dstRect = RectF()

    /** 图片上覆盖的蒙版强度 */
    private const val SCRIM_ALPHA_LIGHT = 0.62f
    private const val SCRIM_ALPHA_DARK = 0.55f

    /**
     * 画背景。返回 true 表示画了自定义背景（纯色或图片），
     * false 表示让调用方按主题默认处理。
     */
    fun draw(
        canvas: Canvas,
        context: Context,
        store: TimetableBackgroundStore,
        width: Float,
        height: Float,
        nightMode: Boolean
    ): Boolean {
        when (store.mode) {
            TimetableBackgroundStore.Mode.SOLID -> {
                val color = store.solidColor ?: return false
                solidPaint.color = color
                canvas.drawRect(0f, 0f, width, height, solidPaint)
                return true
            }

            TimetableBackgroundStore.Mode.IMAGE -> {
                val uri = store.imageUri ?: return false
                val bitmap = loadBitmap(context, uri) ?: return false
                drawCenterCrop(canvas, bitmap, width, height)
                scrimPaint.color = if (nightMode) {
                    Color.argb((SCRIM_ALPHA_DARK * 255).toInt(), 0, 0, 0)
                } else {
                    Color.argb((SCRIM_ALPHA_LIGHT * 255).toInt(), 255, 255, 255)
                }
                canvas.drawRect(0f, 0f, width, height, scrimPaint)
                return true
            }

            TimetableBackgroundStore.Mode.THEME -> return false
        }
    }

    /** 居中裁剪铺满：等比缩放后取中间，不拉伸变形 */
    private fun drawCenterCrop(canvas: Canvas, bitmap: Bitmap, width: Float, height: Float) {
        if (width <= 0f || height <= 0f) return
        val scale = maxOf(width / bitmap.width, height / bitmap.height)
        val visibleW = (width / scale).toInt().coerceAtMost(bitmap.width)
        val visibleH = (height / scale).toInt().coerceAtMost(bitmap.height)
        val left = (bitmap.width - visibleW) / 2
        val top = (bitmap.height - visibleH) / 2
        srcRect.set(left, top, left + visibleW, top + visibleH)
        dstRect.set(0f, 0f, width, height)
        canvas.drawBitmap(bitmap, srcRect, dstRect, bitmapPaint)
    }

    private fun loadBitmap(context: Context, uriString: String): Bitmap? {
        cachedBitmap?.let { if (cachedUri == uriString) return it }

        val bitmap = runCatching {
            // 先只读尺寸，按屏幕大小做采样解码 —— 直接解原图，
            // 一张 4000×3000 的照片会吃掉上百 MB 内存
            val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            context.contentResolver.openInputStream(Uri.parse(uriString))?.use {
                BitmapFactory.decodeStream(it, null, options)
            }
            val sample = calculateSample(options.outWidth, options.outHeight)
            val decodeOptions = BitmapFactory.Options().apply { inSampleSize = sample }
            context.contentResolver.openInputStream(Uri.parse(uriString))?.use {
                BitmapFactory.decodeStream(it, null, decodeOptions)
            }
        }.getOrNull()

        // 文件被删/权限失效时清掉缓存，下次重新尝试
        cachedUri = uriString
        cachedBitmap = bitmap
        return bitmap
    }

    private fun calculateSample(width: Int, height: Int): Int {
        var sample = 1
        val maxDimension = maxOf(width, height)
        while (maxDimension / sample > 2048) sample *= 2
        return sample
    }

    /** 用户在设置页换图/清除后调用，让缓存失效 */
    fun invalidate() {
        cachedUri = null
        cachedBitmap = null
    }

    /** 供设置页判断「这张图还在不在」（权限失效时提示用户重选） */
    fun canRead(context: Context, uriString: String): Boolean =
        runCatching {
            context.contentResolver.openInputStream(Uri.parse(uriString))?.use { true } ?: false
        }.getOrDefault(false)

    /** 图标/预览用：把 Uri 显示名取出来 */
    fun displayName(context: Context, uriString: String): String? = runCatching {
        context.contentResolver.query(Uri.parse(uriString), null, null, null, null)?.use { c ->
            val idx = c.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
            if (idx >= 0 && c.moveToFirst()) c.getString(idx) else null
        } ?: File(uriString).name
    }.getOrNull()
}

package com.unischedule.ui.theme

import androidx.annotation.StringRes
import com.unischedule.R

/**
 * 主题配色预设。
 *
 * 每个预设给出**浅色**与**深色**两套强调色（accent）。深色模式不能直接复用
 * 浅色的饱和色 —— 深底上会刺眼，所以单独调过（提亮 + 略降饱和）。
 *
 * 派生色（primaryDark / container / onContainer）由 [derive] 从 accent 算出，
 * 不逐个手写 —— 手写 8×4 个颜色既易错又难维护，而 HSL 换算是确定性的。
 */
enum class ThemePreset(
    val id: String,
    @StringRes val labelRes: Int,
    val lightAccent: Int,
    val darkAccent: Int
) {
    BLUE("blue", R.string.theme_blue, 0xFF3D5AFE.toInt(), 0xFF8C9EFF.toInt()),
    INDIGO("indigo", R.string.theme_indigo, 0xFF5C6BC0.toInt(), 0xFF9FA8DA.toInt()),
    TEAL("teal", R.string.theme_teal, 0xFF00897B.toInt(), 0xFF4DB6AC.toInt()),
    GREEN("green", R.string.theme_green, 0xFF2E7D32.toInt(), 0xFF81C784.toInt()),
    ORANGE("orange", R.string.theme_orange, 0xFFE65100.toInt(), 0xFFFFB74D.toInt()),
    RED("red", R.string.theme_red, 0xFFC62828.toInt(), 0xFFEF9A9A.toInt()),
    PURPLE("purple", R.string.theme_purple, 0xFF7B1FA2.toInt(), 0xFFCE93D8.toInt()),
    PINK("pink", R.string.theme_pink, 0xFFC2185B.toInt(), 0xFFF48FB1.toInt());

    /** 该预设在当前明暗模式下应使用的强调色 */
    fun accent(dark: Boolean): Int = if (dark) darkAccent else lightAccent

    companion object {
        /** 自定义配色的 id。存 SharedPreferences 用，不在此枚举里 */
        const val CUSTOM_ID = "custom"

        fun fromId(id: String?): ThemePreset? = entries.firstOrNull { it.id == id }
    }
}

/**
 * 由强调色派生出主题所需的其余颜色。
 *
 * **纯 Kotlin，不用 android.graphics.ColorUtils** —— 后者在 JVM 单测里
 * 只会返回默认值（项目开了 `isReturnDefaultValues`），等于这段逻辑完全没法测。
 * 自己写 RGB↔HSL 转换三十行，换来的是「配色算法有测试兜底」，
 * 而这个算法正是出过 bug 的地方（深色模式下把颜色提亮成纯白）。
 */
object AccentDerivation {

    /** 加深：用于状态栏 / 按下态 */
    fun darken(color: Int, amount: Float = 0.18f): Int =
        shiftLightness(color, -amount)

    /**
     * 「容器色」：浅色模式下是强调色的极浅版本（卡片/标签底色），
     * 深色模式下是极深版本。Material 3 的 tonal palette 思想，
     * 这里用 HSL 明度偏移近似 —— 够用且无需引入调色板库。
     */
    fun container(color: Int, dark: Boolean): Int =
        if (dark) shiftLightness(color, -0.55f) else shiftLightness(color, 0.72f)

    /** 容器上的文字色：浅容器配深字，深容器配浅字 */
    fun onContainer(color: Int, dark: Boolean): Int =
        if (dark) shiftLightness(color, 0.55f) else shiftLightness(color, -0.35f)

    /**
     * 自定义色在**深色模式**下的版本。
     *
     * 不能简单地「提亮一大截」—— 实测把明度直接 +0.55 会把任意颜色顶到
     * 纯白（用户明明选了青色，界面却变成白色）。正确做法是把明度**夹到一个
     * 区间**：够亮以保证深底上的可读性，又不至于亮到丢掉色相。
     * 同时略降饱和：高饱和色在深底上刺眼。
     */
    fun forDarkMode(color: Int): Int {
        val hsl = toHsl(color)
        return fromHsl(
            h = hsl[0],
            s = (hsl[1] * 0.85f).coerceAtMost(0.90f),
            l = hsl[2].coerceIn(0.62f, 0.80f),
            alpha = (color ushr 24) and 0xFF
        )
    }

    /** 按 [amount]（-1..1）平移 HSL 明度 */
    private fun shiftLightness(color: Int, amount: Float): Int {
        val hsl = toHsl(color)
        return fromHsl(
            h = hsl[0],
            s = hsl[1],
            l = (hsl[2] + amount).coerceIn(0f, 1f),
            alpha = (color ushr 24) and 0xFF
        )
    }

    // ---------------- RGB ↔ HSL（纯 Kotlin） ----------------

    /** @return [h(0..360), s(0..1), l(0..1)] */
    fun toHsl(color: Int): FloatArray {
        val r = ((color shr 16) and 0xFF) / 255f
        val g = ((color shr 8) and 0xFF) / 255f
        val b = (color and 0xFF) / 255f
        val max = maxOf(r, g, b)
        val min = minOf(r, g, b)
        val l = (max + min) / 2f
        if (max == min) return floatArrayOf(0f, 0f, l)

        val d = max - min
        val s = if (l > 0.5f) d / (2f - max - min) else d / (max + min)
        val h = when (max) {
            r -> ((g - b) / d + (if (g < b) 6f else 0f))
            g -> ((b - r) / d + 2f)
            else -> ((r - g) / d + 4f)
        } * 60f
        return floatArrayOf(h, s, l)
    }

    /** @param h 0..360, s 0..1, l 0..1 */
    fun fromHsl(h: Float, s: Float, l: Float, alpha: Int = 0xFF): Int {
        if (s <= 0f) {
            val v = (l * 255f).toInt().coerceIn(0, 255)
            return (alpha shl 24) or (v shl 16) or (v shl 8) or v
        }
        val q = if (l < 0.5f) l * (1f + s) else l + s - l * s
        val p = 2f * l - q
        val hk = h / 360f
        val r = hueToRgb(p, q, hk + 1f / 3f)
        val g = hueToRgb(p, q, hk)
        val b = hueToRgb(p, q, hk - 1f / 3f)
        return (alpha shl 24) or
            ((r * 255f).toInt().coerceIn(0, 255) shl 16) or
            ((g * 255f).toInt().coerceIn(0, 255) shl 8) or
            (b * 255f).toInt().coerceIn(0, 255)
    }

    private fun hueToRgb(p: Float, q: Float, tRaw: Float): Float {
        var t = tRaw
        if (t < 0f) t += 1f
        if (t > 1f) t -= 1f
        return when {
            t < 1f / 6f -> p + (q - p) * 6f * t
            t < 1f / 2f -> q
            t < 2f / 3f -> p + (q - p) * (2f / 3f - t) * 6f
            else -> p
        }
    }
}

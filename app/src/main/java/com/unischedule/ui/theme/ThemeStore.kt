package com.unischedule.ui.theme

import android.content.Context
import android.content.res.Configuration

/**
 * 主题配色的持久化与解析。
 *
 * 只存「选了哪个预设」或「自定义色是多少」，派生色由 [AccentDerivation] 现算。
 */
class ThemeStore(context: Context) {

    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    /** 当前预设。返回 null 表示用的是自定义色 */
    var preset: ThemePreset?
        get() = ThemePreset.fromId(prefs.getString(KEY_PRESET, null))
        set(value) = prefs.edit()
            .putString(KEY_PRESET, value?.id)
            // 选预设即放弃自定义色，避免两处状态打架
            .remove(KEY_CUSTOM)
            .apply()

    /** 自定义强调色（浅色模式用）。未设置时返回 null */
    var customColor: Int?
        get() = prefs.getInt(KEY_CUSTOM, 0).takeIf { it != 0 }
        set(value) = prefs.edit()
            .putInt(KEY_CUSTOM, value ?: 0)
            .putString(KEY_PRESET, if (value != null) ThemePreset.CUSTOM_ID else null)
            .apply()

    /** 深色模式下自定义色单独存一份（用户可能分别调过） */
    var customColorDark: Int?
        get() = prefs.getInt(KEY_CUSTOM_DARK, 0).takeIf { it != 0 }
        set(value) = prefs.edit().putInt(KEY_CUSTOM_DARK, value ?: 0).apply()

    /**
     * 当前应使用的强调色。
     *
     * 自定义色在深色模式下若用户没单独设置，就按 HSL 提亮自动生成 ——
     * 直接用浅色的饱和色在深底上会刺眼。
     */
    fun accent(context: Context, dark: Boolean = isNight(context)): Int {
        val custom = customColor
        if (custom != null) {
            // 深色模式下用「夹到合适明度区间」的版本，而不是直接提亮一大截 ——
            // 后者会把颜色顶成纯白（真机踩过）
            return if (!dark) custom else (customColorDark ?: AccentDerivation.forDarkMode(custom))
        }
        return (preset ?: ThemePreset.BLUE).accent(dark)
    }

    companion object {
        private const val PREFS_NAME = "theme_settings"
        private const val KEY_PRESET = "preset"
        private const val KEY_CUSTOM = "custom_color"
        private const val KEY_CUSTOM_DARK = "custom_color_dark"

        fun isNight(context: Context): Boolean =
            (context.resources.configuration.uiMode and
                Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
    }
}

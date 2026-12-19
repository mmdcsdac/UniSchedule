package com.unischedule.ui.timetable

/**
 * 课程块配色：按课程名 hash 取色。
 *
 * 底色全部是浅色粉彩，前景是同一色相的深色 —— 保证白字黑字之外，
 * 浅底深字在任何课程名上都可读。深色模式（Phase 8）会换一张同构的暗色表。
 *
 * 刻意不用 Android 资源：自定义 View 的 onDraw 里查资源要绕 Context，
 * 而颜色表是纯数据，直接放代码里反而最直白。
 */
object CoursePalette {

    /** 底色（背景）+ 前景（文字）成对出现 */
    data class Entry(val background: Int, val foreground: Int)

    private val PALETTE = listOf(
        Entry(0xFFE3F2FD.toInt(), 0xFF1565C0.toInt()), // 蓝
        Entry(0xFFFFF3E0.toInt(), 0xFFE65100.toInt()), // 橙
        Entry(0xFFE8F5E9.toInt(), 0xFF2E7D32.toInt()), // 绿
        Entry(0xFFFCE4EC.toInt(), 0xFFC2185B.toInt()), // 粉
        Entry(0xFFF3E5F5.toInt(), 0xFF7B1FA2.toInt()), // 紫
        Entry(0xFFE0F7FA.toInt(), 0xFF00838F.toInt()), // 青
        Entry(0xFFFFF8E1.toInt(), 0xFFF57F17.toInt()), // 黄
        Entry(0xFFEFEBE9.toInt(), 0xFF5D4037.toInt()), // 棕
        Entry(0xFFE8EAF6.toInt(), 0xFF3949AB.toInt()), // 靛
        Entry(0xFFFBE9E7.toInt(), 0xFFD84315.toInt()), // 深橙
        Entry(0xFFE0F2F1.toInt(), 0xFF00695C.toInt()), // 青绿
        Entry(0xFFF1F8E9.toInt(), 0xFF558B2F.toInt())  // 浅绿
    )

    /**
     * 深色模式的同构表：浅色表直接搬到深底上会刺眼，
     * 底色换成同色相的深色调、前景换成浅色调。
     */
    private val PALETTE_DARK = listOf(
        Entry(0xFF24304F.toInt(), 0xFFB9C9F5.toInt()), // 蓝
        Entry(0xFF4A2E12.toInt(), 0xFFF5C58F.toInt()), // 橙
        Entry(0xFF1E3B2A.toInt(), 0xFFA5D9B5.toInt()), // 绿
        Entry(0xFF4A1F2E.toInt(), 0xFFF0A3BA.toInt()), // 粉
        Entry(0xFF3A2350.toInt(), 0xFFD2B3E8.toInt()), // 紫
        Entry(0xFF17404A.toInt(), 0xFF9BDCE8.toInt()), // 青
        Entry(0xFF4A4210.toInt(), 0xFFE8DC8F.toInt()), // 黄
        Entry(0xFF3E312B.toInt(), 0xFFD5BCAE.toInt()), // 棕
        Entry(0xFF27305E.toInt(), 0xFFAEBCF0.toInt()), // 靛
        Entry(0xFF4A2617.toInt(), 0xFFF0B49C.toInt()), // 深橙
        Entry(0xFF1B3D3A.toInt(), 0xFFA0D9D2.toInt()), // 青绿
        Entry(0xFF2E3F1E.toInt(), 0xFFBBD9A0.toInt())  // 浅绿
    )

    /** 按课程名稳定取色：同一门课永远同一个颜色（明暗两套表同 index，切换不跳色） */
    fun forTitle(title: String, dark: Boolean = false): Entry {
        val table = if (dark) PALETTE_DARK else PALETTE
        return table[(title.hashCode() and Int.MAX_VALUE) % table.size]
    }

    /** 用户自定义颜色（color_override）：深色就用白字，浅色用深字 */
    fun forOverride(color: Int): Entry {
        // 按亮度（NTSC 加权）挑前景色
        val r = (color shr 16) and 0xFF
        val g = (color shr 8) and 0xFF
        val b = color and 0xFF
        val luminance = (299 * r + 587 * g + 114 * b) / 1000
        return Entry(color, if (luminance > 140) 0xFF1A1C1E.toInt() else 0xFFFFFFFF.toInt())
    }
}

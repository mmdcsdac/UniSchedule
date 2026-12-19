package com.unischedule.ui.theme

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 配色派生逻辑。
 *
 * 锁住的是一个真机踩过的坑：深色模式下把自定义色**直接提亮一大截**
 * （明度 +0.55）会把任意颜色顶成纯白 —— 用户选了青色，界面变成白色。
 */
class AccentDerivationTest {

    // 用被测对象自己的转换读回 HSL —— 它与生产代码是同一套实现，
    // 所以断言的是「派生结果」，而不是「另一套颜色库怎么看」
    private fun lightness(color: Int): Float = AccentDerivation.toHsl(color)[2]

    private fun saturation(color: Int): Float = AccentDerivation.toHsl(color)[1]

    @Test
    fun `深色模式不把中间调颜色顶成纯白`() {
        // 一个中等明度的青色 —— 之前会被提亮成 #FFFFFF
        val cyan = 0xFF00BFA5.toInt()
        val dark = AccentDerivation.forDarkMode(cyan)
        assertTrue(
            "深色变体不该是纯白（实际明度 ${lightness(dark)}）",
            lightness(dark) < 0.95f
        )
        assertTrue("仍应保留可辨识的色相（饱和度不该归零）", saturation(dark) > 0.2f)
    }

    @Test
    fun `深色模式把暗色提亮到可见区间`() {
        val veryDark = 0xFF102A43.toInt() // 很暗的蓝
        val dark = AccentDerivation.forDarkMode(veryDark)
        assertTrue("深底上要够亮才看得清", lightness(dark) >= 0.60f)
    }

    @Test
    fun `已经很亮的颜色不会被继续提亮`() {
        val light = 0xFFE3F2FD.toInt() // 极浅的蓝
        val dark = AccentDerivation.forDarkMode(light)
        assertTrue("明度被夹在上限内", lightness(dark) <= 0.85f)
    }

    @Test
    fun `多重提亮也不会溢出成白`() {
        // 任取一批颜色，深色变体的明度都必须落在设计区间里
        val samples = intArrayOf(
            0xFF3D5AFE.toInt(), 0xFFE65100.toInt(), 0xFF2E7D32.toInt(),
            0xFFC2185B.toInt(), 0xFF000000.toInt(), 0xFFFFFFFF.toInt(),
            0xFFFF0000.toInt(), 0xFF7B1FA2.toInt()
        )
        samples.forEach { color ->
            val dark = AccentDerivation.forDarkMode(color)
            val l = lightness(dark)
            assertTrue(
                "颜色 ${Integer.toHexString(color)} 的深色变体明度 $l 越界",
                l in 0.60f..0.85f
            )
        }
    }

    @Test
    fun `容器色在浅色模式下比原色更浅 深色模式下更深`() {
        val base = 0xFF3D5AFE.toInt()
        assertTrue(
            "浅色容器应更浅",
            lightness(AccentDerivation.container(base, dark = false)) > lightness(base)
        )
        assertTrue(
            "深色容器应更深",
            lightness(AccentDerivation.container(base, dark = true)) < lightness(base)
        )
    }

    @Test
    fun `每个预设都给出明暗两套不同的强调色`() {
        ThemePreset.entries.forEach { preset ->
            assertTrue(
                "${preset.id} 的深色变体不该与浅色相同",
                preset.lightAccent != preset.darkAccent
            )
            assertTrue(
                "${preset.id} 的深色变体应更亮（深底上才看得清）",
                lightness(preset.darkAccent) > lightness(preset.lightAccent)
            )
        }
    }

    @Test
    fun `预设的强调色不透明`() {
        ThemePreset.entries.forEach { preset ->
            assertEquals(
                "${preset.id} 的强调色必须是完全不透明",
                0xFF,
                (preset.lightAccent ushr 24) and 0xFF
            )
        }
    }
}

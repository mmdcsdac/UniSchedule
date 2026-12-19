package com.unischedule.review.schedule

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 选项随机化与「展示索引 ↔ 原始索引」映射。
 *
 * 这里错一个下标，用户就会「点对了判错」，所以映射被单独钉死。
 */
class OptionShufflerTest {

    private val options = listOf("A 选项", "B 选项", "C 选项", "D 选项")

    @Test
    fun `洗牌结果是原选项的排列 不增不减`() {
        val result = OptionShuffler.shuffle(options, seed = 42L)

        assertEquals(options.size, result.presented.size)
        assertEquals(options.toSet(), result.presented.toSet())
        assertEquals(options.indices.toList(), result.originalIndices.sorted())
    }

    @Test
    fun `同一种子结果可复现`() {
        val a = OptionShuffler.shuffle(options, 12345L)
        val b = OptionShuffler.shuffle(options, 12345L)
        assertEquals(a.presented, b.presented)
        assertEquals(a.originalIndices, b.originalIndices)
    }

    @Test
    fun `不同种子通常得到不同顺序`() {
        val a = OptionShuffler.shuffle(options, 1L)
        val b = OptionShuffler.shuffle(options, 2L)
        // 4! = 24 种排列，两个种子撞上的概率极低；这里只作为抽样检查
        assertNotEquals(a.originalIndices, b.originalIndices)
    }

    @Test
    fun `关闭随机化时保持原始顺序`() {
        val result = OptionShuffler.apply(options, shuffleEnabled = false, fixedSeed = null, randomSeed = 999L)
        assertEquals(options, result.presented)
        assertEquals(options.indices.toList(), result.originalIndices)
    }

    @Test
    fun `固定种子优先于随机种子`() {
        val fixed = OptionShuffler.apply(options, true, fixedSeed = 7L, randomSeed = 8L)
        val again = OptionShuffler.apply(options, true, fixedSeed = 7L, randomSeed = 9999L)
        assertEquals(fixed.presented, again.presented)
    }

    @Test
    fun `展示位置映射回原始原文`() {
        val result = OptionShuffler.shuffle(options, 5L)
        // 逐位置核对：展示项原文 == 原始列表在映射下标处的值
        result.presented.forEachIndexed { presentedIndex, text ->
            assertEquals(options[result.toOriginalIndex(presentedIndex)], text)
        }
    }

    @Test
    fun `选中的展示位置能翻译成原始原文`() {
        val result = OptionShuffler.shuffle(options, 99L)
        val presentedPicks = listOf(0, 2)
        val originals = result.selectionsToOriginal(presentedPicks)

        assertEquals(listOf(result.presented[0], result.presented[2]), originals)
    }

    @Test
    fun `原始下标能反查展示位置`() {
        val result = OptionShuffler.shuffle(options, 2024L)
        options.indices.forEach { originalIndex ->
            val presentedIndex = result.toPresentedIndex(originalIndex)
            assertEquals(originalIndex, result.originalIndices[presentedIndex])
        }
    }

    @Test
    fun `正确项在展示顺序里的位置可以被找到`() {
        val result = OptionShuffler.shuffle(options, 31L)
        val positions = result.presentedPositionsOf(listOf("C 选项"))
        assertEquals(1, positions.size)
        assertEquals("C 选项", result.presented[positions.first()])
    }

    @Test
    fun `稳定种子在不同调用间一致`() {
        assertEquals(
            OptionShuffler.stableSeed("q_abc123"),
            OptionShuffler.stableSeed("q_abc123")
        )
        assertTrue(OptionShuffler.stableSeed("q_a") != OptionShuffler.stableSeed("q_b"))
    }

    @Test
    fun `单选项洗牌不越界`() {
        val single = listOf("唯一选项")
        val result = OptionShuffler.shuffle(single, 1L)
        assertEquals(single, result.presented)
        assertEquals(listOf(0), result.originalIndices)
    }
}

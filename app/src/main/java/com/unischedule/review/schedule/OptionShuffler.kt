package com.unischedule.review.schedule

import kotlin.random.Random

/**
 * 一次展示的洗牌结果。
 *
 * ## 为什么必须留映射
 *
 * 用户看到的是打乱后的顺序，题库里存的是原始顺序（`option_explanations` 的 key、
 * `answer` 都用选项原文）。判分与解析都必须能双向换算，
 * 否则就会出现「点对了却判错」这种最伤人的 bug。
 */
data class ShuffledOptions(
    /** 展示顺序的选项原文 */
    val presented: List<String>,
    /** `originalIndices[i]` = 第 i 个展示项在原始 options 里的下标 */
    val originalIndices: List<Int>,
    /** 本次使用的种子（落库后可复现同一顺序） */
    val seed: Long
) {
    val size: Int get() = presented.size

    /** 展示位置 → 原始下标 */
    fun toOriginalIndex(presentedIndex: Int): Int = originalIndices[presentedIndex]

    /** 原始下标 → 展示位置（解析区按展示顺序遍历时用） */
    fun toPresentedIndex(originalIndex: Int): Int =
        originalIndices.indexOf(originalIndex)

    /** 把「用户点选的展示位置」翻译成「原始选项原文」—— 判分唯一入口 */
    fun selectionsToOriginal(presentedIndices: Collection<Int>): List<String> =
        presentedIndices.filter { it in presented.indices }.map { presented[it] }

    /** 展示顺序下的正确项位置（用于高亮） */
    fun presentedPositionsOf(values: Collection<String>): Set<Int> =
        presented.withIndex().filter { it.value in values }.map { it.index }.toSet()
}

/**
 * 选项随机化（Fisher–Yates）。
 *
 * 用 [Random] 而不是打乱后存库：题库里的顺序是作者写的顺序（常常有规律，
 * 比如正确答案总在 A），每次展示都重排能避免用户背位置。
 *
 * 种子策略（需求 3 / 设置项）：
 *  - 设置「随机化选项」关闭 → 原样返回（`originalIndices = 0..n-1`）
 *  - 设置「固定洗牌种子」开启 → 用题目内容算出的稳定种子，同一题每次顺序相同
 *  - 默认 → 每次进入都新种子
 */
object OptionShuffler {

    fun shuffle(options: List<String>, seed: Long): ShuffledOptions {
        val indices = MutableList(options.size) { it }
        // Fisher–Yates：从后往前，与第 i 个（含）之前的随机位置交换
        val random = Random(seed)
        for (i in indices.size - 1 downTo 1) {
            val j = random.nextInt(i + 1)
            val tmp = indices[i]
            indices[i] = indices[j]
            indices[j] = tmp
        }
        return ShuffledOptions(
            presented = indices.map { options[it] },
            originalIndices = indices,
            seed = seed
        )
    }

    /** 不打乱（设置里关了随机化时用），种子仍记录，便于日志对照 */
    fun identity(options: List<String>, seed: Long = 0L): ShuffledOptions =
        ShuffledOptions(
            presented = options.toList(),
            originalIndices = options.indices.toList(),
            seed = seed
        )

    /**
     * 按设置决定是否洗牌。
     *
     * @param fixedSeed 固定种子（设置开启时传题目的稳定种子），null = 每次都新种子
     */
    fun apply(
        options: List<String>,
        shuffleEnabled: Boolean,
        fixedSeed: Long?,
        randomSeed: Long = Random.nextLong()
    ): ShuffledOptions {
        if (!shuffleEnabled) return identity(options, fixedSeed ?: 0L)
        return shuffle(options, fixedSeed ?: randomSeed)
    }

    /**
     * 「固定种子」用的稳定值：题目 id 的 hash。
     * 不用 `hashCode()` —— 那个在不同 JVM/设备上不保证一致，落库的 seed 会失去意义。
     */
    fun stableSeed(questionId: String): Long {
        var h = -3750763034362895579L // FNV-1a 64 位 offset basis
        for (b in questionId.toByteArray(Charsets.UTF_8)) {
            h = h xor (b.toLong() and 0xFF)
            h *= 1099511628211L
        }
        return h
    }
}

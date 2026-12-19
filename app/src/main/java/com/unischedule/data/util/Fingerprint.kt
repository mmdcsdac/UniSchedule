package com.unischedule.data.util

import java.security.MessageDigest
import java.util.Locale

/**
 * 事件指纹 —— 全局统一的去重依据。
 *
 * 算法固定为 `sha1(title|startTime|location|groupTag)`，四个分量缺一不可：
 *
 *  - `title`      区分同一时段的不同课
 *  - `startTime`  区分同一门课的不同周次（epoch millis，精确到分钟）
 *  - `location`   区分同一门课换了教室（如实验课分地点）
 *  - `groupTag`   **区分同一时段的分组课**。样例数据里
 *                 「病理学 @ 形态楼2楼实验室」周三 2-3 节同时存在
 *                 第5组/第6组/第7组三行，去掉 groupTag 会把三组错误地合并成一条。
 *
 * 选择 sha1 而非 hashCode：跨进程/跨设备稳定，且能直接作为数据库唯一索引，
 * 让 Room 的 OnConflictStrategy.IGNORE 承担去重，避免「先查再插」的竞态。
 */
object Fingerprint {

    private const val SEPARATOR = "|"

    /**
     * @param title     课程名称
     * @param startTime 开始时间（epoch millis）
     * @param location  上课地点，可为 null
     * @param groupTag  分组名称，可为 null（无分组时为 null）
     */
    fun of(
        title: String,
        startTime: Long,
        location: String?,
        groupTag: String?
    ): String {
        val raw = buildString {
            append(normalize(title))
            append(SEPARATOR)
            append(startTime)
            append(SEPARATOR)
            append(normalize(location))
            append(SEPARATOR)
            append(normalize(groupTag))
        }
        return sha1(raw)
    }

    /**
     * 选项标识 —— 冲突检测的基本单位。
     *
     * 定义为「课程名 + 分组名」的归一化拼接：
     *  - 分组课：`病理学|第5组`、`病理学|第6组` —— 同课名不同组，是 3 个选项
     *  - 体育选课：`大三-篮球 上|`、`大三-足球 上|` —— 无分组，靠课名区分
     *
     * 地点不参与：同一选项在不同地点是排课数据问题，不该让用户多选一次。
     */
    fun optionId(title: String, groupTag: String?): String =
        normalize(title) + SEPARATOR + normalize(groupTag)

    /**
     * 宽松键 —— **跨来源**查重用的键，不含地点。
     *
     * ## 为什么需要它
     *
     * [of] 把地点逐字算进指纹，而不同来源对同一间教室的写法不一样：
     * ```
     * 教务 xlsx ：2号教学楼3大(1层)
     * hub 网页  ：2号教学楼3大          ← 楼层后缀被省掉了
     * ```
     * 于是同一节课在两个来源下指纹不同，**唯一索引拦不住**，
     * 用户先导 xlsx 再导网页版就会得到一份重复的课表。
     *
     * ## 去掉地点为什么是安全的
     *
     * 在 482 行真实数据上验证过：
     *  - 「同课名 + 同开始时刻 + 同分组，但地点不同」的情况 **0 例**；
     *  - 宽松键在**单个文件内**找出的重复组，与完整指纹找出的完全相同（都是那 11 行）；
     *  - 唯一会被误合并的是 PBL 那类「同时刻、同课名、不同分组」的平行选项 ——
     *    它们本来就靠 [optionId] 里的 groupTag 区分，不受影响。
     *
     * 也就是说：**地点在这个键里不承载任何区分能力，去掉它只会多认出跨来源的重复。**
     *
     * Phase 3 的导入向导在入库前用它比对，把「已存在同课名同时刻的课」如实告诉用户。
     */
    fun looseKey(title: String, startTime: Long, groupTag: String?): String =
        normalize(title) + SEPARATOR + startTime + SEPARATOR + normalize(groupTag)

    /**
     * 冲突簇键 —— 标识「一组需要用户二选一的平行选项」。
     *
     * ## 为什么不能简单用 (星期, 节次) 当槽位
     *
     * 真实数据证明那样会产生大量假冲突。样例中「周一 7-8 节」跨周次依次是
     * 预防医学(第1周) → 物理诊断学(第2-3周) → 医学心理学(第4周) → 医学统计学(第5,7周)——
     * 这些课**从不同时出现**，是学期内先后接替，全都必须保留。
     * 若按槽位判定，会逼用户在 5 门都要上的课里「选一个」，直接丢数据。
     *
     * ## 正确判据：是否共现
     *
     * 两个选项只有在**同一周次的同一时刻**同时出现，才是真正的平行选项。
     * 算法上是对「共现」关系求连通分量（见 Phase 2 的 ConflictDetector），
     * 本函数只负责把算出来的分量变成稳定的键。
     *
     * 传入同一连通分量内所有选项的 [optionId] 集合，排序后哈希——
     * 与传入顺序无关，且同一组选项在任何设备上得到相同的键。
     */
    fun conflictClusterKey(optionIds: Collection<String>): String {
        if (optionIds.size < 2) return ""
        return sha1(optionIds.map { normalize(it) }.sorted().joinToString(SEPARATOR))
    }

    /**
     * 表头指纹 —— 用于自动识别「这份文件以前导入过，沿用当时的列映射」。
     * 用排序后的表头拼接，这样列顺序调整了也能认出来。
     */
    fun headerFingerprint(headers: List<String>): String {
        val normalized = headers
            .map { it.trim().lowercase(Locale.ROOT) }
            .filter { it.isNotEmpty() }
            .sorted()
        return sha1(normalized.joinToString(SEPARATOR))
    }

    /**
     * 归一化：去首尾空白、合并内部连续空白、全角空格→半角。
     * 样例文件里「大三-篮球 上」这类名称含有多余空格，不归一化会导致
     * 同一门课因空白差异产生两条记录。
     */
    private fun normalize(s: String?): String =
        s?.replace('　', ' ')
            ?.trim()
            ?.replace(Regex("\\s+"), " ")
            .orEmpty()

    private fun sha1(input: String): String {
        val digest = MessageDigest.getInstance("SHA-1").digest(input.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }
}

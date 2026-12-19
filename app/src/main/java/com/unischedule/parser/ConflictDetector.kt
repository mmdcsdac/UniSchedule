package com.unischedule.parser

import com.unischedule.data.entity.ScheduleEvent
import com.unischedule.data.util.Fingerprint

/**
 * 冲突检测 —— 找出「同一时刻必须二选一」的课程组。
 *
 * ## 被真实数据否掉的第一版设计
 *
 * 最初的想法很自然：把 (星期, 节次) 当成一个「槽位」，
 * 同一槽位里出现多门课就是冲突，让用户选一个。
 *
 * 样例数据证明这是错的。看「周一 7-8 节」跨周次的排布：
 *
 * ```
 * 第1周      预防医学
 * 第2-3周    物理诊断学
 * 第4周      医学心理学
 * 第5,7周    医学统计学
 * 第9-13周   PBL专题教学（二）第1~11组
 * ```
 *
 * 前四门课**从不同时出现**，是学期内先后接替，学生全都要上。
 * 按槽位判定会逼用户在这 5 门里「选一个」，直接丢掉 4 门课。
 * 实测这样判出 19 个冲突，其中 12 个是假的。
 *
 * ## 正确判据：共现（co-occurrence）
 *
 * 两个选项只有在**同一时刻真的撞上了**，才是平行选项。
 * 于是问题变成：以「选项」为点、「曾经同时出现」为边，求连通分量。
 *
 * 实测样例数据得到恰好 7 个簇，全部正确：
 *
 * | 簇 | 选项数 | 说明 |
 * |---|---|---|
 * | 体育选课 | 11 | 无分组名，全靠课名区分 |
 * | PBL专题教学（二） | 11 | 第1~11组 |
 * | 病理学 | 3 | 第5/6/7组 |
 * | 机能实验2 | 3 | 第2/3/4组 |
 * | 物理诊断学 | 2 | 1组/2组 |
 * | 物理诊断学 | 2 | 3组/4组 |
 * | 药理学 | 2 | 第1组/第2组 |
 *
 * 注意「物理诊断学」出现了两个独立的簇 —— 它在不同时间是两两分组的，
 * 1/2 组一起上课、3/4 组一起上课。连通分量天然处理了这种情况，
 * 按课程名粗暴聚合反而会错。
 *
 * ## 为什么用「区间重叠」而不是「槽位相等」
 *
 * 两者在样例数据上结果**完全一致**（已实测）。
 * 选区间重叠是因为它对数据录入的微小漂移更稳健：
 * 若某行的时间被录成 14:00-15:35，另一行是 14:05-15:40，
 * 槽位相等判定不出冲突，区间重叠可以。
 * 且它不依赖「时间字符串完全一致」，跨学校更可靠。
 */
object ConflictDetector {

    /** 连通分量的规模上限。超过这个数多半是判据出了问题，宁可放弃也不要给用户一个巨型选择题 */
    private const val MAX_CLUSTER_SIZE = 30

    /**
     * 检测冲突簇。
     *
     * @param events 已解析、已去重的事件。**顺序无所谓**，但同一选项的多个事件
     *               必须都在列表里 —— 共现关系是从全体事件里推出来的。
     * @return 每个冲突簇的键与选项；无冲突时返回空列表
     */
    fun detect(events: List<ScheduleEvent>): List<ConflictCluster> {
        if (events.size < 2) return emptyList()

        // 1. 以 optionId 为点建并查集
        val parent = HashMap<String, String>()
        events.forEach { parent.getOrPut(it.optionId) { it.optionId } }

        // 2. 按开始时间排序，用滑动窗口找互相重叠的事件对
        val sorted = events.sortedBy { it.startTime }
        for (i in sorted.indices) {
            val a = sorted[i]
            for (j in i + 1 until sorted.size) {
                val b = sorted[j]
                // 已排序，b 的开始时间只会更晚；一旦不早于 a 的结束，后面的更不可能重叠
                if (b.startTime >= a.endTime) break
                if (a.optionId == b.optionId) continue
                // 半开区间 [start, end) 重叠：a.end > b.start 且 b.end > a.start
                // 前一条已由 b.start < a.end 保证，这里补后一条
                if (b.endTime > a.startTime) {
                    union(parent, a.optionId, b.optionId)
                }
            }
        }

        // 3. 收集连通分量
        val components = HashMap<String, MutableSet<String>>()
        parent.keys.forEach { id ->
            components.getOrPut(find(parent, id)) { mutableSetOf() }.add(id)
        }

        // 4. 过滤出真正的簇（≥2 个选项），生成稳定的簇键
        val byOption = events.groupBy { it.optionId }
        return components.values
            .filter { it.size >= 2 && it.size <= MAX_CLUSTER_SIZE }
            .map { optionIds ->
                val sortedIds = optionIds.sorted()
                val key = Fingerprint.conflictClusterKey(sortedIds)
                ConflictCluster(
                    key = key,
                    options = sortedIds.map { id -> buildOption(id, byOption[id].orEmpty()) }
                )
            }
            // 按选项数降序，让最大的冲突（体育 11 选 1）排在前面
            .sortedWith(compareByDescending<ConflictCluster> { it.optionCount }
                .thenBy { it.options.firstOrNull()?.title.orEmpty() })
    }

    /**
     * 给每个事件写上它所属的簇键与簇内选项数。
     *
     * 返回新列表，不改原对象 —— [ScheduleEvent] 是 data class，
     * 就地修改会让调用方拿到意料之外的状态。
     */
    fun applyClusters(
        events: List<ScheduleEvent>,
        clusters: List<ConflictCluster>
    ): List<ScheduleEvent> {
        if (clusters.isEmpty()) return events

        val byOption = HashMap<String, ConflictCluster>()
        clusters.forEach { c ->
            c.options.forEach { opt -> byOption[opt.optionId] = c }
        }
        return events.map { e ->
            val c = byOption[e.optionId] ?: return@map e
            e.copy(conflictClusterKey = c.key, conflictOptionCount = c.optionCount)
        }
    }

    private fun buildOption(optionId: String, events: List<ScheduleEvent>): ConflictOption {
        val first = events.minByOrNull { it.startTime }
        return ConflictOption(
            optionId = optionId,
            title = first?.title.orEmpty(),
            groupTag = first?.groupTag,
            eventCount = events.size,
            firstStart = first?.startTime ?: 0L,
            location = first?.location,
            teacher = first?.teacher
        )
    }

    // ---------------- 并查集 ----------------

    private fun find(parent: HashMap<String, String>, x: String): String {
        var root = x
        while (parent[root] != null && parent[root] != root) {
            root = parent[root]!!
        }
        // 路径压缩
        var cur = x
        while (cur != root) {
            val next = parent[cur]!!
            parent[cur] = root
            cur = next
        }
        return root
    }

    private fun union(parent: HashMap<String, String>, a: String, b: String) {
        val ra = find(parent, a)
        val rb = find(parent, b)
        if (ra != rb) parent[ra] = rb
    }
}

/**
 * [ScheduleEvent] 的选项标识，与 [Fingerprint.optionId] 同源。
 * 提成扩展属性是为了让 ConflictDetector 里少写点括号。
 */
private val ScheduleEvent.optionId: String
    get() = Fingerprint.optionId(title, groupTag)

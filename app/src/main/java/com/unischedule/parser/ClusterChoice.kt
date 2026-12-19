package com.unischedule.parser

import com.unischedule.data.entity.ScheduleEvent
import com.unischedule.data.util.Fingerprint

/**
 * 用户在预览页对某个冲突簇做的选择。
 *
 * 刻意放在 parser 包而不是 ui 包：它是**领域概念**（「这门课选哪个平行班」），
 * 不是界面状态。放在这里也让它能跟着 [filterByClusterChoices] 一起跑 JVM 单测 ——
 * 「选了只导入第 6 组，结果一条都没进来」这种错，只有单测拦得住。
 */
sealed interface ClusterChoice {

    /** 全部导入（默认）—— 保守选择，绝不静默丢数据 */
    data object ImportAll : ClusterChoice

    /** 只导入其中一项 */
    data class OnlyOne(val optionId: String) : ClusterChoice

    /** 这个簇整个不导入 */
    data object ImportNone : ClusterChoice
}

/**
 * 按分组选择过滤出真正要入库的事件。
 *
 * **在入库前过滤，而不是入库后再删**：少写一批马上要删的行，
 * 且避免「用户看到导入 463 条、结果只剩 300 条」的困惑。
 *
 * 不属于任何冲突簇的事件（`conflictClusterKey == null`）永远保留 ——
 * 绝大多数课程都是这种，过滤只针对用户真的做过选择的那几个簇。
 *
 * 单测见 `ClusterChoiceTest`。它锁住的正是曾经踩过的坑：
 * 过滤时读错了状态来源（读了「正在导入」而不是「已解析」），
 * 导致整个列表被当成空表，表现为「一条都没导入，且全算作按分组排除」。
 */
fun List<ScheduleEvent>.filterByClusterChoices(
    choices: Map<String, ClusterChoice>
): List<ScheduleEvent> = filter { event ->
    val key = event.conflictClusterKey
    if (key == null) return@filter true
    when (val choice = choices[key]) {
        // 没做过选择的簇默认全留：宁可多导入（可以删），不可少导入（发现不了）
        null, ClusterChoice.ImportAll -> true
        ClusterChoice.ImportNone -> false
        is ClusterChoice.OnlyOne ->
            Fingerprint.optionId(event.title, event.groupTag) == choice.optionId
    }
}

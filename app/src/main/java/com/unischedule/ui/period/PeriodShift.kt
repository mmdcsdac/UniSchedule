package com.unischedule.ui.period

import java.time.LocalTime

/**
 * 「智能计算」：改一节课的时间，后面所有课整体平移。
 *
 * ## 解决什么问题
 *
 * 冬令时把第一节从 08:00 改到 08:30，如果只改这一节，后面 11 节全都要
 * 手动改一遍 —— 而它们的**相对间隔本来没变**，用户真正想表达的是
 * 「今天整体往后半小时」。
 *
 * ## 规则
 *
 * - 只影响 [editedPeriod] **之后**的节次，前面的不动
 * - 平移量 = 被编辑那一节的**开始时间**位移（结束时间的位移通常相同，
 *   用开始时间更符合直觉：用户拖的是「几点上课」）
 * - 平移后越过 00:00 / 23:59 的节次**丢弃**而不是环绕 ——
 *   环绕会造出「凌晨 2 点的第 3 节」这种没有意义的数据
 * - 没有设置过时间的节次保持没有，不凭空生成
 *
 * 纯函数，输入输出都是映射，单测直接断言。
 */
object PeriodShift {

    fun shiftAfter(
        slots: Map<Int, Pair<LocalTime, LocalTime>>,
        editedPeriod: Int,
        deltaMinutes: Long
    ): Map<Int, Pair<LocalTime, LocalTime>> {
        if (deltaMinutes == 0L) return slots

        val deltaSeconds = deltaMinutes * 60
        return slots.mapNotNull { (period, range) ->
            if (period <= editedPeriod) {
                period to range
            } else {
                val start = shiftWithinDay(range.first, deltaSeconds) ?: return@mapNotNull null
                val end = shiftWithinDay(range.second, deltaSeconds) ?: return@mapNotNull null
                period to (start to end)
            }
        }.toMap()
    }

    /**
     * 平移时间；跨出当天返回 null。
     *
     * **不能**用 `LocalTime.plusMinutes` 再判范围 —— 它会静默环绕：
     * 08:55 + 16 小时得到 00:55，而 00:55 是个合法时刻，越界就检查不出来
     * （真机上踩过：后续课表被搬到凌晨）。所以先转成「当天第几秒」做加法，
     * 越界直接判定失败。
     */
    private fun shiftWithinDay(time: LocalTime, deltaSeconds: Long): LocalTime? {
        val shifted = time.toSecondOfDay() + deltaSeconds
        val secondsInDay = 24 * 60 * 60
        if (shifted < 0 || shifted >= secondsInDay) return null
        return LocalTime.ofSecondOfDay(shifted)
    }

    /**
     * 从一个节次的「改前 / 改后」算出平移量（分钟）。
     *
     * 取开始时间的位移；[oldStart] 为 null（这一节原本没设过时间）时返回 0 ——
     * 没有参照就无从谈「平移」。
     */
    fun deltaOf(oldStart: LocalTime?, newStart: LocalTime): Long {
        if (oldStart == null) return 0
        return java.time.Duration.between(oldStart, newStart).toMinutes()
    }

}

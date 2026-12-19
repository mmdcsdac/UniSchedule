package com.unischedule.reminder

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 闹钟身份与窗口计算的纯 JVM 测试。
 *
 * ## 这些断言锁住的是历史 bug
 *
 * 旧实现用 `(eventId % 4096)` 当请求码，导致不同事件共用同一个 `PendingIntent` ——
 * 后者的 `FLAG_UPDATE_CURRENT` 会改写前者的时刻与内容，现象是
 * 「一节课的闹钟消失，另一节课在错误时间带着错误课名响」。
 * 这类 bug 从现象上完全反推不到原因，只能用测试把"每个事件身份唯一"钉死。
 */
class ReminderWindowTest {

    // ---------------- 请求码：不允许撞车 ----------------

    @Test
    fun `请求码不再取模——跨越 4096 边界的两个事件必须得到不同的码`() {
        // 这正是旧实现撞车的最小用例：id 与 id + 4096 在 % 4096 下相等
        val a = ReminderWindow.requestCodeOf(100L)
        val b = ReminderWindow.requestCodeOf(100L + 4096L)
        assertNotEquals("取模撞车的经典用例：两个不同事件不能共用请求码", a, b)
        assertEquals(100, a)
        assertEquals(4196, b)
    }

    @Test
    fun `身份证一——同一学期内几百个事件互不撞车`() {
        // 模拟一次真实导入：id 从 1 连续增长到 3000（跨 4096 前的数量级）
        val codes = (1L..3000L).map { ReminderWindow.requestCodeOf(it) }
        assertEquals("请求码必须与事件一一对应", 3000, codes.toSet().size)

        // 再跨过 4096（第二学期累积，旧实现从这里开始必然撞车）
        val crossed = (1L..9000L).map { ReminderWindow.requestCodeOf(it) }
        assertEquals("跨过 4096 后仍必须一一对应", 9000, crossed.toSet().size)
    }

    @Test
    fun `身份证二——data URI 也唯一，与请求码互为双保险`() {
        val uris = (1L..3000L).map { ReminderWindow.classReminderUri(it) }
        assertEquals("data 参与 PendingIntent 等价判断，也必须唯一", 3000, uris.toSet().size)
        assertTrue(ReminderWindow.classReminderUri(7L).endsWith("/7"))
    }

    @Test
    fun `课程提醒与待办提醒的 data 不会互相顶掉`() {
        // 两个业务各自的 id 都从 1 开始，host 必须区分开
        assertNotEquals(
            ReminderWindow.classReminderUri(1L),
            ReminderWindow.todoReminderUri(1L)
        )
    }

    @Test
    fun `非法 id 退到兜底码而不是抛异常或溢出`() {
        // 0 与负数不该出现（自增主键从 1 起），但真出现时不能让请求码溢出
        assertEquals(ReminderWindow.FALLBACK_REQUEST_CODE, ReminderWindow.requestCodeOf(0L))
        assertEquals(ReminderWindow.FALLBACK_REQUEST_CODE, ReminderWindow.requestCodeOf(-5L))
        assertEquals(
            ReminderWindow.FALLBACK_REQUEST_CODE,
            ReminderWindow.requestCodeOf(Long.MAX_VALUE)
        )
        assertTrue(ReminderWindow.FALLBACK_REQUEST_CODE >= 0)
    }

    // ---------------- 窗口 ----------------

    @Test
    fun `窗口右界正好是 7 天后`() {
        val now = 1_700_000_000_000L
        assertEquals(now + 7 * 24L * 3600 * 1000, ReminderWindow.windowEnd(now))
    }

    @Test
    fun `排程窗口天数与 scheduler 常量一致`() {
        // 两处必须同步：窗口算错会让闹钟排到看不到的地方
        assertEquals(ReminderScheduler.WINDOW_DAYS, ReminderWindow.WINDOW_DAYS)
    }

    @Test
    fun `单窗口条数上限足够覆盖正常课表且不为零`() {
        // 正常课表一周几十节课；上限只是防数据异常时的雪崩
        assertTrue(ReminderWindow.MAX_ALARMS_PER_WINDOW >= 200)
    }
}

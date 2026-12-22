package com.unischedule.data.todo

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import com.unischedule.UniScheduleApp
import com.unischedule.data.entity.ScheduleEvent
import com.unischedule.data.entity.Todo
import com.unischedule.data.entity.TodoCategory
import com.unischedule.data.entity.TodoReminderMode
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * 待办提醒的排程。
 *
 * ## 三种模式
 *
 * - CUSTOM：用户指定的时刻，直接排
 * - FREE_TIME：算出「最近的一个够长空档」（见 [FreeTimeFinder]）再排。
 *   空档会随课表、日程待办、其它提醒变动，所以由 [reschedule] 重算重排；
 *   [Todo.scheduledFreeAt]（上次排定的空闲时刻）记录结果，**没变就保留原闹钟不重建**
 * - NONE：不排
 *
 * ## 空闲提醒避让什么
 *
 * 课程事件 + 未完成「日程」分类待办的起止时间 + 已排定的自定义/空闲提醒时刻。
 * 多个空闲提醒待办按 id 升序依次分配，分配后占据 `[fireAt, fireAt + minFreeMinutes)`，
 * 因此不会同时响，也不会落在日程里。
 *
 * ## 闹钟 id 的分配
 *
 * 课程提醒用 `eventId` 原值（见 [com.unischedule.reminder.ReminderWindow.requestCodeOf]），
 * 待办用 [REQUEST_CODE_BASE] + `todoId` —— 两套互不重叠，清空时也各清各的。
 * 每个 Intent 还带 `data` URI 作为第二重保险，避免不同待办互相顶掉。
 */
object TodoReminderScheduler {

    /** 待办请求码段起点。必须与课程提醒的段（eventId 原值）错开 */
    private const val REQUEST_CODE_BASE = 5000

    /** 兼容扫描/钳制区间 */
    private const val LEGACY_SCAN_RANGE = 2048

    /**
     * 纯函数：为所有待排提醒的待办算出触发时刻。
     *
     * @param reminderTodos 未完成且开了提醒的待办
     * @param busyTodos 未完成的日程类待办（不开提醒也要避让）
     * @param eventsByDate 未来一段时间的课程事件，按日期分组
     * @param config 空闲提醒参数
     * @return 待办 id → 触发时刻（epoch millis）
     */
    fun plan(
        reminderTodos: List<Todo>,
        busyTodos: List<Todo>,
        eventsByDate: Map<LocalDate, List<ScheduleEvent>>,
        config: FreeTimeConfig,
        now: Long,
        zone: ZoneId
    ): Map<Long, Long> {
        val busyByDate = HashMap<LocalDate, MutableList<BusySpan>>()
        eventsByDate.forEach { (date, events) ->
            busyByDate[date] = events.map { BusySpan(it.startTime, it.endTime) }.toMutableList()
        }
        fun addBusy(start: Long, end: Long) {
            if (end <= start || end <= now) return
            val date = Instant.ofEpochMilli(start).atZone(zone).toLocalDate()
            busyByDate.getOrPut(date) { mutableListOf() }.add(BusySpan(start, end))
        }

        // 日程待办先占位：不开提醒也代表这段时间有事
        busyTodos.forEach { todo ->
            val start = todo.startAt
            val end = todo.dueAt
            if (start != null && end != null) addBusy(start, end)
        }

        val result = LinkedHashMap<Long, Long>()

        // 自定义提醒先定下来，也占一小段，避免空闲提醒撞到同一时刻
        reminderTodos
            .filter { it.reminder == TodoReminderMode.CUSTOM }
            .sortedBy { it.id }
            .forEach { todo ->
                val at = todo.customRemindAt
                if (at != null && at > now) {
                    result[todo.id] = at
                    addBusy(at, at + 60_000L)
                }
            }

        // 空闲提醒按 id 升序依次分配，每分配一个就占住 minFreeMinutes
        val from = Instant.ofEpochMilli(now).atZone(zone).toLocalDateTime()
        val occupyMillis = config.minFreeMinutes.coerceAtLeast(FreeTimeConfig.MIN_FREE_MINUTES) * 60_000L
        reminderTodos
            .filter { it.reminder == TodoReminderMode.FREE_TIME }
            .sortedBy { it.id }
            .forEach { todo ->
                val slot = FreeTimeFinder.findNextFreeSlotWithBusy(
                    busyByDate = busyByDate,
                    from = from,
                    zone = zone,
                    config = config
                ) ?: return@forEach
                val fireAt = slot.atZone(zone).toInstant().toEpochMilli()
                if (fireAt <= now) return@forEach
                val due = todo.dueAt
                if (due != null && fireAt > due) return@forEach // 截止后才轮到的空档没有提醒价值
                result[todo.id] = fireAt
                addBusy(fireAt, fireAt + occupyMillis)
            }

        return result
    }

    /**
     * 重排全部待办提醒。
     *
     * 只取消「不再需要」或「时刻变了」的闹钟；[Todo.scheduledFreeAt]（已排空闲时刻）
     * 没变的空闲提醒保留原闹钟，不重建。配置改动后传 [forceRebuild] = true 强制全重建。
     */
    suspend fun reschedule(context: Context, forceRebuild: Boolean = false) {
        val app = context.applicationContext
        val db = (app as UniScheduleApp).database
        val config = FreeTimeConfigStore(app).load()
        val zone = ZoneId.systemDefault()
        val now = System.currentTimeMillis()
        val todos = db.todoDao().getPendingForReminder()
        val scheduleTodos = db.todoDao().getPendingSchedules()
        val allIds = db.todoDao().allIds().toSet()

        val hasFreeTimeTodo = todos.any { it.reminder == TodoReminderMode.FREE_TIME }
        val eventsByDate: Map<LocalDate, List<ScheduleEvent>> =
            if (hasFreeTimeTodo) loadEvents(db, zone, now) else emptyMap()

        val planned = plan(todos, scheduleTodos, eventsByDate, config, now, zone)
        val keepCodes = planned.keys.map { requestCodeOf(it) }.toSet()

        // 1) 清掉老版本无 data 的幽灵闹钟，以及请求码段里不再保留的闹钟
        cancelStale(app, keepCodes)
        // 2) 数据库里已完成/取消提醒的待办，用真实 id 精确取消（覆盖 id ≥ 2048 的钳制槽位）
        allIds.minus(planned.keys).forEach { cancel(app, it) }

        if (planned.isEmpty()) return
        val alarmManager = app.getSystemService(AlarmManager::class.java)
        val todoById = todos.associateBy { it.id }

        planned.forEach { (todoId, fireAt) ->
            val todo = todoById[todoId] ?: return@forEach
            val unchanged = !forceRebuild &&
                todo.reminder == TodoReminderMode.FREE_TIME &&
                todo.scheduledFreeAt == fireAt
            if (unchanged) return@forEach

            cancel(app, todo.id)
            val pi = pendingIntent(app, todo, fireAt)
            com.unischedule.reminder.AlarmSetter.schedule(
                alarmManager = alarmManager,
                spec = specOf(todo, fireAt),
                pi = pi,
                iconIntent = null
            )
            if (todo.reminder == TodoReminderMode.FREE_TIME) {
                db.todoDao().setScheduledFreeAt(todo.id, fireAt)
            }
        }
    }

    /** 只重排某一条（新增/编辑后即时生效）。空闲提醒需全局避让，因此走完整重排 */
    suspend fun rescheduleOne(context: Context, todo: Todo) {
        reschedule(context)
    }

    /**
     * 待办提醒没有「课程」语义，但排程器要的是 [ReminderPolicy.ReminderSpec]
     * （它只用到 fireAt）。用一个最小的 spec 适配，避免为待办再写一套排程代码。
     */
    private fun specOf(todo: Todo, fireAt: Long) =
        com.unischedule.reminder.ReminderPolicy.ReminderSpec(
            eventId = todo.id,
            title = todo.title,
            startTime = fireAt,
            location = null,
            fireAt = fireAt,
            leadMinutes = 0
        )

    /** 清空全部待办闹钟（供「清空数据」等场景调用） */
    fun cancelAll(context: Context) = cancelStale(context, emptySet())

    /** 扫历史请求码区间，清理老格式与已失效的闹钟，但保留 [keepCodes] 内的新格式闹钟 */
    private fun cancelStale(context: Context, keepCodes: Set<Int>) {
        val app = context.applicationContext
        val alarmManager = app.getSystemService(AlarmManager::class.java)
        for (offset in 0 until LEGACY_SCAN_RANGE) {
            val code = REQUEST_CODE_BASE + offset
            // 老版本（无 data）的 Intent 一律取消，避免升级后残留幽灵闹钟
            PendingIntent.getBroadcast(
                app, code, legacyIntent(app),
                PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE
            )?.let { pi ->
                alarmManager.cancel(pi)
                pi.cancel()
            }
            if (code in keepCodes) continue
            PendingIntent.getBroadcast(
                app, code, newIntent(app, offset.toLong()),
                PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE
            )?.let { pi ->
                alarmManager.cancel(pi)
                pi.cancel()
            }
        }
    }

    private fun cancel(context: Context, todoId: Long) {
        val app = context.applicationContext
        val alarmManager = app.getSystemService(AlarmManager::class.java)
        listOf(legacyIntent(app), newIntent(app, todoId)).forEach { intent ->
            val pi = PendingIntent.getBroadcast(
                app, requestCodeOf(todoId), intent,
                PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE
            ) ?: return@forEach
            alarmManager.cancel(pi)
            pi.cancel()
        }
    }

    /**
     * 老版本（无 `data`）的 Intent 形态。
     *
     * 取消时必须两种形态都试：`PendingIntent` 的等价判断把 `data` 算在内，
     * 所以升级后新代码带着 `data` 去取老闹钟会得到 null。
     */
    private fun legacyIntent(app: Context) = Intent(app, TodoAlarmReceiver::class.java)

    /** 当前版本（带 `data`）的 Intent 形态，与 [pendingIntent] 必须完全一致 */
    private fun newIntent(app: Context, todoId: Long) =
        Intent(app, TodoAlarmReceiver::class.java).apply {
            data = android.net.Uri.parse(
                com.unischedule.reminder.ReminderWindow.todoReminderUri(todoId)
            )
        }

    /** 取未来一周的课程，按日期分组（空闲查找用） */
    private suspend fun loadEvents(
        db: com.unischedule.data.db.AppDatabase,
        zone: ZoneId,
        now: Long
    ): Map<LocalDate, List<ScheduleEvent>> {
        val to = now + (FreeTimeConfig.MAX_DAYS_AHEAD + 1) * 24L * 3600 * 1000
        return db.scheduleEventDao()
            .getUpcomingForReminder(now, to)
            .groupBy { Instant.ofEpochMilli(it.startTime).atZone(zone).toLocalDate() }
    }

    /**
     * 待办请求码 = 基址 + todoId **原值**（不再取模）。
     *
     * id 超出可用区间时钳到段内最后一个码：宁可让极端情况下的两条待办
     * 共用一个槽位，也不能让请求码溢出到课程提醒的段里互相顶掉。
     */
    private fun requestCodeOf(todoId: Long): Int {
        if (todoId <= 0L) return REQUEST_CODE_BASE
        val offset = todoId.coerceAtMost(LEGACY_SCAN_RANGE - 1L)
        return REQUEST_CODE_BASE + offset.toInt()
    }

    /**
     * 内容全部塞进 extras：响铃时进程可能已被杀，接收器不能碰数据库。
     * `data` 参与 `PendingIntent` 的等价判断，是「不同待办永不互相顶掉」的第二重保险。
     */
    private fun pendingIntent(app: Context, todo: Todo, fireAt: Long): PendingIntent {
        val intent = newIntent(app, todo.id).apply {
            putExtra(TodoAlarmReceiver.EXTRA_TODO_ID, todo.id)
            putExtra(TodoAlarmReceiver.EXTRA_TITLE, todo.title)
            putExtra(TodoAlarmReceiver.EXTRA_CATEGORY, todo.category)
            putExtra(TodoAlarmReceiver.EXTRA_DUE_AT, todo.dueAt ?: -1L)
        }
        return PendingIntent.getBroadcast(
            app, requestCodeOf(todo.id), intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }
}

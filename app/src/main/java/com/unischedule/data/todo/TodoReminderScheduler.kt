package com.unischedule.data.todo

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import com.unischedule.UniScheduleApp
import com.unischedule.data.entity.ScheduleEvent
import com.unischedule.data.entity.Todo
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
 * - FREE_TIME：算出「最近的一个空闲时刻」（见 [FreeTimeFinder]）再排。
 *   空闲会随课表变动，所以**每天由 ReminderWorker 重算重排**；
 *   已排的时刻记在 `scheduled_free_at` 里，没变就不重建闹钟
 * - NONE：不排
 *
 * ## 闹钟 id 的分配
 *
 * 课程提醒用 `eventId` 原值（见 [com.unischedule.reminder.ReminderWindow.requestCodeOf]），
 * 待办用 [REQUEST_CODE_BASE] + `todoId` —— 两套互不重叠，清空时也各清各的。
 *
 * **早先是 `todoId % 2048`**，与课程提醒的 `eventId % 4096` 是同一种错：
 * 取模必然撞车，而 `PendingIntent` 的等价判断不比较 extras，
 * 于是两个待办的闹钟会互相顶掉（一个消失、另一个在错误时间响、内容还是错的）。
 * 现在改为不取模，并且给 Intent 加上带 id 的 `data` 作为第二重保险。
 */
object TodoReminderScheduler {

    /** 待办请求码段起点。必须与课程提醒的段（eventId 原值）错开 */
    private const val REQUEST_CODE_BASE = 5000

    /** 空闲提醒的搜索窗口：从「现在」往后找 */
    private const val FREE_LOOKAHEAD_DAYS = 7

    /**
     * 重排全部待办提醒。
     *
     * 先清掉所有待办闹钟再重建：用户取消提醒、勾选完成、改了时间，
     * 残留的旧闹钟都必须消失，否则会出现「勾掉了还在响」。
     */
    suspend fun reschedule(context: Context) {
        val app = context.applicationContext
        cancelAll(app)

        val db = (app as UniScheduleApp).database
        val todos = db.todoDao().getPendingForReminder()
        if (todos.isEmpty()) return

        val zone = ZoneId.systemDefault()
        val now = System.currentTimeMillis()
        val alarmManager = app.getSystemService(AlarmManager::class.java)

        // 空闲提醒要查课表。**在这里一次性查好**而不是用 by lazy：
        // lazy 的初始化块不是 suspend 上下文，里面没法 await 数据库查询
        val hasFreeTimeTodo = todos.any { it.reminder == TodoReminderMode.FREE_TIME }
        val eventsByDate: Map<LocalDate, List<ScheduleEvent>> =
            if (hasFreeTimeTodo) loadEvents(db, zone, now) else emptyMap()

        todos.forEach { todo ->
            val fireAt = when (todo.reminder) {
                TodoReminderMode.CUSTOM -> todo.customRemindAt
                TodoReminderMode.FREE_TIME -> freeTimeFor(todo, eventsByDate, zone, now)
                TodoReminderMode.NONE -> null
            } ?: return@forEach

            if (fireAt <= now) return@forEach

            // 空闲排程记下来：下次重排若结果相同就不重建（省电也避免抖动）
            if (todo.reminder == TodoReminderMode.FREE_TIME &&
                todo.scheduledFreeAt != fireAt
            ) {
                db.todoDao().setScheduledFreeAt(todo.id, fireAt)
            }

            val pi = pendingIntent(app, todo, fireAt)
            // 与课程提醒共用同一个排程器：档位降级、异常兜底只有一处实现
            com.unischedule.reminder.AlarmSetter.schedule(
                alarmManager = alarmManager,
                spec = specOf(todo, fireAt),
                pi = pi,
                iconIntent = null
            )
        }
    }

    /** 只重排某一条（新增/编辑后即时生效，省去全表扫描） */
    suspend fun rescheduleOne(context: Context, todo: Todo) {
        val app = context.applicationContext
        cancel(app, todo.id)
        if (todo.done || todo.reminder == TodoReminderMode.NONE) return

        val zone = ZoneId.systemDefault()
        val now = System.currentTimeMillis()
        val fireAt = when (todo.reminder) {
            TodoReminderMode.CUSTOM -> todo.customRemindAt
            TodoReminderMode.FREE_TIME -> {
                val db = (app as UniScheduleApp).database
                freeTimeFor(todo, loadEvents(db, zone, now), zone, now)
            }
            TodoReminderMode.NONE -> null
        } ?: return
        if (fireAt <= now) return

        val alarmManager = app.getSystemService(AlarmManager::class.java)
        val pi = pendingIntent(app, todo, fireAt)
        com.unischedule.reminder.AlarmSetter.schedule(
            alarmManager = alarmManager,
            spec = specOf(todo, fireAt),
            pi = pi,
            iconIntent = null
        )
    }

    /**
     * 待办提醒没有"课程"语义，但排程器要的是 [ReminderPolicy.ReminderSpec]
     * （它只用到 `fireAt`）。用一个最小的 spec 适配，避免为待办再写一套排程代码。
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

    fun cancelAll(context: Context) {
        val app = context.applicationContext
        val alarmManager = app.getSystemService(AlarmManager::class.java)
        // 这里仍然按区间扫一遍：待办没有像课程那样做请求码记账，
        // 而 2048 次 FLAG_NO_CREATE 查询是廉价的（不会创建任何 PendingIntent）。
        //
        // 每个码要试两种 Intent —— 见 legacyIntent 的说明。
        // 取不到就跳过，绝不创建（那正是历史上一进设置页就卡死的原因）。
        for (offset in 0 until LEGACY_SCAN_RANGE) {
            val code = REQUEST_CODE_BASE + offset
            listOf(legacyIntent(app), newIntent(app, offset.toLong())).forEach { intent ->
                val pi = PendingIntent.getBroadcast(
                    app, code, intent,
                    PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE
                ) ?: return@forEach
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
     * **取消时必须两种形态都试**：`PendingIntent` 的等价判断把 `data` 算在内，
     * 所以升级后新代码带着 `data` 去取老闹钟会得到 null —— 老闹钟就变成
     * "系统里有、应用取消不掉"的幽灵，正是"勾掉了还在响"的成因。
     */
    private fun legacyIntent(app: Context) = Intent(app, TodoAlarmReceiver::class.java)

    /** 当前版本（带 `data`）的 Intent 形态，与 [pendingIntent] 必须完全一致 */
    private fun newIntent(app: Context, todoId: Long) =
        Intent(app, TodoAlarmReceiver::class.java).apply {
            data = android.net.Uri.parse(
                com.unischedule.reminder.ReminderWindow.todoReminderUri(todoId)
            )
        }

    // ---------------- 内部 ----------------

    /**
     * 空闲提醒时刻 = 最近一个够长的空档起点，但不能晚于截止时间
     * （截止前还没提醒就失去意义了）。
     */
    private fun freeTimeFor(
        todo: Todo,
        eventsByDate: Map<LocalDate, List<ScheduleEvent>>,
        zone: ZoneId,
        now: Long
    ): Long? {
        val from = Instant.ofEpochMilli(now).atZone(zone).toLocalDateTime()
        val slot: LocalDateTime = FreeTimeFinder.findNextFreeSlot(
            eventsByDate = eventsByDate,
            from = from,
            zone = zone,
            maxDaysAhead = FREE_LOOKAHEAD_DAYS
        ) ?: return null

        val slotMillis = slot.atZone(zone).toInstant().toEpochMilli()
        // 截止之后才轮到的空档没有提醒价值
        val due = todo.dueAt
        if (due != null && slotMillis > due) return null
        return slotMillis
    }

    /** 取未来一周的课程，按日期分组（空闲查找用） */
    private suspend fun loadEvents(
        db: com.unischedule.data.db.AppDatabase,
        zone: ZoneId,
        now: Long
    ): Map<LocalDate, List<ScheduleEvent>> {
        val to = now + (FREE_LOOKAHEAD_DAYS + 1) * 24L * 3600 * 1000
        return db.scheduleEventDao()
            .getUpcomingForReminder(now, to)
            .groupBy { Instant.ofEpochMilli(it.startTime).atZone(zone).toLocalDate() }
    }

    /**
     * 待办请求码 = 基址 + todoId **原值**（不再取模）。
     *
     * 取模会让两个不同的待办共用一个 `PendingIntent`，而后者的
     * `FLAG_UPDATE_CURRENT` 会改写前者的时刻与内容 —— 一个待办不响、
     * 另一个在错误时间响且内容错乱。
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
     * 兼容扫描/钳制区间。
     *
     * 老版本是 `todoId % 2048`，所以历史闹钟的请求码全部落在
     * `[5000, 5000+2048)` 内 —— [cancelAll] 仍按这个区间扫，
     * 保证升级后能把旧闹钟清干净。
     */
    private const val LEGACY_SCAN_RANGE = 2048

    /**
     * 内容全部塞进 extras：响铃时进程可能已被杀，接收器不能碰数据库。
     *
     * `data` 参与 `PendingIntent` 的等价判断，是"不同待办永不互相顶掉"的
     * 第二重保险（第一重是请求码不再取模）。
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

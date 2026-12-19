package com.unischedule.reminder

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import com.unischedule.UniScheduleApp
import com.unischedule.data.entity.ScheduleEvent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.time.ZoneId
import java.util.Collections
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 把提醒策略落成 AlarmManager 的闹钟。
 *
 * ## 滚动窗口
 *
 * 每次重排只会安排未来 [WINDOW_DAYS] 天内的提醒，而不是整个学期 ——
 * 一次几百个 PendingIntent 既浪费内存，也撑爆某些 ROM 的闹钟上限。
 * 窗口由三件事续上：
 *  1. [ReminderWorker] 的周期任务（6 小时一轮，即使漏掉前面的钩子也会续）
 *  2. 数据变化钩子：文件导入、日历导入、设置改动后立刻重排
 *  3. **响铃即续期**（[rollForward]）—— 每次真的响了一声，顺手把窗口往前推。
 *     这一条是"应用长期不被打开"场景下的最后保险：只要响过一次，
 *     后面的窗口就自己接上了，不再完全依赖 WorkManager 能否被系统调度。
 *
 * ## 重排即覆盖
 *
 * 每次重排先 cancelAll 再重建：AlarmManager 的闹钟按 (PendingIntent 相等性)
 * 去重，改设置后残留的旧闹钟必须显式清掉，否则「关了提醒还在响」。
 *
 * ## 为什么"清掉旧闹钟"不能只靠这里
 *
 * 重排只在上面三个时机发生。用户放假 7 天不打开应用 → 假期前排下的窗口
 * 原样生效、到点就响，这就是历史 bug「假期照响（响的还确实是那天课表里的课）」。
 * 因此响铃瞬间还有一道独立的核对，见 [ReminderDelivery]。
 *
 * ## 记账为什么要存"请求码 + data URI"两样
 *
 * 请求码只决定"槽位"，`Intent.data` 决定"身份"（两者都参与
 * `PendingIntent` 的等价判断）。只记请求码的话，取消时重建出的 Intent
 * 与排程时不等价（`data` 对不上），`FLAG_NO_CREATE` 就会返回 null，
 * 闹钟变成"系统里有、应用取消不掉"的孤儿 —— 也就是"关了提醒还在响"。
 * 所以每个槽位把当时用的 `data` 一起存下来（见 [IntentRecord]）。
 */
object ReminderScheduler {

    /** 每次排未来多少天的提醒。与 [ReminderWindow.WINDOW_DAYS] 必须一致 */
    const val WINDOW_DAYS = ReminderWindow.WINDOW_DAYS

    /** 上一轮重排实际生效的最低档位。设置页用它把"被降级"这件事说清楚 */
    @Volatile
    var lastTier: AlarmTier? = null
        private set

    /**
     * 复排的并发闸门。
     *
     * 重排 = 读记账 → 取消 → 重建 → 写记账，中间要 await 数据库查询，
     * **不是原子的**。两个调用者并发跑（例如响铃后的续期撞上 WorkManager）
     * 会互相覆盖记账：后写的那次把自己的码存下去，把对方排的闹钟变成
     * "系统里有、账本里没有"的孤儿 —— 取消不掉，也就永远关不掉。
     * 用一个标志保证同时只有一次重排在进行（真忙时后来者直接跳过，
     * 因为正在进行的那次本来就会把窗口推到同样的位置）。
     */
    private val rescheduling = AtomicBoolean(false)

    /** 续期用的应用级作用域（只在"响铃后顺手续期""权限恢复"这类场景用） */
    private val rollScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /**
     * 按当前设置重排全部提醒。
     * @return 实际安排的条数（fireAt 已过的不算）
     */
    suspend fun reschedule(context: Context): Int {
        val app = context.applicationContext
        cancelAll(app)

        val store = ReminderStore(app)
        if (store.mode == ReminderMode.NONE) {
            android.util.Log.i(TAG, "提醒模式 NONE，全部关闭")
            lastTier = null
            return 0
        }

        val db = (app as UniScheduleApp).database
        val now = System.currentTimeMillis()
        val to = ReminderWindow.windowEnd(now)
        val events = db.scheduleEventDao().getUpcomingForReminder(now, to)

        // 每个事件自己的提前量：CUSTOM 用逐课设置，其余两种用设置页的统一值
        val leadOf: (ScheduleEvent) -> Int = { e ->
            if (store.mode == ReminderMode.CUSTOM) e.reminderMinutesBefore
            else store.leadMinutes
        }

        // 「第一节课」模式需要按天/时段分组，交给策略层
        val specs = ReminderPolicy.compute(
            events = events,
            mode = store.mode,
            leadMinutes = leadOf,
            zone = ZoneId.systemDefault(),
            from = now,
            to = to
        )

        val alarmManager = app.getSystemService(AlarmManager::class.java)
        // 多线程访问（rollForward 与本次重排可能交叠），用同步集合串行化 add
        val records = Collections.synchronizedList(mutableListOf<IntentRecord>())
        var scheduled = 0
        var lowestTier: AlarmTier? = null

        specs.asSequence()
            .filter { it.fireAt > now }
            .take(ReminderWindow.MAX_ALARMS_PER_WINDOW)
            .forEach { spec ->
                val record = IntentRecord.of(spec.eventId)
                val pi = buildPendingIntent(app, record, spec)
                val tier = AlarmSetter.schedule(alarmManager, spec, pi, alarmIconIntent(app))
                // 记录"最弱"的那一档：只要有一条掉到非精确，设置页就该提示
                lowestTier = when {
                    lowestTier == null -> tier
                    tier.ordinal > lowestTier!!.ordinal -> tier
                    else -> lowestTier
                }
                records += record
                scheduled++
            }

        saveRecords(app, records.toList())
        lastTier = lowestTier
        android.util.Log.i(
            TAG, "重排完成: 模式=${store.mode} 候选事件=${events.size} " +
                "spec=${specs.size} 实际安排=$scheduled 最低档位=${lowestTier ?: "无"}"
        )
        return scheduled
    }

    /**
     * 响铃后把窗口往前推一格。
     *
     * 与 [reschedule] 的唯一区别是它**不阻塞调用者**，而且自带并发闸门：
     * 正在重排时直接返回，不排队（排队没有意义 —— 进行中的那次会把窗口
     * 推到完全相同的位置）。
     *
     * 这一步是"应用长期没被打开"时的关键续命手段：`ReminderWorker` 的
     * 周期任务在国产 ROM 上会被冻结，但只要闹钟响过一次，
     * 后面的 7 天就被重新排上了。
     */
    fun rollForward(context: Context, reason: String) {
        if (!rescheduling.compareAndSet(false, true)) {
            android.util.Log.i(TAG, "已有重排在跑，跳过续期（$reason）")
            return
        }
        val app = context.applicationContext
        rollScope.launch {
            try {
                val n = reschedule(app)
                android.util.Log.i(TAG, "窗口续期完成（$reason）: $n 条")
            } catch (e: Exception) {
                android.util.Log.w(TAG, "窗口续期失败（$reason）", e)
            } finally {
                rescheduling.set(false)
            }
        }
    }

    private const val TAG = "ReminderScheduler"

    private const val PREFS = "reminder_scheduled"
    private const val KEY_RECORDS = "records"
    private const val KEY_JSON_CODE = "code"

    /**
     * 记账里事件 id 的键名。
     *
     * **不要用 "uri"** —— 存进去的是 id（Long），重建 data 用
     * [ReminderWindow.classReminderUri]，键名与内容对不上会在调试时误导人。
     */
    private const val KEY_JSON_EVENT_ID = "event_id"

    /**
     * 一个已排闹钟的完整身份。
     *
     * @param code `AlarmManager` 的请求码（= 槽位）
     * @param eventId 事件 id。取消时要用它重建出**逐字相同**的 `data`，
     *   否则 `FLAG_NO_CREATE` 取不回已经排下的那个 PendingIntent
     */
    data class IntentRecord(val code: Int, val eventId: Long) {
        /** 与排程时使用的 data 完全一致 */
        val dataUri: String get() = ReminderWindow.classReminderUri(eventId)

        companion object {
            fun of(eventId: Long): IntentRecord =
                IntentRecord(ReminderWindow.requestCodeOf(eventId), eventId)
        }
    }

    /**
     * 诊断用：我们自己已排程的提醒条数与最近一条的响铃时刻。
     *
     * **不能拿 `AlarmManager.nextAlarmClock` 充数** —— 那是系统里所有应用的
     * 下一个闹钟，多半是别的 App 的，显示给用户会误导（实测就是如此）。
     * 这里按与排程完全相同的策略重算一遍，得到的是确确实实属于本应用的。
     */
    suspend fun pendingSummary(context: Context): Pair<Int, Long?> {
        val app = context.applicationContext

        // 直接读记账，不再扫请求码区间（每次进设置页都要跑，扫一遍太浪费）
        val count = loadRecords(app).size

        // 用与排程同样的输入重算最近一条
        val store = ReminderStore(app)
        if (store.mode == ReminderMode.NONE) return count to null

        val now = System.currentTimeMillis()
        val to = ReminderWindow.windowEnd(now)
        val events = (app as UniScheduleApp).database.scheduleEventDao()
            .getUpcomingForReminder(now, to)
        val next = ReminderPolicy.compute(
            events = events,
            mode = store.mode,
            leadMinutes = { e ->
                if (store.mode == ReminderMode.CUSTOM) e.reminderMinutesBefore
                else store.leadMinutes
            },
            zone = ZoneId.systemDefault(),
            from = now,
            to = to
        ).map { it.fireAt }.filter { it > now }.minOrNull()

        return count to next
    }

    /**
     * 取消本应用排下的全部课程提醒。
     *
     * ## 为什么不能「扫一遍请求码区间」
     *
     * 最初的写法是遍历请求码区间、用 `FLAG_NO_CREATE` 取回再取消，
     * 取不到时还「兜底新建一个再取消」——**那个兜底会真的创建出几千个
     * PendingIntent**。进一次提醒设置页会触发两三次重排，于是每次进页面
     * 就要发出两万多次 binder 调用，手机直接卡住甚至闪退（真机实测）。
     *
     * 现在的做法：把**实际排过的槽位（含身份）**存下来，只取消这些（通常几十个）。
     * 取消时严格用 `FLAG_NO_CREATE`，取不到就跳过，绝不创建。
     *
     * ## 为什么每种身份要试多个候选
     *
     * 升级兼容：老版本（v1.8 及以前）排的闹钟
     *  - 请求码是 `eventId % 4096`（新版是 `eventId` 原值）
     *  - Intent 没有 `data`（新版带 `eventId` 的 data URI）
     *
     * `PendingIntent` 的等价判断把这两样都算在内，所以每一个老闹钟都要用
     * "老码 + 无 data" 的形态才取得回来。漏掉任何一种，它就会带上"应用再也
     * 取消不掉"的孤儿身份继续响 —— 那正是历史 bug 里"关了提醒还在响"的成因。
     */
    fun cancelAll(context: Context) {
        val app = context.applicationContext
        val alarmManager = app.getSystemService(AlarmManager::class.java)

        val candidates = mutableListOf<Pair<Int, Intent>>()
        loadRecords(app).forEach { record ->
            // 1) 新形态：原码 + 带 data
            candidates += record.code to intentFor(app, record)
            // 2) 老形态：老码（取模）+ 无 data
            val legacyCode = (record.eventId % LEGACY_CODE_RANGE).toInt()
            if (legacyCode != record.code) {
                candidates += legacyCode to Intent(app, AlarmReceiver::class.java)
            }
            // 3) 新码 + 无 data（防御：万一某次升级只改了码没改 data）
            candidates += record.code to Intent(app, AlarmReceiver::class.java)
        }

        candidates.forEach { (code, intent) ->
            val pi = PendingIntent.getBroadcast(
                app, code, intent,
                PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE
            ) ?: return@forEach
            alarmManager.cancel(pi)
            pi.cancel()
        }
        saveRecords(app, emptyList())
    }

    /** 老版本的取模基数 */
    private const val LEGACY_CODE_RANGE = 4096

    /**
     * 排程与取消**必须**共用这一个构造函数。
     *
     * `PendingIntent` 的身份由 (请求码 + `Intent` 的 `filterEquals` + flags) 决定，
     * 两处只要有一处少设/多设了 `data`，取消就会取回 null ——
     * 闹钟变成"系统里有、应用管不着"的孤儿。
     */
    private fun intentFor(context: Context, record: IntentRecord) =
        Intent(context, AlarmReceiver::class.java).apply {
            data = Uri.parse(record.dataUri)
        }

    // ---------------- 已排程槽位的记账 ----------------

    /**
     * 用 JSON 而不是 `putStringSet`：一个槽位要存两个字段（码 + 事件 id），
     * 字符串集合塞不下。用 `org.json` 是 Android 平台自带的，不引新依赖。
     */
    private fun loadRecords(context: Context): List<IntentRecord> {
        val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_RECORDS, null)
            ?: return legacyRecords(context)

        return runCatching {
            val array = JSONArray(raw)
            (0 until array.length()).mapNotNull { i ->
                val obj = array.optJSONObject(i) ?: return@mapNotNull null
                val code = obj.optInt(KEY_JSON_CODE, Int.MIN_VALUE)
                val eventId = obj.optLong(KEY_JSON_EVENT_ID, Long.MIN_VALUE)
                if (code == Int.MIN_VALUE || eventId == Long.MIN_VALUE) null
                else IntentRecord(code, eventId)
            }
        }.getOrElse {
            // 记账损坏时不能假装"没有闹钟"（那会留下取消不掉的孤儿），
            // 退回旧版记账至少能把大部分清掉
            android.util.Log.w(TAG, "记账解析失败，退回旧格式", it)
            legacyRecords(context)
        }
    }

    /**
     * 旧版记账（只有一个请求码字符串集合）的还原。
     *
     * 旧版码 = `eventId % 4096`，所以对 id < 4096 的事件可以原样还原成
     * (code = eventId)。id 更大的事件还原不准确，但 [cancelAll] 同时会按
     * "老码 + 无 data"再试一次，照样能清掉。
     */
    private fun legacyRecords(context: Context): List<IntentRecord> =
        legacyCodes(context).map { IntentRecord(it, it.toLong()) }

    private fun saveRecords(context: Context, records: List<IntentRecord>) {
        val json = JSONArray().apply {
            records.forEach { r ->
                put(
                    JSONObject().apply {
                        put(KEY_JSON_CODE, r.code)
                        put(KEY_JSON_EVENT_ID, r.eventId)
                    }
                )
            }
        }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_RECORDS, json.toString())
            // 旧键清掉，避免两套记账并存互相打架
            .remove(LEGACY_KEY_CODES)
            .apply()
    }

    private const val LEGACY_KEY_CODES = "codes"

    private fun legacyCodes(context: Context): Set<Int> =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getStringSet(LEGACY_KEY_CODES, emptySet())
            // getStringSet 返回的是内部集合的活引用，必须复制；
            // 直接遍历它在别的线程改写时可能抛 ConcurrentModificationException
            .orEmpty()
            .mapNotNull { it.toIntOrNull() }
            .toSet()

    /**
     * 提醒内容全部放进 Intent extras —— 响铃时 Receiver 不需要读数据库就能
     * 发通知（进程被杀后闹钟照样能把通知发出来）。
     *
     * `data` 必须设置：它参与 `PendingIntent` 的等价判断，是"不同事件永不
     * 互相顶掉"的硬保险（旧版靠 `eventId % 4096` 区分，必然撞车）。
     */
    private fun buildPendingIntent(
        context: Context,
        record: IntentRecord,
        spec: ReminderPolicy.ReminderSpec
    ): PendingIntent {
        val intent = intentFor(context, record).apply {
            putExtra(AlarmReceiver.EXTRA_TITLE, spec.title)
            putExtra(AlarmReceiver.EXTRA_START_TIME, spec.startTime)
            putExtra(AlarmReceiver.EXTRA_LOCATION, spec.location)
            putExtra(AlarmReceiver.EXTRA_EVENT_ID, spec.eventId)
            // 提前量随闹钟一起带走：通知里要写「还有 X 分钟上课」，
            // 而它必须与用户设置的提前时间一致
            putExtra(AlarmReceiver.EXTRA_LEAD_MINUTES, spec.leadMinutes)
        }
        return PendingIntent.getBroadcast(
            context, record.code, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    /** 点状态栏闹钟图标 → 打开提醒设置页（系统用它展示「已设闹铃」） */
    private fun alarmIconIntent(context: Context): PendingIntent =
        PendingIntent.getActivity(
            context, 0,
            Intent(context, com.unischedule.ui.reminder.ReminderSettingsActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
}

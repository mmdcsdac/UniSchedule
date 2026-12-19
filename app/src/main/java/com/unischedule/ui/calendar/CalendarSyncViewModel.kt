package com.unischedule.ui.calendar

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.unischedule.R
import com.unischedule.UniScheduleApp
import com.unischedule.data.calendar.CalendarBridge
import com.unischedule.data.calendar.CalendarInfo
import com.unischedule.data.entity.ScheduleEvent
import com.unischedule.data.util.Fingerprint
import com.unischedule.ui.timetable.WeekMath
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.ZoneId

/**
 * 日历同步页的状态机：导出（课表 → 系统日历）与导入（系统日历 → 课表）。
 *
 * ## 导出策略：只导没导过的
 *
 * 每条事件用 calendar_event_id 记账（Room 里已有），导出时只取
 * `calendar_event_id IS NULL` 的。用户「再导一次」不会产生重复 ——
 * 系统日历侧被用户手动删掉的情况留给 Phase 7 的同步对账处理。
 *
 * ## 导入策略：与文件导入同一套去重
 *
 * 指纹（title|start|location）唯一索引 + 宽松键（title|start|group）
 * 双保险 —— 用户先导了文件再导日历、或反过来，都不会出现重复课。
 * 预览先算好「新增 / 已有」，让用户确认后再真正写库。
 */
class CalendarSyncViewModel(app: Application) : AndroidViewModel(app) {

    private val db = (app as UniScheduleApp).database
    private val zone: ZoneId = ZoneId.systemDefault()
    private val appContext = app.applicationContext

    private val _calendars = MutableStateFlow<List<CalendarInfo>?>(null)
    val calendars: StateFlow<List<CalendarInfo>?> = _calendars.asStateFlow()

    /** 导入范围 [from, to)。学期边界 ±7 天；无数据时近 9 个月 */
    private val _range = MutableStateFlow<Pair<Long, Long>?>(null)
    val range: StateFlow<Pair<Long, Long>?> = _range.asStateFlow()

    private val _busy = MutableStateFlow(false)
    val busy: StateFlow<Boolean> = _busy.asStateFlow()

    /** 一次性消息（结果 toast / 错误提示）。消费后置 null */
    private val _message = MutableStateFlow<String?>(null)
    val message: StateFlow<String?> = _message.asStateFlow()

    private val _importPreview = MutableStateFlow<ImportPreview?>(null)
    val importPreview: StateFlow<ImportPreview?> = _importPreview.asStateFlow()

    /** 用户勾选的日历（导入范围） */
    val selectedCalendarIds = LinkedHashSet<Long>()

    /** 学期第 1 周周一（导入事件的周次推导用） */
    private var week1Monday: Long? = null

    /** 当前生效的作息表（日历事件推节次用；没有用户表时回退默认） */
    private var activeTable: com.unischedule.parser.PeriodTimeTable =
        com.unischedule.parser.PeriodTimeTable.DEFAULT

    init {
        viewModelScope.launch {
            val dao = db.scheduleEventDao()
            val earliestStart = dao.getEarliestStart()
            val from = earliestStart
                ?.minus(7L * 24 * 3600 * 1000)
                ?: (System.currentTimeMillis() - 90L * 24 * 3600 * 1000)
            val to = (dao.getLatestEnd()
                ?.plus(7L * 24 * 3600 * 1000))
                ?: (System.currentTimeMillis() + 180L * 24 * 3600 * 1000)
            week1Monday = earliestStart?.let {
                WeekMath.semesterWeek1Monday(it, dao.getMinWeek(), zone)
            }
            activeTable = com.unischedule.data.entity.resolveActivePeriodTable(
                db.periodTableDao().getAll(), System.currentTimeMillis()
            )?.let { com.unischedule.parser.PeriodTimeTable(it.entries()) }
                ?: com.unischedule.parser.PeriodTimeTable.DEFAULT
            _range.value = from to to
            reloadCalendars()
        }
    }

    fun reloadCalendars() {
        val range = _range.value ?: return
        viewModelScope.launch {
            _busy.value = true
            try {
                _calendars.value = withContext(Dispatchers.IO) {
                    CalendarBridge.listCalendars(appContext, range.first, range.second, withEventCount = true)
                }
            } catch (e: Exception) {
                // Provider 报错（URI 不合法、权限被回收等）不能把 App 带崩，
                // 转成提示信息让用户知道这条链路不通
                _message.value = appContext.getString(
                    R.string.cal_sync_fetch_failed
                ) + (e.message?.let { "（$it）" } ?: "")
            } finally {
                _busy.value = false
            }
        }
    }

    // ---------------- 导出 ----------------

    /**
     * 导出到 [calendarId]。
     *
     * 先查一次「该日历里已有的 (标题, 开始时间)」—— 用户换日历重导时，
     * calendar_event_id 记账对不上新日历，靠这个兜底防重。
     */
    fun exportTo(calendarId: Long) {
        viewModelScope.launch {
            _busy.value = true
            try {
                val result = withContext(Dispatchers.IO) { doExport(calendarId) }
                _message.value = if (result == 0) {
                    appContext.getString(R.string.cal_sync_export_nothing)
                } else {
                    appContext.getString(R.string.cal_sync_export_done, result)
                }
            } catch (e: Exception) {
                _message.value = appContext.getString(
                    R.string.cal_sync_fetch_failed
                ) + (e.message?.let { "（$it）" } ?: "")
            } finally {
                _busy.value = false
            }
        }
    }

    private suspend fun doExport(calendarId: Long): Int {
        val dao = db.scheduleEventDao()
        val pending = dao.getNotExported()
        if (pending.isEmpty()) return 0

        // 目标日历里已有的 (标题, 开始) 对 —— 跨日历重导的兜底去重
        val range = _range.value
        val existing = if (range != null) {
            CalendarBridge.queryEvents(appContext, listOf(calendarId), range.first, range.second)
        } else {
            emptyList()
        }
        val existingKeys = existing.map {
            it.title?.trim().orEmpty() to it.startTime
        }.toHashSet()

        val fresh = pending.filter { (it.title to it.startTime) !in existingKeys }
        if (fresh.isEmpty()) return 0

        val calendarIds = CalendarBridge.exportEvents(appContext, fresh, calendarId, zone)
        // applyBatch 是单事务：成功时结果数与 fresh 一致，逐条记账
        fresh.forEachIndexed { i, event ->
            if (i < calendarIds.size) {
                dao.linkCalendarEvent(event.id, calendarIds[i])
            }
        }
        return fresh.size
    }

    // ---------------- 导入 ----------------

    fun resetImportPreview() {
        _importPreview.value = null
    }

    /** 拉取所选日历的事件并生成预览（不写库）。返回预览；事件为空返回 null 并提示 */
    fun buildImportPreview() {
        val ids = selectedCalendarIds.toList()
        if (ids.isEmpty()) {
            _message.value = appContext.getString(R.string.cal_sync_no_calendar_selected)
            return
        }
        val range = _range.value ?: return
        viewModelScope.launch {
            _busy.value = true
            try {
                val preview = withContext(Dispatchers.IO) {
                    val external = CalendarBridge.queryEvents(
                        appContext, ids, range.first, range.second
                    )
                    computePreview(external)
                }
                if (preview == null) {
                    _message.value = appContext.getString(R.string.cal_sync_import_empty)
                } else {
                    _importPreview.value = preview
                }
            } catch (e: Exception) {
                _message.value = appContext.getString(
                    R.string.cal_sync_fetch_failed
                ) + (e.message?.let { "（$it）" } ?: "")
            } finally {
                _busy.value = false
            }
        }
    }

    /**
     * 把外部事件映射成课表事件，算好「新增 / 已有」。
     *
     * 已有 = 宽松键（课名+开始时刻+分组）在库里出现过 —— 与文件导入
     * 同一套跨来源判据，用户先导文件再导日历不会出现重复课。
     */
    private suspend fun computePreview(external: List<com.unischedule.data.calendar.ExternalCalendarEvent>): ImportPreview? {
        // 周锚点兜底：数据库是空的（首次从日历导入）时，用「最早一条日历事件
        // 所在周的周一」当学期第 1 周 —— 与文件导入的推导同一套假设：
        // 课表最早的事件在第 1 周。这个假设写进了 WeekMath 的注释。
        val anchor = week1Monday
            ?: external.minOfOrNull { it.startTime }
                ?.let { WeekMath.weekMonday(it, zone) }
        val mapped = external.mapNotNull { CalendarMapper.map(it, anchor, zone, activeTable) }
        if (mapped.isEmpty()) return null

        val dao = db.scheduleEventDao()
        val existingKeys = HashSet<String>()
        mapped.map { it.startTime }.distinct().chunked(500).forEach { chunk ->
            existingKeys += dao.findLooseKeysAt(chunk)
        }
        val fresh = mapped.filter {
            Fingerprint.looseKey(it.title, it.startTime, it.groupTag) !in existingKeys
        }
        return ImportPreview(
            total = mapped.size,
            fresh = fresh,
            skipped = mapped.size - fresh.size
        )
    }

    /** 确认后写库。靠唯一索引兜底，竞态下也不会重复 */
    fun confirmImport() {
        val preview = _importPreview.value ?: return
        viewModelScope.launch {
            _busy.value = true
            try {
                val inserted = withContext(Dispatchers.IO) {
                    val ids = db.scheduleEventDao().insertAll(preview.fresh)
                    // 数据变了，重排闹铃（失败不阻断导入，周期任务兜底）
                    runCatching {
                        com.unischedule.reminder.ReminderScheduler.reschedule(appContext)
                    }
                    ids.count { it > 0 }
                }
                _importPreview.value = null
                _message.value = appContext.getString(R.string.cal_sync_import_done, inserted)
            } catch (e: Exception) {
                _message.value = appContext.getString(
                    R.string.cal_sync_fetch_failed
                ) + (e.message?.let { "（$it）" } ?: "")
            } finally {
                _busy.value = false
            }
        }
    }

    fun consumeMessage() {
        _message.value = null
    }

    fun toggleCalendar(id: Long) {
        if (!selectedCalendarIds.add(id)) selectedCalendarIds.remove(id)
        // 勾选变化 → 上一次的预览作废
        _importPreview.value = null
    }

    /** 用户选中的日历是否为空（初始化后默认全选） */
    fun ensureSelectionDefault() {
        if (selectedCalendarIds.isNotEmpty()) return
        _calendars.value?.forEach { selectedCalendarIds += it.id }
    }
}

/** 导入预览：算好再让用户确认，不直接写库 */
data class ImportPreview(
    val total: Int,
    /** 真正要写入的事件 */
    val fresh: List<ScheduleEvent>,
    /** 与库里已有记录撞宽松键的数量 */
    val skipped: Int
)

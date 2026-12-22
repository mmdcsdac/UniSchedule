package com.unischedule.ui.timetable

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.unischedule.UniScheduleApp
import com.unischedule.data.entity.ScheduleEvent
import com.unischedule.data.entity.Todo
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.time.ZoneId

/**
 * 周视图的状态。
 *
 * ## 为什么按「日期周」而不是「教学周」取数据
 *
 * 每条事件都带着绝对时间（epoch millis），真正的权威是时间本身。
 * 按 [currentMonday, +7天) 过滤，展示的就是**真实发生过的日期**；
 * 「第 N 周」只是标签（由窗口内事件的 weekNumber 众数、或锚点推算），
 * 错了也只错标签，不错数据。
 *
 * ## 为什么是 Activity 作用域
 *
 * 底部导航用 show/hide 切 Tab，Fragment 不会销毁重建。
 * ViewModel 挂在 Activity 上，「切到网站页再切回来，还停在上次看的周」
 * 这个体验才成立。挂在 Fragment 上会跟着销毁丢状态。
 */
class TimetableViewModel(app: Application) : AndroidViewModel(app) {

    private val db = (app as UniScheduleApp).database
    private val zone: ZoneId = ZoneId.systemDefault()

    // ---------------- 当前周 ----------------

    private val _currentMonday = MutableStateFlow(
        WeekMath.weekMonday(System.currentTimeMillis(), zone)
    )
    val currentMonday: StateFlow<Long> = _currentMonday.asStateFlow()

    // ---------------- 学期边界（响应式加载） ----------------

    /**
     * 学期边界与学期第 1 周周一。
     *
     * 不能一次性加载：日历同步页可以在「数据库还是空的」的时候导入数据，
     * 一次性加载会把 null 边界永久固化。改为观察 count ——
     * 数据来了（文件导入 / 日历导入）就重新算一遍边界。
     */
    val bounds: StateFlow<SemesterBounds?> = db.scheduleEventDao().observeCount()
        .flatMapLatest { count ->
            flow {
                if (count == 0) {
                    emit(null)
                } else {
                    emit(loadBounds())
                }
            }
        }
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    private suspend fun loadBounds(): SemesterBounds {
        val dao = db.scheduleEventDao()
        val earliestStart = dao.getEarliestStart()
        val earliestWeek = dao.getMinWeek()
        val week1Monday = earliestStart?.let {
            WeekMath.semesterWeek1Monday(it, earliestWeek, zone)
        }
        return SemesterBounds(
            earliestStart = earliestStart,
            latestEnd = dao.getLatestEnd(),
            minWeek = dao.getMinWeek(),
            maxWeek = dao.getMaxWeek(),
            maxPeriodEnd = dao.getMaxPeriodEnd() ?: BlockLayout.MAX_PERIOD,
            week1Monday = week1Monday
        )
    }

    // ---------------- 数据流 ----------------

    /** 当前周的事件。Room Flow → 导入新数据后课表自动刷新，无需手动通知 */
    val events: Flow<List<ScheduleEvent>> = _currentMonday.flatMapLatest { monday ->
        db.scheduleEventDao().observeBetween(
            monday, WeekMath.weekEndExclusive(monday, zone)
        )
    }

    /** 全部待办：日程转成课表块，截止时间画成截止线，完成后 Flow 自动移除 */
    val todos: StateFlow<List<Todo>> = db.todoDao().observeAll()
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    /** 数据库里一条课程都没有（首次启动的空状态） */
    val isEmpty: Flow<Boolean> =
        db.scheduleEventDao().observeCount().map { it == 0 }

    /**
     * 当前生效的作息表（用户可编辑的夏/冬令时表）。
     *
     * 解析缺时间的课表、日历导入推算节次、网格反查都用它。
     * 没有任何用户表时回退 [com.unischedule.parser.PeriodTimeTable.DEFAULT]。
     */
    val activePeriodTable: StateFlow<com.unischedule.parser.PeriodTimeTable> =
        db.periodTableDao().observeAll()
            .map { tables ->
                com.unischedule.data.entity.resolveActivePeriodTable(
                    tables, System.currentTimeMillis()
                )?.let { com.unischedule.parser.PeriodTimeTable(it.entries()) }
                    ?: com.unischedule.parser.PeriodTimeTable.DEFAULT
            }
            .stateIn(
                viewModelScope,
                SharingStarted.Eagerly,
                com.unischedule.parser.PeriodTimeTable.DEFAULT
            )

    // ---------------- 操作 ----------------

    fun goPrevWeek() {
        _currentMonday.value -= WeekMath.WEEK_MILLIS
    }

    fun goNextWeek() {
        _currentMonday.value += WeekMath.WEEK_MILLIS
    }

    fun goToday() {
        _currentMonday.value = WeekMath.weekMonday(System.currentTimeMillis(), zone)
    }

    /** 跳转到指定教学周（周次选择器用）。无锚点时忽略 */
    fun jumpToWeek(weekNumber: Int) {
        val anchor = bounds.value?.week1Monday ?: return
        _currentMonday.value = anchor + (weekNumber - 1) * WeekMath.WEEK_MILLIS
    }

    /**
     * 当前周是第几教学周。
     *
     * 优先取窗口内事件的 weekNumber 众数 —— 数据自带的周次最可信；
     * 窗口里没课（假期、开学前）时用锚点推算。
     */
    fun weekNumberOf(monday: Long, windowEvents: List<ScheduleEvent>): Int? {
        val fromData = windowEvents.mapNotNull { it.weekNumber }
            .groupingBy { it }
            .eachCount()
            .maxByOrNull { it.value }
            ?.key
        if (fromData != null) return fromData
        return WeekMath.weekNumberOf(monday, bounds.value?.week1Monday)
    }
}

/**
 * 学期边界。
 *
 * [week1Monday] 是「第 1 周周一」—— 由最早事件的日期反推，
 * 见 [WeekMath.semesterWeek1Monday] 的推导说明。
 */
data class SemesterBounds(
    val earliestStart: Long?,
    val latestEnd: Long?,
    val minWeek: Int?,
    val maxWeek: Int?,
    val maxPeriodEnd: Int,
    val week1Monday: Long?
)

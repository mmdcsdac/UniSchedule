package com.unischedule.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.Context
import android.content.Intent
import android.widget.RemoteViews
import android.widget.RemoteViewsService
import com.unischedule.R
import com.unischedule.UniScheduleApp
import com.unischedule.ui.MainActivity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * 今日课程桌面小组件。
 *
 * ## 数据获取
 *
 * 直接查 Room（今日 00:00 到明日 00:00 的事件）。查询量很小，
 * RemoteViewsFactory 的 onDataSetChanged 里同步跑一次即可 ——
 * 相比 WorkManager + 缓存文件的方案，少一整条数据通路。
 *
 * ## 刷新时机
 *
 * - 系统按 updatePeriodMillis（30 分钟，最小值）定期回调 onUpdate
 * - 用户改课表后，桌面上的数据要到下一次更新才变 ——
 *   小组件的固有限制，任何方案都一样，文档里说清楚即可
 */
class TodayClassesWidget : AppWidgetProvider() {

    override fun onUpdate(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetIds: IntArray
    ) {
        appWidgetIds.forEach { id ->
            appWidgetManager.updateAppWidget(id, buildViews(context, appWidgetManager, id))
        }
    }

    private fun buildViews(
        context: Context,
        manager: AppWidgetManager,
        widgetId: Int
    ): RemoteViews {
        val views = RemoteViews(context.packageName, R.layout.widget_today_classes)

        // 表头：日期 + 点击回 App
        val today = LocalDate.now(ZoneId.systemDefault())
        views.setTextViewText(
            R.id.tvWidgetDate,
            today.format(DateTimeFormatter.ofPattern("M月d日 EEEE"))
        )
        views.setOnClickPendingIntent(
            R.id.widgetHeader,
            openApp(context, widgetId)
        )

        // 列表数据由 RemoteViewsService 提供
        val listIntent = Intent(context, TodayClassesService::class.java)
        views.setRemoteAdapter(R.id.widgetList, listIntent)
        views.setPendingIntentTemplate(R.id.widgetList, openApp(context, widgetId))
        views.setEmptyView(R.id.widgetList, R.id.tvWidgetEmpty)
        return views
    }

    private fun openApp(context: Context, widgetId: Int): PendingIntent =
        PendingIntent.getActivity(
            context, widgetId,
            Intent(context, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

    /** 列表数据源：今日课程 */
    class TodayClassesService : RemoteViewsService() {
        override fun onGetViewFactory(intent: Intent): RemoteViewsFactory =
            TodayClassesFactory(applicationContext)
    }

    class TodayClassesFactory(private val context: Context) :
        RemoteViewsService.RemoteViewsFactory {

        private var rows: List<com.unischedule.data.entity.ScheduleEvent> = emptyList()
        private val timeFmt = DateTimeFormatter.ofPattern("HH:mm")
        private val zone: ZoneId = ZoneId.systemDefault()

        override fun onCreate() = Unit

        override fun onDataSetChanged() {
            // 小查询直接同步跑；Room 已为 Flow 之外的场景提供 suspend 版本
            rows = runBlocking(Dispatchers.IO) {
                val now = System.currentTimeMillis()
                val zoned = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
                val dayStart = zoned.atStartOfDay(zone).toInstant().toEpochMilli()
                val dayEnd = zoned.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
                (context.applicationContext as UniScheduleApp)
                    .database.scheduleEventDao().getDay(dayStart, dayEnd)
            }
        }

        override fun getCount(): Int = rows.size

        override fun getViewAt(position: Int): RemoteViews {
            val event = rows[position]
            val views = RemoteViews(context.packageName, R.layout.widget_class_item)
            views.setTextViewText(R.id.tvWidgetTime, timeRange(event))
            views.setTextViewText(R.id.tvWidgetTitle, event.title)
            views.setTextViewText(
                R.id.tvWidgetLocation,
                event.location?.takeIf { it.isNotBlank() } ?: ""
            )
            return views
        }

        private fun timeRange(event: com.unischedule.data.entity.ScheduleEvent): String {
            val start = Instant.ofEpochMilli(event.startTime).atZone(zone).format(timeFmt)
            val end = Instant.ofEpochMilli(event.endTime).atZone(zone).format(timeFmt)
            return "$start–$end"
        }

        override fun getLoadingView(): RemoteViews? = null
        override fun getViewTypeCount(): Int = 1
        override fun getItemId(position: Int): Long = rows[position].id
        override fun hasStableIds(): Boolean = true
        override fun onDestroy() = Unit
    }
}

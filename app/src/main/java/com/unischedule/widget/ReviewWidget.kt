package com.unischedule.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.Context
import android.content.Intent
import android.widget.RemoteViews
import com.unischedule.R
import com.unischedule.UniScheduleApp
import com.unischedule.ui.review.ReviewSessionActivity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import java.time.LocalDate
import java.time.format.DateTimeFormatter

/**
 * 刷题桌面小组件。
 *
 * 显示当前到期题数与今日已答次数，点「开始刷题」直接进答题页；
 * 点标题进复习首页。查询量只有两条 COUNT，直接在 onUpdate 的 IO 线程同步完成。
 */
class ReviewWidget : AppWidgetProvider() {

    override fun onUpdate(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetIds: IntArray
    ) {
        appWidgetIds.forEach { id ->
            appWidgetManager.updateAppWidget(id, buildViews(context, id))
        }
    }

    private fun buildViews(context: Context, widgetId: Int): RemoteViews {
        val views = RemoteViews(context.packageName, R.layout.widget_review)
        val now = System.currentTimeMillis()
        val today = WidgetPresentation.todayStamp(now)
        val dayStart = WidgetPresentation.dayStartStamp(now)

        val (due, answered) = runBlocking(Dispatchers.IO) {
            val dao = (context.applicationContext as UniScheduleApp).database.reviewDao()
            dao.countDue(today) to dao.countAnsweredSince(dayStart)
        }

        views.setTextViewText(
            R.id.tvWidgetReviewDate,
            LocalDate.now().format(DateTimeFormatter.ofPattern("M月d日"))
        )
        views.setTextViewText(R.id.tvWidgetDue, WidgetPresentation.dueHeadline(due))
        views.setTextViewText(R.id.tvWidgetAnswered, WidgetPresentation.answeredSubline(answered))
        views.setOnClickPendingIntent(R.id.widgetReviewHeader, openReviewHome(context, widgetId))
        views.setOnClickPendingIntent(R.id.btnWidgetStart, openSession(context, widgetId))
        return views
    }

    private fun openReviewHome(context: Context, widgetId: Int): PendingIntent =
        PendingIntent.getActivity(
            context, widgetId,
            Intent(context, com.unischedule.ui.MainActivity::class.java)
                .putExtra(com.unischedule.ui.MainActivity.EXTRA_TAB,
                    com.unischedule.ui.MainActivity.TAB_REVIEW),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

    private fun openSession(context: Context, widgetId: Int): PendingIntent =
        PendingIntent.getActivity(
            context, widgetId + 100_000,
            Intent(context, ReviewSessionActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
}

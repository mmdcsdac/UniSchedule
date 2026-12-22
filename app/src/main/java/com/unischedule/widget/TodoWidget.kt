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
import com.unischedule.data.entity.Todo
import com.unischedule.ui.MainActivity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import java.time.LocalDate
import java.time.format.DateTimeFormatter

/**
 * 待办桌面小组件。
 *
 * 与今日课程组件同一套机制（标准 RemoteViews + RemoteViewsService），
 * 在 vivo / 华为 / 小米 / OPPO 等 ROM 上都能添加；不依赖厂商私有原子组件 SDK。
 * 展示最近 5 条未完成任务，点击任意条目直达待办页。
 */
class TodoWidget : AppWidgetProvider() {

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
        val views = RemoteViews(context.packageName, R.layout.widget_todo)
        views.setTextViewText(
            R.id.tvWidgetTodoDate,
            LocalDate.now().format(DateTimeFormatter.ofPattern("M月d日"))
        )
        views.setOnClickPendingIntent(R.id.widgetTodoHeader, openTodo(context, widgetId))

        val listIntent = Intent(context, TodoListService::class.java)
        views.setRemoteAdapter(R.id.widgetTodoList, listIntent)
        views.setPendingIntentTemplate(R.id.widgetTodoList, openTodo(context, widgetId))
        views.setEmptyView(R.id.widgetTodoList, R.id.tvWidgetTodoEmpty)
        return views
    }

    private fun openTodo(context: Context, widgetId: Int): PendingIntent =
        PendingIntent.getActivity(
            context, widgetId,
            Intent(context, MainActivity::class.java)
                .putExtra(MainActivity.EXTRA_TAB, MainActivity.TAB_TODO),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

    class TodoListService : RemoteViewsService() {
        override fun onGetViewFactory(intent: Intent): RemoteViewsFactory =
            TodoListFactory(applicationContext)
    }

    class TodoListFactory(private val context: Context) :
        RemoteViewsService.RemoteViewsFactory {

        private var rows: List<Todo> = emptyList()

        override fun onCreate() = Unit

        override fun onDataSetChanged() {
            rows = runBlocking(Dispatchers.IO) {
                (context.applicationContext as UniScheduleApp)
                    .database.todoDao().widgetTodos()
            }
        }

        override fun getCount(): Int = rows.size

        override fun getViewAt(position: Int): RemoteViews {
            val todo = rows[position]
            val views = RemoteViews(context.packageName, R.layout.widget_todo_item)
            views.setTextViewText(R.id.tvWidgetTodoCategory, todo.category)
            views.setTextViewText(R.id.tvWidgetTodoTitle, todo.title)
            views.setTextViewText(
                R.id.tvWidgetTodoDue,
                WidgetPresentation.todoDueText(todo.dueAt, System.currentTimeMillis())
            )
            views.setOnClickFillInIntent(R.id.widgetTodoRow, Intent())
            return views
        }

        override fun getLoadingView(): RemoteViews? = null
        override fun getViewTypeCount(): Int = 1
        override fun getItemId(position: Int): Long = rows[position].id
        override fun hasStableIds(): Boolean = true
        override fun onDestroy() = Unit
    }
}

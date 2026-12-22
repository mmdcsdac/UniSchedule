package com.unischedule.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.widget.RemoteViews
import android.widget.RemoteViewsService
import com.unischedule.R
import com.unischedule.UniScheduleApp
import com.unischedule.data.entity.Todo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import java.time.LocalDate
import java.time.format.DateTimeFormatter

/**
 * 待办桌面小组件。
 *
 * 与今日课程组件同一套机制（标准 RemoteViews + RemoteViewsService），
 * 在 vivo / 华为 / 小米 / OPPO 等 ROM 上都能添加；不依赖厂商私有原子组件 SDK。
 *
 * 交互贴近常见待办卡：顶部右侧显示未完成总数、每行左侧圆圈一键完成、
 * 底部「+」直接打开完整新建待办页（[TodoEditorActivity]），保存后直接回桌面。
 *
 * 兼容性：列表项的所有 setOnClickFillInIntent（点击意图填充）只绑定在 TextView 上，
 * 不在 FrameLayout / LinearLayout 等 ViewGroup 上绑定，避免部分 ROM 的桌面组件显示「无法添加小部件」。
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
        // 数据库繁忙或迁移中时降级显示 0，绝不让 onUpdate 抛异常导致桌面显示「无法添加小部件」
        val pendingCount = try {
            val dao = (context.applicationContext as UniScheduleApp).database.todoDao()
            runBlocking(Dispatchers.IO) { dao.pendingCountSync() }
        } catch (t: Throwable) {
            android.util.Log.e("TodoWidget", "读取未完成待办数失败", t)
            0
        }
        views.setTextViewText(R.id.tvWidgetTodoCount, pendingCount.toString())
        views.setTextViewText(
            R.id.tvWidgetTodoDate,
            LocalDate.now().format(DateTimeFormatter.ofPattern("M月d日"))
        )
        views.setOnClickPendingIntent(R.id.widgetTodoHeader, openTodo(context, widgetId))
        views.setOnClickPendingIntent(R.id.widgetTodoAdd, quickAdd(context, widgetId))

        val listIntent = Intent(context, TodoListService::class.java)
        views.setRemoteAdapter(R.id.widgetTodoList, listIntent)
        views.setPendingIntentTemplate(R.id.widgetTodoList, actionTemplate(context, widgetId))
        views.setEmptyView(R.id.widgetTodoList, R.id.tvWidgetTodoEmpty)
        return views
    }

    private fun openTodo(context: Context, widgetId: Int): PendingIntent =
        PendingIntent.getActivity(
            context, widgetId,
            Intent(context, com.unischedule.ui.MainActivity::class.java)
                .putExtra(com.unischedule.ui.MainActivity.EXTRA_TAB,
                    com.unischedule.ui.MainActivity.TAB_TODO),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

    private fun quickAdd(context: Context, widgetId: Int): PendingIntent =
        PendingIntent.getActivity(
            context, widgetId + 10_000,
            Intent(context, TodoEditorActivity::class.java)
                .putExtra(TodoEditorActivity.EXTRA_FROM_WIDGET, true)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

    /** 列表项点击模板：具体动作由每行的 fillInIntent 决定 */
    private fun actionTemplate(context: Context, widgetId: Int): PendingIntent =
        PendingIntent.getBroadcast(
            context, widgetId + 20_000,
            Intent(context, TodoWidgetActionReceiver::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

    companion object {
        /** 数据变更后立刻同步所有待办组件实例（含列表与计数） */
        fun refreshAll(context: Context) {
            val manager = AppWidgetManager.getInstance(context)
            val ids = manager.getAppWidgetIds(ComponentName(context, TodoWidget::class.java))
            ids.forEach { id ->
                val views = TodoWidget().buildViews(context, id)
                manager.updateAppWidget(id, views)
                manager.notifyAppWidgetViewDataChanged(id, R.id.widgetTodoList)
            }
        }
    }

    class TodoListService : RemoteViewsService() {
        override fun onGetViewFactory(intent: Intent): RemoteViewsFactory =
            TodoListFactory(applicationContext)
    }

    class TodoListFactory(private val context: Context) :
        RemoteViewsService.RemoteViewsFactory {

        private var rows: List<Todo> = emptyList()

        override fun onCreate() = Unit

        override fun onDataSetChanged() {
            rows = try {
                runBlocking(Dispatchers.IO) {
                    (context.applicationContext as UniScheduleApp)
                        .database.todoDao().widgetTodos()
                }
            } catch (t: Throwable) {
                android.util.Log.e("TodoWidget", "读取待办列表失败", t)
                emptyList()
            }
        }

        override fun getCount(): Int = rows.size

        override fun getViewAt(position: Int): RemoteViews {
            val todo = rows.getOrNull(position)
            val views = RemoteViews(context.packageName, R.layout.widget_todo_item)
            try {
                views.setInt(
                    R.id.widgetTodoRow, "setBackgroundResource",
                    if (position % 2 == 0) R.drawable.widget_todo_row_warm
                    else R.drawable.widget_todo_row_cool
                )
            } catch (t: Throwable) {
                android.util.Log.w("TodoWidget", "设置行背景失败，使用默认背景", t)
            }
            views.setTextViewText(R.id.tvWidgetTodoTitle, todo?.title.orEmpty())
            views.setTextViewText(
                R.id.tvWidgetTodoDue,
                if (todo == null) "" else WidgetPresentation.todoTimeText(
                    todo.category, todo.startAt, todo.dueAt, System.currentTimeMillis()
                )
            )
            // 所有点击意图只绑定在 TextView 上：圆圈完成，标题/时间打开待办页
            views.setOnClickFillInIntent(
                R.id.widgetTodoCheck,
                Intent()
                    .putExtra(TodoWidgetActionReceiver.EXTRA_ACTION,
                        TodoWidgetActionReceiver.ACTION_COMPLETE)
                    .putExtra(TodoWidgetActionReceiver.EXTRA_TODO_ID, todo?.id ?: -1L)
            )
            val openIntent = Intent().putExtra(
                TodoWidgetActionReceiver.EXTRA_ACTION,
                TodoWidgetActionReceiver.ACTION_OPEN
            )
            views.setOnClickFillInIntent(R.id.tvWidgetTodoTitle, openIntent)
            views.setOnClickFillInIntent(R.id.tvWidgetTodoDue, openIntent)
            return views
        }

        override fun getLoadingView(): RemoteViews? = null
        override fun getViewTypeCount(): Int = 1
        override fun getItemId(position: Int): Long = rows[position].id
        override fun hasStableIds(): Boolean = true
        override fun onDestroy() = Unit
    }
}

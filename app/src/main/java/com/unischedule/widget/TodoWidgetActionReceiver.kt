package com.unischedule.widget

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import com.unischedule.UniScheduleApp
import com.unischedule.data.todo.TodoReminderScheduler

/**
 * 待办组件条目点击的分发器。
 *
 * 组件列表用 setPendingIntentTemplate + setOnClickFillInIntent 把「点圆圈完成」
 * 和「点标题打开待办页」两条路径合并到一个广播入口，避免 RemoteViews 限制。
 */
class TodoWidgetActionReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                when (intent.getStringExtra(EXTRA_ACTION)) {
                    ACTION_COMPLETE -> {
                        val id = intent.getLongExtra(EXTRA_TODO_ID, -1L)
                        if (id >= 0) {
                            val dao = (context.applicationContext as UniScheduleApp)
                                .database.todoDao()
                            val todo = dao.getById(id)
                            if (todo != null && !todo.done) {
                                dao.setDone(id, true, System.currentTimeMillis())
                                TodoReminderScheduler.reschedule(context.applicationContext)
                                TodoWidget.refreshAll(context)
                            }
                        }
                    }
                    ACTION_OPEN -> context.startActivity(
                        Intent(context, com.unischedule.ui.MainActivity::class.java)
                            .putExtra(
                                com.unischedule.ui.MainActivity.EXTRA_TAB,
                                com.unischedule.ui.MainActivity.TAB_TODO
                            )
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    )
                }
            } finally {
                pending.finish()
            }
        }
    }

    companion object {
        const val EXTRA_ACTION = "extra_todo_widget_action"
        const val EXTRA_TODO_ID = "extra_todo_widget_id"
        const val ACTION_COMPLETE = "complete"
        const val ACTION_OPEN = "open"
    }
}

package com.unischedule.data.todo

import android.Manifest
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.unischedule.R
import com.unischedule.UniScheduleApp
import com.unischedule.ui.MainActivity
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * 待办闹钟响了 → 发通知。
 *
 * 与课程提醒（[com.unischedule.reminder.AlarmReceiver]）一样，
 * 内容全部来自 Intent extras —— 响铃时进程多半已被系统杀掉。
 */
class TodoAlarmReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val title = intent.getStringExtra(EXTRA_TITLE) ?: return
        val dueAt = intent.getLongExtra(EXTRA_DUE_AT, -1L)

        val body = if (dueAt > 0) {
            val due = Instant.ofEpochMilli(dueAt).atZone(ZoneId.systemDefault())
                .format(DUE_FMT)
            context.getString(R.string.todo_notification_due, due)
        } else {
            context.getString(R.string.todo_notification_no_due)
        }

        val contentIntent = PendingIntent.getActivity(
            context, 0,
            Intent(context, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val notification = NotificationCompat.Builder(
            context, UniScheduleApp.CHANNEL_TODO_REMINDER
        )
            .setSmallIcon(R.drawable.ic_nav_todo)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setAutoCancel(true)
            .setContentIntent(contentIntent)
            .build()

        if (ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS)
            == PackageManager.PERMISSION_GRANTED
        ) {
            NotificationManagerCompat.from(context).notify(NOTIFICATION_ID, notification)
        }
    }

    companion object {
        const val EXTRA_TODO_ID = "extra_todo_id"
        const val EXTRA_TITLE = "extra_todo_title"
        const val EXTRA_CATEGORY = "extra_todo_category"
        const val EXTRA_DUE_AT = "extra_todo_due_at"

        private const val NOTIFICATION_ID = 2003
        private val DUE_FMT: DateTimeFormatter = DateTimeFormatter.ofPattern("M月d日 HH:mm")
    }
}

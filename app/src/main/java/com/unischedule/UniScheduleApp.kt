package com.unischedule

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.media.AudioAttributes
import android.media.RingtoneManager
import android.util.Log
import com.unischedule.data.db.AppDatabase
import com.unischedule.data.db.SeedData
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * 应用入口。
 *
 * Phase 0 只做两件事：
 *  1. 建立通知渠道（Phase 6 的闹铃提醒要用；提前建好，避免首次响铃时渠道还没创建导致通知被丢弃）
 *  2. 预留全局初始化钩子
 *
 * Phase 1 会在这里挂 Room 的 [com.unischedule.data.AppDatabase] 单例；
 * Phase 6 会在这里挂 WorkManager 的自定义 Configuration。
 */
class UniScheduleApp : Application() {

    /**
     * 应用级协程作用域。
     *
     * 用 SupervisorJob：某个子任务失败不该连累其它任务。
     * 只用于「活到进程结束」的初始化工作，业务逻辑请用 ViewModel 的 scope。
     */
    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** Phase 1 起可用的数据库单例 */
    val database: AppDatabase by lazy { AppDatabase.get(this) }

    override fun onCreate() {
        super.onCreate()
        instance = this
        createNotificationChannels()
        seedDatabase()

        // Phase 6：提醒窗口的兜底续命任务 + 启动时重排一次
        // （开机重排另有 BootCompletedReceiver；这里是「应用被打开」这个时机）
        com.unischedule.reminder.ReminderWorker.ensureScheduled(this)

        // 随手复习：锁屏通知的周期任务（幂等，重复注册不会叠加）
        com.unischedule.review.lock.ReviewLockWorker.ensureScheduled(this)

        // 随手复习：亮屏 → 若还在锁屏就把复习页直接盖上（进程存活期间生效）
        registerLockScreenTrigger()

        appScope.launch {
            runCatching { com.unischedule.reminder.ReminderScheduler.reschedule(this@UniScheduleApp) }
        }
    }

    /**
     * 注册「亮屏 → 锁屏复习」的运行时接收器。
     *
     * **为什么必须运行时注册**：`ACTION_SCREEN_ON` 属于隐式广播，
     * Android 8 起不会再投递给清单里静态声明的接收器（真机实测：日志一条都没有）。
     * 运行时注册只在本进程存活时有效 —— 所以另有
     * [com.unischedule.review.lock.ReviewLockWorker] 作为进程被杀后的兜底。
     *
     * 用 `RECEIVER_EXPORTED` 而不是 NOT_EXPORTED：SCREEN_ON 是受保护广播，
     * 只有 system_server 能发，不会被人冒充；显式声明导出可避免部分 ROM 的兼容问题。
     */
    private fun registerLockScreenTrigger() {
        runCatching {
            androidx.core.content.ContextCompat.registerReceiver(
                this,
                com.unischedule.review.lock.LockScreenTriggerReceiver(),
                android.content.IntentFilter(android.content.Intent.ACTION_SCREEN_ON),
                androidx.core.content.ContextCompat.RECEIVER_EXPORTED
            )
        }.onFailure { Log.w(TAG, "亮屏接收器注册失败，锁屏复习退化为周期提醒", it) }
    }

    /**
     * 播种预置数据（内置列映射、常用网站）。
     *
     * 放在 IO 线程异步执行：数据库创建 + 写入不该阻塞冷启动，
     * 而播种失败也不影响主界面可用（只是首次导入时没有预设可选）。
     */
    private fun seedDatabase() {
        appScope.launch {
            runCatching { SeedData.seed(database) }
                .onFailure { Log.w(TAG, "预置数据写入失败，不影响主流程", it) }
        }
    }

    private fun createNotificationChannels() {
        // 通知渠道从 API 26 起才存在，正好是我们的 minSdk，所以不需要版本判断
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

        // 上课提醒：高优先级 + **系统闹铃铃声**。
        // 用闹铃音而不是默认通知音，是因为用户要的是「闹钟响起来」——
        // 全屏响铃页被系统限制时（见 ReminderSettingsActivity 的后台保障），
        // 至少横幅本身也是闹钟的声音，而不是一声轻轻的提示音。
        val classReminder = NotificationChannel(
            CHANNEL_CLASS_REMINDER,
            getString(R.string.channel_class_reminder),
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = getString(R.string.channel_class_reminder_desc)
            setSound(
                alarmSoundUri(),
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ALARM)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build()
            )
            enableVibration(true)
            vibrationPattern = longArrayOf(0, 400, 200, 400)
            enableLights(true)
        }

        // 待办提醒：独立渠道，同样是闹铃音
        val todoReminder = NotificationChannel(
            CHANNEL_TODO_REMINDER,
            getString(R.string.channel_todo_reminder),
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = getString(R.string.channel_todo_reminder_desc)
            setSound(
                RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM),
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ALARM)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build()
            )
            enableVibration(true)
            vibrationPattern = longArrayOf(0, 300, 200, 300)
        }

        // 同步/后台任务：低优先级，静默
        val sync = NotificationChannel(
            CHANNEL_SYNC,
            getString(R.string.channel_sync),
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = getString(R.string.channel_sync_desc)
            setShowBadge(false)
        }

        // 锁屏复习（全屏页）：必须 HIGH 才能带 fullScreenIntent 弹出，
        // 但**静音**——它会把屏幕点亮直接盖在锁屏上，再响一声就太吵了。
        val reviewLock = NotificationChannel(
            CHANNEL_REVIEW_LOCK,
            getString(R.string.channel_review_lock),
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = getString(R.string.channel_review_lock_desc)
            setSound(null, null)
            enableVibration(false)
            lockscreenVisibility = android.app.Notification.VISIBILITY_PUBLIC
            setShowBadge(false)
        }

        manager.createNotificationChannels(listOf(classReminder, todoReminder, sync, reviewLock))
        Log.i(
            TAG,
            "通知渠道已就绪: $CHANNEL_CLASS_REMINDER, $CHANNEL_TODO_REMINDER, $CHANNEL_SYNC, $CHANNEL_REVIEW_LOCK"
        )
    }

    /**
     * 闹铃音的 Uri。
     *
     * 逐级回退：有些精简 ROM 没装闹铃音，`getDefaultUri(TYPE_ALARM)` 会返回 null，
     * 直接 setSound(null) 会让渠道**完全静音** —— 现象就是「通知弹了但不响」。
     * 依次退到通知音、系统默认音，保证一定有声音。
     */
    private fun alarmSoundUri(): android.net.Uri? =
        RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
            ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
            ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)
            ?: if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.P) {
                // getValidRingtoneUri 是 API 28 才有的方法，低版本上不调用
                android.media.RingtoneManager.getValidRingtoneUri(this)
            } else {
                null
            }

    companion object {
        private const val TAG = "UniScheduleApp"

        /**
         * 上课提醒渠道。
         *
         * **id 带版本号是有意的**：通知渠道的音效一旦创建就不可更改，
         * 老用户手机上已经建好的 `unischedule.class_reminder`（默认提示音）
         * 改不动，只有换一个新 id 才能让闹铃铃声真正生效。
         */
        const val CHANNEL_CLASS_REMINDER = "unischedule.class_reminder_v2"

        /** 待办提醒渠道（同样用闹铃铃声） */
        const val CHANNEL_TODO_REMINDER = "unischedule.todo_reminder"

        /** 后台同步等静默通知渠道 */
        const val CHANNEL_SYNC = "unischedule.sync"

        /**
         * 锁屏复习（全屏页）。
         *
         * 与 [CHANNEL_SYNC] 分开是必须的：`fullScreenIntent` 只有在**高重要性**渠道上
         * 才会被系统当成「全屏意图」处理，低重要性渠道最多给个横幅。
         * 声音在渠道里关掉了（`setSound(null, null)`），弹出的只是页面。
         */
        const val CHANNEL_REVIEW_LOCK = "unischedule.review_lock"

        /**
         * 全局 Application 引用。
         *
         * 仅用于没有 Context 可拿的角落（例如 Phase 6 的 BroadcastReceiver 里取数据库）。
         * 业务代码请优先用 requireContext() / viewLifecycleOwner，不要依赖这个。
         */
        @Volatile
        lateinit var instance: UniScheduleApp
            private set

        /**
         * Application 是否已经构造完成。
         *
         * **不要写 `::instance.isInitialized`**：`instance` 的 setter 是 private，
         * 它的 backing field 在外部文件不可访问，那样写在编译期就会报
         * 「Backing field of 'var instance' is not accessible at this point」。
         * 这个属性在 companion 内部读，绕开了可访问性问题。
         *
         * 用途：`BroadcastReceiver` 可能在 `Application.onCreate()` 跑完之前就被触发
         * （进程刚被闹钟拉起时），取数据库前必须先确认单例可用。
         */
        val isReady: Boolean get() = ::instance.isInitialized
    }
}

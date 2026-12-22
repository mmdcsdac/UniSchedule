package com.unischedule.widget

import android.appwidget.AppWidgetManager
import android.content.Context
import android.content.pm.PackageManager
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.unischedule.data.db.AppDatabase
import com.unischedule.data.entity.Todo
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 三个桌面组件的数据与注册验证。
 *
 * 真正的小组件外观需要在桌面长按添加（系统 Launcher 行为），
 * 这里验证两件可自动化的事：系统能发现三个 provider；数据查询口径正确。
 */
@RunWith(AndroidJUnit4::class)
class WidgetDataTest {

    private lateinit var db: AppDatabase
    private lateinit var ctx: Context

    @Before
    fun setUp() {
        ctx = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(ctx, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
    }

    @After
    fun tearDown() = db.close()

    @Test
    fun `系统能发现三个桌面组件且各自有配置元数据`() {
        val receivers = ctx.packageManager.queryBroadcastReceivers(
            android.content.Intent(AppWidgetManager.ACTION_APPWIDGET_UPDATE),
            PackageManager.GET_META_DATA
        )
        val names = receivers.mapNotNull { it.activityInfo.name }.toSet()
        assertTrue("今日课程组件", names.contains("com.unischedule.widget.TodayClassesWidget"))
        assertTrue("待办组件", names.contains("com.unischedule.widget.TodoWidget"))
        assertTrue("刷题组件", names.contains("com.unischedule.widget.ReviewWidget"))
        receivers.filter { it.activityInfo.name.startsWith("com.unischedule.widget.") }
            .forEach { info ->
                assertTrue(
                    "${info.activityInfo.name} 缺少 appwidget-provider 元数据",
                    info.activityInfo.metaData?.containsKey("android.appwidget.provider") == true
                )
            }
    }

    @Test
    fun `待办组件只取最近五条未完成任务且截止早的排前`() = runTest {
        val dao = db.todoDao()
        val base = 1_800_000_000_000L
        dao.insert(Todo(title = "已完成", done = true, dueAt = base))
        dao.insert(Todo(title = "无截止", dueAt = null))
        (1..5).forEach { i ->
            dao.insert(Todo(title = "任务$i", dueAt = base + i * 3_600_000L))
        }
        val rows = dao.widgetTodos()
        assertEquals(5, rows.size)
        assertEquals(listOf("任务1", "任务2", "任务3", "任务4", "任务5"), rows.map { it.title })
    }

    @Test
    fun `待办组件未完成总数随快速添加和圆圈完成变化`() = runTest {
        val dao = db.todoDao()
        assertEquals(0, dao.pendingCountSync())
        val id = dao.insert(Todo(title = "快速加的一条", category = "作业"))
        assertEquals(1, dao.pendingCountSync())
        dao.setDone(id, true, System.currentTimeMillis())
        assertEquals(0, dao.pendingCountSync())
    }

    @Test
    fun `快速添加面板与条目点击分发器已在清单注册`() {
        val pkgInfo = ctx.packageManager.getPackageInfo(ctx.packageName, PackageManager.GET_ACTIVITIES)
        val activities = pkgInfo.activities?.map { it.name }?.toSet().orEmpty()
        assertTrue(activities.contains("com.unischedule.widget.QuickAddTodoActivity"))
        assertTrue(activities.contains("com.unischedule.ui.network.HustWebImportActivity"))
        val allReceivers = ctx.packageManager.getPackageInfo(
            ctx.packageName, PackageManager.GET_RECEIVERS
        ).receivers?.map { it.name }?.toSet().orEmpty()
        assertTrue(allReceivers.contains("com.unischedule.widget.TodoWidgetActionReceiver"))
    }

    @Test
    fun `刷题组件到期题数与今日作答次数口径正确`() = runTest {
        val sql = db.openHelper.writableDatabase
        sql.execSQL(
            "INSERT INTO review_pack (pack_id, pack_name, imported_at, question_count) " +
                "VALUES ('p1', '测试包', '2026-12-01', 3)"
        )
        sql.execSQL(
            """
            INSERT INTO review_question
                (id, pack_id, course, type, stem, options, answer, option_explanations,
                 difficulty, content_hash, next_review_at, repetitions, ease_factor,
                 interval_days, imported_at)
            VALUES
                ('q1', 'p1', '数学', 'single_choice', '题干1', '["甲"]', '甲', '{}', 1, 'h1', '2026-12-20', 0, 2.5, 0, 0),
                ('q2', 'p1', '数学', 'single_choice', '题干2', '["乙"]', '乙', '{}', 1, 'h2', '2026-12-22', 0, 2.5, 0, 0),
                ('q3', 'p1', '数学', 'single_choice', '题干3', '["丙"]', '丙', '{}', 1, 'h3', '2026-12-30', 0, 2.5, 0, 0)
            """.trimIndent()
        )
        sql.execSQL(
            """
            INSERT INTO review_answer_record
                (question_id, course, is_correct, answered_at, next_review_at,
                 repetitions, ease_factor, interval_days, source)
            VALUES
                ('q1', '数学', 1, '2026-12-22T09:00:00', '2026-12-25', 1, 2.5, 1, 'in_app'),
                ('q2', '数学', 0, '2026-12-21T09:00:00', '2026-12-22', 0, 2.3, 0, 'in_app')
            """.trimIndent()
        )
        assertEquals(2, db.reviewDao().countDue("2026-12-22"))
        assertEquals(1, db.reviewDao().countAnsweredSince("2026-12-22T00:00:00"))
    }
}

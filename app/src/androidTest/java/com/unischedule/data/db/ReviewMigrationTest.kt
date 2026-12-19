package com.unischedule.data.db

import androidx.room.testing.MigrationTestHelper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * v3 → v4 迁移的真机验证。
 *
 * ## 为什么必须有这一条
 *
 * 「迁移 SQL 与实体生成的建表语句不一致」是这类增量功能最典型的线上崩溃：
 * 升级后第一次查 `review_question` 就报 `no such column`，而且只有**已安装旧版**的
 * 用户会中招 —— 全新安装的测试机永远复现不出来。
 *
 * 本测试用 `MigrationTestHelper`：
 *  1. 按 `app/schemas/3.json` 造一个真正的 v3 库
 *  2. 跑 [AppDatabase.MIGRATION_3_4]，并让 Room 用 `4.json` 逐表校验（列/类型/索引/外键）
 *  3. 再断言「课表表结构没被改动」和「删题库包会级联删题、但不删流水」
 *
 * 校验通过 = 迁移后的库结构与 Room 按实体期望的结构完全一致。
 */
@RunWith(AndroidJUnit4::class)
class ReviewMigrationTest {

    @get:Rule
    val helper = MigrationTestHelper(
        InstrumentationRegistry.getInstrumentation(),
        AppDatabase::class.java
    )

    private fun columns(db: androidx.sqlite.db.SupportSQLiteDatabase, table: String): List<String> =
        db.query("PRAGMA table_info(`$table`)").use { cursor ->
            buildList {
                while (cursor.moveToNext()) {
                    // 依次：cid, name, type, notnull, dflt_value, pk
                    add(
                        "${cursor.getString(1)}|${cursor.getString(2)}|" +
                            "${cursor.getInt(3)}|${cursor.getInt(5)}"
                    )
                }
            }
        }

    private fun tableExists(db: androidx.sqlite.db.SupportSQLiteDatabase, table: String): Boolean =
        db.query(
            "SELECT name FROM sqlite_master WHERE type='table' AND name=?",
            arrayOf(table)
        ).use { it.moveToFirst() }

    @Test
    fun `migrate3To4_新增复习四表_且不改动课表`() {
        // ---- 1. 造一个 v3 库，记下课表结构 ----
        val v3 = helper.createDatabase(DB_NAME, 3)
        val scheduleColumnsBefore = columns(v3, "schedule_event")
        val todoColumnsBefore = columns(v3, "todo")
        v3.close()

        // ---- 2. 跑迁移，Room 会拿 4.json 校验 ----
        val db = helper.runMigrationsAndValidate(DB_NAME, 4, true, AppDatabase.MIGRATION_3_4)

        // 课表 / 待办的列一个都没变
        assertEquals(scheduleColumnsBefore, columns(db, "schedule_event"))
        assertEquals(todoColumnsBefore, columns(db, "todo"))

        // 四张新表都在
        listOf("review_pack", "review_question", "review_answer_record", "review_exam_date")
            .forEach { table ->
                assertTrue("缺少表 $table", tableExists(db, table))
            }

        // ---- 3. 外键 CASCADE：删包 → 题跟着删；流水保留 ----
        db.execSQL("PRAGMA foreign_keys = ON")
        db.execSQL(
            "INSERT INTO review_pack (pack_id, pack_name, imported_at, question_count) " +
                "VALUES ('p1', '迁移测试包', '2026-11-09', 1)"
        )
        db.execSQL(
            """
            INSERT INTO review_question
                (id, pack_id, course, type, stem, options, answer, option_explanations,
                 difficulty, content_hash, next_review_at, repetitions, ease_factor,
                 interval_days, imported_at)
            VALUES
                ('q1', 'p1', '内科学', 'single_choice', '题干', '["甲","乙"]', '甲',
                 '{"甲":"a","乙":"b"}', 1, 'hash1', '2026-11-09', 0, 2.5, 0, 0)
            """.trimIndent()
        )
        db.execSQL(
            """
            INSERT INTO review_answer_record
                (question_id, course, user_answer, is_correct, answered_at,
                 repetitions, ease_factor, interval_days, next_review_at, source)
            VALUES
                ('q1', '内科学', '["甲"]', 1, '2026-11-09T10:00:00', 1, 2.6, 1,
                 '2026-11-10', 'in_app')
            """.trimIndent()
        )

        fun count(table: String): Int = db.query("SELECT COUNT(*) FROM `$table`").use {
            it.moveToFirst(); it.getInt(0)
        }
        assertEquals(1, count("review_question"))
        assertEquals(1, count("review_answer_record"))

        db.execSQL("DELETE FROM review_pack WHERE pack_id = 'p1'")

        assertEquals("删包应级联删题", 0, count("review_question"))
        assertEquals("答题记录必须保留", 1, count("review_answer_record"))

        db.close()
    }

    private companion object {
        const val DB_NAME = "review-migration-test.db"
    }
}

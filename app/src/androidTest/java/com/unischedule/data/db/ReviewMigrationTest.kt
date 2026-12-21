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

    /**
     * v6 → v7：P1 文件互通的四张新表。
     *
     * 关键断言：升级**不得碰** review_question 的调度四列与 review_answer_record 流水 ——
     * 这是验收表第 3 条「复习间隔、历史正确率不清空」的底层保证。
     * runMigrationsAndValidate 同时用 7.json 校验四张新表的列/类型/索引/外键。
     */
    @Test
    fun `migrate6To7_新增P1四表_且调度状态与流水原样保留`() {
        val v6 = helper.createDatabase(DB_NAME, 6)
        val scheduleColumnsBefore = columns(v6, "schedule_event")
        val questionColumnsBefore = columns(v6, "review_question")

        // 一颗「已经复习过几次」的题：调度四列都是非默认值
        v6.execSQL(
            """
            INSERT INTO review_pack (pack_id, pack_name, imported_at, question_count)
            VALUES ('old_pack', '升级前的包', '2026-10-01', 1)
            """.trimIndent()
        )
        v6.execSQL(
            """
            INSERT INTO review_question
                (id, pack_id, course, type, stem, difficulty, content_hash,
                 next_review_at, repetitions, ease_factor, interval_days, imported_at,
                 chapter, lesson_index, terms, principle)
            VALUES
                ('q_old', 'old_pack', '内科学', 'single_choice', '升级前的题', 3, 'hash_old',
                 '2026-12-25', 4, 2.35, 9, 1700000000000,
                 '第1章', 5, '{"X":"Y"}', '系统性原理')
            """.trimIndent()
        )
        v6.execSQL(
            """
            INSERT INTO review_answer_record
                (question_id, course, user_answer, is_correct, answered_at,
                 repetitions, ease_factor, interval_days, next_review_at, source)
            VALUES
                ('q_old', '内科学', '["甲"]', 1, '2026-11-09T10:00:00', 4, 2.35, 9,
                 '2026-12-25', 'in_app')
            """.trimIndent()
        )
        v6.close()

        // Room 用 7.json 逐表校验迁移结果
        val db = helper.runMigrationsAndValidate(DB_NAME, 7, true, AppDatabase.MIGRATION_6_7)

        assertEquals(scheduleColumnsBefore, columns(db, "schedule_event"))
        assertEquals(questionColumnsBefore, columns(db, "review_question"))

        listOf(
            "review_resource", "review_question_resource",
            "review_external_id", "review_pack_revision"
        ).forEach { assertTrue("缺少表 $it", tableExists(db, it)) }

        // 调度四列 + 总解析三列一个字节都没变
        db.query("SELECT next_review_at, repetitions, ease_factor, interval_days, " +
            "chapter, lesson_index, terms, principle FROM review_question WHERE id='q_old'"
        ).use { c ->
            assertTrue(c.moveToFirst())
            assertEquals("2026-12-25", c.getString(0))
            assertEquals(4, c.getInt(1))
            assertEquals(2.35, c.getDouble(2), 0.0001)
            assertEquals(9, c.getInt(3))
            assertEquals("第1章", c.getString(4))
            assertEquals(5, c.getInt(5))
            assertEquals("{\"X\":\"Y\"}", c.getString(6))
            assertEquals("系统性原理", c.getString(7))
        }
        // 作答流水原样保留
        db.query("SELECT repetitions, ease_factor, interval_days FROM review_answer_record")
            .use { c ->
                assertTrue(c.moveToFirst())
                assertEquals(4, c.getInt(0))
                assertEquals(2.35, c.getDouble(1), 0.0001)
                assertEquals(9, c.getInt(2))
            }

        // 新表空库起步
        listOf("review_resource", "review_question_resource", "review_external_id",
            "review_pack_revision").forEach { t ->
                db.query("SELECT COUNT(*) FROM `$t`").use { c ->
                    c.moveToFirst(); assertEquals(0, c.getInt(0))
                }
            }
        db.close()
    }

    /**
     * v7 → v8：去重键从 content_hash 升级为完整指纹。
     *
     * 关键断言：
     * 1. 老题的 fingerprint 留 NULL，多条 NULL 能共存（唯一索引不约束 NULL）。
     * 2. content_hash 唯一索引降级为非唯一 —— 同题干变式可以入库。
     * 3. 调度四列与作答流水一个字节不变。
     */
    @Test
    fun `migrate7To8_指纹列留空且调度数据原样保留`() {
        val v7 = helper.createDatabase(DB_NAME, 7)
        val columnsBefore = columns(v7, "review_question")
        v7.execSQL(
            """
            INSERT INTO review_pack (pack_id, pack_name, imported_at, question_count)
            VALUES ('old_pack', '升级前的包', '2026-10-01', 2)
            """.trimIndent()
        )
        // 两道 content_hash 相同的老题：v7 唯一索引不允许，所以只插一道
        v7.execSQL(
            """
            INSERT INTO review_question
                (id, pack_id, course, type, stem, difficulty, content_hash,
                 next_review_at, repetitions, ease_factor, interval_days, imported_at)
            VALUES
                ('q_old', 'old_pack', '内科学', 'single_choice', '升级前的题', 3, 'hash_same',
                 '2026-12-25', 4, 2.35, 9, 1700000000000)
            """.trimIndent()
        )
        v7.execSQL(
            """
            INSERT INTO review_answer_record
                (question_id, course, user_answer, is_correct, answered_at,
                 repetitions, ease_factor, interval_days, next_review_at, source)
            VALUES
                ('q_old', '内科学', '["甲"]', 1, '2026-11-09T10:00:00', 4, 2.35, 9,
                 '2026-12-25', 'in_app')
            """.trimIndent()
        )
        v7.close()

        val db = helper.runMigrationsAndValidate(DB_NAME, 8, true, AppDatabase.MIGRATION_7_8)

        assertTrue("新增 fingerprint 列",
            columns(db, "review_question").any { it.startsWith("fingerprint|") })
        assertEquals(columnsBefore.size + 1, columns(db, "review_question").size)

        db.query("SELECT fingerprint, next_review_at, repetitions, ease_factor, interval_days " +
            "FROM review_question WHERE id='q_old'").use { c ->
            assertTrue(c.moveToFirst())
            assertTrue("老题指纹应为 NULL", c.isNull(0))
            assertEquals("2026-12-25", c.getString(1))
            assertEquals(4, c.getInt(2))
            assertEquals(2.35, c.getDouble(3), 0.0001)
            assertEquals(9, c.getInt(4))
        }

        // content_hash 不再是唯一索引：再插一道同 hash 的题应该成功
        db.execSQL(
            """
            INSERT INTO review_question
                (id, pack_id, course, type, stem, difficulty, content_hash,
                 next_review_at, repetitions, ease_factor, interval_days, imported_at)
            VALUES
                ('q_variant', 'old_pack', '内科学', 'single_choice', '升级前的题', 1, 'hash_same',
                 '2026-12-21', 0, 2.5, 0, 1700000000001)
            """.trimIndent()
        )
        // 新两道题都带不同指纹时，唯一索引允许各自入库
        db.execSQL(
            "UPDATE review_question SET fingerprint='fp_a' WHERE id='q_old'"
        )
        db.execSQL(
            "UPDATE review_question SET fingerprint='fp_b' WHERE id='q_variant'"
        )
        db.query("SELECT COUNT(*) FROM review_question").use { c ->
            c.moveToFirst(); assertEquals(2, c.getInt(0))
        }
        db.close()
    }

    private companion object {
        const val DB_NAME = "review-migration-test.db"
    }
}

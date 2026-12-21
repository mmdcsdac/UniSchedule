package com.unischedule.review

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.unischedule.data.db.AppDatabase
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 共享题删包转交的真 Room 验证。
 *
 * 一道题可以通过各自的 external_id 映射同时挂在多个包下。旧实现直接删父包，
 * review_question 的外键 CASCADE 会把别的包还在用的题一起删掉，那些包就残缺了。
 * 本测试造「p1、p2 共用一道题」的场景，断言删 p1 后题与题-资源关联转交到 p2，
 * 答题流水保留；直到最后一个包删除，题才真正消失。
 */
@RunWith(AndroidJUnit4::class)
class SharedQuestionDeleteTest {

    private lateinit var db: AppDatabase
    private lateinit var repo: ReviewRepository

    @Before
    fun setUp() {
        val ctx: Context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(ctx, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        repo = ReviewRepository(ctx, db)
    }

    @After
    fun tearDown() = db.close()

    private fun exec(sql: String) = db.openHelper.writableDatabase.execSQL(sql)

    private fun count(table: String, where: String = ""): Int {
        val clause = if (where.isEmpty()) "" else " WHERE $where"
        return db.openHelper.writableDatabase
            .query("SELECT COUNT(*) FROM `$table`$clause")
            .use { c -> c.moveToFirst(); c.getInt(0) }
    }

    private fun packIdOf(questionId: String): String? =
        db.openHelper.writableDatabase
            .query("SELECT pack_id FROM review_question WHERE id = ?", arrayOf(questionId))
            .use { c -> if (c.moveToFirst()) c.getString(0) else null }

    @Test
    fun `删共享题父包_题与关联转交存活包_流水保留`() = runTest {
        // ---- 造两个包共用一道题 ----
        exec(
            "INSERT INTO review_pack (pack_id, pack_name, imported_at, question_count) " +
                "VALUES ('p1', '包1', '2026-12-01', 1)"
        )
        exec(
            "INSERT INTO review_pack (pack_id, pack_name, imported_at, question_count) " +
                "VALUES ('p2', '包2', '2026-12-01', 0)"
        )
        exec(
            """
            INSERT INTO review_question
                (id, pack_id, course, type, stem, options, answer, option_explanations,
                 difficulty, content_hash, next_review_at, repetitions, ease_factor,
                 interval_days, imported_at)
            VALUES
                ('q_shared', 'p1', '内科学', 'single_choice', '共用题干', '["甲","乙"]', '甲',
                 '{}', 1, 'hash_shared', '2026-12-01', 0, 2.5, 0, 0)
            """.trimIndent()
        )
        // 两包各自持有到同一道本地题的映射（external_id 映射（包内公开题号 → 本地实际题号））
        exec(
            "INSERT INTO review_external_id " +
                "(pack_id, external_id, local_question_id, content_hash, revision) " +
                "VALUES ('p1', 'eq1', 'q_shared', 'hash_shared', 1)"
        )
        exec(
            "INSERT INTO review_external_id " +
                "(pack_id, external_id, local_question_id, content_hash, revision) " +
                "VALUES ('p2', 'eq1', 'q_shared', 'hash_shared', 1)"
        )
        exec(
            """
            INSERT INTO review_question_resource
                (question_id, pack_id, resource_ids_json, chapter, origin, answer_source,
                 original_type, source_label, revision)
            VALUES ('q_shared', 'p1', '[]', '第一章', 'original', 'source', 'choice', '示例', 1)
            """.trimIndent()
        )
        exec(
            """
            INSERT INTO review_answer_record
                (question_id, course, user_answer, is_correct, answered_at,
                 repetitions, ease_factor, interval_days, next_review_at, source)
            VALUES
                ('q_shared', '内科学', '["甲"]', 1, '2026-12-01T10:00:00', 1, 2.6, 1,
                 '2026-12-02', 'in_app')
            """.trimIndent()
        )

        // ---- 删 p1：题必须转交到 p2，不能被 CASCADE 掉 ----
        assertTrue("p1 应删除成功", repo.deletePack("p1"))
        assertEquals("共享题必须还在", "p2", packIdOf("q_shared"))
        assertEquals(
            "题-资源关联（题目与讲义资料的对应关系）应一起转交",
            1,
            count("review_question_resource", "question_id='q_shared' AND pack_id='p2'")
        )
        assertEquals("p1 的外部映射随包删除", 0, count("review_external_id", "pack_id='p1'"))
        assertEquals("p2 的外部映射保留", 1, count("review_external_id", "pack_id='p2'"))
        assertEquals("答题流水必须保留", 1, count("review_answer_record", "question_id='q_shared'"))

        // ---- 删 p2：最后一个引用消失，题才真正删除；流水仍保留 ----
        assertTrue("p2 应删除成功", repo.deletePack("p2"))
        assertEquals("最后一个包删除后题才消失", null, packIdOf("q_shared"))
        assertEquals("题-资源关联也消失", 0, count("review_question_resource", "question_id='q_shared'"))
        assertEquals("流水始终保留", 1, count("review_answer_record", "question_id='q_shared'"))
    }
}

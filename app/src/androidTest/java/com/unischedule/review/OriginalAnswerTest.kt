package com.unischedule.review

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.unischedule.data.db.AppDatabase
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 「查看原文答案」的数据来源验证。
 *
 * 题目-资源关联表同时存 original_answer 与 answer_source。教材原文与 AI 参考答案
 * 必须在界面上区别标注，否则用户会把 AI 生成内容当教材原文背。
 */
@RunWith(AndroidJUnit4::class)
class OriginalAnswerTest {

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

    private fun fixture(pack: String, question: String, answer: String?, source: String) {
        exec(
            "INSERT INTO review_pack (pack_id, pack_name, imported_at, question_count) " +
                "VALUES ('$pack', '包$pack', '2026-12-01', 1)"
        )
        exec(
            """
            INSERT INTO review_question
                (id, pack_id, course, type, stem, options, answer, option_explanations,
                 difficulty, content_hash, next_review_at, repetitions, ease_factor,
                 interval_days, imported_at)
            VALUES ('$question', '$pack', '内科学', 'single_choice', '题干$question',
                 '["甲","乙"]', '甲', '{}', 1, 'hash_$question', '2026-12-01', 0, 2.5, 0, 0)
            """.trimIndent()
        )
        exec(
            """
            INSERT INTO review_question_resource
                (question_id, pack_id, resource_ids_json, chapter, origin, answer_source,
                 original_type, source_label, original_answer, revision)
            VALUES ('$question', '$pack', '[]', '第一章', 'adapted', '$source', 'choice',
                 '示例', ${if (answer == null) "NULL" else "'$answer'"}, 1)
            """.trimIndent()
        )
    }

    @Test
    fun `原文答案按来源区分_AI参考答案被标记`() = runTest {
        fixture("p1", "q_book", "教材原文解析", "source")
        fixture("p2", "q_ai", "AI 生成的解析", "ai_reference")
        fixture("p3", "q_none", null, "none")

        val book = repo.originalAnswerForQuestion("q_book", "p1")
        assertNotNull(book)
        assertEquals("教材原文解析", book!!.text)
        assertFalse("教材原文不能标成 AI", book.isAiReference)

        val ai = repo.originalAnswerForQuestion("q_ai", "p2")
        assertNotNull(ai)
        assertEquals("AI 生成的解析", ai!!.text)
        assertTrue("AI 参考答案必须标记，界面据此显眼提示", ai.isAiReference)

        assertNull("没有原文答案时不展示按钮内容", repo.originalAnswerForQuestion("q_none", "p3"))
        assertNull("查错包不能串答案", repo.originalAnswerForQuestion("q_book", "p2"))
    }
}

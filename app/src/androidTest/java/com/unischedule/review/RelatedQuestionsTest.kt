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
 * 讲义反查相关题 + 课程名对应。
 *
 * 反查按 resource_ids_json 里的资源 id 精确匹配，不能靠章节文字把别的包的同名课拉进来。
 */
@RunWith(AndroidJUnit4::class)
class RelatedQuestionsTest {

    private lateinit var db: AppDatabase
    private lateinit var repo: ReviewRepository
    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        repo = ReviewRepository(context, db)
    }

    @After
    fun tearDown() = db.close()

    private fun exec(sql: String) = db.openHelper.writableDatabase.execSQL(sql)

    private fun fixture(pack: String, question: String, resourceIds: String) {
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
                 original_type, source_label, revision)
            VALUES ('$question', '$pack', '$resourceIds', '第一章', 'original', 'source',
                 'choice', '示例', 1)
            """.trimIndent()
        )
    }

    @Test
    fun `按讲义id反查相关题_只命中的题被组进练习`() = runTest {
        fixture("p1", "q1", "[\"r_shared\"]")
        fixture("p2", "q2", "[\"r_shared\",\"r_extra\"]")
        fixture("p3", "q3", "[\"r_other\"]")

        val ids = repo.relatedQuestionIds(listOf("r_shared"))
        assertEquals(setOf("q1", "q2"), ids)
        assertTrue("无关讲义不能被拉进来", "q3" !in ids)

        val session = repo.buildSession(limit = 10, onlyQuestionIds = setOf("q2"))
        assertEquals(1, session.size)
        assertEquals("q2", session[0].question.id)

        assertTrue("空 id 集合不组卷", repo.buildSession(onlyQuestionIds = emptySet()).isEmpty())
        assertEquals(3, repo.buildSession(limit = 10).size)
    }

    @Test
    fun `课程名对应持久化后用于课表匹配`() {
        val settings = ReviewSettings(context)
        assertEquals("内科学（A班）", settings.aliasFor("内科学（A班）"))
        settings.setCourseAlias("内科学（A班）", "内科学")
        assertEquals("内科学", settings.aliasFor("内科学（A班）"))
        assertEquals("未对应过的课程原样返回", "生理学", settings.aliasFor("生理学"))
        settings.setCourseAlias("病理学", "")
        assertEquals("空目标不写入", "病理学", settings.aliasFor("病理学"))

        // 新实例重新读，确认是一次性确认、持久生效
        assertEquals("内科学", ReviewSettings(context).aliasFor("内科学（A班）"))
    }
}

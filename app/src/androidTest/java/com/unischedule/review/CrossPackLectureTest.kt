package com.unischedule.review

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.unischedule.data.db.AppDatabase
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 同题跨包时「查看讲义」的关联查询验证。
 *
 * 学习资料主键是 (pack_id, id)，两个包都可能有 id 为 r1 的资料。
 * 旧实现只取第一条 question_resource 关联并按 id 查，会漏掉另一个包的讲义；
 * 这里断言两包关联都返回、同名不同包不互相覆盖、当前包排在前面。
 */
@RunWith(AndroidJUnit4::class)
class CrossPackLectureTest {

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

    @Test
    fun `同题跨包讲义都返回_同名资料按包区分_当前包优先`() = runTest {
        listOf("p1", "p2").forEach { pack ->
            exec(
                "INSERT INTO review_pack (pack_id, pack_name, imported_at, question_count) " +
                    "VALUES ('$pack', '包$pack', '2026-12-01', 1)"
            )
        }
        exec(
            """
            INSERT INTO review_question
                (id, pack_id, course, type, stem, options, answer, option_explanations,
                 difficulty, content_hash, next_review_at, repetitions, ease_factor,
                 interval_days, imported_at)
            VALUES ('q1', 'p1', '内科学', 'single_choice', '共用题', '["甲","乙"]', '甲',
                 '{}', 1, 'hash1', '2026-12-01', 0, 2.5, 0, 0)
            """.trimIndent()
        )

        // 两个包各有 id 为 r1 的资料，另有 p2 独有的 r2
        fun insertResource(pack: String, id: String, title: String) = exec(
            """
            INSERT INTO review_resource
                (id, pack_id, kind, course, chapter, title, body_md, source_label,
                 related_ids_json, revision, imported_at)
            VALUES ('$id', '$pack', 'lecture', '内科学', '第一章', '$title', '正文', '示例课件',
                 '[]', 1, 0)
            """.trimIndent()
        )
        insertResource("p1", "r1", "包1的讲义")
        insertResource("p2", "r1", "包2的讲义")
        insertResource("p2", "r2", "包2补充讲义")

        // 同一道题在两个包各有一条讲义关联（题目-资源关联表的复合主键含 pack_id）
        fun insertLink(pack: String, ids: String) = exec(
            """
            INSERT INTO review_question_resource
                (question_id, pack_id, resource_ids_json, chapter, origin, answer_source,
                 original_type, source_label, revision)
            VALUES ('q1', '$pack', '$ids', '第一章', 'original', 'source', 'choice', '示例', 1)
            """.trimIndent()
        )
        insertLink("p1", "[\"r1\"]")
        insertLink("p2", "[\"r1\",\"r2\",\"missing\"]")

        val resources = repo.resourcesForQuestion("q1", "p1")
        assertEquals("两个包的讲义都要返回", 3, resources.size)
        assertEquals("当前题所属包的讲义排最前", "包1的讲义", resources[0].title)
        assertEquals("同 id 不同包的资料不能被去重吃掉", "包2的讲义", resources[1].title)
        assertEquals("另一个包的独有资料也要在", "包2补充讲义", resources[2].title)
        assertEquals("不存在的资源 id 静默跳过", 3, resources.size)

        // 不指定优先包时同样返回全部，不因默认参数漏关联
        assertEquals(3, repo.resourcesForQuestion("q1").size)
    }
}

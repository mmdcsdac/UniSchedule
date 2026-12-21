package com.unischedule.review

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.unischedule.data.db.AppDatabase
import com.unischedule.data.entity.ReviewAnswerRecord
import com.unischedule.review.importer.MobilePackReader
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 纯阅读包在真 Room 上的首次入库验证。
 *
 * 只看静态 schema 会漏掉外键行为：resources 和 pack_revision 都外键依赖 review_pack，
 * 而旧实现只在有 questions.json 时才建父包，导致 0 题的阅读包整包回滚。
 * 这里用真实 Room 内存库 + 真实 ZIP 字节走完整条导入链。
 */
@RunWith(AndroidJUnit4::class)
class ReadingOnlyImportTest {

    private lateinit var db: AppDatabase

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext(),
            AppDatabase::class.java
        ).allowMainThreadQueries().build()
    }

    @After
    fun tearDown() = db.close()

    private fun fixture(name: String): ByteArray =
        InstrumentationRegistry.getInstrumentation().context.assets.open(name).use { it.readBytes() }

    @Test
    fun `空库首次导入纯阅读包_父包与3条资料都入库`() = runTest {
        val bytes = fixture("study-agent/reading/only.zip")
        val unzipped = MobilePackReader.unzip(bytes)
        val packId = MobilePackReader.parse(unzipped).manifest.packId

        val repo = ReviewRepository(ApplicationProvider.getApplicationContext(), db)
        val result = repo.importMobilePack(unzipped)

        assertFalse("不应被当作旧包拒绝", result.rejectedDowngrade)
        assertEquals(0, result.questionsInserted)
        assertEquals(3, result.resourcesTouched)

        val pack = db.reviewDao().getPack(packId)
        assertNotNull("纯阅读包必须先建父记录，否则外键回滚", pack)
        assertEquals(0, pack!!.questionCount)
        assertTrue(pack.packName.isNotBlank())

        assertEquals(3, db.reviewDao().getResourcesByPack(packId).size)
        assertEquals(2, db.reviewDao().getRevision(packId)?.revision)
        assertEquals(0, db.reviewDao().getAllRecords().size)
    }

    @Test
    fun `先兼容包后纯阅读包_同packId复用父包且资料更新`() = runTest {
        val compat = MobilePackReader.unzip(fixture("study-agent/reading/compat.zip"))
        val only = MobilePackReader.unzip(fixture("study-agent/reading/only.zip"))
        val packId = MobilePackReader.parse(compat).manifest.packId
        val repo = ReviewRepository(ApplicationProvider.getApplicationContext(), db)

        val first = repo.importMobilePack(compat)
        assertEquals(1, first.questionsInserted)
        assertEquals(3, first.resourcesTouched)

        // 造一条作答流水，验证后续纯阅读包更新不会碰历史。
        val beforeQuestions = db.reviewDao().getAllQuestions()
        assertEquals(1, beforeQuestions.size)
        db.reviewDao().insertRecord(
            ReviewAnswerRecord(
                questionId = beforeQuestions[0].id,
                course = beforeQuestions[0].course,
                userAnswer = "[]",
                isCorrect = true,
                answeredAt = "2026-12-21T12:00:00",
                nextReviewAt = beforeQuestions[0].nextReviewAt,
                source = ReviewAnswerRecord.SOURCE_IN_APP
            )
        )

        val second = repo.importMobilePack(only)
        assertFalse(second.rejectedDowngrade)
        assertEquals(0, second.questionsInserted)
        assertEquals(3, second.resourcesTouched)

        assertEquals(1, db.reviewDao().getAllQuestions().size)
        assertEquals(1, db.reviewDao().getAllRecords().size)
        assertEquals(2, db.reviewDao().getRevision(packId)?.revision)
        assertEquals(3, db.reviewDao().getResourcesByPack(packId).size)
    }
}

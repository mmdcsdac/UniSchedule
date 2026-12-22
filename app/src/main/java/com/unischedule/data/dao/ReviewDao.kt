package com.unischedule.data.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.unischedule.data.entity.ReviewAnswerRecord
import com.unischedule.data.entity.ReviewCourseProgress
import com.unischedule.data.entity.ReviewExamDate
import com.unischedule.data.entity.ReviewExternalId
import com.unischedule.data.entity.ReviewPack
import com.unischedule.data.entity.ReviewPackRevision
import com.unischedule.data.entity.ReviewQuestion
import com.unischedule.data.entity.ReviewQuestionResource
import com.unischedule.data.entity.ReviewResource
import kotlinx.coroutines.flow.Flow

/**
 * 「随手复习」的 DAO。
 *
 * 与课程表 DAO 的关系：**只读**课程表（[ScheduleEventDao]），本模块自己的状态全在
 * review_* 四张表里，绝不改动课表数据。课程与考试日期之间用课程名关联。
 *
 * 所有查询都是 suspend / Flow —— 调用方（Activity / ViewModel）负责切 IO，
 * 这里不做线程切换，便于单测直接跑在 `runTest` 里。
 */
@Dao
interface ReviewDao {

    // ==================== 题库包 ====================

    /** 包列表，最新导入的在前（管理页直接用） */
    @Query("SELECT * FROM review_pack ORDER BY imported_at DESC")
    fun observePacks(): Flow<List<ReviewPack>>

    @Query("SELECT * FROM review_pack ORDER BY imported_at DESC")
    suspend fun getPacks(): List<ReviewPack>

    @Query("SELECT * FROM review_pack WHERE pack_id = :packId")
    suspend fun getPack(packId: String): ReviewPack?

    /**
     * 插入包。
     *
     * **刻意用 IGNORE 而不是 REPLACE**：REPLACE 在 SQLite 里是「先 DELETE 再 INSERT」，
     * 父行被删会触发 `review_question` 的外键 CASCADE —— 重复导入同一个包时
     * 会把该包已有的题全删掉。题数更新走 [updatePackCount]。
     */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertPack(pack: ReviewPack): Long

    @Query("UPDATE review_pack SET question_count = :count WHERE pack_id = :packId")
    suspend fun updatePackCount(packId: String, count: Int)

    /**
     * 删除包。题目靠外键 CASCADE 一起删；
     * `review_answer_record` **无外键**，历史记录保留（见实体注释）。
     */
    @Query("DELETE FROM review_pack WHERE pack_id = :packId")
    suspend fun deletePack(packId: String): Int

    /** 某包里的全部本地题 id（删包转交用） */
    @Query("SELECT id FROM review_question WHERE pack_id = :packId")
    suspend fun questionIdsInPack(packId: String): List<String>

    /**
     * 这些本地题还被哪些**其他包**通过 external_id 映射引用。
     * 返回 (local_question_id → 其他包 id)；删包时这些题要转交，不能跟着 CASCADE 一起没。
     */
    @Query(
        "SELECT local_question_id, pack_id FROM review_external_id " +
            "WHERE local_question_id IN (:questionIds) AND pack_id != :excludedPack " +
            "GROUP BY local_question_id, pack_id"
    )
    suspend fun otherPackRefsForQuestions(
        questionIds: List<String>,
        excludedPack: String
    ): List<MapEntry>

    /** 把共享题转交给另一个包，避免删父包时 CASCADE 删掉别的包还在用的题 */
    @Query("UPDATE review_question SET pack_id = :newPackId WHERE id IN (:questionIds)")
    suspend fun reassignQuestions(questionIds: List<String>, newPackId: String)

    /** 题目-资源关联同样带 pack_id 外键，转交时一起改，避免被 CASCADE 删掉 */
    @Query(
        "UPDATE review_question_resource SET pack_id = :newPackId " +
            "WHERE question_id IN (:questionIds) AND pack_id = :oldPackId"
    )
    suspend fun reassignQuestionResources(
        questionIds: List<String>,
        oldPackId: String,
        newPackId: String
    )

    /** 结果行封装（Room 不支持直接返回 Pair） */
    data class MapEntry(
        @androidx.room.ColumnInfo(name = "local_question_id")
        val localQuestionId: String,
        @androidx.room.ColumnInfo(name = "pack_id")
        val packId: String
    )

    // ==================== 题目 ====================

    /**
     * 批量插入。id 或 content_hash 冲突的行会被跳过（返回 -1），
     * 这样「导入时算过的去重」与「数据库层去重」双保险，
     * 并发导入不会插进两份。
     */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertQuestions(questions: List<ReviewQuestion>): List<Long>

    @Query("SELECT * FROM review_question")
    suspend fun getAllQuestions(): List<ReviewQuestion>

    /** 按课程取题 —— 课程筛选后出题用，能走 course 索引 */
    @Query("SELECT * FROM review_question WHERE course = :course")
    suspend fun getQuestionsByCourse(course: String): List<ReviewQuestion>

    @Query("SELECT * FROM review_question WHERE id = :id")
    suspend fun getQuestion(id: String): ReviewQuestion?

    @Query("SELECT * FROM review_question WHERE id IN (:ids)")
    suspend fun getQuestionsByIds(ids: List<String>): List<ReviewQuestion>

    /**
     * 导入前的重复检测：按 id 与 content_hash 各查一次。
     *
     * 为什么不写成一条 OR 查询：两条都能走索引（主键 / 唯一索引），
     * 合并成 `WHERE id IN (...) OR content_hash IN (...)` 会退化成全表扫。
     */
    @Query("SELECT id FROM review_question WHERE id IN (:ids)")
    suspend fun findExistingIds(ids: List<String>): List<String>

    @Query("SELECT * FROM review_question WHERE content_hash IN (:hashes)")
    suspend fun findQuestionsByHashes(hashes: List<String>): List<ReviewQuestion>

    /** 按完整内容指纹查重。v7 老行 fingerprint 为 NULL，不会被命中 */
    @Query("SELECT * FROM review_question WHERE fingerprint IN (:fingerprints)")
    suspend fun findQuestionsByFingerprints(fingerprints: List<String>): List<ReviewQuestion>

    /**
     * 写回某题的当前调度状态。
     *
     * 只更新这四个字段：题干等内容是导入时定好的，答题不该碰。
     */
    @Query(
        """
        UPDATE review_question
        SET repetitions = :repetitions,
            ease_factor = :easeFactor,
            interval_days = :intervalDays,
            next_review_at = :nextReviewAt
        WHERE id = :id
        """
    )
    suspend fun updateSchedule(
        id: String,
        repetitions: Int,
        easeFactor: Double,
        intervalDays: Int,
        nextReviewAt: String
    )

    @Query("SELECT COUNT(*) FROM review_question")
    fun observeQuestionCount(): Flow<Int>

    @Query("SELECT COUNT(*) FROM review_question")
    suspend fun countQuestions(): Int

    /** 题库里出现过的课程名（去重），用于筛选与考试日期设置页 */
    @Query("SELECT DISTINCT course FROM review_question ORDER BY course ASC")
    suspend fun getQuestionCourses(): List<String>

    /** 题库里出现过的标签原文（JSON 数组），由 Kotlin 侧拆开去重 */
    @Query("SELECT tags FROM review_question WHERE tags IS NOT NULL")
    suspend fun getAllTagJson(): List<String>

    // ==================== 作答流水 ====================

    @Insert
    suspend fun insertRecord(record: ReviewAnswerRecord): Long

    /** 全量流水。题量级（万级以内）一次读进来在 IO 线程算统计完全够 */
    @Query("SELECT * FROM review_answer_record ORDER BY answered_at ASC, id ASC")
    suspend fun getAllRecords(): List<ReviewAnswerRecord>

    @Query("SELECT * FROM review_answer_record WHERE question_id = :questionId ORDER BY id DESC")
    suspend fun getRecordsForQuestion(questionId: String): List<ReviewAnswerRecord>

    /**
     * 每题最近一条记录。
     *
     * 「已掌握」要求「repetitions ≥ 3 且**最近一次**正确」，
     * 所以必须拿到每题最后一条，而不是任意一条。
     */
    @Query(
        """
        SELECT r.* FROM review_answer_record r
        JOIN (
            SELECT question_id, MAX(id) AS max_id
            FROM review_answer_record
            GROUP BY question_id
        ) latest ON latest.max_id = r.id
        """
    )
    suspend fun getLatestRecordPerQuestion(): List<ReviewAnswerRecord>

    @Query("SELECT COUNT(*) FROM review_answer_record")
    fun observeRecordCount(): Flow<Int>

    // ==================== 考试日期 ====================

    @Query("SELECT * FROM review_exam_date ORDER BY exam_date ASC")
    fun observeExamDates(): Flow<List<ReviewExamDate>>

    @Query("SELECT * FROM review_exam_date ORDER BY exam_date ASC")
    suspend fun getExamDates(): List<ReviewExamDate>

    @Query("SELECT * FROM review_exam_date WHERE course = :course")
    suspend fun getExamDate(course: String): ReviewExamDate?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertExamDate(examDate: ReviewExamDate)

    @Query("DELETE FROM review_exam_date WHERE course = :course")
    suspend fun deleteExamDate(course: String)

    // ==================== 学习进度（知识体系） ====================

    @Query("SELECT * FROM review_course_progress ORDER BY course ASC")
    fun observeCourseProgress(): Flow<List<ReviewCourseProgress>>

    @Query("SELECT * FROM review_course_progress ORDER BY course ASC")
    suspend fun getCourseProgress(): List<ReviewCourseProgress>

    @Query("SELECT * FROM review_course_progress WHERE course = :course")
    suspend fun getProgress(course: String): ReviewCourseProgress?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertProgress(progress: ReviewCourseProgress)

    @Query("DELETE FROM review_course_progress WHERE course = :course")
    suspend fun deleteProgress(course: String)

    /** 各课程已导入的题数 + 最小/最大课时序号，进度页用来显示「题库覆盖到第几课时」 */
    @Query(
        """
        SELECT course,
               COUNT(*) AS total,
               MIN(lesson_index) AS minLesson,
               MAX(lesson_index) AS maxLesson
        FROM review_question
        GROUP BY course
        """
    )
    suspend fun getLessonCoverage(): List<CourseLessonCoverage>

    // ==================== P1 学习资源（只读阅读，不进 SM-2） ====================

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertResources(resources: List<ReviewResource>): List<Long>

    /** 同包同 id 的资源已存在时更新正文（高 revision 更新讲义），不动 id 主键 */
    @Query(
        """
        UPDATE review_resource SET
            kind = :kind, course = :course, chapter = :chapter, title = :title,
            body_md = :bodyMd, source_label = :sourceLabel, page = :page, asset = :asset,
            outline_json = :outlineJson, related_ids_json = :relatedIdsJson,
            english = :english, answer_md = :answerMd, recall_json = :recallJson,
            revision = :revision
        WHERE pack_id = :packId AND id = :id
        """
    )
    suspend fun updateResource(
        packId: String, id: String, kind: String, course: String, chapter: String,
        title: String, bodyMd: String, sourceLabel: String, page: Int?, asset: String?,
        outlineJson: String?, relatedIdsJson: String, english: String?, answerMd: String?,
        recallJson: String?, revision: Int
    )

    @Query("SELECT * FROM review_resource WHERE pack_id = :packId ORDER BY chapter ASC, id ASC")
    suspend fun getResourcesByPack(packId: String): List<ReviewResource>

    @Query("SELECT DISTINCT course FROM review_resource WHERE pack_id = :packId ORDER BY course ASC")
    suspend fun getResourceCourses(packId: String): List<String>

    @Query("SELECT * FROM review_resource WHERE pack_id = :packId AND id = :id")
    suspend fun getResource(packId: String, id: String): ReviewResource?

    @Query("SELECT COUNT(*) FROM review_resource WHERE pack_id = :packId")
    suspend fun countResources(packId: String): Int

    // ---- 题目 → 资源映射 ----

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertQuestionResources(links: List<ReviewQuestionResource>): List<Long>

    /**
     * 一道题在所有包里的讲义关联。同题跨包复用时会有多条，不能只取一条 ——
     * 否则题后「查看讲义」会漏掉另一个包的精讲。
     */
    @Query("SELECT * FROM review_question_resource WHERE question_id = :questionId ORDER BY pack_id")
    suspend fun getLinksForQuestion(questionId: String): List<ReviewQuestionResource>

    @Query("SELECT * FROM review_question_resource WHERE pack_id = :packId")
    suspend fun getLinksByPack(packId: String): List<ReviewQuestionResource>

    @Query(
        """
        UPDATE review_question_resource SET resource_ids_json = :resourceIdsJson,
            chapter = :chapter, origin = :origin, answer_source = :answerSource,
            original_type = :originalType, source_label = :sourceLabel,
            original_answer = :originalAnswer, revision = :revision
        WHERE question_id = :questionId AND pack_id = :packId
        """
    )
    suspend fun updateQuestionResource(
        questionId: String, packId: String, resourceIdsJson: String, chapter: String,
        origin: String, answerSource: String, originalType: String, sourceLabel: String,
        originalAnswer: String?, revision: Int
    )

    /** 原题完整答案与来源（source / authored / ai_reference / none） */
    data class OriginalAnswerInfo(
        @androidx.room.ColumnInfo(name = "original_answer")
        val originalAnswer: String?,
        @androidx.room.ColumnInfo(name = "answer_source")
        val answerSource: String
    )

    @Query(
        "SELECT original_answer, answer_source FROM review_question_resource " +
            "WHERE question_id = :questionId AND pack_id = :packId"
    )
    suspend fun originalAnswerInfo(questionId: String, packId: String): OriginalAnswerInfo?

    // ---- 外部 ID 映射 ----

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertExternalIds(ids: List<ReviewExternalId>): List<Long>

    @Query("SELECT * FROM review_external_id WHERE pack_id = :packId AND external_id = :externalId")
    suspend fun getExternalId(packId: String, externalId: String): ReviewExternalId?

    @Query("SELECT * FROM review_external_id WHERE pack_id = :packId")
    suspend fun getExternalIdsByPack(packId: String): List<ReviewExternalId>

    // ---- 包修订记录 ----

    @Query("SELECT * FROM review_pack_revision WHERE pack_id = :packId")
    suspend fun getRevision(packId: String): ReviewPackRevision?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertRevision(revision: ReviewPackRevision)

    // ---- 刷题桌面组件 ----

    /** 到期题数：next_review_at（下次复习日期）不大于今天即算到期 */
    @Query(
        """
        SELECT COUNT(*) FROM review_question
        WHERE next_review_at IS NOT NULL AND next_review_at <= :today
        """
    )
    suspend fun countDue(today: String): Int

    /** 今日已作答次数：answered_at（作答时间戳）按本地日期前缀比较 */
    @Query("SELECT COUNT(*) FROM review_answer_record WHERE answered_at >= :dayStart")
    suspend fun countAnsweredSince(dayStart: String): Int
}

/** 进度页用的聚合结果（非实体） */
data class CourseLessonCoverage(
    val course: String,
    val total: Int,
    val minLesson: Int?,
    val maxLesson: Int?
)

package com.unischedule.review

import android.content.Context
import androidx.room.withTransaction
import com.unischedule.UniScheduleApp
import com.unischedule.data.entity.ReviewAnswerRecord
import com.unischedule.data.entity.ReviewCourseProgress
import com.unischedule.data.entity.ReviewExamDate
import com.unischedule.data.entity.ReviewExternalId
import com.unischedule.data.entity.ReviewPack
import com.unischedule.data.entity.ReviewPackRevision
import com.unischedule.data.entity.ReviewQuestion
import com.unischedule.data.entity.ReviewQuestionResource
import com.unischedule.data.entity.ReviewResource
import com.unischedule.review.importer.ImportPlanner
import com.unischedule.review.importer.MobileImportPlanner
import com.unischedule.review.importer.MobilePackParser
import com.unischedule.review.importer.MobilePackReader
import com.unischedule.review.importer.QuestionPackParser
import com.unischedule.review.json.LiteJson
import com.unischedule.review.lock.LockPromptFactory
import com.unischedule.review.lock.LockPromptState
import com.unischedule.review.model.DuplicateInDb
import com.unischedule.review.model.ImportPlan
import com.unischedule.review.model.PackFormatException
import com.unischedule.review.model.QuestionContent
import com.unischedule.review.model.QuestionDraft
import com.unischedule.review.model.QuestionType
import com.unischedule.review.model.ReviewSessionItem
import com.unischedule.review.schedule.ExamWeights
import com.unischedule.review.schedule.LearnedBoundary
import com.unischedule.review.schedule.OptionShuffler
import com.unischedule.review.schedule.ReviewScheduler
import com.unischedule.review.schedule.ScheduleCandidate
import com.unischedule.review.schedule.ScheduleContext
import com.unischedule.review.schedule.Sm2
import com.unischedule.review.schedule.Sm2State
import com.unischedule.review.schedule.TimetableExamParser
import com.unischedule.review.stats.AnswerLog
import com.unischedule.review.stats.QuestionState
import com.unischedule.review.stats.ReviewStats
import com.unischedule.review.stats.ReviewStatsCalculator
import com.unischedule.review.util.ReviewDates
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext
import java.io.File
import java.time.LocalDate
import java.time.ZoneId

/**
 * 「随手复习」的数据门面。
 *
 * 分工：
 *  - 解析 / 校验 / 去重 / 调度 / SM-2 / 统计 全是**纯函数**，在各自文件里
 *  - 本类只做三件事：查数据库、拼上下文、把结果写回（**全部 suspend，跑在调用方给的 IO 上下文**）
 *
 * 这样算法可以脱离 Android 单测，而本类里的时序问题（先写题状态再插流水、包与题在同一事务）
 * 也能一眼看清。
 */
class ReviewRepository(private val context: Context) {

    private val appContext: Context = context.applicationContext

    /**
     * 仪器测试可注入内存库。生产路径不传，仍用 [UniScheduleApp] 的单例库。
     * 这样「纯阅读包首次入库」这类外键问题能在真 Room 上验证，而不是只靠静态 SQL 推断。
     */
    private var injectedDatabase: com.unischedule.data.db.AppDatabase? = null

    constructor(
        context: Context,
        database: com.unischedule.data.db.AppDatabase
    ) : this(context) {
        injectedDatabase = database
    }

    private val db get() = injectedDatabase ?: (appContext as UniScheduleApp).database
    private val reviewDao get() = db.reviewDao()
    private val scheduleDao get() = db.scheduleEventDao()

    private val settings: ReviewSettings get() = ReviewSettings(appContext)

    // ==================== 题库包 ====================

    fun observePacks(): Flow<List<ReviewPack>> = reviewDao.observePacks()

    fun observeQuestionCount(): Flow<Int> = reviewDao.observeQuestionCount()

    fun observeRecordCount(): Flow<Int> = reviewDao.observeRecordCount()

    suspend fun packs(): List<ReviewPack> = reviewDao.getPacks()

    /**
     * 删除题库包。
     *
     * 题目靠外键 CASCADE 删除；`review_answer_record` 保留（需求 8：
     * 「已产生的 answer_records 保留但标记题目失效」）。
     * 统计里「已掌握题数」只统计题目还存在的，所以这些流水自动不再计入掌握。
     *
     * **共享题转交**（看板清单优先修复 3）：一道题可能同时属于多个包
     * （各包有各自的 external_id 映射）。直接删父包会把别的包还在用的题
     * CASCADE 掉，导致那些包残缺、历史作答流水变成孤儿。删之前先查
     * 哪些题还被其他包引用，把它们连同 question_resource 关联一起转交到
     * 一个存活包，再删本包。整个流程在单事务内完成。
     */
    suspend fun deletePack(packId: String): Boolean = withContext(Dispatchers.IO) {
        var deleted = false
        db.withTransaction {
            val questionIds = reviewDao.questionIdsInPack(packId)
            if (questionIds.isNotEmpty()) {
                // 一个题可能被多个包引用，取每个题的第一个存活包作为新归属
                val refs = questionIds.chunked(SQL_CHUNK)
                    .flatMap { reviewDao.otherPackRefsForQuestions(it, packId) }
                    .groupBy { it.localQuestionId }
                    .mapValues { it.value.first().packId }
                if (refs.isNotEmpty()) {
                    refs.forEach { (questionId, newPack) ->
                        reviewDao.reassignQuestions(listOf(questionId), newPack)
                        reviewDao.reassignQuestionResources(listOf(questionId), packId, newPack)
                    }
                }
            }
            deleted = reviewDao.deletePack(packId) > 0
        }
        deleted
    }

    // ==================== 导入 ====================

    /**
     * 解析 + 与数据库比对，产出预览用的 [ImportPlan]。
     *
     * 抛 [com.unischedule.review.model.PackFormatException] 表示文件整体不可用
     * （不是 JSON、schema 不对、空题库），UI 直接弹错误文案即可。
     */
    suspend fun planImport(rawText: String): ImportPlan {
        val parsed = QuestionPackParser.parse(rawText)
        if (parsed.valid.isEmpty()) {
            // 全都不合格时也要给完整预览（错误列表是重点），所以照样返回计划
            return ImportPlanner.plan(parsed, emptySet(), emptySet())
        }

        val ids = parsed.valid.map { it.id }
        val hashes = parsed.valid.map { it.contentHash }

        // SQLite 变量上限（老版本 999），分批查，避免题多时直接抛异常
        val existingIds = ids.chunked(SQL_CHUNK).flatMap { reviewDao.findExistingIds(it) }.toSet()
        val existingHashes = hashes.chunked(SQL_CHUNK)
            .flatMap { reviewDao.findQuestionsByHashes(it) }
            .map { it.contentHash }
            .toSet()

        return ImportPlanner.plan(parsed, existingIds, existingHashes)
    }

    /**
     * 写入合法且不重复的题 + 创建/更新包记录。
     *
     * 全程一个事务：包与题要么都在，要么都不在（否则会出现「包存在但 0 题」的幽灵行）。
     *
     * @return 实际写入的题数
     */
    suspend fun commitImport(plan: ImportPlan): Int {
        if (plan.toInsert.isEmpty()) return 0

        val today = ReviewDates.today()
        val now = System.currentTimeMillis()

        return db.withTransaction {
            reviewDao.insertPack(
                ReviewPack(
                    packId = plan.meta.packId,
                    packName = plan.meta.packName,
                    author = plan.meta.author,
                    createdAt = plan.meta.createdAt,
                    importedAt = ReviewDates.format(today),
                    questionCount = 0
                )
            )
            val rowIds = reviewDao.insertQuestions(
                plan.toInsert.map { it.toEntity(plan.meta.packId, today, now) }
            )
            val inserted = rowIds.count { it != -1L }
            val existing = reviewDao.getPack(plan.meta.packId)?.questionCount ?: 0
            reviewDao.updatePackCount(plan.meta.packId, existing + inserted)
            inserted
        }
    }

    // ==================== P1 完整学习包 ====================

    /**
     * 为完整学习包构造增量决策所需的「库内现状」。
     *
     * 只读，不改任何东西。外部 id 映射、本地题 id、内容哈希、资源 id 分别查出来，
     * 交给纯函数 [MobileImportPlanner.plan] 决策。
     */
    suspend fun planMobilePack(
        parsed: MobilePackParser.ParsedMobilePack,
        questionIdToHash: Map<String, String>
    ): MobileImportPlanner.Plan {
        val packId = parsed.manifest.packId
        val revision = reviewDao.getRevision(packId)
        val questionsJson = parsed.questionsJson

        val externalRows = reviewDao.getExternalIdsByPack(packId)
        val allQuestions = reviewDao.getAllQuestions()
        val existingIds = allQuestions.map { it.id }.toSet()
        val existingHashes = allQuestions.associate { it.id to it.contentHash }
        // 只有新题有指纹；v7 老题 fingerprint 为 null，规划器回退旧哈希
        val existingFingerprints = allQuestions.mapNotNull { q ->
            q.fingerprint?.let { q.id to it }
        }.toMap()
        val resourceIds = reviewDao.getResourcesByPack(packId).map { it.id }.toSet()

        val state = MobileImportPlanner.ExistingState(
            packId = packId,
            storedRevision = revision?.revision ?: -1,
            mappedIds = externalRows.associate { it.externalId to it.localQuestionId },
            localQuestionIds = existingIds,
            localContentHashes = existingHashes.values.toSet(),
            existingHashById = existingHashes,
            existingFingerprintById = existingFingerprints,
            existingResourceIds = resourceIds
        )
        return MobileImportPlanner.plan(parsed.questionsJson, parsed.resources,
            parsed.manifest, state, questionIdToHash)
    }

    /**
     * 事务写入完整学习包的资源、题目-资源映射、外部 id 映射、包修订记录。
     *
     * **绝不写题目的调度四列**（next_review_at / repetitions / ease_factor /
     * interval_days），也不写 review_answer_record。
     * 题目本体由已有的 commitImport 走 V3 解析器写入；这个方法只处理「关系与资料」。
     *
     * @param questionIds 计划里每道题对应的本地题 id（由导入链在题目写完后回填）
     * @return 新增资源数 + 更新资源数
     */
    suspend fun commitMobilePack(
        plan: MobileImportPlanner.Plan,
        questionIds: Map<String, String>
    ): Int {
        if (plan.rejectDowngrade) return 0
        val packId = plan.packId
        val now = System.currentTimeMillis()

        return db.withTransaction {
            // 1) 题目 → 资源映射（按本地题 id 落库）
            val links = plan.questionLinks.mapNotNull { link ->
                val localId = questionIds[link.questionId] ?: return@mapNotNull null
                ReviewQuestionResource(
                    questionId = localId,
                    packId = packId,
                    resourceIdsJson = LiteJson.encodeNullableList(link.resourceIds) ?: "[]",
                    chapter = link.chapter,
                    origin = link.origin,
                    answerSource = link.answerSource,
                    originalType = link.originalType,
                    sourceLabel = link.sourceLabel,
                    originalAnswer = link.originalAnswer,
                    revision = plan.incomingRevision
                )
            }
            if (links.isNotEmpty()) reviewDao.insertQuestionResources(links)

            // 2) 资源：新增 / 高版本更新（正文、讲义、图片路径）
            var touched = 0
            for (rp in plan.resources) {
                when (rp.action) {
                    MobileImportPlanner.ResourcePlan.Action.INSERT,
                    MobileImportPlanner.ResourcePlan.Action.UPDATE -> {
                        val d = rp.draft
                        val entity = ReviewResource(
                            id = d.id,
                            packId = packId,
                            kind = d.kind,
                            course = d.course,
                            chapter = d.chapter,
                            title = d.title,
                            bodyMd = d.bodyMd,
                            sourceLabel = d.sourceLabel,
                            page = d.page,
                            asset = d.asset,
                            outlineJson = LiteJson.encodeNullableList(d.outline),
                            relatedIdsJson = LiteJson.encodeNullableList(d.relatedIds) ?: "[]",
                            english = d.english,
                            answerMd = d.answerMd,
                            recallJson = LiteJson.stringify(
                                d.recall.map { mapOf("q" to it.question, "a" to it.answer) }
                            ).takeIf { d.recall.isNotEmpty() },
                            revision = plan.incomingRevision,
                            importedAt = now
                        )
                        val rowId = reviewDao.insertResources(listOf(entity)).firstOrNull() ?: -1L
                        if (rowId == -1L) {
                            // 已存在：走更新（高 revision 才会走到这里，规划器已判过）
                            reviewDao.updateResource(
                                packId = packId, id = d.id, kind = d.kind, course = d.course,
                                chapter = d.chapter, title = d.title, bodyMd = d.bodyMd,
                                sourceLabel = d.sourceLabel, page = d.page, asset = d.asset,
                                outlineJson = entity.outlineJson,
                                relatedIdsJson = entity.relatedIdsJson,
                                english = d.english, answerMd = d.answerMd,
                                recallJson = entity.recallJson,
                                revision = plan.incomingRevision
                            )
                        }
                        touched++
                    }
                    MobileImportPlanner.ResourcePlan.Action.SKIP -> Unit
                }
            }

            // 3) 外部 id → 本地题 id 映射（重复导入幂等：INSERT IGNORE）
            val mappings = plan.newExternalIdMappings.mapNotNull { (externalId, localId, hash) ->
                questionIds[externalId]?.let { realLocalId ->
                    ReviewExternalId(
                        packId = packId,
                        externalId = externalId,
                        localQuestionId = realLocalId,
                        sourceId = hash,
                        contentHash = hash,
                        revision = plan.incomingRevision
                    )
                }
            }
            if (mappings.isNotEmpty()) reviewDao.insertExternalIds(mappings)

            // 4) 包修订记录（单调递增）
            reviewDao.upsertRevision(
                ReviewPackRevision(
                    packId = packId,
                    revision = plan.incomingRevision,
                    resourceCount = plan.resourceInsertCount + plan.resourceUpdateCount,
                    assetCount = 0, // 图片以文件形式随包交付，DB 不存二进制
                    importedAt = now
                )
            )
            touched
        }
    }

    /**
     * 一站式导入完整学习包：解析 → 题目按 V3 原解析器落库 → 资源/映射落库。
     *
     * 外层 ZIP 的 questions.json 与独立 V3 逐字节一致，所以题目完全走原链路
     * （planImport / commitImport），复用原来的去重、判分、乱序与预览逻辑。
     * 这里只额外处理「先 JSON 后 ZIP」时题目已存在的情况。
     *
     * @return 导入结果统计（题目新增数 + 资源新增/更新数）
     */
    suspend fun importMobilePack(unzipped: MobilePackReader.Unzipped): MobilePackImportResult {
        val parsed = MobilePackReader.parse(unzipped)
        val packId = parsed.manifest.packId
        val today = ReviewDates.today()

        // ---------- 阶段 1：只解析和规划，一个字节都不写 ----------
        // 外层清单与内层题库的包标识必须一致，否则资源会挂到别的包上。
        val v3 = parsed.questionsJson?.let { QuestionPackParser.parse(it) }
        if (v3 != null && v3.meta.packId != packId) {
            throw PackFormatException(
                "外层清单与题库的包标识不一致：$packId / ${v3.meta.packId}"
            )
        }
        val drafts = v3?.valid ?: emptyList()
        // 指纹取代旧 contentHash 作为「题意是否变化」的判据：
        // 同题干不同选项的变式有不同指纹，不会再被当成同一道题复用旧答案。
        val draftHash = drafts.associate { it.id to it.fingerprint }

        // 用库内真实现状做题目去重：以前这里传空集，预览看不到「复用/冲突」。
        val existingById = reviewDao.getAllQuestions().associateBy { it.id }
        val v3Plan = v3?.let { parsedPack ->
            val ids = drafts.map { it.id }
            val fingerprints = drafts.map { it.fingerprint }
            val existingIds = ids.chunked(SQL_CHUNK)
                .flatMap { reviewDao.findExistingIds(it) }.toSet()
            // 用完整指纹查重：同题干不同选项的变式各有指纹，不会再被合并
            val existingFingerprints = fingerprints.chunked(SQL_CHUNK)
                .flatMap { reviewDao.findQuestionsByFingerprints(it) }
                .mapNotNull { it.fingerprint }.toSet()
            ImportPlanner.plan(parsedPack, existingIds, existingFingerprints)
        }

        // 资源/修订计划。旧包倒灌在这里就被挡住，不会碰图片和数据库。
        val mobilePlan = planMobilePack(parsed, draftHash)
        if (mobilePlan.rejectDowngrade) {
            return MobilePackImportResult(
                packName = packId,
                questionsInserted = 0,
                questionsReused = 0,
                questionsSkipped = 0,
                resourcesTouched = 0,
                rejectedDowngrade = true,
                skipReasons = mobilePlan.skipReasons
            )
        }

        // 以库内实际 id 建立「包内题目 id → 本地题 id」映射，重复题不复制第二份。
        val questionIds = LinkedHashMap<String, String>()
        for (draft in drafts) {
            val local = when {
                draft.id in existingById -> draft.id
                else -> existingById.values.firstOrNull { it.fingerprint == draft.fingerprint }?.id
                    ?: existingById.values.firstOrNull { it.fingerprint == null && it.contentHash == draft.contentHash }?.id
                    ?: draft.id
            }
            questionIds[draft.id] = local
        }

        // ---------- 阶段 2：图片先落临时目录，事务成功再提交 ----------
        // Room 回滚不会撤销文件写入，所以不能直接写正式目录。
        val tmpDir = File(appContext.filesDir, "review_assets_tmp/$packId")
        val finalDir = File(appContext.filesDir, "review_assets/$packId")
        parsed.assets.forEach { (path, bytes) ->
            val name = path.substringAfterLast('/')
            if (name.isNotBlank() && !name.contains("..")) {
                File(tmpDir, name).apply { parentFile?.mkdirs() }.writeBytes(bytes)
            }
        }

        var insertedQuestions = 0
        var touchedResources = 0
        try {
            db.withTransaction {
                // 父包无条件先建/复用：纯阅读包没有题目，但资源和修订表都外键依赖它。
                // insertPack 是 IGNORE，不会 REPLACE 已有父记录，更不会级联删掉老题。
                if (reviewDao.getPack(packId) == null) {
                    val fallbackName = parsed.resources.items.firstOrNull()?.let { res ->
                        listOfNotNull(
                            res.course.takeIf { it.isNotBlank() },
                            res.chapter.takeIf { it.isNotBlank() },
                            packId
                        ).joinToString(" · ")
                    } ?: packId
                    reviewDao.insertPack(
                        ReviewPack(
                            packId = packId,
                            packName = v3?.meta?.packName?.takeIf { it.isNotBlank() } ?: fallbackName,
                            author = v3?.meta?.author,
                            createdAt = v3?.meta?.createdAt,
                            importedAt = ReviewDates.format(today),
                            questionCount = 0
                        )
                    )
                }

                val toInsert = v3Plan?.toInsert ?: emptyList()
                if (toInsert.isNotEmpty()) {
                    val before = reviewDao.countQuestions()
                    reviewDao.insertQuestions(toInsert.map { it.toEntity(packId, today, System.currentTimeMillis()) })
                    insertedQuestions = reviewDao.countQuestions() - before
                    val oldCount = reviewDao.getPack(packId)?.questionCount ?: 0
                    reviewDao.updatePackCount(packId, oldCount + insertedQuestions)
                }

                touchedResources = commitMobilePack(mobilePlan, questionIds)
            }

            // 事务成功：把暂存图片提交到正式目录。
            finalDir.mkdirs()
            tmpDir.listFiles()?.forEach { src ->
                if (src.isFile) src.copyTo(File(finalDir, src.name), overwrite = true)
            }
        } finally {
            // 事务失败时清暂存；成功时清暂存副本（正式目录已有一份）。
            tmpDir.deleteRecursively()
        }

        val skipped = (v3?.invalid?.size ?: 0) + (v3?.duplicatesInFile?.size ?: 0) +
            (v3Plan?.duplicatesInDb?.size ?: 0)
        return MobilePackImportResult(
            packName = packId,
            questionsInserted = insertedQuestions,
            questionsReused = v3Plan?.duplicatesInDb?.size ?: 0,
            questionsSkipped = skipped,
            resourcesTouched = touchedResources,
            rejectedDowngrade = false,
            skipReasons = mobilePlan.skipReasons +
                (v3?.invalid?.map { "第${it.index}题无效：${it.reasons.joinToString("、")}" } ?: emptyList()) +
                (v3Plan?.duplicatesInDb?.map {
                    "题目 ${it.draft.id} 与库内${if (it.matchedBy == DuplicateInDb.MatchBy.ID) "同 ID" else "同题干"}重复，已复用"
                } ?: emptyList())
        )
    }

    data class MobilePackImportResult(
        val packName: String,
        val questionsInserted: Int,
        /** 命中库内已有题、直接复用的数量（不重复插一份） */
        val questionsReused: Int = 0,
        /** 无效题 + 文件内重复 + 与库内冲突被跳过的数量 */
        val questionsSkipped: Int = 0,
        val resourcesTouched: Int,
        val rejectedDowngrade: Boolean,
        val skipReasons: List<String>
    )

    /**
     * 取某题关联的资源，供题后「查看相关精讲」用。
     *
     * 同一道题可以挂在多个包下，每个包各有自己的讲义关联。合并所有关联，
     * 按 (pack_id, resource_id) 去重；当前题所属包排在最前，优先展示。
     */
    suspend fun resourcesForQuestion(
        questionId: String,
        preferredPackId: String? = null
    ): List<ReviewResource> {
        val links = reviewDao.getLinksForQuestion(questionId)
        if (links.isEmpty()) return emptyList()
        val ordered = if (preferredPackId == null) {
            links
        } else {
            links.sortedByDescending { it.packId == preferredPackId }
        }
        val seen = HashSet<Pair<String, String>>()
        val result = ArrayList<ReviewResource>()
        for (link in ordered) {
            for (id in LiteJson.decodeListOrEmpty(link.resourceIdsJson)) {
                // 复合主键是 (pack_id, id)，只按 id 去重会把不同包的同名资料误删
                if (seen.add(link.packId to id)) {
                    reviewDao.getResource(link.packId, id)?.let(result::add)
                }
            }
        }
        return result
    }

    /**
     * 反查引用了这些讲义资源的本地题。
     *
     * 按 resource_ids_json 里的资源 id 精确比对，不靠章节文字去猜 ——
     * 不同包里同名课程、同名章节的题不会被错误地拉进「相关题」。
     */
    suspend fun relatedQuestionIds(resourceIds: Collection<String>): Set<String> {
        if (resourceIds.isEmpty()) return emptySet()
        val wanted = resourceIds.toSet()
        val result = LinkedHashSet<String>()
        for (pack in reviewDao.getPacks()) {
            for (link in reviewDao.getLinksByPack(pack.packId)) {
                if (LiteJson.decodeListOrEmpty(link.resourceIdsJson).any { it in wanted }) {
                    result.add(link.questionId)
                }
            }
        }
        return result
    }

    /** 课表里的课程名（去重），供资料课程名一次性对应使用 */
    suspend fun timetableCourses(): List<String> = scheduleDao.getAllCourseTitles()

    /** 原题完整答案；AI 生成的答案要单独标注，不能让用户误以为是书上原文 */
    data class OriginalAnswer(val text: String, val isAiReference: Boolean)

    suspend fun originalAnswerForQuestion(questionId: String, packId: String): OriginalAnswer? {
        val info = reviewDao.originalAnswerInfo(questionId, packId) ?: return null
        val text = info.originalAnswer?.takeIf { it.isNotBlank() } ?: return null
        return OriginalAnswer(text, info.answerSource == "ai_reference")
    }

    /** 学习资料目录：某包的全部资源 */
    suspend fun resourcesByPack(packId: String): List<ReviewResource> =
        reviewDao.getResourcesByPack(packId)

    /** 单条资料（整页阅读用；复合主键 pack_id + id） */
    suspend fun resource(packId: String, id: String): ReviewResource? =
        reviewDao.getResource(packId, id)

    /** 学习资料目录：某包的全部课程名 */
    suspend fun resourceCourses(packId: String): List<String> =
        reviewDao.getResourceCourses(packId)

    /** 学习资料目录：某包某章的资源 */
    suspend fun resourcesInChapter(packId: String, chapter: String): List<ReviewResource> =
        reviewDao.getResourcesByPack(packId).filter { it.chapter == chapter }

    private fun QuestionDraft.toEntity(
        packId: String,
        today: LocalDate,
        now: Long
    ): ReviewQuestion {
        val isCard = type == QuestionType.CARD
        return ReviewQuestion(
            id = id,
            packId = packId,
            course = course,
            type = type.wire,
            stem = stem,
            options = if (isCard) null else LiteJson.encodeNullableList(options),
            answer = when {
                isCard -> null
                type == QuestionType.SINGLE -> answer.firstOrNull()
                else -> LiteJson.stringify(answer)
            },
            optionExplanations = if (isCard) null else LiteJson.encodeNullableMap(explanations),
            content = if (isCard) content else null,
            tip = tip,
            tags = LiteJson.encodeNullableList(tags),
            difficulty = difficulty,
            contentHash = contentHash,
            fingerprint = fingerprint,
            chapter = chapter,
            lessonIndex = lessonIndex,
            overallExplanation = overallExplanation,
            terms = if (terms.isEmpty()) null else LiteJson.encodeNullableMap(terms),
            principle = principle,
            nextReviewAt = ReviewDates.format(today),
            repetitions = 0,
            easeFactor = Sm2.INITIAL_EASE_FACTOR,
            intervalDays = 0,
            importedAt = now
        )
    }

    // ==================== 出题 ====================

    /**
     * 组一套练习。
     *
     * 待出题池 = 全部题目（可先按课程 / 标签筛），未到期的题只是基础分低，
     * 不会被排除 —— 否则「今天没有到期题」时用户点开始练习会得到空列表。
     *
     * @param dueOnly 只取今天到期的题。锁屏复习页用它：锁屏是主动打扰，
     *                不该把「今天还没到期」的题也推上来。
     */
    suspend fun buildSession(
        limit: Int = settings.sessionSize,
        course: String? = null,
        tag: String? = null,
        dueOnly: Boolean = false,
        /** 最近展示过的题（最新在前）：锁屏页用它轮转，避免每次点亮都是同一道 */
        recentIds: List<String> = emptyList(),
        /**
         * 指定第一题（锁屏通知已经宣布了哪道题）。
         * 保证「通知里写的是 A，点开整页看到的也是 A」，而不是另算一遍。
         */
        firstId: String? = null,
        /**
         * 是否把本套题记进「最近出过」并让下一次避开。
         *
         * App 内练习传 true（否则几百道同分题会每次都出同一批）；
         * 锁屏路径自己维护轮转，传 false 免得把两套轮转搅在一起。
         */
        remember: Boolean = true,
        /**
         * 轮转种子。null = 按默认规则（练习用当前时间，锁屏/拦截页用固定 0）。
         *
         * 应用锁拦截页每次都要传一个新值，否则「每次进来都是同一道题」。
         */
        seed: Long? = null,
        /**
         * 只出「有可点选项」的题。应用锁拦截页必须开：
         * 它只会渲染选项复选框，抽到知识卡就没有可点项，提交永远被拦住。
         */
        requireOptions: Boolean = false,
        /** 只从这些题里出（练习相关题）；null = 不限制 */
        onlyQuestionIds: Collection<String>? = null
    ): List<ReviewSessionItem> {
        val all = when {
            onlyQuestionIds != null -> {
                val ids = onlyQuestionIds.toSet()
                if (ids.isEmpty()) emptyList()
                else reviewDao.getAllQuestions().filter { it.id in ids }
            }
            course.isNullOrBlank() -> reviewDao.getAllQuestions()
            else -> reviewDao.getQuestionsByCourse(course)
        }
        if (all.isEmpty()) return emptyList()

        val today = ReviewDates.today()
        // 知识体系边界：只出「学过的 + 马上要学的」
        val progressByCourse = runCatching { reviewDao.getCourseProgress() }
            .getOrDefault(emptyList())
            .associateBy { it.course }

        val filtered = all
            .filter { tag.isNullOrBlank() || tag in QuestionContent.tags(it) }
            .filter { isWithinLearnedBoundary(it, progressByCourse) }
            .filter { !requireOptions ||
                (QuestionContent.type(it) != QuestionType.CARD &&
                    QuestionContent.options(it).size >= 2) }
            .filter { question ->
                if (!dueOnly) return@filter true
                // 知识卡同样要到期：它在排序里排末尾，必须靠 reserveCardSlots 留席位，
                // 不能在这里一刀切掉——否则锁屏路径永远看不到简答题。
                val next = ReviewDates.parseDate(question.nextReviewAt) ?: return@filter true
                !next.isAfter(today)
            }
        if (filtered.isEmpty()) return emptyList()

        val context = scheduleContext(today)
        val candidates = filtered.map { it.toCandidate() }
        // 不靠「排除出过的题」制造变化，而是每次换一个轮转种子：
        // 同分题按 hash(id + seed) 打散，每次开练自然不同，题库小的时候也不会被掏空。
        val effectiveSeed = seed ?: if (remember) System.currentTimeMillis() else 0L
        // 先全量排序（不截断），再按「今天/明天/其它」配比抽取 ——
        // 如果先截断到 limit，配比就没有可换的余地，5 题会全被今天的课占满。
        val rankedAll = ReviewScheduler.rank(
            candidates, context, candidates.size, recentIds, effectiveSeed,
            // C：错题回炉 —— 最近答错的题优先再出一次
            priorityIds = runCatching { settings.wrongQuestionIds.toSet() }.getOrDefault(emptySet())
        )
        val mixed = ReviewScheduler.mixByCourse(rankedAll, context, limit)
        // 保证一套题里至少有一道知识卡（简答题）：它排末尾，不预留席位就会被 take(limit) 截掉
        val ranked = ReviewScheduler.reserveCardSlots(mixed, limit)
        val byId = filtered.associateBy { it.id }

        val ordered = buildList {
            if (!firstId.isNullOrBlank()) byId[firstId]?.let { add(it) }
            ranked.forEach { scored -> byId[scored.candidate.id]?.let { add(it) } }
        }.distinctBy { it.id }.take(limit)

        return ordered.map { it.toSessionItem() }
    }

    /**
     * 从课表里解析考试日期（课程名 → 最早一场）。
     *
     * 课表里考试是单独一条记录，所以不需要用户手填；
     * 用户手动在「设置考试日期」里改过的会覆盖这里的值（见 [scheduleContext]）。
     */
    suspend fun timetableExamDates(today: LocalDate = ReviewDates.today()): Map<String, LocalDate> =
        runCatching {
            TimetableExamParser.extract(scheduleDao.getExamEvents(), today)
        }.getOrDefault(emptyMap())

    /**
     * 把课表里的考试日期**写进** `review_exam_date`，让它们也能在设置页里看到/编辑。
     * @return 写入条数
     */
    suspend fun importTimetableExamDates(today: LocalDate = ReviewDates.today()): Int {
        val parsed = timetableExamDates(today)
        if (parsed.isEmpty()) return 0
        var count = 0
        parsed.forEach { (course, date) ->
            runCatching {
                reviewDao.upsertExamDate(ReviewExamDate(course, ReviewDates.format(date)))
                count++
            }
        }
        return count
    }

    /**
     * 知识体系边界：这题「学过 / 马上要学」吗？
     *
     * - 题没标 `lessonIndex` → 不限制（老题库照常出）
     * - 该课程没设进度 → 不限制（否则刚导入的题全被挡住，用户以为导入失败）
     * - 否则：`lessonIndex ≤ 已学 + 提前量 + 1`（+1 = 马上要学的那一课时）
     */
    private fun isWithinLearnedBoundary(
        question: ReviewQuestion,
        progressByCourse: Map<String, ReviewCourseProgress>
    ): Boolean {
        val progress = progressByCourse[question.course]
        return LearnedBoundary.isEligible(
            lessonIndex = question.lessonIndex,
            hasProgress = progress != null,
            effectiveLearned = progress?.effectiveLearned ?: 0
        )
    }

    /**
     * 某门课「课表里的一次次上课」——学习进度页用它做勾选项。
     *
     * [LessonRow.passed] 按**今天**估算：开始时间早于现在就算「已经学过」，
     * 用户可以在页面上改（提前/补勾/取消）。
     */
    data class LessonRow(
        val index: Int,
        val dateText: String,
        val content: String,
        val passed: Boolean
    )

    suspend fun courseLessons(course: String): List<LessonRow> {
        val events = runCatching { scheduleDao.getByTitle(course) }.getOrDefault(emptyList())
        val zone = ZoneId.systemDefault()
        val now = System.currentTimeMillis()
        return events.mapIndexed { i, event ->
            val date = java.time.Instant.ofEpochMilli(event.startTime).atZone(zone)
            LessonRow(
                index = i + 1,
                dateText = date.format(java.time.format.DateTimeFormatter.ofPattern("MM-dd")),
                content = event.content?.takeIf { it.isNotBlank() }
                    ?: event.courseCategory?.takeIf { it.isNotBlank() }
                    ?: "第 ${event.periodStart ?: "-"}-${event.periodEnd ?: "-"} 节",
                passed = event.startTime <= now
            )
        }
    }

    // ==================== 学习进度（知识体系） ====================

    /** 进度页的数据：课程、已学/共几课时、提前量、题库覆盖的课时范围 */
    data class CourseProgressRow(
        val course: String,
        val learnedUnits: Int,
        val totalUnits: Int,
        val offsetUnits: Int,
        val questionCount: Int,
        val minLesson: Int?,
        val maxLesson: Int?
    ) {
        val effectiveLearned: Int get() = (learnedUnits + offsetUnits).coerceAtLeast(0)
    }

    suspend fun progressRows(): List<CourseProgressRow> {
        val courses = courseNames()
        val progress = runCatching { reviewDao.getCourseProgress() }.getOrDefault(emptyList())
            .associateBy { it.course }
        val coverage = runCatching { reviewDao.getLessonCoverage() }.getOrDefault(emptyList())
            .associateBy { it.course }

        return courses.map { course ->
            val p = progress[course]
            val c = coverage[course]
            CourseProgressRow(
                course = course,
                learnedUnits = p?.learnedUnits ?: 0,
                totalUnits = p?.totalUnits ?: 0,
                offsetUnits = p?.offsetUnits ?: 0,
                questionCount = c?.total ?: 0,
                minLesson = c?.minLesson,
                maxLesson = c?.maxLesson
            )
        }
    }

    suspend fun getProgress(course: String): ReviewCourseProgress? =
        runCatching { reviewDao.getProgress(course) }.getOrNull()

    suspend fun saveProgress(
        course: String,
        learnedUnits: Int,
        totalUnits: Int,
        offsetUnits: Int
    ) {
        reviewDao.upsertProgress(
            ReviewCourseProgress(
                course = course,
                learnedUnits = learnedUnits.coerceAtLeast(0),
                totalUnits = totalUnits.coerceAtLeast(0),
                offsetUnits = offsetUnits,
                updatedAt = System.currentTimeMillis()
            )
        )
    }

    /**
     * 把 [from] 的进度复制给 [to]。
     *
     * 课表调整（课程改名 / 换教材）时用：不必从第 1 课时重新数，
     * 直接把旧课程的已学进度继承过来。
     */
    suspend fun inheritProgress(from: String, to: String): Boolean {
        val source = reviewDao.getProgress(from) ?: return false
        reviewDao.upsertProgress(
            source.copy(course = to, updatedAt = System.currentTimeMillis())
        )
        return true
    }

    /** 「整体提前 N 课时」：所有已设进度的课程统一加偏移 */
    suspend fun shiftAllProgress(delta: Int) {
        val rows = reviewDao.getCourseProgress()
        rows.forEach { row ->
            reviewDao.upsertProgress(
                row.copy(
                    offsetUnits = (row.offsetUnits + delta).coerceIn(-MAX_OFFSET, MAX_OFFSET),
                    updatedAt = System.currentTimeMillis()
                )
            )
        }
    }

    /**
     * 锁屏路径：从**今天已到期**（next_review_at ≤ 今天）的题里按 final_score 取最高一题，
     * 转成「二选一」题面。
     *
     * 与 App 内练习的区别是有意的：App 内是用户主动点进来的，没到期也让他练；
     * 锁屏是**主动打扰**，没到期就不该占用户的锁屏。
     *
     * 返回 [LockPromptState] 而不是可空对象：真机上「今天刚练完、明天才到期」
     * 被误报成「没有可用的题库」，所以必须把「空库」和「今天没到期」分开。
     */
    /**
     * @param recentIds 最近在锁屏上出现过的题（最新在前）。用户经常「看一眼、不答、直接关掉」，
     *        若不排除，每次亮屏算出来还是同一道（权重是确定性的）。
     *        全看过之后由 [ReviewScheduler.pickRotating] 按时间种子轮转。
     */
    suspend fun lockPromptState(
        today: LocalDate = ReviewDates.today(),
        recentIds: List<String> = emptyList()
    ): LockPromptState {
        val candidatesAll = reviewDao.getAllQuestions()
            // 知识卡没有可点的答案；选项解析失败的非卡片题同样不能出。
            .filter { QuestionContent.type(it) != QuestionType.CARD &&
                QuestionContent.options(it).size >= 2 }

        if (candidatesAll.isEmpty()) return LockPromptState.EmptyBank

        val due = candidatesAll.filter { question ->
            val next = ReviewDates.parseDate(question.nextReviewAt) ?: return@filter true
            !next.isAfter(today)
        }
        if (due.isEmpty()) return LockPromptState.NoneDue

        // 到期题只有一道时，锁屏上就会「每次都是这一道」（另一道已答过、排到明天）。
        // 这时把库存里其它选择题也纳入轮转，保证还能换题；到期题仍然优先。
        val pool = if (due.size >= 2) {
            due
        } else {
            val dueIds = due.map { it.id }.toSet()
            due + candidatesAll.filter { it.id !in dueIds }
        }

        val context = scheduleContext(today)
        val top = ReviewScheduler.rank(
            pool.map { it.toCandidate() },
            context,
            limit = 1,
            recentIds = recentIds,
            priorityIds = runCatching { settings.wrongQuestionIds.toSet() }
                .getOrDefault(emptySet())
        ).firstOrNull()
            ?: return LockPromptState.NoneDue
        val question = pool.firstOrNull { it.id == top.candidate.id }
            ?: return LockPromptState.NoneDue

        val type = QuestionContent.type(question)
        // 同一天内种子固定：通知被重复构建时题面不会跳；跨天换新题
        val seed = OptionShuffler.stableSeed("${question.id}#$today")
        val prompt = LockPromptFactory.build(
            questionId = question.id,
            type = type,
            course = question.course,
            stem = question.stem,
            options = QuestionContent.options(question),
            answer = QuestionContent.answerSet(question),
            seed = seed
        ) ?: return LockPromptState.NoneDue

        return LockPromptState.Ready(prompt)
    }

    /** 今天 / 明天有课的课程名 + 考试日期，喂给调度算法 */
    suspend fun scheduleContext(today: LocalDate): ScheduleContext {
        val zone = ZoneId.systemDefault()
        val dayStart = today.atStartOfDay(zone).toInstant().toEpochMilli()
        val tomorrowStart = today.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
        val dayAfterStart = today.plusDays(2).atStartOfDay(zone).toInstant().toEpochMilli()

        val todayCourses = runCatching {
            scheduleDao.getDay(dayStart, tomorrowStart).map { it.title }.toSet()
        }.getOrDefault(emptySet())
        val tomorrowCourses = runCatching {
            scheduleDao.getDay(tomorrowStart, dayAfterStart).map { it.title }.toSet()
        }.getOrDefault(emptySet())

        val manualExams = runCatching {
            reviewDao.getExamDates()
                .mapNotNull { row ->
                    ReviewDates.parseDate(row.examDate)?.let { row.course to it }
                }
                .toMap()
        }.getOrDefault(emptyMap())

        // 课表里的「××考试」也算数：手动设置的优先（用户明确改过的覆盖课表）
        val timetableExams = runCatching { timetableExamDates(today) }.getOrDefault(emptyMap())
        val exams = timetableExams + manualExams

        return ScheduleContext(
            today = today,
            todayCourses = todayCourses,
            tomorrowCourses = tomorrowCourses,
            examDates = exams,
            // 用户在设置里调过的考试加权曲线
            examWeights = ExamWeights(
                urgent = settings.examWeightUrgent,
                near = settings.examWeightNear,
                soon = settings.examWeightSoon
            )
        )
    }

    private fun ReviewQuestion.toCandidate(): ScheduleCandidate =
        ScheduleCandidate(
            id = id,
            // 用户确认过的「资料课程名 → 课表课程名」对应在这里生效：
            // 课表权重和考试日期按课表名匹配，不对应就永远算不到一起
            course = settings.aliasFor(course),
            nextReviewAt = ReviewDates.parseDate(nextReviewAt),
            difficulty = difficulty,
            // 知识体系：预习取「紧接着的一节」，复习按课时铺开
            lessonIndex = lessonIndex,
            // 知识卡排在选择题之后（用户要「先选择、后简答」）
            isCard = QuestionContent.type(this) == QuestionType.CARD
        )

    private fun ReviewQuestion.toSessionItem(): ReviewSessionItem {
        val type = QuestionContent.type(this)
        val options = QuestionContent.options(this)
        val shuffled = if (type == QuestionType.CARD) {
            null
        } else {
            OptionShuffler.apply(
                options = options,
                shuffleEnabled = settings.shuffleOptions,
                fixedSeed = settings.seedFor(id)
            )
        }
        return ReviewSessionItem(
            question = this,
            type = type,
            originalOptions = options,
            shuffled = shuffled,
            correctAnswers = QuestionContent.answers(this)
        )
    }

    // ==================== 作答 + SM-2 ====================

    /**
     * 写回一次作答。
     *
     * 同一个事务里做两件事：
     *  1. 更新题目上的**当前**调度状态（下一次出题要用）
     *  2. 插一条流水（统计要用）
     *
     * 只写一处会导致「统计有、调度没有」或反过来，那是最难查的一类错。
     */
    suspend fun submitAnswer(
        questionId: String,
        userAnswer: Collection<String>,
        correct: Boolean,
        seed: Long?,
        source: String = ReviewAnswerRecord.SOURCE_IN_APP,
        today: LocalDate = ReviewDates.today()
    ): Sm2State? {
        val question = reviewDao.getQuestion(questionId) ?: return null
        val before = Sm2State(
            repetitions = question.repetitions,
            easeFactor = question.easeFactor,
            intervalDays = question.intervalDays,
            nextReviewAt = ReviewDates.parseDate(question.nextReviewAt) ?: today
        )
        val after = Sm2.update(before, correct, today)
        val answeredAt = ReviewDates.nowStamp()

        db.withTransaction {
            reviewDao.updateSchedule(
                id = question.id,
                repetitions = after.repetitions,
                easeFactor = after.easeFactor,
                intervalDays = after.intervalDays,
                nextReviewAt = ReviewDates.format(after.nextReviewAt)
            )
            reviewDao.insertRecord(
                ReviewAnswerRecord(
                    questionId = question.id,
                    course = question.course,
                    userAnswer = LiteJson.encodeNullableList(userAnswer.toList()),
                    isCorrect = correct,
                    answeredAt = answeredAt,
                    repetitions = after.repetitions,
                    easeFactor = after.easeFactor,
                    intervalDays = after.intervalDays,
                    nextReviewAt = ReviewDates.format(after.nextReviewAt),
                    shuffleSeed = seed,
                    source = source
                )
            )
        }
        // C：错题回炉 —— 答错进错题本（下次优先出），答对移除
        runCatching {
            if (correct) settings.clearWrong(question.id) else settings.markWrong(question.id)
        }
        return after
    }

    // ==================== 统计 ====================

    suspend fun stats(today: LocalDate = ReviewDates.today()): ReviewStats {
        val records = reviewDao.getAllRecords()
        val questions = reviewDao.getAllQuestions()
        val latest = reviewDao.getLatestRecordPerQuestion().associateBy { it.questionId }

        val logs = records.mapNotNull { record ->
            val date = ReviewDates.dateOfStamp(record.answeredAt) ?: return@mapNotNull null
            AnswerLog(
                questionId = record.questionId,
                course = record.course,
                isCorrect = record.isCorrect,
                date = date
            )
        }
        val states = questions.map { question ->
            QuestionState(
                id = question.id,
                course = question.course,
                repetitions = question.repetitions,
                lastCorrect = latest[question.id]?.isCorrect
            )
        }
        return ReviewStatsCalculator.compute(logs, states, today)
    }

    // ==================== 课程 / 标签 / 考试日期 ====================

    /** 题库里出现过的课程（筛选用），并上课程表里的课程（填考试日期时用） */
    suspend fun courseNames(): List<String> {
        val fromQuestions = runCatching { reviewDao.getQuestionCourses() }.getOrDefault(emptyList())
        val fromSchedule = runCatching { scheduleDao.getAllCourseTitles() }.getOrDefault(emptyList())
        return (fromQuestions + fromSchedule).distinct().sorted()
    }

    suspend fun tags(): List<String> =
        runCatching {
            reviewDao.getAllTagJson()
                .flatMap { LiteJson.decodeListOrEmpty(it) }
                .distinct()
                .sorted()
        }.getOrDefault(emptyList())

    suspend fun examDates(): List<ReviewExamDate> =
        runCatching { reviewDao.getExamDates() }.getOrDefault(emptyList())

    suspend fun setExamDate(course: String, date: LocalDate?) {
        if (date == null) reviewDao.deleteExamDate(course)
        else reviewDao.upsertExamDate(ReviewExamDate(course, ReviewDates.format(date)))
    }

    companion object {
        /** SQLite 的 SQLITE_MAX_VARIABLE_NUMBER 保守值 */
        private const val SQL_CHUNK = 500

        /**
         * 出题边界往后多看几课时。
         *
         * 1 = 「马上要学的那一节」：让学生能提前一天看到下一课时的题，
         * 又不至于把整学期没学的内容都推出来。
         */
        const val LOOKAHEAD_UNITS = 1

        /** 进度偏移的上下限，防止手滑点成几千 */
        const val MAX_OFFSET = 200

        /**
         * 依赖注入的简化版：项目没有 DI 框架（无 Hilt/Koin），
         * 各处都是 `(context.applicationContext as UniScheduleApp).database`，
         * 这里用工厂方法保持同样的手感。
         */
        fun of(context: Context): ReviewRepository = ReviewRepository(context)
    }
}

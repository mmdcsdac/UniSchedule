package com.unischedule.data.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.TypeConverters
import androidx.sqlite.db.SupportSQLiteDatabase
import com.unischedule.data.dao.BookmarkDao
import com.unischedule.data.dao.ColumnMappingDao
import com.unischedule.data.dao.ImportBatchDao
import com.unischedule.data.dao.PeriodTableDao
import com.unischedule.data.dao.ReviewDao
import com.unischedule.data.dao.ScheduleEventDao
import com.unischedule.data.dao.TodoDao
import com.unischedule.data.entity.Bookmark
import com.unischedule.data.entity.ColumnMapping
import com.unischedule.data.entity.ImportBatch
import com.unischedule.data.entity.PeriodTable
import com.unischedule.data.entity.ReviewAnswerRecord
import com.unischedule.data.entity.ReviewExamDate
import com.unischedule.data.entity.ReviewCourseProgress
import com.unischedule.data.entity.ReviewExternalId
import com.unischedule.data.entity.ReviewPack
import com.unischedule.data.entity.ReviewPackRevision
import com.unischedule.data.entity.ReviewQuestion
import com.unischedule.data.entity.ReviewQuestionResource
import com.unischedule.data.entity.ReviewResource
import com.unischedule.data.entity.ScheduleEvent
import com.unischedule.data.entity.Todo

@Database(
    entities = [
        ScheduleEvent::class,
        ImportBatch::class,
        ColumnMapping::class,
        Bookmark::class,
        PeriodTable::class,
        Todo::class,
        // v4：「随手复习」模块（题目 / 题库包 / 作答流水 / 考试日期）
        ReviewQuestion::class,
        ReviewPack::class,
        ReviewAnswerRecord::class,
        ReviewExamDate::class,
        // v5：知识体系（每门课学到第几课时 + 整体提前/延后）
        ReviewCourseProgress::class,
        // v7：Study Agent × UniSchedule P1 文件互通（学习资源 / 题目关联 / 外部ID映射 / 包修订）
        ReviewResource::class,
        ReviewQuestionResource::class,
        ReviewExternalId::class,
        ReviewPackRevision::class
    ],
    version = 9,
    exportSchema = true
)
@TypeConverters(Converters::class)
abstract class AppDatabase : RoomDatabase() {

    abstract fun scheduleEventDao(): ScheduleEventDao
    abstract fun importBatchDao(): ImportBatchDao
    abstract fun columnMappingDao(): ColumnMappingDao
    abstract fun bookmarkDao(): BookmarkDao
    abstract fun periodTableDao(): PeriodTableDao
    abstract fun todoDao(): TodoDao
    abstract fun reviewDao(): ReviewDao

    companion object {
        private const val DB_NAME = "unischedule.db"

        @Volatile
        private var INSTANCE: AppDatabase? = null

        fun get(context: Context): AppDatabase =
            INSTANCE ?: synchronized(this) {
                INSTANCE ?: build(context.applicationContext).also { INSTANCE = it }
            }

        private fun build(context: Context): AppDatabase =
            Room.databaseBuilder(context, AppDatabase::class.java, DB_NAME)
                // 外键约束默认关闭，必须显式开启，否则 ImportBatch 的 CASCADE 不生效
                .addCallback(object : RoomDatabase.Callback() {
                    override fun onOpen(db: SupportSQLiteDatabase) {
                        super.onOpen(db)
                        db.execSQL("PRAGMA foreign_keys = ON")
                    }

                    override fun onCreate(db: SupportSQLiteDatabase) {
                        super.onCreate(db)
                        db.execSQL("PRAGMA foreign_keys = ON")
                    }
                })
                // 破坏性迁移会清掉用户课表 —— 已发布后不能再用，
                // 每个版本升级都必须写真正的 Migration
                .addMigrations(
                    MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4,
                    MIGRATION_4_5, MIGRATION_5_6, MIGRATION_6_7, MIGRATION_7_8,
                    MIGRATION_8_9
                )
                .build()

        /**
         * v1 → v2：新增作息时间表（夏令时/冬令时作息）。
         *
         * SQL 必须与 Room 按实体生成的建表语句完全一致（列名、类型、非空），
         * 否则升级后查询会报「no such column」。
         */
        private val MIGRATION_1_2 = object : androidx.room.migration.Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `period_table` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `name` TEXT NOT NULL,
                        `effective_from` INTEGER,
                        `effective_to` INTEGER,
                        `entries_text` TEXT NOT NULL,
                        `is_builtin` INTEGER NOT NULL,
                        `created_at` INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
            }
        }

        /**
         * v2 → v3：新增待办事项表。
         *
         * SQL 必须与 Room 按 [Todo] 生成的建表语句逐字一致，
         * 否则升级后查询报「no such column」。
         */
        private val MIGRATION_2_3 = object : androidx.room.migration.Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `todo` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `title` TEXT NOT NULL,
                        `category` TEXT NOT NULL,
                        `due_at` INTEGER,
                        `reminder_mode` TEXT NOT NULL,
                        `custom_remind_at` INTEGER,
                        `scheduled_free_at` INTEGER,
                        `done` INTEGER NOT NULL,
                        `completed_at` INTEGER,
                        `created_at` INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_todo_done` ON `todo` (`done`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_todo_due_at` ON `todo` (`due_at`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_todo_category` ON `todo` (`category`)")
            }
        }

        /**
         * v3 → v4：新增「随手复习」四张表（题目 / 题库包 / 作答流水 / 考试日期）。
         *
         * 这是**纯增量**迁移：只 CREATE，不 ALTER 任何既有表 ——
         * 课程表、待办、作息表的数据一个字节都不动（需求：不要修改课程表原有功能）。
         *
         * SQL 必须与 Room 按实体生成的建表语句逐字一致（列名、类型、非空、主键、
         * 外键、索引名），否则升级后查询报「no such column / no such table」。
         * 一致性由 `app/schemas/` 导出的 v4 schema 与
         * [com.unischedule.data.db.ReviewMigrationTest] 真跑一遍锁定。
         *
         * 可见性定为 internal（不是 private）：androidTest 需要把这条迁移交给
         * `MigrationTestHelper.runMigrationsAndValidate` 实际执行。
         */
        internal val MIGRATION_3_4 = object : androidx.room.migration.Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                // ---- 题库包 ----
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `review_pack` (
                        `pack_id` TEXT NOT NULL,
                        `pack_name` TEXT NOT NULL,
                        `author` TEXT,
                        `created_at` TEXT,
                        `imported_at` TEXT NOT NULL,
                        `question_count` INTEGER NOT NULL,
                        PRIMARY KEY(`pack_id`)
                    )
                    """.trimIndent()
                )

                // ---- 题目 ----
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `review_question` (
                        `id` TEXT NOT NULL,
                        `pack_id` TEXT NOT NULL,
                        `course` TEXT NOT NULL,
                        `type` TEXT NOT NULL,
                        `stem` TEXT NOT NULL,
                        `options` TEXT,
                        `answer` TEXT,
                        `option_explanations` TEXT,
                        `content` TEXT,
                        `tip` TEXT,
                        `tags` TEXT,
                        `difficulty` INTEGER NOT NULL,
                        `content_hash` TEXT NOT NULL,
                        `next_review_at` TEXT NOT NULL,
                        `repetitions` INTEGER NOT NULL,
                        `ease_factor` REAL NOT NULL,
                        `interval_days` INTEGER NOT NULL,
                        `imported_at` INTEGER NOT NULL,
                        PRIMARY KEY(`id`),
                        FOREIGN KEY(`pack_id`) REFERENCES `review_pack`(`pack_id`)
                            ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    "CREATE UNIQUE INDEX IF NOT EXISTS `index_review_question_content_hash` " +
                        "ON `review_question` (`content_hash`)"
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_review_question_pack_id` " +
                        "ON `review_question` (`pack_id`)"
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_review_question_course` " +
                        "ON `review_question` (`course`)"
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_review_question_next_review_at` " +
                        "ON `review_question` (`next_review_at`)"
                )

                // ---- 作答流水（刻意不加外键：题目删了，历史正确率也要留着） ----
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `review_answer_record` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `question_id` TEXT NOT NULL,
                        `course` TEXT NOT NULL,
                        `user_answer` TEXT,
                        `is_correct` INTEGER NOT NULL,
                        `answered_at` TEXT NOT NULL,
                        `repetitions` INTEGER NOT NULL,
                        `ease_factor` REAL NOT NULL,
                        `interval_days` INTEGER NOT NULL,
                        `next_review_at` TEXT NOT NULL,
                        `shuffle_seed` INTEGER,
                        `source` TEXT NOT NULL
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_review_answer_record_question_id` " +
                        "ON `review_answer_record` (`question_id`)"
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_review_answer_record_answered_at` " +
                        "ON `review_answer_record` (`answered_at`)"
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_review_answer_record_course` " +
                        "ON `review_answer_record` (`course`)"
                )

                // ---- 考试日期 ----
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `review_exam_date` (
                        `course` TEXT NOT NULL,
                        `exam_date` TEXT NOT NULL,
                        PRIMARY KEY(`course`)
                    )
                    """.trimIndent()
                )
            }
        }

        /**
         * v4 → v5：知识体系（题目加章节/课时/整体解释 + 每门课的学习进度表）。
         *
         * 纯增量：只 ADD COLUMN（可空）和 CREATE TABLE，既有数据一条不动。
         * 题目加的三列都可空 → 老题库照常导入、照常出题（视为「随时可出」）。
         */
        internal val MIGRATION_4_5 = object : androidx.room.migration.Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `review_question` ADD COLUMN `chapter` TEXT")
                db.execSQL("ALTER TABLE `review_question` ADD COLUMN `lesson_index` INTEGER")
                db.execSQL("ALTER TABLE `review_question` ADD COLUMN `overall_explanation` TEXT")

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `review_course_progress` (
                        `course` TEXT NOT NULL,
                        `learned_units` INTEGER NOT NULL,
                        `total_units` INTEGER NOT NULL,
                        `offset_units` INTEGER NOT NULL,
                        `updated_at` INTEGER NOT NULL,
                        PRIMARY KEY(`course`)
                    )
                    """.trimIndent()
                )
            }
        }

        /**
         * v5 → v6：题目增加「总解析」两列（名词解释 + 系统性原理）。
         *
         * 纯增量：两条可空 TEXT，老题不受影响；解析区在缺省时不显示这两块。
         */
        internal val MIGRATION_5_6 = object : androidx.room.migration.Migration(5, 6) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `review_question` ADD COLUMN `terms` TEXT")
                db.execSQL("ALTER TABLE `review_question` ADD COLUMN `principle` TEXT")
            }
        }

        /**
         * v6 → v7：Study Agent P1 文件互通的四张新表（纯增量，只 CREATE）。
         *
         * 不碰 review_question / review_answer_record / 调度四列一个字节 ——
         * 老用户的题目、复习间隔、正确率、作答流水原样保留（验收表第 3 条）。
         * 建表 SQL 由 Room 从实体生成到 `app/schemas/.../7.json`，这里逐字抄写，
         * 由 [com.unischedule.data.db.ReviewMigrationTest] 的 runMigrationsAndValidate 校验。
         */
        internal val MIGRATION_6_7 = object : androidx.room.migration.Migration(6, 7) {
            override fun migrate(db: SupportSQLiteDatabase) {
                // ---- 学习资源 ----
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `review_resource` (
                        `id` TEXT NOT NULL,
                        `pack_id` TEXT NOT NULL,
                        `kind` TEXT NOT NULL,
                        `course` TEXT NOT NULL,
                        `chapter` TEXT NOT NULL,
                        `title` TEXT NOT NULL,
                        `body_md` TEXT NOT NULL,
                        `source_label` TEXT NOT NULL,
                        `page` INTEGER,
                        `asset` TEXT,
                        `outline_json` TEXT,
                        `related_ids_json` TEXT NOT NULL,
                        `english` TEXT,
                        `answer_md` TEXT,
                        `recall_json` TEXT,
                        `revision` INTEGER NOT NULL,
                        `imported_at` INTEGER NOT NULL,
                        PRIMARY KEY(`pack_id`, `id`),
                        FOREIGN KEY(`pack_id`) REFERENCES `review_pack`(`pack_id`)
                            ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_review_resource_pack_id` " +
                        "ON `review_resource` (`pack_id`)"
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_review_resource_pack_id_chapter` " +
                        "ON `review_resource` (`pack_id`, `chapter`)"
                )

                // ---- 题目 → 资源映射 ----
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `review_question_resource` (
                        `question_id` TEXT NOT NULL,
                        `pack_id` TEXT NOT NULL,
                        `resource_ids_json` TEXT NOT NULL,
                        `chapter` TEXT NOT NULL,
                        `origin` TEXT NOT NULL,
                        `answer_source` TEXT NOT NULL,
                        `original_type` TEXT NOT NULL,
                        `source_label` TEXT NOT NULL,
                        `original_answer` TEXT,
                        `revision` INTEGER NOT NULL,
                        PRIMARY KEY(`question_id`, `pack_id`),
                        FOREIGN KEY(`question_id`) REFERENCES `review_question`(`id`)
                            ON UPDATE NO ACTION ON DELETE CASCADE,
                        FOREIGN KEY(`pack_id`) REFERENCES `review_pack`(`pack_id`)
                            ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_review_question_resource_pack_id` " +
                        "ON `review_question_resource` (`pack_id`)"
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_review_question_resource_pack_id_chapter` " +
                        "ON `review_question_resource` (`pack_id`, `chapter`)"
                )

                // ---- 外部 ID → 本地题 ID ----
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `review_external_id` (
                        `pack_id` TEXT NOT NULL,
                        `external_id` TEXT NOT NULL,
                        `local_question_id` TEXT NOT NULL,
                        `source_id` TEXT,
                        `content_hash` TEXT NOT NULL,
                        `revision` INTEGER NOT NULL,
                        PRIMARY KEY(`pack_id`, `external_id`),
                        FOREIGN KEY(`pack_id`) REFERENCES `review_pack`(`pack_id`)
                            ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_review_external_id_local_question_id` " +
                        "ON `review_external_id` (`local_question_id`)"
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_review_external_id_source_id` " +
                        "ON `review_external_id` (`source_id`)"
                )

                // ---- 包修订记录 ----
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `review_pack_revision` (
                        `pack_id` TEXT NOT NULL,
                        `revision` INTEGER NOT NULL,
                        `resource_count` INTEGER NOT NULL,
                        `asset_count` INTEGER NOT NULL,
                        `imported_at` INTEGER NOT NULL,
                        PRIMARY KEY(`pack_id`),
                        FOREIGN KEY(`pack_id`) REFERENCES `review_pack`(`pack_id`)
                            ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                    """.trimIndent()
                )
            }
        }

        /**
         * v7 → v8：去重键从「课程+题干」升级为完整内容指纹。
         *
         * 为什么必须迁移：旧 `content_hash` 唯一索引让同题干但选项/答案/卡背不同的
         * 变式题进不了库（看板审阅清单优先修复 3）。新列 `fingerprint` 容纳完整指纹，
         * 唯一索引改落在它上面。
         *
         * 老行 `fingerprint` 留 NULL —— SQLite 唯一索引允许多个 NULL，
         * 老题全部共存，调度四列 / 作答流水 / 所有其他列一个字节都不动。
         * 老题再次被导入时，规划器按 externalId / id / content_hash 命中复用，
         * 不会重复插入，也不会因为没指纹而误判冲突。
         */
        internal val MIGRATION_7_8 = object : androidx.room.migration.Migration(7, 8) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `review_question` ADD COLUMN `fingerprint` TEXT")
                // 旧唯一索引挡住同题干变式，改为非唯一
                db.execSQL("DROP INDEX IF EXISTS `index_review_question_content_hash`")
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_review_question_content_hash` " +
                        "ON `review_question` (`content_hash`)"
                )
                // 新唯一索引：NULL 不参与唯一性约束，老行全部留空
                db.execSQL(
                    "CREATE UNIQUE INDEX IF NOT EXISTS `index_review_question_fingerprint` " +
                        "ON `review_question` (`fingerprint`)"
                )
            }
        }

        /**
         * v8 → v9：待办加「日程起始时刻」（startAt）。
         *
         * 纯增量：只给 todo 加一个可空 INTEGER 列，老待办保持不变。
         * 非日程分类的待办 startAt 为 null，仍按截止时间在课表上画截止线。
         */
        internal val MIGRATION_8_9 = object : androidx.room.migration.Migration(8, 9) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `todo` ADD COLUMN `start_at` INTEGER")
            }
        }

        /**
         * 关闭并清空单例。仅供测试使用。
         */
        fun closeForTest() {
            INSTANCE?.close()
            INSTANCE = null
        }
    }
}

/**
 * 预置数据。
 *
 * 在数据库首次创建后写入「内置列映射」和「常用网站」。
 * 这里用 suspend 函数而非 RoomDatabase.Callback 里直接写库，
 * 因为 Callback 的 onCreate 在主线程且没有 DAO 实例；
 * 由 [com.unischedule.UniScheduleApp] 在启动时调用本函数完成播种。
 *
 * 全部使用 IGNORE 策略，重复调用无副作用。
 */
object SeedData {

    suspend fun seed(db: AppDatabase) {
        seedMappings(db.columnMappingDao())
        seedBookmarks(db.bookmarkDao())
    }

    /**
     * 内置列映射预设。
     *
     * 表头指纹留空字符串——它必须由真实文件的实际表头算出，
     * 因此这里只放「结构模板」，真正匹配时由 Phase 2 用
     * [ColumnMapping.sampleMedicalSchool] 现场生成。
     * 这里播种的是给用户看的、可复制的起点。
     */
    private suspend fun seedMappings(dao: ColumnMappingDao) {
        val existing = dao.getAll()
        if (existing.any { it.isBuiltin }) return

        // 预设：扁平明细表通用模板（不含具体列索引，用户导入时按实际表头填充）
        dao.insert(
            ColumnMapping(
                name = "扁平明细表（通用模板）",
                headerFingerprint = "",
                headerRowIndex = 2,
                dataStartRowIndex = 3,
                layout = ColumnMapping.LAYOUT_FLAT,
                isBuiltin = true,
                entries = emptyList()
            )
        )
    }

    /**
     * 常用网站预设。
     *
     * 这些是医学类院校高频入口的通用站点，用户可删可改。
     * 具体的教务系统 URL 各校不同，需要用户自己添加——
     * 硬编码某个学校的地址既不准也会过期。
     */
    private suspend fun seedBookmarks(dao: BookmarkDao) {
        if ((dao.getMaxSortOrder() ?: -1) >= 0) return

        val presets = listOf(
            Bookmark(title = "中国大学MOOC", url = "https://www.icourse163.org",
                category = "学习", sortOrder = 0, pinned = true),
            Bookmark(title = "学信网", url = "https://www.chsi.com.cn",
                category = "教务", sortOrder = 1, pinned = true),
            Bookmark(title = "中国知网", url = "https://www.cnki.net",
                category = "学习", sortOrder = 2),
            Bookmark(title = "PubMed", url = "https://pubmed.ncbi.nlm.nih.gov",
                category = "医学", sortOrder = 3),
            Bookmark(title = "万方数据", url = "https://www.wanfangdata.com.cn",
                category = "学习", sortOrder = 4),
            Bookmark(title = "学校官网", url = "https://www.example.edu.cn",
                category = "教务", sortOrder = 5, desktopMode = true)
        )
        presets.forEach { dao.insert(it) }
    }
}

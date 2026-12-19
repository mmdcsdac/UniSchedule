-- ============================================================================
--  UniSchedule「随手复习」数据表（SQLite / Room v3 → v4 迁移）
--
--  这份 SQL 与 app/src/main/java/com/unischedule/data/db/AppDatabase.kt 里的
--  MIGRATION_3_4 逐字一致，单独放一份便于：
--    · 直接在 sqlite3 里核对表结构（PRAGMA table_info）
--    · code review 时对照 Room 导出的 app/schemas/.../4.json
--
--  纯增量：只 CREATE，不 ALTER 任何既有表 —— 课表 / 待办 / 作息表一个字节都不动。
-- ============================================================================

PRAGMA foreign_keys = ON;

-- ---------------------------------------------------------------- 题库包
CREATE TABLE IF NOT EXISTS `review_pack` (
    `pack_id` TEXT NOT NULL,
    `pack_name` TEXT NOT NULL,
    `author` TEXT,
    `created_at` TEXT,
    `imported_at` TEXT NOT NULL,
    `question_count` INTEGER NOT NULL,
    PRIMARY KEY(`pack_id`)
);

-- ---------------------------------------------------------------- 题目
-- 调度状态（repetitions / ease_factor / interval_days / next_review_at）刻意放在
-- 题目行上：只靠 answer_records 的话，「从没做过的新题」永远没有 next_review_at，
-- 也就永远排不进待出题池。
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
);

CREATE UNIQUE INDEX IF NOT EXISTS `index_review_question_content_hash`
    ON `review_question` (`content_hash`);
CREATE INDEX IF NOT EXISTS `index_review_question_pack_id`
    ON `review_question` (`pack_id`);
CREATE INDEX IF NOT EXISTS `index_review_question_course`
    ON `review_question` (`course`);
CREATE INDEX IF NOT EXISTS `index_review_question_next_review_at`
    ON `review_question` (`next_review_at`);

-- ---------------------------------------------------------------- 作答流水
-- 刻意**不加**外键：题目被删（删题库包）后，历史正确率仍要保留；
-- 统计「已掌握」时才 JOIN 现存题目，孤儿记录自动不计入掌握。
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
);

CREATE INDEX IF NOT EXISTS `index_review_answer_record_question_id`
    ON `review_answer_record` (`question_id`);
CREATE INDEX IF NOT EXISTS `index_review_answer_record_answered_at`
    ON `review_answer_record` (`answered_at`);
CREATE INDEX IF NOT EXISTS `index_review_answer_record_course`
    ON `review_answer_record` (`course`);

-- ---------------------------------------------------------------- 考试日期
-- 独立于课程表：考试日期是用户手填的一次性信息，重导课表不该把它冲掉。
CREATE TABLE IF NOT EXISTS `review_exam_date` (
    `course` TEXT NOT NULL,
    `exam_date` TEXT NOT NULL,
    PRIMARY KEY(`course`)
);

-- ============================================================================
--  日期字符串格式约定（都是本地时间，不用 UTC —— 打卡/今日做题按本地日期分桶）
--    next_review_at / exam_date / imported_at(pack)  : "yyyy-MM-dd"
--    answered_at                                     : "yyyy-MM-dd'T'HH:mm:ss"
-- ============================================================================

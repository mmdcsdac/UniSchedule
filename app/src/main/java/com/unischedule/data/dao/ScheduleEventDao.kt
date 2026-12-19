package com.unischedule.data.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import com.unischedule.data.entity.ScheduleEvent
import kotlinx.coroutines.flow.Flow

/**
 * 课程事件 DAO。
 *
 * 去重全部交给 `fingerprint` 唯一索引 + [OnConflictStrategy.IGNORE]，
 * 不用「先 SELECT 再 INSERT」——那样在并发导入时会撞车，
 * 且 482 条记录逐条查询会明显变慢。
 */
@Dao
interface ScheduleEventDao {

    // ---------------- 插入 ----------------

    /**
     * 批量插入，指纹重复的自动跳过。
     * @return 每条记录的行号，-1 表示因冲突被跳过
     */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertAll(events: List<ScheduleEvent>): List<Long>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insert(event: ScheduleEvent): Long

    @Update
    suspend fun update(event: ScheduleEvent)

    // ---------------- 查询：课表主界面（Phase 4） ----------------

    /** 按教学周取整周课程，供 ViewPager2 的某一页使用 */
    @Query(
        """
        SELECT * FROM schedule_event
        WHERE week_number = :week
        ORDER BY day_of_week ASC, period_start ASC, title ASC
        """
    )
    fun observeWeek(week: Int): Flow<List<ScheduleEvent>>

    /** 按绝对时间范围取课，用于跨周边界和「今天」视图 */
    @Query(
        """
        SELECT * FROM schedule_event
        WHERE start_time >= :from AND start_time < :to
        ORDER BY start_time ASC, period_start ASC
        """
    )
    fun observeBetween(from: Long, to: Long): Flow<List<ScheduleEvent>>

    /** 某一天的全部课程（今日课程小组件、倒计时用） */
    @Query(
        """
        SELECT * FROM schedule_event
        WHERE start_time >= :dayStart AND start_time < :dayEnd
        ORDER BY start_time ASC
        """
    )
    fun observeDay(dayStart: Long, dayEnd: Long): Flow<List<ScheduleEvent>>

    @Query(
        """
        SELECT * FROM schedule_event
        WHERE start_time >= :dayStart AND start_time < :dayEnd
        ORDER BY start_time ASC
        """
    )
    suspend fun getDay(dayStart: Long, dayEnd: Long): List<ScheduleEvent>

    /** 下一节课（Phase 4 倒计时） */
    @Query(
        """
        SELECT * FROM schedule_event
        WHERE start_time > :now
        ORDER BY start_time ASC
        LIMIT 1
        """
    )
    fun observeNextEvent(now: Long): Flow<ScheduleEvent?>

    /** 正在上的课（倒计时显示"剩余 xx 分钟"） */
    @Query(
        """
        SELECT * FROM schedule_event
        WHERE start_time <= :now AND end_time > :now
        ORDER BY start_time ASC
        LIMIT 1
        """
    )
    fun observeCurrentEvent(now: Long): Flow<ScheduleEvent?>

    // ---------------- 查询：分组筛选（设置里的面板） ----------------

    /**
     * 取全部需要用户做选择的冲突簇。
     *
     * 簇键由 Phase 2 的 ConflictDetector 用「共现连通分量」算出后写入，
     * 这里只负责把同一簇的记录捞出来。为避免同一簇内跨周次的重复记录撑爆结果，
     * 调用方通常只需要每个簇的「选项清单」，见 [getClusterOptions]。
     */
    @Query(
        """
        SELECT * FROM schedule_event
        WHERE conflict_cluster_key IN (
            SELECT conflict_cluster_key FROM schedule_event
            WHERE conflict_cluster_key IS NOT NULL
            GROUP BY conflict_cluster_key
            HAVING COUNT(DISTINCT COALESCE(group_tag, title)) > 1
        )
        ORDER BY day_of_week ASC, period_start ASC, group_tag ASC
        """
    )
    suspend fun getConflictClusters(): List<ScheduleEvent>

    /** 取某个冲突簇下的全部记录（含跨周次的重复） */
    @Query(
        """
        SELECT * FROM schedule_event
        WHERE conflict_cluster_key = :key
        ORDER BY week_number ASC, group_tag ASC, teacher ASC
        """
    )
    suspend fun getClusterOptions(key: String): List<ScheduleEvent>

    /**
     * 取冲突簇内**去重后**的选项清单 —— Phase 3「选分组」页面直接用它渲染单选项。
     * 每个 (课程名, 分组名) 只出现一次，附带一个代表性周次。
     */
    @Query(
        """
        SELECT * FROM schedule_event
        WHERE conflict_cluster_key = :key
        GROUP BY COALESCE(group_tag, title)
        ORDER BY group_tag ASC, title ASC
        """
    )
    suspend fun getDistinctOptions(key: String): List<ScheduleEvent>

    /** 取全部存在冲突的簇键 */
    @Query(
        """
        SELECT DISTINCT conflict_cluster_key FROM schedule_event
        WHERE conflict_cluster_key IS NOT NULL
        """
    )
    suspend fun getAllClusterKeys(): List<String>

    /**
     * 保留选中的选项，删除同簇内的其余平行选项。
     *
     * 比较式的列顺序**必须**与 [com.unischedule.data.util.Fingerprint.optionId]
     * 一致（title 在前、groupTag 在后），否则运行时静默删错行。
     * 为避免两处手写不一致，这里用 SQL 的拼接顺序与之一致，并由单元测试锁定。
     *
     * @param keepTitle 保留的课程名
     * @param keepGroup 保留的分组名，无分组传空串
     */
    @Query(
        """
        DELETE FROM schedule_event
        WHERE conflict_cluster_key = :key
          AND (title || '|' || COALESCE(group_tag, '')) != (:keepTitle || '|' || :keepGroup)
        """
    )
    suspend fun deleteOtherOptions(key: String, keepTitle: String, keepGroup: String): Int

    /** 删除整个簇（用户选择「都不上」时用） */
    @Query("DELETE FROM schedule_event WHERE conflict_cluster_key = :key")
    suspend fun deleteCluster(key: String): Int

    /**
     * 取某个簇下所有不同的选项标识。
     * 拼接顺序与 [com.unischedule.data.util.Fingerprint.optionId] 保持一致。
     */
    @Query(
        """
        SELECT DISTINCT title || '|' || COALESCE(group_tag, '') AS optionId
        FROM schedule_event
        WHERE conflict_cluster_key = :key
        """
    )
    suspend fun getOptionIds(key: String): List<String>

    // ---------------- 查询：导出（Phase 7） ----------------

    /** 全部事件按开始时间排序，供导出 ICS/xlsx/csv */
    @Query("SELECT * FROM schedule_event ORDER BY start_time ASC")
    suspend fun getAllForExport(): List<ScheduleEvent>

    // ---------------- 查询：统计与元数据 ----------------

    @Query("SELECT COUNT(*) FROM schedule_event")
    fun observeCount(): Flow<Int>

    @Query("SELECT MIN(week_number) FROM schedule_event")
    suspend fun getMinWeek(): Int?

    @Query("SELECT MAX(week_number) FROM schedule_event")
    suspend fun getMaxWeek(): Int?

    @Query("SELECT MIN(start_time) FROM schedule_event")
    suspend fun getEarliestStart(): Long?

    @Query("SELECT MAX(end_time) FROM schedule_event")
    suspend fun getLatestEnd(): Long?

    /** 数据里出现过的最大节次（Phase 4 网格行数）。无数据返回 null */
    @Query("SELECT MAX(period_end) FROM schedule_event")
    suspend fun getMaxPeriodEnd(): Int?

    /** 全部课程名（去重），用于配色分配 */
    @Query("SELECT DISTINCT title FROM schedule_event ORDER BY title ASC")
    suspend fun getAllCourseTitles(): List<String>

    @Query("SELECT DISTINCT department FROM schedule_event WHERE department IS NOT NULL")
    suspend fun getAllDepartments(): List<String>

    @Query("SELECT * FROM schedule_event WHERE id = :id")
    suspend fun getById(id: Long): ScheduleEvent?

    /**
     * 某门课的全部上课记录（按时间升序）。
     *
     * 学习进度页用它把「教学内容 + 日期」列成勾选项：
     * 已经上过的日期默认勾上，用户再按实际情况改。
     */
    @Query("SELECT * FROM schedule_event WHERE title = :title ORDER BY start_time ASC")
    suspend fun getByTitle(title: String): List<ScheduleEvent>

    /**
     * 课表里所有「考试」类记录（教学内容或课程名里带「考试」字样）。
     *
     * 用户的课表把考试也排成了单独一条，所以考试日期可以直接读，
     * 不必手填 —— 见 [com.unischedule.review.schedule.TimetableExamParser]。
     */
    @Query(
        """
        SELECT * FROM schedule_event
        WHERE content LIKE '%考试%' OR content LIKE '%考核%' OR content LIKE '%测验%'
           OR title LIKE '%考试%'
        ORDER BY start_time ASC
        """
    )
    suspend fun getExamEvents(): List<ScheduleEvent>

    @Query("SELECT * FROM schedule_event WHERE id = :id")
    fun observeById(id: Long): Flow<ScheduleEvent?>

    // ---------------- 查询：Phase 6 闹铃 ----------------

    /** 取未来一段时间内需要提醒的事件，用于批量排程闹钟 */
    @Query(
        """
        SELECT * FROM schedule_event
        WHERE reminder_enabled = 1
          AND start_time > :from AND start_time <= :to
        ORDER BY start_time ASC
        """
    )
    suspend fun getUpcomingForReminder(from: Long, to: Long): List<ScheduleEvent>

    // ---------------- 查询：Phase 5 日历同步 ----------------

    /** 尚未导出到系统日历的事件 */
    @Query("SELECT * FROM schedule_event WHERE calendar_event_id IS NULL")
    suspend fun getNotExported(): List<ScheduleEvent>

    /** 已导出的事件（用于增量比对） */
    @Query("SELECT * FROM schedule_event WHERE calendar_event_id IS NOT NULL")
    suspend fun getExported(): List<ScheduleEvent>

    @Query("UPDATE schedule_event SET calendar_event_id = :calendarId WHERE id = :id")
    suspend fun linkCalendarEvent(id: Long, calendarId: Long)

    @Query("UPDATE schedule_event SET calendar_event_id = NULL, calendar_dirty_ts = NULL WHERE id = :id")
    suspend fun unlinkCalendarEvent(id: Long)

    // ---------------- 用户操作 ----------------

    /** 用指纹查是否已存在（Phase 3 预览去重统计用，非插入路径） */
    @Query("SELECT COUNT(*) FROM schedule_event WHERE fingerprint IN (:fingerprints)")
    suspend fun countByFingerprints(fingerprints: List<String>): Int

    @Query("SELECT fingerprint FROM schedule_event WHERE fingerprint IN (:fingerprints)")
    suspend fun findExistingFingerprints(fingerprints: List<String>): List<String>

    /**
     * 取指定开始时刻上已存在记录的**宽松键**，用于跨来源查重。
     *
     * 拼接顺序必须与 [com.unischedule.data.util.Fingerprint.looseKey] 一致
     * （title 在前、groupTag 在后），否则运行时会静默漏判重复。
     * 与 [deleteOtherOptions] 一样，这里的一致性由单元测试锁定。
     *
     * 只按 start_time 过滤是为了能走 `start_time` 索引；
     * 调用方用 Kotlin 侧算出的键做交集即可。
     *
     * 注意 SQLite 的变量上限（SQLITE_MAX_VARIABLE_NUMBER，老版本是 999），
     * 事件多时要分批调用，见 ImportViewModel.findExistingLooseKeys。
     */
    @Query(
        """
        SELECT title || '|' || start_time || '|' || COALESCE(group_tag, '') AS looseKey
        FROM schedule_event
        WHERE start_time IN (:startTimes)
        """
    )
    suspend fun findLooseKeysAt(startTimes: List<Long>): List<String>

    @Query("UPDATE schedule_event SET color_override = :color WHERE title = :title")
    suspend fun setColorByTitle(title: String, color: Int?)

    @Query("UPDATE schedule_event SET reminder_enabled = :enabled WHERE id = :id")
    suspend fun setReminderEnabled(id: Long, enabled: Boolean)

    @Query("UPDATE schedule_event SET reminder_minutes_before = :minutes WHERE id = :id")
    suspend fun setReminderMinutes(id: Long, minutes: Int)

    @Query("DELETE FROM schedule_event WHERE id = :id")
    suspend fun deleteById(id: Long)

    @Query("DELETE FROM schedule_event WHERE batch_id = :batchId")
    suspend fun deleteByBatch(batchId: Long): Int

    @Query("DELETE FROM schedule_event")
    suspend fun deleteAll()
}

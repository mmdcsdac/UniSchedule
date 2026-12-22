package com.unischedule.data.dao

import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Update
import com.unischedule.data.entity.Todo
import kotlinx.coroutines.flow.Flow

@Dao
interface TodoDao {

    @Insert
    suspend fun insert(todo: Todo): Long

    @Update
    suspend fun update(todo: Todo)

    @Delete
    suspend fun delete(todo: Todo)

    /**
     * 列表排序：**未完成在前**，其内按截止时间升序（没截止的排最后），
     * 再按创建时间倒序。用户打开待办页最想先看到「最近要交的」。
     */
    @Query(
        """
        SELECT * FROM todo
        ORDER BY done ASC,
                 CASE WHEN due_at IS NULL THEN 1 ELSE 0 END ASC,
                 due_at ASC,
                 created_at DESC
        """
    )
    fun observeAll(): Flow<List<Todo>>

    @Query("SELECT * FROM todo WHERE id = :id")
    suspend fun getById(id: Long): Todo?

    /** 未完成且开了提醒的待办，供重排闹钟 */
    @Query("SELECT * FROM todo WHERE done = 0 AND reminder_mode != 'NONE'")
    suspend fun getPendingForReminder(): List<Todo>

    /** 未完成的「日程」分类待办（有起止时间），空闲提醒必须避开它们 */
    @Query(
        """
        SELECT * FROM todo
        WHERE done = 0 AND category = '日程'
          AND start_at IS NOT NULL AND due_at IS NOT NULL AND due_at > start_at
        """
    )
    suspend fun getPendingSchedules(): List<Todo>

    /** 全部待办 id（含已完成），用于精确取消不再需要提醒的闹钟 */
    @Query("SELECT id FROM todo")
    suspend fun allIds(): List<Long>

    @Query("UPDATE todo SET done = :done, completed_at = :completedAt WHERE id = :id")
    suspend fun setDone(id: Long, done: Boolean, completedAt: Long?)

    /** 记录已安排的空闲提醒时刻，避免每次重排都重建同一个闹钟 */
    @Query("UPDATE todo SET scheduled_free_at = :at WHERE id = :id")
    suspend fun setScheduledFreeAt(id: Long, at: Long?)

    /** 待办桌面组件：最近要办的 5 条未完成任务，有截止时间的排前 */
    @Query(
        """
        SELECT * FROM todo WHERE done = 0
        ORDER BY CASE WHEN due_at IS NULL THEN 1 ELSE 0 END, due_at ASC, id ASC
        LIMIT 5
        """
    )
    suspend fun widgetTodos(): List<Todo>

    @Query("SELECT COUNT(*) FROM todo WHERE done = 0")
    fun observePendingCount(): Flow<Int>

    /** 待办组件一次性读取未完成总数（AppWidgetProvider 更新时用） */
    @Query("SELECT COUNT(*) FROM todo WHERE done = 0")
    suspend fun pendingCountSync(): Int

    @Query("DELETE FROM todo")
    suspend fun deleteAll()
}

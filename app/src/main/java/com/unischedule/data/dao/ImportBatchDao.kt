package com.unischedule.data.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
import com.unischedule.data.entity.ImportBatch
import kotlinx.coroutines.flow.Flow

@Dao
interface ImportBatchDao {

    @Insert
    suspend fun insert(batch: ImportBatch): Long

    /**
     * 更新批次。
     *
     * 导入流程是「先建批次 → 插事件 → 回填统计」，
     * 因此插完事件后必须能把真实的入库数写回来。
     */
    @Update
    suspend fun update(batch: ImportBatch)

    /** 只回填统计字段，避免把整行覆盖成过期的快照 */
    @Query(
        """
        UPDATE import_batch
        SET imported_count = :imported, skipped_count = :skipped, failed_count = :failed
        WHERE id = :id
        """
    )
    suspend fun updateCounts(id: Long, imported: Int, skipped: Int, failed: Int)

    @Query("SELECT * FROM import_batch ORDER BY created_at DESC")
    fun observeAll(): Flow<List<ImportBatch>>

    @Query("SELECT * FROM import_batch ORDER BY created_at DESC")
    suspend fun getAll(): List<ImportBatch>

    /** 清空全部批次（设置页「清空课表」用；事件靠外键级联删除） */
    @Query("DELETE FROM import_batch")
    suspend fun deleteAllBatches()

    @Query("SELECT * FROM import_batch WHERE id = :id")
    suspend fun getById(id: Long): ImportBatch?

    /** 同一份文件是否已经导入过（用内容 hash 判定） */
    @Query("SELECT * FROM import_batch WHERE content_hash = :hash LIMIT 1")
    suspend fun findByContentHash(hash: String): ImportBatch?

    /**
     * 删除批次。事件表对 batch_id 声明了 CASCADE 外键，
     * 但 SQLite 的外键约束默认是关的，Room 会自动开启，
     * 所以这里删除批次即可连带删掉其下所有事件。
     */
    @Query("DELETE FROM import_batch WHERE id = :id")
    suspend fun deleteById(id: Long): Int

    @Transaction
    @Query("SELECT COUNT(*) FROM schedule_event WHERE batch_id = :batchId")
    suspend fun countEventsOf(batchId: Long): Int
}

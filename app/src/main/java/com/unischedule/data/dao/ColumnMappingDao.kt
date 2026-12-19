package com.unischedule.data.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Update
import com.unischedule.data.entity.ColumnMapping
import kotlinx.coroutines.flow.Flow

@Dao
interface ColumnMappingDao {

    @Insert
    suspend fun insert(mapping: ColumnMapping): Long

    @Update
    suspend fun update(mapping: ColumnMapping)

    /** Phase 3 首选查找：表头指纹完全匹配，用户零操作 */
    @Query("SELECT * FROM column_mapping WHERE header_fingerprint = :fingerprint LIMIT 1")
    suspend fun findByFingerprint(fingerprint: String): ColumnMapping?

    /** 按最近使用排序，Phase 3 里置顶推荐 */
    @Query("SELECT * FROM column_mapping ORDER BY last_used_at DESC, created_at DESC")
    fun observeAll(): Flow<List<ColumnMapping>>

    @Query("SELECT * FROM column_mapping ORDER BY is_builtin DESC, last_used_at DESC")
    suspend fun getAll(): List<ColumnMapping>

    @Query("SELECT * FROM column_mapping WHERE id = :id")
    suspend fun getById(id: Long): ColumnMapping?

    @Query("UPDATE column_mapping SET last_used_at = :ts WHERE id = :id")
    suspend fun touch(id: Long, ts: Long = System.currentTimeMillis())

    /** 内置映射不允许删除，只能改副本 */
    @Query("DELETE FROM column_mapping WHERE id = :id AND is_builtin = 0")
    suspend fun deleteById(id: Long): Int
}

package com.unischedule.data.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Update
import com.unischedule.data.entity.PeriodTable
import kotlinx.coroutines.flow.Flow

@Dao
interface PeriodTableDao {

    @Insert
    suspend fun insert(table: PeriodTable): Long

    @Update
    suspend fun update(table: PeriodTable)

    @Query("DELETE FROM period_table WHERE id = :id")
    suspend fun deleteById(id: Long)

    /** 全量（页面渲染用）。生效中/最近使用靠代码侧 resolveActivePeriodTable */
    @Query("SELECT * FROM period_table ORDER BY created_at ASC")
    fun observeAll(): Flow<List<PeriodTable>>

    @Query("SELECT * FROM period_table ORDER BY created_at ASC")
    suspend fun getAll(): List<PeriodTable>
}

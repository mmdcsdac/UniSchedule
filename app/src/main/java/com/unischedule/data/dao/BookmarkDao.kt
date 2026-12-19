package com.unischedule.data.dao

import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Update
import com.unischedule.data.entity.Bookmark
import kotlinx.coroutines.flow.Flow

@Dao
interface BookmarkDao {

    @Insert
    suspend fun insert(bookmark: Bookmark): Long

    @Update
    suspend fun update(bookmark: Bookmark)

    @Delete
    suspend fun delete(bookmark: Bookmark)

    /** 置顶优先，其次按手动排序，最后按最近访问 */
    @Query(
        """
        SELECT * FROM bookmark
        ORDER BY pinned DESC, sort_order ASC, last_visited_at DESC, created_at ASC
        """
    )
    fun observeAll(): Flow<List<Bookmark>>

    @Query(
        """
        SELECT * FROM bookmark
        WHERE category IS :category
        ORDER BY pinned DESC, sort_order ASC, created_at ASC
        """
    )
    fun observeByCategory(category: String?): Flow<List<Bookmark>>

    @Query("SELECT DISTINCT category FROM bookmark WHERE category IS NOT NULL ORDER BY category ASC")
    fun observeCategories(): Flow<List<String>>

    @Query(
        """
        SELECT * FROM bookmark
        WHERE title LIKE '%' || :q || '%' OR url LIKE '%' || :q || '%'
        ORDER BY visit_count DESC
        """
    )
    suspend fun search(q: String): List<Bookmark>

    @Query("UPDATE bookmark SET visit_count = visit_count + 1, last_visited_at = :ts WHERE id = :id")
    suspend fun recordVisit(id: Long, ts: Long = System.currentTimeMillis())

    @Query("SELECT MAX(sort_order) FROM bookmark")
    suspend fun getMaxSortOrder(): Int?

    @Query("DELETE FROM bookmark")
    suspend fun deleteAll()
}

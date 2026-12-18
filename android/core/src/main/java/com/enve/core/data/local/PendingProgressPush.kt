package com.enve.core.data.local

import kotlinx.coroutines.flow.Flow
import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.enve.core.data.model.BookSource

@Entity(
    tableName = "pending_progress_push",
    primaryKeys = ["source", "connectionKey", "bookId", "mediaType"],
)
data class PendingProgressPush(
    val bookId: String,
    val source: String = BookSource.GRIMMORY.name,
    val connectionKey: String = "",
    val mediaType: String,
    val percentage: Float,
    val isFinished: Boolean,
    val createdAt: Long,
    val attempts: Int = 1,
    val lastAttemptAt: Long = 0L,
    val lastError: String? = null,
)

@Dao
interface PendingProgressPushDao {
    @Query("SELECT COUNT(*) FROM pending_progress_push")
    fun observeCount(): Flow<Int>

    @Query("SELECT * FROM pending_progress_push ORDER BY createdAt ASC")
    fun observeAll(): Flow<List<PendingProgressPush>>

    @Query("SELECT * FROM pending_progress_push ORDER BY createdAt ASC")
    suspend fun getAll(): List<PendingProgressPush>

    @Query("SELECT * FROM pending_progress_push WHERE bookId = :bookId AND source = :source AND connectionKey = :connectionKey AND mediaType = :mediaType LIMIT 1")
    suspend fun get(bookId: String, source: String, connectionKey: String, mediaType: String): PendingProgressPush?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(item: PendingProgressPush)

    @androidx.room.Transaction
    suspend fun upsertUnlessNewer(item: PendingProgressPush) {
        val current = get(item.bookId, item.source, item.connectionKey, item.mediaType)
        if (current == null || current.createdAt <= item.createdAt) upsert(item)
    }

    @Query("DELETE FROM pending_progress_push WHERE bookId = :bookId AND source = :source AND connectionKey = :connectionKey")
    suspend fun delete(bookId: String, source: String, connectionKey: String)

    @Query("""
        DELETE FROM pending_progress_push
        WHERE bookId = :bookId AND source = 'GRIMMORY' AND connectionKey = :connectionKey
            AND mediaType = 'EBOOK' AND createdAt <= :observedAt
    """)
    suspend fun discardGrimmoryEbookProgressThrough(bookId: String, connectionKey: String, observedAt: Long)

    @Query("DELETE FROM pending_progress_push WHERE bookId = :bookId AND source = :source AND connectionKey = :connectionKey AND createdAt = :createdAt AND percentage = :percentage AND mediaType = :mediaType AND isFinished = :isFinished")
    suspend fun deleteIfUnchanged(bookId: String, source: String, connectionKey: String, createdAt: Long, percentage: Float, mediaType: String, isFinished: Boolean): Int

    @Query("""
        UPDATE pending_progress_push SET attempts = MIN(attempts + 1, 999), lastAttemptAt = :attemptedAt, lastError = :message
        WHERE bookId = :bookId AND source = :source AND connectionKey = :connectionKey
          AND createdAt = :createdAt AND percentage = :percentage AND mediaType = :mediaType AND isFinished = :isFinished
    """)
    suspend fun recordFailureIfUnchanged(bookId: String, source: String, connectionKey: String,
        createdAt: Long, percentage: Float, mediaType: String, isFinished: Boolean, attemptedAt: Long, message: String): Int

    @Query("DELETE FROM pending_progress_push WHERE createdAt < :cutoffEpochMs")
    suspend fun pruneOlderThan(cutoffEpochMs: Long)
}

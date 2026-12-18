package com.enve.core.data.model

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Entity(
    tableName = "vocab_entries",
    indices = [Index("bookStableId"), Index("nextReviewAt"), Index("lookedUpAt")],
)
data class VocabEntry(
    @PrimaryKey val id: String,
    @ColumnInfo val bookStableId: String,
    @ColumnInfo val word: String,
    @ColumnInfo val sentence: String,
    @ColumnInfo val sentenceBefore: String = "",
    @ColumnInfo val sentenceAfter: String = "",
    @ColumnInfo val locator: String? = null,
    @ColumnInfo val position: Double = 0.0,
    @ColumnInfo val chapterTitle: String? = null,
    @ColumnInfo val definitionSnapshot: String? = null,
    @ColumnInfo val userNote: String? = null,
    @ColumnInfo val lookedUpAt: Long = System.currentTimeMillis(),
    @ColumnInfo val tags: String = "",
    @ColumnInfo val sourceLanguage: String? = null,
    @ColumnInfo val studyBox: Int = 0,
    @ColumnInfo val nextReviewAt: Long? = null,
    @ColumnInfo val firstReviewedAt: Long? = null,
    @ColumnInfo val lastReviewedAt: Long? = null,
    @ColumnInfo val reviewStreak: Int = 0,
) {
    @get:androidx.room.Ignore
    val maskedSentence: String?
        get() {
            val term = word.trim()
            if (term.isEmpty() || sentence.isBlank()) return null
            val pattern = Regex("""(?<![\p{L}\p{M}\p{N}])${Regex.escape(term)}(?![\p{L}\p{M}\p{N}])""", RegexOption.IGNORE_CASE)
            val masked = pattern.replace(sentence, "____")
            return masked.takeIf { it != sentence && it.any(Char::isLetterOrDigit) }
        }

    fun isDue(now: Long = System.currentTimeMillis()): Boolean =
        studyBox < 5 && (nextReviewAt == null || nextReviewAt <= now)

    val isNew: Boolean get() = studyBox == 0 && nextReviewAt == null
    val isMastered: Boolean get() = studyBox >= 5
}

data class VocabBookTitle(val bookStableId: String, val title: String)

@Dao
interface VocabEntryDao {
    @Query("""
        SELECT v.bookStableId, MIN(b.title) AS title
        FROM (SELECT DISTINCT bookStableId FROM vocab_entries) v
        JOIN book_cache b ON b.id = v.bookStableId OR b.cacheKey = v.bookStableId
        GROUP BY v.bookStableId HAVING COUNT(DISTINCT b.title) = 1
    """)
    fun observeBookTitles(): Flow<List<VocabBookTitle>>


    @Query("SELECT * FROM vocab_entries ORDER BY lookedUpAt DESC")
    fun observeAll(): Flow<List<VocabEntry>>

    @Query("SELECT * FROM vocab_entries ORDER BY lookedUpAt DESC")
    suspend fun getAll(): List<VocabEntry>

    @Query("SELECT * FROM vocab_entries WHERE id = :id LIMIT 1")
    suspend fun getById(id: String): VocabEntry?

    @Query("SELECT COUNT(*) FROM vocab_entries")
    fun observeCount(): Flow<Int>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entry: VocabEntry)

    @Query("DELETE FROM vocab_entries WHERE id = :id")
    suspend fun delete(id: String)

    @Query("""
        UPDATE vocab_entries
           SET firstReviewedAt = CASE WHEN studyBox = 0 AND nextReviewAt IS NULL
                                      THEN :reviewedAt ELSE firstReviewedAt END,
               studyBox = :box, nextReviewAt = :nextReviewAt,
               lastReviewedAt = :reviewedAt, reviewStreak = :streak
         WHERE id = :id AND lastReviewedAt IS :previousReview
    """)
    suspend fun applyReview(
        id: String,
        box: Int,
        nextReviewAt: Long?,
        reviewedAt: Long,
        streak: Int,
        previousReview: Long?,
    ): Int

    @Query("UPDATE vocab_entries SET userNote = :note, definitionSnapshot = :definition WHERE id = :id")
    suspend fun updateNoteAndDefinition(id: String, note: String?, definition: String?)

    @Query("""
        UPDATE vocab_entries SET definitionSnapshot = :definition
        WHERE id = :id AND (:onlyIfMissing = 0 OR COALESCE(definitionSnapshot, '') = '')
    """)
    suspend fun updateDefinition(id: String, definition: String?, onlyIfMissing: Boolean): Int

    @Query("UPDATE vocab_entries SET bookStableId = :targetBookStableId WHERE bookStableId = :sourceBookStableId")
    suspend fun moveBookEntries(sourceBookStableId: String, targetBookStableId: String)
}

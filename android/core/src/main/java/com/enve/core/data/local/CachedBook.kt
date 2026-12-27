package com.enve.core.data.local

import androidx.room.*
import com.enve.core.data.model.AppMediaType
import com.enve.core.data.model.Book
import com.enve.core.data.model.BookSource
import com.enve.core.data.model.ComicMetadata
import com.enve.core.data.model.ReadStatus
import com.enve.core.data.sync.SyncSnapshot
import com.enve.core.data.util.FINISHED_PROGRESS_THRESHOLD
import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull

@Entity(
    tableName = "book_cache",
    indices = [
        Index("connectionId"),
        Index("source"),
        Index("mediaType"),
        Index("lastReadTime"),
        Index("addedOn"),
        Index("isFinished"),
        Index("readProgress"),
        Index("inProgress"),
        Index("comicSeriesId"),
    ],
)
data class CachedBook(
    @PrimaryKey val cacheKey: String,
    val id: String,
    val connectionId: String?,
    val source: String,
    val mediaType: String,
    val title: String,
    val author: String?,
    val narrator: String?,
    val coverUrl: String?,
    val duration: Long,
    val currentTime: Long,
    val isFinished: Boolean,
    val readProgress: Float,
    val epubProgress: Float?,
    val epubLocator: String?,
    val lastReadTime: Long,
    val addedOn: Long,
    val libraryId: String?,
    val libraryName: String?,
    val seriesName: String?,
    val seriesNumber: String?,
    val publisher: String?,
    val publishedDate: String?,
    val description: String?,
    val language: String?,
    val pageCount: Int?,
    val isDownloaded: Boolean,
    val hideFromContinue: Boolean,
    val readAlongAvailable: Boolean,
    val hasAudio: Boolean = false,
    val hasEbook: Boolean = false,
    val categoriesJson: String,
    val subtitle: String?,
    val isbn13: String?,
    val personalRating: Float?,
    val goodreadsRating: Float?,
    val primaryFileType: String?,

    val inProgress: Boolean,

    val cachedAt: Long,

    val narratorEnrichedAt: Long = 0L,
    val serverReadStatus: String? = null,
    val opdsAcquisitionUrl: String? = null,
    val opdsProgressionUrl: String? = null,
    val hardcoverBookId: Int? = null,
    val hardcoverSlug: String? = null,
    val comicMetadataJson: String? = null,
    val comicSeriesId: String? = null,
)

data class CachedDownloadState(
    val cacheKey: String,
    val id: String,
    val connectionId: String?,
    val source: String,
    val isDownloaded: Boolean,
    val mediaType: String,
    val readAlongAvailable: Boolean,
)

data class GrimmoryFormatCandidate(
    val cacheKey: String,
    val id: String,
    val primaryFileType: String?,
    val connectionId: String?,
    val title: String,
    val author: String?,
    val isbn13: String?,
    val seriesName: String?,
    val seriesNumber: String?,
)

@Dao
interface BookCacheDao {

    @Query("""
        SELECT cacheKey, id, connectionId, primaryFileType, title, author, isbn13, seriesName, seriesNumber
        FROM book_cache
        WHERE source = 'GRIMMORY' AND (mediaType = 'EBOOK' OR hasEbook OR readAlongAvailable)
          AND (cacheKey IN (:groupKeys) OR title = :title COLLATE NOCASE
            OR (:titleToken != '' AND instr(lower(title), :titleToken) > 0)
            OR (:isbn != '' AND upper(replace(replace(isbn13, '-', ''), ' ', '')) = :isbn))
    """)
    fun observeGrimmoryFormatCandidates(
        groupKeys: List<String>, title: String, titleToken: String, isbn: String,
    ): Flow<List<GrimmoryFormatCandidate>>

    @Query("UPDATE book_cache SET readAlongAvailable = 1, hasAudio = 1, hasEbook = 1 WHERE cacheKey = :cacheKey")
    suspend fun markReadAlongAvailable(cacheKey: String)

    @Transaction
    suspend fun upsert(books: List<CachedBook>) {
        val narratedKeys = getByCacheKeys(books.map { it.cacheKey })
            .filter { it.readAlongAvailable }.mapTo(mutableSetOf()) { it.cacheKey }
        replaceRows(books.map { book ->
            if (book.cacheKey in narratedKeys) book.copy(readAlongAvailable = true, hasAudio = true, hasEbook = true)
            else book
        })
    }

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun replaceRows(books: List<CachedBook>)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIfAbsent(book: CachedBook): Long

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIfAbsent(books: List<CachedBook>): List<Long>

    @Query("""
        UPDATE book_cache
        SET readProgress = :progress,
            epubProgress = :ebookProgress,
            currentTime = :currentTimeSec,
            epubLocator = :locatorJson,
            isFinished = :finished,
            serverReadStatus = :readStatus,
            lastReadTime = :updatedAt,
            inProgress = CASE
                WHEN :finished = 0 AND hideFromContinue = 0
                    AND (:progress > 0.001 OR :ebookProgress > 0.001 OR :currentTimeSec > 0)
                THEN 1 ELSE 0
            END
        WHERE cacheKey = :cacheKey AND source = :source
            AND :updatedAt > lastReadTime
            AND NOT EXISTS (
                SELECT 1 FROM pending_progress_push
                WHERE bookId = book_cache.id AND source = book_cache.source
                    AND connectionKey = COALESCE(book_cache.connectionId, '')
            )
    """)
    suspend fun applyRemoteProgress(
        cacheKey: String,
        source: String,
        progress: Float,
        ebookProgress: Float?,
        currentTimeSec: Long,
        locatorJson: String?,
        finished: Boolean,
        readStatus: String?,
        updatedAt: Long,
    ): Int

    @Query("UPDATE book_cache SET epubLocator = :locatorJson, epubProgress = :progress WHERE id = :bookId AND (connectionId = :connectionId OR (:connectionId IS NULL AND connectionId IS NULL))")
    suspend fun updateEpubProgress(bookId: String, connectionId: String?, locatorJson: String?, progress: Float)

    @Query("""
        SELECT * FROM book_cache
        WHERE id = :bookId
          AND (connectionId = :connectionId OR (:connectionId IS NULL AND connectionId IS NULL))
        LIMIT 1
    """)
    suspend fun getByIdAndConnection(bookId: String, connectionId: String?): CachedBook?

    @Transaction
    suspend fun acceptListeningPosition(
        expected: CachedBook,
        pending: PendingProgressPush?,
        positionSec: Long,
        progress: Float,
        finished: Boolean,
    ): Boolean {
        val current = getByCacheKey(expected.cacheKey) ?: return false
        if (!expected.matchesAudiobookCheckpoint(current) ||
            getPendingAudiobookProgress(current.id, current.source, current.connectionId.orEmpty()) != pending
        ) return false
        val reading = current.hasEbook && current.readerPercentage in 0.001f..0.999f
        val listening = !finished && (positionSec > 0 || progress > 0f)
        replaceRows(listOf(current.copy(
            readProgress = progress,
            epubProgress = if (current.hasEbook) current.epubProgress else progress,
            currentTime = positionSec,
            lastReadTime = System.currentTimeMillis(),
            isFinished = finished,
            serverReadStatus = when {
                finished -> "READ"
                reading || listening -> "READING"
                else -> "UNREAD"
            },
            inProgress = !current.hideFromContinue && (reading || listening),
        )))
        if (pending != null) {
            deleteAcknowledgedAudiobookProgress(current.id, current.source, current.connectionId.orEmpty(), pending.createdAt, pending.percentage)
        }
        return true
    }

    @Transaction
    suspend fun resolveEnveAudioConflict(
        expected: CachedBook,
        pending: PendingProgressPush?,
        remote: SyncSnapshot,
        fromHearth: Boolean = false,
    ): Boolean {
        val current = getByCacheKey(expected.cacheKey) ?: return false
        if (current.source != BookSource.ENVE_LIBRARY.name || current.mediaType != AppMediaType.AUDIOBOOK.name ||
            current.id != expected.id || !expected.matchesAudiobookCheckpoint(current) ||
            getPendingAudiobookProgress(current.id, current.source, current.connectionId.orEmpty()) != pending
        ) return false
        val updatedAt = remote.updatedAt ?: return false
        if (fromHearth) {
            if (updatedAt <= current.lastReadTime ||
                (current.lastReadTime <= 0L && (current.currentTime > 0L || current.readProgress > 0f || current.isFinished))
            ) return false
        } else {
            val capturedAt = current.lastReadTime.takeIf { it > 0L } ?: pending?.createdAt ?: return false
            if (updatedAt < capturedAt) return false
        }
        val positionSec = (remote.positionMs ?: return false) / 1000L
        val listening = if (fromHearth) remote.percentage in 0.001f..0.999f
            else !remote.finished && (remote.percentage > 0.001f || positionSec > 0L)
        val reading = current.hasEbook && if (fromHearth) current.readerPercentage in 0.001f..0.999f
            else current.readerPercentage > 0.001f && current.readerPercentage < FINISHED_PROGRESS_THRESHOLD
        val finished = remote.finished && !(fromHearth && reading)
        replaceRows(listOf(current.copy(
            readProgress = remote.percentage,
            epubProgress = if (current.hasEbook) current.epubProgress else remote.percentage,
            currentTime = positionSec,
            lastReadTime = updatedAt,
            isFinished = finished,
            serverReadStatus = when {
                finished -> "READ"
                listening || reading -> "READING"
                else -> "UNREAD"
            },
            inProgress = !current.hideFromContinue && (reading || listening),
        )))
        if (pending != null) {
            deleteAcknowledgedAudiobookProgress(current.id, current.source, current.connectionId.orEmpty(), pending.createdAt, pending.percentage)
        }
        return true
    }

    @Transaction
    suspend fun commitAudiobookCommandIfUnchanged(
        expected: CachedBook, progress: Float, positionSec: Long, finished: Boolean, hidden: Boolean,
        status: String?, nowMs: Long, pendingCreatedAt: Long?, pendingPercentage: Float,
    ): Int {
        if (!expected.matchesAudiobookCheckpoint(getByCacheKey(expected.cacheKey))) return 0
        val dirty = getPendingAudiobookProgress(expected.id, expected.source, expected.connectionId.orEmpty())
        if (dirty?.createdAt != pendingCreatedAt || (dirty != null && dirty.percentage != pendingPercentage)) return 0
        val updated = updateAudiobookCommand(expected.cacheKey, progress, positionSec, finished, hidden, status, nowMs)
        if (updated > 0 && pendingCreatedAt != null) {
            deleteAcknowledgedAudiobookProgress(expected.id, expected.source, expected.connectionId.orEmpty(), pendingCreatedAt, pendingPercentage)
        }
        return updated
    }

    @Query("""
        UPDATE book_cache SET readProgress = :progress,
            epubProgress = CASE WHEN source = 'ENVE_LIBRARY' AND hasEbook = 1 THEN epubProgress ELSE :progress END,
            currentTime = :positionSec, isFinished = :finished, hideFromContinue = :hidden,
            serverReadStatus = :status, lastReadTime = :nowMs,
            inProgress = CASE WHEN :finished = 0 AND :hidden = 0 AND (:progress > 0.001 OR :positionSec > 0) THEN 1 ELSE 0 END
        WHERE cacheKey = :cacheKey
    """)
    suspend fun updateAudiobookCommand(cacheKey: String, progress: Float, positionSec: Long, finished: Boolean, hidden: Boolean, status: String?, nowMs: Long): Int

    @Query("""
        UPDATE book_cache SET readProgress = :progress, epubProgress = :progress,
            epubLocator = :locator, isFinished = :finished, serverReadStatus = :status,
            lastReadTime = :nowMs,
            inProgress = CASE WHEN :finished = 0 AND hideFromContinue = 0 AND :progress > 0.001 THEN 1 ELSE 0 END
        WHERE cacheKey = :cacheKey AND mediaType = 'EBOOK'
    """)
    suspend fun updateReadingCommand(cacheKey: String, progress: Float, locator: String?, finished: Boolean, status: String?, nowMs: Long): Int

    @Query("SELECT * FROM pending_progress_push WHERE bookId = :bookId AND source = :source AND connectionKey = :connectionKey AND mediaType = 'AUDIOBOOK' LIMIT 1")
    suspend fun getPendingAudiobookProgress(bookId: String, source: String, connectionKey: String): PendingProgressPush?

    @Query("""
        SELECT EXISTS(SELECT 1 FROM pending_progress_push
            WHERE source = 'ENVE_LIBRARY' AND connectionKey = :connectionId AND bookId = :bookId
                AND (:mediaType IS NULL OR mediaType = :mediaType))
    """)
    suspend fun hasPendingEnveProgress(bookId: String, connectionId: String, mediaType: String? = null): Boolean

    @Query("""
        DELETE FROM book_cache WHERE NOT ((mediaType = 'AUDIOBOOK' OR hasAudio = 1 OR currentTime > 0)
            AND (lastReadTime > 0 OR EXISTS (SELECT 1 FROM pending_progress_push p WHERE p.bookId = book_cache.id AND p.source = book_cache.source AND p.connectionKey = COALESCE(book_cache.connectionId, '') AND p.mediaType = 'AUDIOBOOK')))
            AND NOT EXISTS (SELECT 1 FROM pending_progress_push p WHERE p.bookId = book_cache.id AND p.source = 'ENVE_LIBRARY'
                AND p.source = book_cache.source AND p.connectionKey = book_cache.connectionId AND p.mediaType = 'EBOOK')
    """)
    suspend fun clearCatalogPreservingAudioCheckpoints()

    @Query("""
        DELETE FROM book_cache WHERE connectionId = :connectionId
            AND NOT ((mediaType = 'AUDIOBOOK' OR hasAudio = 1 OR currentTime > 0)
            AND (lastReadTime > 0 OR EXISTS (SELECT 1 FROM pending_progress_push p WHERE p.bookId = book_cache.id AND p.source = book_cache.source AND p.connectionKey = COALESCE(book_cache.connectionId, '') AND p.mediaType = 'AUDIOBOOK')))
            AND NOT EXISTS (SELECT 1 FROM pending_progress_push p WHERE p.bookId = book_cache.id AND p.source = 'ENVE_LIBRARY'
                AND p.source = book_cache.source AND p.connectionKey = book_cache.connectionId AND p.mediaType = 'EBOOK')
    """)
    suspend fun deleteCatalogForConnectionPreservingAudioCheckpoints(connectionId: String)

    @Transaction
    suspend fun acknowledgeAudiobookProgress(expected: CachedBook, createdAt: Long, percentage: Float): Int {
        if (!expected.matchesAudiobookCheckpoint(getByCacheKey(expected.cacheKey))) return 0
        return deleteAcknowledgedAudiobookProgress(expected.id, expected.source, expected.connectionId.orEmpty(), createdAt, percentage)
    }

    @Query("""
        DELETE FROM pending_progress_push
        WHERE bookId = :bookId AND source = :source AND connectionKey = :connectionKey
            AND mediaType = 'AUDIOBOOK' AND createdAt = :createdAt AND percentage = :percentage
    """)
    suspend fun deleteAcknowledgedAudiobookProgress(bookId: String, source: String, connectionKey: String, createdAt: Long, percentage: Float): Int

    @Transaction
    suspend fun updateAudiobookProgressIfUnchanged(
        expected: CachedBook,
        progress: Float,
        currentTimeSec: Long,
        nowMs: Long,
    ): Int {
        if (!expected.matchesAudiobookCheckpoint(getByCacheKey(expected.cacheKey))) return 0
        return updateAudiobookProgress(expected.cacheKey, progress, currentTimeSec, nowMs)
    }

    @Query("""
        UPDATE book_cache
        SET readProgress = :progress,
            epubProgress = CASE WHEN source IN ('BOOKORBIT', 'ENVE_LIBRARY') AND hasEbook = 1 THEN epubProgress ELSE :progress END,
            currentTime = :currentTimeSec,
            epubLocator = CASE WHEN source = 'STORYTELLER' THEN NULL ELSE epubLocator END,
            lastReadTime = :nowMs,
            isFinished = CASE
                WHEN serverReadStatus IN ('READ', 'COMPLETED', 'FINISHED') OR :progress >= 0.99 THEN 1
                ELSE 0
            END,
            serverReadStatus = CASE
                WHEN source IN ('GRIMMORY', 'BOOKORBIT', 'ENVE_LIBRARY') AND (serverReadStatus IS NULL OR serverReadStatus = 'UNREAD')
                    AND :progress < 0.99 AND (:progress > 0.001 OR :currentTimeSec > 0)
                THEN 'READING' ELSE serverReadStatus
            END,
            inProgress = CASE
                WHEN hideFromContinue = 0
                    AND (source != 'GRIMMORY' OR serverReadStatus IS NULL OR serverReadStatus IN ('READING', 'RE_READING', 'UNREAD'))
                    AND :progress < 0.99 AND (:progress > 0.001 OR :currentTimeSec > 0)
                THEN 1 ELSE 0
            END
        WHERE cacheKey = :cacheKey
    """)
    suspend fun updateAudiobookProgress(cacheKey: String, progress: Float, currentTimeSec: Long, nowMs: Long): Int

    @Query("SELECT * FROM book_cache WHERE id = :bookId LIMIT 1")
    suspend fun getById(bookId: String): CachedBook?

    @Query("SELECT * FROM book_cache WHERE id IN (:bookIds)")
    suspend fun getByIds(bookIds: List<String>): List<CachedBook>

    @Query("""
        UPDATE book_cache SET opdsAcquisitionUrl = :url
        WHERE id = :bookId
          AND (connectionId = :connectionId OR (:connectionId IS NULL AND connectionId IS NULL))
    """)
    suspend fun setOpdsAcquisitionUrl(bookId: String, connectionId: String?, url: String): Int

    @Query("SELECT * FROM book_cache WHERE id = :bookId LIMIT 1")
    fun observeById(bookId: String): Flow<CachedBook?>

    @Query("SELECT * FROM book_cache WHERE cacheKey = :cacheKey LIMIT 1")
    suspend fun getByCacheKey(cacheKey: String): CachedBook?

    @Query("SELECT * FROM book_cache WHERE cacheKey = :cacheKey LIMIT 1")
    fun observeByCacheKey(cacheKey: String): Flow<CachedBook?>

    @Query("SELECT * FROM book_cache WHERE cacheKey IN (:cacheKeys)")
    suspend fun getByCacheKeys(cacheKeys: List<String>): List<CachedBook>

    @Query("SELECT * FROM book_cache WHERE source = :source AND connectionId = :connectionId")
    suspend fun getBySourceAndConnection(source: String, connectionId: String): List<CachedBook>

    @Query("SELECT * FROM book_cache WHERE mediaType = 'AUDIOBOOK' AND id IN (:bookIds)")
    suspend fun getAudiobooksByIds(bookIds: List<String>): List<CachedBook>

    @Query("""
        UPDATE book_cache
        SET title = :title,
            subtitle = :subtitle,
            author = :author,
            narrator = :narrator,
            coverUrl = :coverUrl,
            duration = :duration,
            description = :description,
            seriesName = :seriesName,
            seriesNumber = :seriesNumber,
            publisher = :publisher,
            publishedDate = :publishedDate,
            isbn13 = :isbn13,
            language = :language,
            pageCount = :pageCount,
            categoriesJson = :categoriesJson,
            cachedAt = :nowMs
        WHERE cacheKey = :bookKey
    """)
    suspend fun updateLocalMetadata(
        bookKey: String,
        title: String,
        subtitle: String?,
        author: String?,
        narrator: String?,
        coverUrl: String?,
        duration: Long,
        description: String?,
        seriesName: String?,
        seriesNumber: String?,
        publisher: String?,
        publishedDate: String?,
        isbn13: String?,
        language: String?,
        pageCount: Int?,
        categoriesJson: String,
        nowMs: Long,
    )

    @Query("""
        UPDATE book_cache
        SET isFinished = :finished,
            serverReadStatus = CASE
                WHEN :finished THEN 'READ'
                WHEN serverReadStatus IN ('READ', 'COMPLETED', 'FINISHED') THEN NULL
                ELSE serverReadStatus
            END,
            readProgress = CASE WHEN :finished THEN 1.0 ELSE readProgress END,
            epubProgress = CASE WHEN :finished AND epubProgress IS NOT NULL THEN 1.0 ELSE epubProgress END,
            inProgress = CASE WHEN :finished THEN 0 ELSE inProgress END,
            lastReadTime = :nowMs
        WHERE id = :bookId AND (connectionId = :connectionId OR (:connectionId IS NULL AND connectionId IS NULL))
    """)
    suspend fun updateFinishedStatus(bookId: String, connectionId: String?, finished: Boolean, nowMs: Long)

    @Query("""
        UPDATE book_cache
        SET personalRating = :rating,
            cachedAt = :nowMs
        WHERE id = :bookId AND (connectionId = :connectionId OR (:connectionId IS NULL AND connectionId IS NULL))
    """)
    suspend fun updatePersonalRating(
        bookId: String,
        connectionId: String?,
        rating: Float,
        nowMs: Long,
    )

    @Query("""
        UPDATE book_cache
        SET personalRating = :rating,
            serverReadStatus = COALESCE(:serverReadStatus, serverReadStatus),
            isFinished = CASE
                WHEN :serverReadStatus IN ('READ', 'SKIMMED') THEN 1
                WHEN :serverReadStatus IS NOT NULL THEN 0
                ELSE isFinished
            END,
            hideFromContinue = CASE
                WHEN :serverReadStatus = 'ABANDONED' THEN 1
                WHEN :serverReadStatus IS NOT NULL THEN 0
                ELSE hideFromContinue
            END,
            readProgress = CASE
                WHEN :serverReadStatus IN ('READ', 'SKIMMED') THEN 1.0
                WHEN :serverReadStatus = 'UNREAD' THEN 0.0
                ELSE readProgress
            END,
            epubProgress = CASE
                WHEN source = 'ENVE_LIBRARY' AND mediaType = 'AUDIOBOOK' AND hasEbook = 1 THEN epubProgress
                WHEN :serverReadStatus IN ('READ', 'SKIMMED') AND epubProgress IS NOT NULL THEN 1.0
                WHEN :serverReadStatus = 'UNREAD' AND epubProgress IS NOT NULL THEN 0.0
                ELSE epubProgress
            END,
            inProgress = CASE
                WHEN :serverReadStatus IN ('READING', 'REREADING', 'ON_HOLD') THEN 1
                WHEN :serverReadStatus IS NOT NULL THEN 0
                ELSE inProgress
            END,
            cachedAt = :nowMs
        WHERE id = :bookId AND connectionId = :connectionId
    """)
    suspend fun updateBookOrbitUserData(
        bookId: String,
        connectionId: String,
        rating: Float?,
        serverReadStatus: String?,
        nowMs: Long,
    )

    @Query("""
        UPDATE book_cache
        SET isFinished = :finished,
            hideFromContinue = :hideFromContinue,
            serverReadStatus = :serverReadStatus,
            readProgress = CASE WHEN :finished THEN 1.0 ELSE readProgress END,
            epubProgress = CASE WHEN :finished AND epubProgress IS NOT NULL THEN 1.0 ELSE epubProgress END,
            inProgress = CASE
                WHEN :finished OR :hideFromContinue THEN 0
                WHEN source = 'GRIMMORY' AND :serverReadStatus NOT IN ('READING', 'RE_READING') THEN 0
                WHEN readProgress > 0.001 AND readProgress < 0.99 THEN 1
                WHEN epubProgress IS NOT NULL AND epubProgress > 0.001 AND epubProgress < 0.99 THEN 1
                WHEN currentTime > 0 THEN 1
                ELSE 0
            END,
            lastReadTime = :nowMs
        WHERE id = :bookId AND (connectionId = :connectionId OR (:connectionId IS NULL AND connectionId IS NULL))
    """)
    suspend fun updateReadState(
        bookId: String,
        connectionId: String?,
        finished: Boolean,
        hideFromContinue: Boolean,
        serverReadStatus: String,
        nowMs: Long,
    )

    @Query("""
        UPDATE book_cache
        SET readProgress = 0, epubProgress = 0, epubLocator = NULL, currentTime = 0,
            isFinished = 0, hideFromContinue = 0, inProgress = 0,
            serverReadStatus = 'UNREAD', lastReadTime = :resetAt
        WHERE cacheKey = :cacheKey AND source = 'GRIMMORY' AND mediaType = 'EBOOK'
            AND lastReadTime <= :cutoff
    """)
    suspend fun resetGrimmoryEbookReadState(cacheKey: String, cutoff: Long, resetAt: Long)

    @Query("""
        UPDATE book_cache
        SET readProgress = CASE
                WHEN source IN ('BOOKORBIT', 'ENVE_LIBRARY') AND mediaType = 'AUDIOBOOK' AND :currentTimeSec < 0 THEN readProgress
                ELSE :progress
            END,
            epubProgress = CASE
                WHEN source IN ('BOOKORBIT', 'ENVE_LIBRARY') AND hasEbook = 1 AND :currentTimeSec >= 0 THEN epubProgress
                ELSE :progress
            END,
            isFinished = CASE
                WHEN serverReadStatus IN ('READ', 'COMPLETED', 'FINISHED') THEN 1
                WHEN source IN ('BOOKORBIT', 'ENVE_LIBRARY') AND mediaType = 'AUDIOBOOK' AND :currentTimeSec < 0 THEN isFinished
                WHEN :progress >= 0.99 THEN 1
                ELSE 0
            END,
            currentTime = CASE
                WHEN :currentTimeSec >= 0 THEN :currentTimeSec
                WHEN source = 'STORYTELLER' AND epubLocator IS NOT :locatorJson THEN 0
                ELSE currentTime
            END,
            epubLocator = CASE WHEN source = 'STORYTELLER' THEN :locatorJson ELSE COALESCE(:locatorJson, epubLocator) END,
            lastReadTime = CASE
                WHEN source IN ('BOOKORBIT', 'ENVE_LIBRARY') AND mediaType = 'AUDIOBOOK' AND :currentTimeSec < 0 THEN lastReadTime
                ELSE :nowMs
            END,
            serverReadStatus = CASE
                WHEN source IN ('GRIMMORY', 'BOOKORBIT', 'ENVE_LIBRARY') AND (serverReadStatus IS NULL OR serverReadStatus = 'UNREAD')
                    AND :progress < 0.99 AND (:progress > 0.001 OR :currentTimeSec > 0)
                THEN 'READING' ELSE serverReadStatus
            END,
            inProgress = CASE
                WHEN source IN ('BOOKORBIT', 'ENVE_LIBRARY') AND mediaType = 'AUDIOBOOK' AND :currentTimeSec < 0 THEN
                    CASE WHEN hideFromContinue = 0 AND (
                        (:progress > 0.001 AND :progress < 0.99) OR
                        (isFinished = 0 AND readProgress < 0.99 AND (readProgress > 0.001 OR currentTime > 0))
                    ) THEN 1 ELSE 0 END
                WHEN hideFromContinue = 0
                    AND (source != 'GRIMMORY' OR serverReadStatus IS NULL OR serverReadStatus IN ('READING', 'RE_READING', 'UNREAD'))
                    AND :progress < 0.99
                    AND (:progress > 0.001 OR :currentTimeSec > 0)
                THEN 1
                ELSE 0
            END
        WHERE id = :bookId AND (connectionId = :connectionId OR (:connectionId IS NULL AND connectionId IS NULL))
            AND (source != 'STORYTELLER' OR lastReadTime <= :nowMs)
            AND (source != 'GRIMMORY' OR mediaType != 'EBOOK' OR
                CASE WHEN serverReadStatus = 'UNREAD' AND lastReadTime > 0
                    THEN :nowMs > lastReadTime AND :nowMs <= :receivedAtMs
                    ELSE lastReadTime <= :nowMs OR lastReadTime > :receivedAtMs
                END)
    """)
    suspend fun updateUnifiedProgress(
        bookId: String,
        connectionId: String?,
        progress: Float,
        currentTimeSec: Long,
        locatorJson: String?,
        nowMs: Long,
        receivedAtMs: Long = System.currentTimeMillis(),
    ): Int

    @Query("""
        UPDATE book_cache SET
            readProgress = :progress,
            epubProgress = :epubProgress, epubLocator = :locatorJson,
            currentTime = :currentTimeSec, lastReadTime = :observedAt, inProgress = 1,
            serverReadStatus = CASE WHEN serverReadStatus IS NULL OR serverReadStatus = 'UNREAD'
                THEN 'READING' ELSE serverReadStatus END
        WHERE cacheKey = :cacheKey AND isFinished = 0 AND hideFromContinue = 0
            AND lastReadTime = 0 AND currentTime = 0 AND readProgress = 0
            AND COALESCE(epubProgress, 0) = 0 AND epubLocator IS NULL
    """)
    suspend fun seedImportedProgress(
        cacheKey: String,
        progress: Float,
        epubProgress: Float?,
        locatorJson: String?,
        currentTimeSec: Long,
        observedAt: Long,
    ): Int

    @Query("SELECT cacheKey, id, connectionId, source, isDownloaded, mediaType, readAlongAvailable FROM book_cache ORDER BY cacheKey")
    fun observeDownloadStates(): Flow<List<CachedDownloadState>>

    @Query("""
        UPDATE book_cache SET isDownloaded = :downloaded
        WHERE cacheKey = :cacheKey AND source = :source AND isDownloaded != :downloaded
    """)
    suspend fun reconcileDownloadedStatus(cacheKey: String, source: String, downloaded: Boolean)

    @Query("""
        UPDATE book_cache
        SET isDownloaded = :downloaded,
            cachedAt = :nowMs
        WHERE id = :bookId AND (connectionId = :connectionId OR (:connectionId IS NULL AND connectionId IS NULL))
    """)
    suspend fun updateDownloadedStatus(
        bookId: String,
        connectionId: String?,
        downloaded: Boolean,
        nowMs: Long,
    ): Int

    @Query("""
        UPDATE book_cache
        SET isDownloaded = :downloaded,
            cachedAt = :nowMs
        WHERE id = :bookId
    """)
    suspend fun updateDownloadedStatusById(bookId: String, downloaded: Boolean, nowMs: Long)

    @Query("""
        SELECT cacheKey, id, connectionId, source FROM book_cache
        WHERE mediaType = 'AUDIOBOOK' AND narratorEnrichedAt = 0
        LIMIT :limit
    """)
    suspend fun audiobooksNeedingNarratorEnrichment(limit: Int = 1000): List<BookCacheIdentity>

    @Query("SELECT COUNT(*) FROM book_cache WHERE mediaType = 'AUDIOBOOK' AND narratorEnrichedAt = 0")
    suspend fun countAudiobooksNeedingNarratorEnrichment(): Int

    @Query("""
        UPDATE book_cache
        SET narrator = COALESCE(:narrator, narrator),
            narratorEnrichedAt = :nowMs
        WHERE cacheKey = :cacheKey
    """)
    suspend fun setNarrator(cacheKey: String, narrator: String?, nowMs: Long)

    @Query("DELETE FROM book_cache WHERE connectionId = :connectionId")
    suspend fun deleteByConnection(connectionId: String)

    @Query("""
        DELETE FROM book_cache
        WHERE connectionId = :connectionId
          AND libraryId = :libraryId
          AND cachedAt < :refreshedAt
    """)
    suspend fun deleteStaleForConnectionLibrary(connectionId: String, libraryId: String, refreshedAt: Long)

    @Query("DELETE FROM book_cache WHERE connectionId = :connectionId AND libraryId = :libraryId")
    suspend fun deleteForConnectionLibrary(connectionId: String, libraryId: String)

    @Query("DELETE FROM book_cache WHERE source = :source AND connectionId IS NULL")
    suspend fun deleteBySource(source: String)

    @Query("DELETE FROM book_cache WHERE cacheKey IN (:bookKeys)")
    suspend fun deleteByCacheKeys(bookKeys: List<String>)

    @Query("DELETE FROM book_cache")
    suspend fun clearAll()

    @Query("SELECT COUNT(*) FROM book_cache")
    suspend fun count(): Int

    @Query("SELECT COUNT(*) FROM book_cache WHERE connectionId = :connectionId")
    suspend fun countForConnection(connectionId: String): Int

    @Query("SELECT DISTINCT connectionId FROM book_cache WHERE connectionId IS NOT NULL")
    suspend fun getConnectionIds(): List<String>

    @Query("SELECT MAX(cachedAt) FROM book_cache")
    suspend fun newestCacheWrite(): Long?

    @Query("SELECT COUNT(*) FROM book_cache WHERE inProgress = 1 AND lastReadTime = 0")
    suspend fun countInProgressMissingTouchTime(): Int

    @Query("""
        SELECT source || ':' || CASE WHEN id != '' THEN id ELSE title END
        FROM book_cache
        WHERE isFinished = 1
           OR hideFromContinue = 1
           OR readProgress >= 0.99
           OR COALESCE(epubProgress, 0) >= 0.99
           OR (source = 'GRIMMORY' AND serverReadStatus IS NOT NULL AND serverReadStatus NOT IN ('READING', 'RE_READING'))
    """)
    fun observeSuppressedContinueIdentities(): Flow<List<String>>

    @Query("""
        SELECT * FROM book_cache
        WHERE inProgress = 1 AND isFinished = 0 AND hideFromContinue = 0
          AND (source != 'GRIMMORY' OR serverReadStatus IS NULL OR serverReadStatus IN ('READING', 'RE_READING'))
        ORDER BY lastReadTime DESC, addedOn DESC
        LIMIT :limit
    """)
    suspend fun getInProgressOnce(limit: Int = 50): List<CachedBook>

    @Query("""
        SELECT * FROM book_cache
        WHERE inProgress = 1 AND isFinished = 0 AND hideFromContinue = 0
          AND source = :source AND connectionId = :connectionId
          AND (
              (opdsProgressionUrl IS NOT NULL AND TRIM(opdsProgressionUrl) != '')
              OR (:includeCalibre AND UPPER(primaryFileType) = 'EPUB' AND opdsAcquisitionUrl LIKE '%/get/epub/%')
          )
        ORDER BY lastReadTime DESC, addedOn DESC
        LIMIT :limit
    """)
    suspend fun getInProgressWithProgressionService(
        source: String,
        connectionId: String,
        limit: Int,
        includeCalibre: Boolean = false,
    ): List<CachedBook>

    @Query("""
        SELECT * FROM book_cache
        ORDER BY addedOn DESC
        LIMIT :limit OFFSET :offset
    """)
    suspend fun getRecentlyAdded(limit: Int = 40, offset: Int = 0): List<CachedBook>

    @Query("""
        SELECT * FROM book_cache
        WHERE mediaType IN ('EBOOK', 'AUDIOBOOK')
        ORDER BY addedOn DESC
        LIMIT :limit
    """)
    suspend fun getBooksForLinking(limit: Int = 20000): List<CachedBook>

    @Query("""
        SELECT * FROM book_cache
        WHERE isDownloaded = 1
        ORDER BY lastReadTime DESC, addedOn DESC
        LIMIT :limit
    """)
    suspend fun getDownloaded(limit: Int = 40): List<CachedBook>

    @Query("""
        SELECT * FROM book_cache
        WHERE inProgress = 1 AND isFinished = 0 AND hideFromContinue = 0
          AND (source != 'GRIMMORY' OR serverReadStatus IS NULL OR serverReadStatus IN ('READING', 'RE_READING'))
        ORDER BY lastReadTime DESC, addedOn DESC
        LIMIT :limit
    """)
    fun observeInProgress(limit: Int = 50): Flow<List<CachedBook>>

    @Query("""
        SELECT * FROM book_cache
        WHERE inProgress = 1 AND isFinished = 0 AND hideFromContinue = 0
          AND (source != 'GRIMMORY' OR serverReadStatus IS NULL OR serverReadStatus IN ('READING', 'RE_READING'))
          AND (libraryId IS NULL OR libraryId NOT IN (:excludedLibraryIds))
        ORDER BY lastReadTime DESC, addedOn DESC
        LIMIT :limit
    """)
    fun observeInProgressExcludingLibraries(
        excludedLibraryIds: List<String>,
        limit: Int = 500,
    ): Flow<List<CachedBook>>

    @Query("""
        SELECT * FROM book_cache
        ORDER BY addedOn DESC
        LIMIT :limit
    """)
    fun observeRecentlyAdded(limit: Int = 40): Flow<List<CachedBook>>

    @Query("""
        SELECT * FROM book_cache
        WHERE libraryId IS NULL OR libraryId NOT IN (:excludedLibraryIds)
        ORDER BY addedOn DESC
        LIMIT :limit
    """)
    fun observeRecentlyAddedExcludingLibraries(
        excludedLibraryIds: List<String>,
        limit: Int = 40,
    ): Flow<List<CachedBook>>

    @Query("""
        SELECT * FROM book_cache
        WHERE isDownloaded = 1
        ORDER BY lastReadTime DESC, addedOn DESC
        LIMIT :limit
    """)
    fun observeDownloaded(limit: Int = 40): Flow<List<CachedBook>>

    @Query("""
        SELECT * FROM book_cache
        WHERE isDownloaded = 1
          AND (libraryId IS NULL OR libraryId NOT IN (:excludedLibraryIds))
        ORDER BY lastReadTime DESC, addedOn DESC
        LIMIT :limit
    """)
    fun observeDownloadedExcludingLibraries(
        excludedLibraryIds: List<String>,
        limit: Int = 40,
    ): Flow<List<CachedBook>>

    @Query("SELECT COUNT(*) FROM book_cache")
    fun observeCount(): Flow<Int>

    @Query("SELECT COUNT(*) FROM book_cache WHERE libraryId IS NULL OR libraryId NOT IN (:excludedLibraryIds)")
    fun observeCountExcludingLibraries(excludedLibraryIds: List<String>): Flow<Int>

    @Query("""
        SELECT * FROM book_cache
        ORDER BY addedOn DESC
        LIMIT :limit
    """)
    fun observeAll(limit: Int = 20000): Flow<List<CachedBook>>

    @Query("""
        SELECT cacheKey, id, connectionId, source, mediaType, title, subtitle,
               author, narrator, coverUrl, duration, currentTime, isFinished,
               readProgress, epubProgress, lastReadTime, addedOn, libraryId,
               libraryName, seriesName, seriesNumber, publisher, publishedDate,
               language, categoriesJson, pageCount, isbn13, personalRating, goodreadsRating,
               primaryFileType, isDownloaded, hideFromContinue,
               readAlongAvailable, hasAudio, hasEbook, inProgress, serverReadStatus,
               opdsAcquisitionUrl, opdsProgressionUrl, hardcoverBookId, hardcoverSlug, comicMetadataJson
        FROM book_cache
        ORDER BY addedOn DESC
    """)
    fun observeAllForList(): Flow<List<CachedBookListItem>>

    @Query("""
        SELECT cacheKey, id, connectionId, source, mediaType, title, subtitle,
               author, narrator, coverUrl, duration, currentTime, isFinished,
               readProgress, epubProgress, lastReadTime, addedOn, libraryId,
               libraryName, seriesName, seriesNumber, publisher, publishedDate,
               language, categoriesJson, pageCount, isbn13, personalRating, goodreadsRating,
               primaryFileType, isDownloaded, hideFromContinue,
               readAlongAvailable, hasAudio, hasEbook, inProgress, serverReadStatus,
               opdsAcquisitionUrl, opdsProgressionUrl, hardcoverBookId, hardcoverSlug, comicMetadataJson
        FROM book_cache
        WHERE (libraryId IS NULL OR libraryId NOT IN (:excludedLibraryIds))
          AND (source != 'SILO' OR isDownloaded = 1 OR inProgress = 1 OR cacheKey IN (
              SELECT cacheKey FROM book_cache WHERE source = 'SILO'
                AND (libraryId IS NULL OR libraryId NOT IN (:excludedLibraryIds))
              ORDER BY cachedAt DESC LIMIT 1200
          ))
        ORDER BY addedOn DESC
    """)
    fun observeCatalogLocalBooks(excludedLibraryIds: List<String>): Flow<List<CachedBookListItem>>

    @Query("""
        SELECT cacheKey, id, connectionId, source, mediaType, title, subtitle,
               author, narrator, coverUrl, duration, currentTime, isFinished,
               readProgress, epubProgress, lastReadTime, addedOn, libraryId,
               libraryName, seriesName, seriesNumber, publisher, publishedDate,
               language, categoriesJson, pageCount, isbn13, personalRating, goodreadsRating,
               primaryFileType, isDownloaded, hideFromContinue,
               readAlongAvailable, hasAudio, hasEbook, inProgress, serverReadStatus,
               opdsAcquisitionUrl, opdsProgressionUrl, hardcoverBookId, hardcoverSlug, comicMetadataJson
        FROM book_cache
        WHERE libraryId IS NULL OR libraryId NOT IN (:excludedLibraryIds)
        ORDER BY addedOn DESC
    """)
    fun observeAllForListExcludingLibraries(excludedLibraryIds: List<String>): Flow<List<CachedBookListItem>>

    @Query("""
        SELECT seriesName AS name, COUNT(*) AS count
        FROM book_cache
        WHERE seriesName IS NOT NULL AND seriesName != ''
        GROUP BY seriesName
        ORDER BY seriesName COLLATE NOCASE
    """)
    suspend fun groupBySeries(): List<BrowseGroupRow>

    @Query("""
        SELECT author AS name, COUNT(*) AS count
        FROM book_cache
        WHERE author IS NOT NULL AND author != ''
        GROUP BY author
        ORDER BY author COLLATE NOCASE
    """)
    suspend fun groupByAuthor(): List<BrowseGroupRow>

    @Query("""
        SELECT narrator AS name, COUNT(*) AS count
        FROM book_cache
        WHERE narrator IS NOT NULL AND narrator != ''
        GROUP BY narrator
        ORDER BY narrator COLLATE NOCASE
    """)
    suspend fun groupByNarrator(): List<BrowseGroupRow>

    @Query("""
        SELECT categoriesJson FROM book_cache
        WHERE categoriesJson IS NOT NULL AND categoriesJson != '[]' AND categoriesJson != ''
    """)
    suspend fun allCategoriesJson(): List<String>

    @Query("""
        SELECT coverUrl FROM book_cache
        WHERE seriesName = :seriesName AND coverUrl IS NOT NULL
        ORDER BY CAST(seriesNumber AS REAL) ASC, addedOn DESC
        LIMIT 1
    """)
    suspend fun firstCoverForSeries(seriesName: String): String?

    @Query("""
        SELECT coverUrl FROM book_cache
        WHERE author = :authorName AND coverUrl IS NOT NULL
        ORDER BY addedOn DESC
        LIMIT 1
    """)
    suspend fun firstCoverForAuthor(authorName: String): String?

    @Query("""
        SELECT * FROM book_cache
        WHERE seriesName = :seriesName
        ORDER BY CAST(seriesNumber AS REAL) ASC, addedOn DESC
        LIMIT :limit
    """)
    suspend fun booksWhereSeries(seriesName: String, limit: Int = 1000): List<CachedBook>

    @Query("""
        SELECT * FROM book_cache
        WHERE TRIM(seriesName) COLLATE NOCASE = :seriesName
          AND source = :source
          AND mediaType = 'AUDIOBOOK'
          AND (connectionId = :connectionId OR (connectionId IS NULL AND :connectionId IS NULL))
          AND (libraryId = :libraryId OR (libraryId IS NULL AND :libraryId IS NULL))
        ORDER BY CAST(seriesNumber AS REAL) ASC, title COLLATE NOCASE ASC
        LIMIT :limit
    """)
    suspend fun audiobooksInSeries(
        seriesName: String,
        source: String,
        connectionId: String?,
        libraryId: String?,
        limit: Int = 1000,
    ): List<CachedBook>

    @Query("""
        SELECT * FROM book_cache
        WHERE comicSeriesId = :seriesId
          AND source = :source
          AND (connectionId = :connectionId OR (connectionId IS NULL AND :connectionId IS NULL))
          AND (libraryId = :libraryId OR (libraryId IS NULL AND :libraryId IS NULL))
        ORDER BY addedOn DESC, cacheKey ASC
    """)
    suspend fun comicsInSeries(
        seriesId: String,
        source: String,
        connectionId: String?,
        libraryId: String?,
    ): List<CachedBook>

    @Query("""
        SELECT * FROM book_cache
        WHERE author LIKE :authorMatch
        ORDER BY addedOn DESC
        LIMIT :limit
    """)
    suspend fun booksWhereAuthorLike(authorMatch: String, limit: Int = 1000): List<CachedBook>

    @Query("""
        SELECT * FROM book_cache
        WHERE narrator LIKE :narratorMatch
        ORDER BY addedOn DESC
        LIMIT :limit
    """)
    suspend fun booksWhereNarratorLike(narratorMatch: String, limit: Int = 1000): List<CachedBook>

    @Query("""
        SELECT * FROM book_cache
        WHERE categoriesJson LIKE :tagMatch
        ORDER BY addedOn DESC
        LIMIT :limit
    """)
    suspend fun booksWhereTagLike(tagMatch: String, limit: Int = 1000): List<CachedBook>

    @Query("""
        SELECT * FROM book_cache
        WHERE mediaType = 'AUDIOBOOK'
          AND (title LIKE '%' || :query || '%'
            OR author LIKE '%' || :query || '%'
            OR narrator LIKE '%' || :query || '%')
        ORDER BY lastReadTime DESC, addedOn DESC
        LIMIT 1000
    """)
    suspend fun searchAudiobooksByMetadata(query: String): List<CachedBook>

    @Query("""
        SELECT * FROM book_cache
        WHERE mediaType IN (:mediaTypes)
          AND (title LIKE '%' || :query || '%'
            OR author LIKE '%' || :query || '%'
            OR narrator LIKE '%' || :query || '%')
        ORDER BY lastReadTime DESC, addedOn DESC
        LIMIT 1000
    """)
    suspend fun searchPositionBooksByMetadata(query: String, mediaTypes: List<String>): List<CachedBook>


    @Query("""
        SELECT * FROM book_cache
        WHERE mediaType = 'AUDIOBOOK'
          AND isFinished = 0 AND hideFromContinue = 0
          AND (source != 'GRIMMORY' OR serverReadStatus IS NULL OR serverReadStatus IN ('READING', 'RE_READING'))
          AND (currentTime > 0 OR readProgress > 0.001)
        ORDER BY lastReadTime DESC, addedOn DESC
        LIMIT :limit
    """)
    suspend fun getInProgressAudiobooksOnce(limit: Int): List<CachedBook>

    @Query("""
        SELECT * FROM book_cache
        WHERE mediaType = 'AUDIOBOOK'
        ORDER BY addedOn DESC
        LIMIT :limit
    """)
    suspend fun getRecentlyAddedAudiobooks(limit: Int): List<CachedBook>

    @Query("""
        SELECT * FROM book_cache
        WHERE mediaType = 'AUDIOBOOK'
        ORDER BY title COLLATE NOCASE ASC
        LIMIT :limit
    """)
    suspend fun getAudiobooksForCar(limit: Int): List<CachedBook>

    @Query("""
        SELECT * FROM book_cache
        WHERE mediaType = 'AUDIOBOOK' AND isDownloaded = 1
        ORDER BY lastReadTime DESC, addedOn DESC
        LIMIT :limit
    """)
    suspend fun getDownloadedAudiobooksForCar(limit: Int): List<CachedBook>
}

data class BrowseGroupRow(val name: String, val count: Int)

data class BookCacheIdentity(
    val cacheKey: String,
    val id: String,
    val connectionId: String?,
    val source: String,
)

data class CachedBookListItem(
    val cacheKey: String,
    val id: String,
    val connectionId: String?,
    val source: String,
    val mediaType: String,
    val title: String,
    val subtitle: String?,
    val author: String?,
    val narrator: String?,
    val coverUrl: String?,
    val duration: Long,
    val currentTime: Long,
    val isFinished: Boolean,
    val readProgress: Float,
    val epubProgress: Float?,
    val lastReadTime: Long,
    val addedOn: Long,
    val libraryId: String?,
    val libraryName: String?,
    val seriesName: String?,
    val seriesNumber: String?,
    val publisher: String?,
    val publishedDate: String?,
    val language: String?,
    val categoriesJson: String = "[]",
    val pageCount: Int?,
    val isbn13: String?,
    val personalRating: Float?,
    val goodreadsRating: Float?,
    val primaryFileType: String?,
    val isDownloaded: Boolean,
    val hideFromContinue: Boolean,
    val readAlongAvailable: Boolean,
    val hasAudio: Boolean,
    val hasEbook: Boolean,
    val inProgress: Boolean,
    val serverReadStatus: String?,
    val opdsAcquisitionUrl: String?,
    val opdsProgressionUrl: String?,
    val hardcoverBookId: Int? = null,
    val hardcoverSlug: String? = null,
    val comicMetadataJson: String?,
)

private val cacheJson = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }

val CachedBook.hasSeparateListeningPosition: Boolean
    get() = source == BookSource.ENVE_LIBRARY.name && mediaType == AppMediaType.AUDIOBOOK.name && hasEbook

val CachedBook.readerPercentage: Float
    get() = epubProgress ?: if (hasSeparateListeningPosition) 0f else readProgress

val CachedBook.readerUpdatedAt: Long
    get() = if (hasSeparateListeningPosition) readerLocatorTime(epubLocator) ?: 0L else lastReadTime

fun readerLocatorTime(locator: String?): Long? {
    if (locator == null) return null
    return runCatching { cacheJson.parseToJsonElement(locator).jsonObject["observedAt"]?.jsonPrimitive?.longOrNull }
        .getOrNull()?.takeIf { it > 0L }
}

private fun decodeComicMetadata(json: String?): ComicMetadata? =
    json?.let { runCatching { cacheJson.decodeFromString<ComicMetadata>(it) }.getOrNull() }

fun CachedBook.toBook(): Book {
    val categories = runCatching {
        cacheJson.decodeFromString<List<String>>(categoriesJson)
    }.getOrDefault(emptyList())
    val normalizedStatus = serverReadStatus?.uppercase()
    val statusFinished = normalizedStatus in terminalServerReadStatuses
    return Book(
        id = id,
        title = title,
        subtitle = subtitle,
        author = author,
        narrator = narrator,
        description = description,
        coverUrl = coverUrl,
        duration = duration,
        currentTime = currentTime,
        isFinished = isFinished || statusFinished,
        source = runCatching { BookSource.valueOf(source) }.getOrDefault(BookSource.GRIMMORY),
        mediaType = runCatching { AppMediaType.valueOf(mediaType) }.getOrDefault(AppMediaType.AUDIOBOOK),
        readStatus = when {
            statusFinished || isFinished -> ReadStatus.COMPLETED
            normalizedStatus in activeServerReadStatuses -> ReadStatus.IN_PROGRESS
            normalizedStatus == "PAUSED" || normalizedStatus == "ON_HOLD" -> ReadStatus.ON_HOLD
            inProgress -> ReadStatus.IN_PROGRESS
            else -> ReadStatus.UNREAD
        },
        seriesName = seriesName,
        seriesNumber = seriesNumber,
        publisher = publisher,
        publishedDate = publishedDate,
        isbn13 = isbn13,
        hardcoverBookId = hardcoverBookId,
        hardcoverSlug = hardcoverSlug,
        language = language,
        pageCount = pageCount,
        categories = categories,
        personalRating = personalRating,
        goodreadsRating = goodreadsRating,
        primaryFileType = primaryFileType,
        libraryId = libraryId,
        libraryName = libraryName,
        connectionId = connectionId,
        addedOn = addedOn,
        lastReadTime = lastReadTime,
        readProgress = readProgress,
        epubProgress = epubProgress,
        epubLocator = epubLocator,
        readAlongAvailable = readAlongAvailable,
        hasAudio = hasAudio || mediaType == "AUDIOBOOK" || readAlongAvailable,
        hasEbook = hasEbook || mediaType == "EBOOK" || readAlongAvailable,
        hideFromContinue = hideFromContinue,
        serverReadStatus = normalizedStatus,
        isDownloaded = isDownloaded,
        opdsAcquisitionUrl = opdsAcquisitionUrl,
        opdsProgressionUrl = opdsProgressionUrl,
        comic = decodeComicMetadata(comicMetadataJson),
    )
}

fun List<CachedBookListItem>.toBooks(): List<Book> {
    val shared = HashMap<String, String>()
    return map { it.toBook(shared) }
}

private fun HashMap<String, String>.share(value: String?): String? = value?.let { getOrPut(it) { it } }

private fun CachedBookListItem.toBook(shared: HashMap<String, String>): Book {
    val normalizedStatus = serverReadStatus?.uppercase()
    val statusFinished = normalizedStatus in terminalServerReadStatuses
    return Book(
        id = id,
        title = title,
        subtitle = subtitle,
        author = shared.share(author),
        narrator = shared.share(narrator),
        description = null,
        coverUrl = coverUrl,
        duration = duration,
        currentTime = currentTime,
        isFinished = isFinished || statusFinished,
        source = runCatching { BookSource.valueOf(source) }.getOrDefault(BookSource.GRIMMORY),
        mediaType = runCatching { AppMediaType.valueOf(mediaType) }.getOrDefault(AppMediaType.AUDIOBOOK),
        readStatus = when {
            statusFinished || isFinished -> ReadStatus.COMPLETED
            normalizedStatus in activeServerReadStatuses -> ReadStatus.IN_PROGRESS
            normalizedStatus == "PAUSED" || normalizedStatus == "ON_HOLD" -> ReadStatus.ON_HOLD
            inProgress -> ReadStatus.IN_PROGRESS
            else -> ReadStatus.UNREAD
        },
        seriesName = shared.share(seriesName),
        seriesNumber = shared.share(seriesNumber),
        publisher = shared.share(publisher),
        publishedDate = publishedDate,
        isbn13 = isbn13,
        hardcoverBookId = hardcoverBookId,
        hardcoverSlug = hardcoverSlug,
        language = shared.share(language),
        pageCount = pageCount,
        categories = if (categoriesJson == "[]") emptyList()
        else runCatching { cacheJson.decodeFromString<List<String>>(categoriesJson).map { shared.getOrPut(it) { it } } }.getOrDefault(emptyList()),
        personalRating = personalRating,
        goodreadsRating = goodreadsRating,
        primaryFileType = shared.share(primaryFileType),
        libraryId = shared.share(libraryId),
        libraryName = shared.share(libraryName),
        connectionId = shared.share(connectionId),
        addedOn = addedOn,
        lastReadTime = lastReadTime,
        readProgress = readProgress,
        epubProgress = epubProgress,
        epubLocator = null,
        readAlongAvailable = readAlongAvailable,
        hasAudio = hasAudio || mediaType == "AUDIOBOOK" || readAlongAvailable,
        hasEbook = hasEbook || mediaType == "EBOOK" || readAlongAvailable,
        hideFromContinue = hideFromContinue,
        serverReadStatus = shared.share(normalizedStatus),
        isDownloaded = isDownloaded,
        opdsAcquisitionUrl = opdsAcquisitionUrl,
        opdsProgressionUrl = opdsProgressionUrl,
        comic = decodeComicMetadata(comicMetadataJson),
    )
}

fun Book.toCachedBook(nowMs: Long = System.currentTimeMillis()): CachedBook {
    val key = "${connectionId ?: source.name}:$id"
    val normalizedStatus = serverReadStatus?.uppercase()
    val statusFinished = normalizedStatus in terminalServerReadStatuses
    val statusAllowsContinue = source != BookSource.GRIMMORY || normalizedStatus == null || normalizedStatus in activeServerReadStatuses
    val audioProgress = if (duration > 0 && currentTime > 0) currentTime.toFloat() / duration else readProgress
    val epubProg = epubProgress ?: 0f
    val inProg = !isFinished && !statusFinished && !hideFromContinue && statusAllowsContinue && (
        audioProgress in 0.01f..FINISHED_PROGRESS_THRESHOLD ||
        epubProg in 0.01f..FINISHED_PROGRESS_THRESHOLD ||
        currentTime > 0L
    )
    val effectiveLastReadTime = when {
        lastReadTime > 0L -> lastReadTime
        source == BookSource.GRIMMORY && mediaType == AppMediaType.EBOOK -> 0L
        inProg -> nowMs
        else -> 0L
    }
    val cats = runCatching {
        cacheJson.encodeToString(
            kotlinx.serialization.serializer<List<String>>(),
            categories,
        )
    }.getOrDefault("[]")
    return CachedBook(
        cacheKey = key,
        id = id,
        connectionId = connectionId,
        source = source.name,
        mediaType = mediaType.name,
        title = title,
        author = author,
        narrator = narrator,
        coverUrl = coverUrl,
        duration = duration,
        currentTime = currentTime,
        isFinished = isFinished || statusFinished,
        readProgress = readProgress,
        epubProgress = epubProgress,
        epubLocator = epubLocator,
        lastReadTime = effectiveLastReadTime,
        addedOn = addedOn,
        libraryId = libraryId,
        libraryName = libraryName,
        seriesName = seriesName,
        seriesNumber = seriesNumber,
        publisher = publisher,
        publishedDate = publishedDate,
        description = description,
        language = language,
        pageCount = pageCount,
        isDownloaded = isDownloaded,
        hideFromContinue = hideFromContinue,
        readAlongAvailable = readAlongAvailable,
        hasAudio = hasAudio,
        hasEbook = hasEbook,
        categoriesJson = cats,
        subtitle = subtitle,
        isbn13 = isbn13,
        hardcoverBookId = hardcoverBookId,
        hardcoverSlug = hardcoverSlug,
        personalRating = personalRating,
        goodreadsRating = goodreadsRating,
        primaryFileType = primaryFileType,
        inProgress = inProg,
        cachedAt = nowMs,
        serverReadStatus = normalizedStatus,
        opdsAcquisitionUrl = opdsAcquisitionUrl,
        opdsProgressionUrl = opdsProgressionUrl,
        comicMetadataJson = comic?.let { cacheJson.encodeToString(ComicMetadata.serializer(), it) },
        comicSeriesId = comic?.seriesId,
    )
}

private val activeServerReadStatuses = setOf("READING", "RE_READING")
private val terminalServerReadStatuses = setOf("READ", "COMPLETED", "FINISHED")

private fun CachedBook.matchesAudiobookCheckpoint(other: CachedBook?): Boolean =
    other != null && cacheKey == other.cacheKey && source == other.source && connectionId == other.connectionId &&
        currentTime == other.currentTime && readProgress == other.readProgress &&
        lastReadTime == other.lastReadTime && isFinished == other.isFinished &&
        hideFromContinue == other.hideFromContinue && serverReadStatus == other.serverReadStatus

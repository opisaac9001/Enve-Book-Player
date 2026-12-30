package com.enve.app.data.reader

import androidx.room.withTransaction
import com.enve.app.data.local.ReaderDatabase
import com.enve.core.data.local.PendingProgressPush
import com.enve.core.data.local.hasSeparateListeningPosition
import com.enve.core.data.local.readerLocatorTime
import com.enve.core.data.local.readerPercentage
import com.enve.core.data.local.readerUpdatedAt
import com.enve.core.data.model.AppMediaType
import com.enve.core.data.model.Book
import com.enve.core.data.model.BookSource
import com.enve.core.data.sync.SupersededReadingProgress
import com.enve.core.data.sync.SyncSnapshot
import com.enve.core.data.util.FINISHED_PROGRESS_THRESHOLD
import com.enve.core.reader.EpubBridgeCheckpoint
import com.enve.core.reader.EpubBridgeCheckpointCodec
import com.enve.core.reader.ReaderCheckpointIdentity
import com.enve.core.reader.ReaderEngineKind
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import javax.inject.Inject

class EnveReadingProgressStore @Inject constructor(
    private val database: ReaderDatabase,
    private val readers: EpubBridgeCheckpointStore? = null,
) {
    fun supports(book: Book): Boolean = book.source == BookSource.ENVE_LIBRARY && book.connectionId != null

    fun handlesPush(book: Book): Boolean = supports(book) || (book.source == BookSource.SILO && book.connectionId != null)

    suspend fun stage(book: Book, percentage: Float, locator: String?, observedAt: Long, queue: Boolean = false) {
        database.withTransaction {
            val books = database.bookCacheDao()
            val current = books.getByCacheKey(book.uniqueKey) ?: return@withTransaction
            if (!handlesPush(book) || current.source != book.source.name || current.connectionId != book.connectionId) return@withTransaction
            val capturedAt = readerLocatorTime(locator) ?: observedAt
            val latest = readerLocatorTime(current.epubLocator) ?: current.readerUpdatedAt
            if (latest > capturedAt || current.readerUpdatedAt > observedAt) return@withTransaction
            val progress = percentage.coerceIn(0f, 1f)
            val pending = database.pendingProgressPushDao()
            val existing = pending.get(book.id, book.source.name, book.connectionId.orEmpty(), AppMediaType.EBOOK.name)
            if (existing != null && existing.createdAt > observedAt) return@withTransaction
            if (books.updateUnifiedProgress(book.id, book.connectionId, progress, -1L, locator, observedAt) == 0) return@withTransaction
            if (queue && (existing?.createdAt != observedAt || existing.percentage != progress || current.epubLocator != locator)) {
                pending.upsert(PendingProgressPush(
                    book.id, book.source.name, book.connectionId.orEmpty(), AppMediaType.EBOOK.name,
                    progress, progress >= 1f, observedAt,
                ))
            }
        }
    }

    suspend fun acknowledge(book: Book, percentage: Float, locator: String?, observedAt: Long) {
        database.withTransaction {
            val current = database.bookCacheDao().getByCacheKey(book.uniqueKey) ?: return@withTransaction
            if (handlesPush(book) && current.source == book.source.name && current.connectionId == book.connectionId &&
                current.epubLocator == locator && current.readerPercentage == percentage && current.readerUpdatedAt <= observedAt
            ) retire(book, percentage, observedAt)
        }
    }

    private suspend fun retire(book: Book, percentage: Float, observedAt: Long) {
        val pending = database.pendingProgressPushDao()
        val entry = pending.get(book.id, book.source.name, book.connectionId.orEmpty(), AppMediaType.EBOOK.name) ?: return
        if (entry.createdAt != observedAt || entry.percentage != percentage) return
        pending.deleteIfUnchanged(entry.bookId, entry.source, entry.connectionKey, entry.createdAt, entry.percentage, entry.mediaType, entry.isFinished)
    }

    private fun fileId(locator: String?): String? = locator?.let {
        runCatching { Json.parseToJsonElement(it).jsonObject["providerFileId"]?.jsonPrimitive?.content }.getOrNull()
    }

    suspend fun applyReset(book: Book, reset: SyncSnapshot): Boolean = applyPosition(book, reset, null)

    internal suspend fun applyPosition(
        book: Book,
        snapshot: SyncSnapshot,
        background: EpubBridgeCheckpointStore?,
    ): Boolean = database.withTransaction {
        if (!supports(book) || (background == null && !snapshot.isReset)) return@withTransaction false
        val updatedAt = snapshot.updatedAt ?: return@withTransaction false
        val edition = fileId(snapshot.locatorJson) ?: return@withTransaction false
        val books = database.bookCacheDao()
        val current = books.getByCacheKey(book.uniqueKey) ?: return@withTransaction background == null
        if (current.source != book.source.name || current.connectionId != book.connectionId) return@withTransaction false
        val localEdition = fileId(current.epubLocator)
        if (current.readerUpdatedAt > updatedAt || (localEdition != null && localEdition != edition)) {
            return@withTransaction false
        }
        val pending = database.pendingProgressPushDao().get(book.id, book.source.name, book.connectionId.orEmpty(), AppMediaType.EBOOK.name)
        if (pending != null && pending.createdAt > updatedAt) return@withTransaction false
        if (background != null) {
            if (pending != null || current.epubLocator == snapshot.locatorJson ||
                background.isReaderOpen(book.id, book.connectionId)
            ) return@withTransaction false
            val untouched = current.epubLocator == null && current.readerPercentage == 0f
            if ((snapshot.isReset || !untouched) && (current.readerUpdatedAt <= 0L || localEdition != edition)) {
                return@withTransaction false
            }
            if (!snapshot.isReset && updatedAt <= current.readerUpdatedAt) return@withTransaction false
        }
        resolve(book, current.readerPercentage, current.epubLocator, pending?.createdAt ?: updatedAt,
            SupersededReadingProgress(edition, snapshot), background)
        books.getByCacheKey(book.uniqueKey)?.epubLocator == snapshot.locatorJson
    }

    suspend fun resolve(
        book: Book,
        percentage: Float,
        locator: String?,
        observedAt: Long,
        result: SupersededReadingProgress,
        background: EpubBridgeCheckpointStore? = null,
    ) {
        database.withTransaction {
            val books = database.bookCacheDao()
            val current = books.getByCacheKey(book.uniqueKey) ?: return@withTransaction
            if (!handlesPush(book) || current.source != book.source.name || current.connectionId != book.connectionId ||
                current.epubLocator != locator || current.readerPercentage != percentage || current.readerUpdatedAt > observedAt
            ) return@withTransaction

            val remote = result.progress
            if (book.source == BookSource.SILO && remote == null) {
                retire(book, percentage, observedAt)
                return@withTransaction
            }
            if (background?.isReaderOpen(book.id, book.connectionId) == true) return@withTransaction
            if (remote?.isReset == true && (remote.updatedAt ?: 0L) < (readerLocatorTime(locator) ?: observedAt)) return@withTransaction
            val pending = database.pendingProgressPushDao().get(book.id, book.source.name, book.connectionId.orEmpty(), AppMediaType.EBOOK.name)
            if (pending != null && pending.createdAt > observedAt) return@withTransaction
            val checkpoint = EpubBridgeCheckpointCodec.decode(locator)
            if (checkpoint != null) {
                if (checkpoint.providerFileId != result.providerFileId) return@withTransaction
                val key = ReaderCheckpointIdentity.key(
                    book.source, book.connectionId, book.id, checkpoint.providerFileId, checkpoint.publicationSha256,
                )
                val checkpoints = database.epubBridgeCheckpointDao()
                val stored = checkpoints.get(key)
                if (stored != null) {
                    if (stored.revision != checkpoint.revision || stored.observedAt > checkpoint.observedAt) return@withTransaction
                    if (stored.writerEpoch != checkpoint.writerEpoch) {
                        val reopenedSilo = book.source == BookSource.SILO && readers?.isReaderOpen(book.id, book.connectionId) == false
                        if ((!reopenedSilo && remote?.isReset != true && background == null) || stored.writerEpoch < checkpoint.writerEpoch ||
                            stored.observedAt != checkpoint.observedAt ||
                            EpubBridgeCheckpointCodec.decode(stored.checkpointJson) != checkpoint.copy(writerEpoch = stored.writerEpoch)
                        ) return@withTransaction
                    }
                    val resolved = remote?.locatorJson?.let {
                        EpubBridgeCheckpointCodec.fromReadiumLocator(
                            it,
                            checkpoint.publicationSha256,
                            checkpoint.providerFileId,
                            stored.writerEpoch,
                            stored.revision,
                            remote.updatedAt ?: 0L,
                        )
                    } ?: EpubBridgeCheckpoint(
                        publicationSha256 = checkpoint.publicationSha256,
                        providerFileId = checkpoint.providerFileId,
                        revision = stored.revision,
                        writerEpoch = stored.writerEpoch,
                        observedAt = remote?.updatedAt ?: 0L,
                        sourceEngine = if (remote?.epubCfi != null) ReaderEngineKind.FOLIATE else checkpoint.sourceEngine,
                        epubCfi = remote?.epubCfi,
                        totalProgression = remote?.percentage?.toDouble(),
                        narration = EpubBridgeCheckpointCodec.narration(remote?.locatorJson),
                    )
                    checkpoints.upsert(stored.copy(
                        observedAt = resolved.observedAt,
                        checkpointJson = EpubBridgeCheckpointCodec.encode(resolved),
                    ))
                }
            }
            val progress = remote?.percentage ?: 0f
            if (current.hasSeparateListeningPosition) {
                val reading = if (background != null) progress in 0.001f..0.999f
                    else progress > 0.001f && progress < FINISHED_PROGRESS_THRESHOLD
                val listening = !current.isFinished && current.readProgress < FINISHED_PROGRESS_THRESHOLD &&
                    (current.currentTime > 0 || current.readProgress > 0.001f)
                books.replaceRows(listOf(current.copy(
                    epubProgress = progress,
                    epubLocator = remote?.locatorJson,
                    isFinished = current.isFinished && !(background != null && reading),
                    serverReadStatus = when {
                        background != null && reading -> "READING"
                        remote?.isReset == true && !listening && !current.isFinished &&
                            current.serverReadStatus in setOf("READING", "RE_READING", "REREADING") -> "UNREAD"
                        else -> current.serverReadStatus
                    },
                    inProgress = !current.hideFromContinue && (reading || listening),
                )))
            } else {
                val finished = progress >= FINISHED_PROGRESS_THRESHOLD
                val status = when {
                    finished -> "READ"
                    progress > 0.001f -> "READING"
                    else -> "UNREAD"
                }
                books.updateReadingCommand(book.uniqueKey, progress, remote?.locatorJson, finished, status, remote?.updatedAt ?: 0L)
            }
            retire(book, percentage, observedAt)
        }
    }
}

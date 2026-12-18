package com.enve.app.data.sync

import com.enve.app.data.reader.EnveReadingProgressStore
import com.enve.app.data.reader.EpubBridgeCheckpointStore
import com.enve.app.playback.mirrorPlaybackCheckpoint
import com.enve.bookorbit.EnveHearthProgressHandler
import com.enve.core.data.local.BookCacheDao
import com.enve.core.data.local.CachedBook
import com.enve.core.data.local.hasSeparateListeningPosition
import com.enve.core.data.local.toBook
import com.enve.core.data.model.AppMediaType
import com.enve.core.data.model.BookSource
import com.enve.core.data.sync.AudiobookCheckpointOrder
import com.enve.core.data.sync.SyncSnapshot

class EnveHearthProgressStore(
    private val books: BookCacheDao,
    private val reading: EnveReadingProgressStore,
    private val readers: EpubBridgeCheckpointStore,
    private val order: AudiobookCheckpointOrder,
    private val playerOpen: (CachedBook) -> Boolean,
) : EnveHearthProgressHandler {
    override suspend fun apply(book: CachedBook, snapshot: SyncSnapshot, sequence: Long): Boolean {
        if (book.source != BookSource.ENVE_LIBRARY.name || book.connectionId.isNullOrBlank() ||
            snapshot.source != BookSource.ENVE_LIBRARY.displayName || (snapshot.updatedAt ?: 0L) <= 0L
        ) return false
        if (snapshot.isReset) {
            if (snapshot.percentage != 0f || snapshot.finished) return false
        } else if (snapshot.percentage !in 0f..1f || snapshot.finished != (snapshot.percentage > 0.999f) ||
            (!book.hasSeparateListeningPosition && snapshot.percentage !in 0.001f..0.999f)
        ) {
            return false
        }
        if (snapshot.locatorJson != null) {
            if (book.mediaType != AppMediaType.EBOOK.name && !book.hasSeparateListeningPosition) return false
            return reading.applyPosition(book.toBook(), snapshot, readers)
        }
        if (book.mediaType != AppMediaType.AUDIOBOOK.name || (snapshot.positionMs ?: -1L) < 0L) return false
        if (snapshot.isReset && (snapshot.positionMs != 0L ||
                (book.currentTime <= 0L && book.readProgress <= 0f && !book.isFinished))
        ) return false
        return mirrorPlaybackCheckpoint(order, book.cacheKey, book, sequence, isEnabled = { !playerOpen(book) }) {
            books.resolveEnveAudioConflict(it, null, snapshot, fromHearth = !snapshot.isReset)
        }
    }
}

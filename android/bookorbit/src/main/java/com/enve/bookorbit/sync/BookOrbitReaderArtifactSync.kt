package com.enve.bookorbit.sync

import com.enve.core.data.model.Book
import com.enve.core.data.model.BookSource
import com.enve.core.data.model.ReaderAnnotation
import com.enve.core.data.model.ReaderAnnotationDao
import com.enve.core.data.provider.ProviderAdapter
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

data class BookOrbitReaderArtifactSyncResult(
    val pulled: Int,
    val pushed: Int,
)

@Singleton
class BookOrbitReaderArtifactSync @Inject constructor(
    private val dao: ReaderAnnotationDao,
) {
    suspend fun sync(book: Book, adapter: ProviderAdapter): BookOrbitReaderArtifactSyncResult =
        syncBookOrbitReaderArtifacts(book, adapter, dao)
}

internal suspend fun syncBookOrbitReaderArtifacts(
    book: Book,
    adapter: ProviderAdapter,
    dao: ReaderAnnotationDao,
): BookOrbitReaderArtifactSyncResult {
    val provider = book.source.name.lowercase()
    val dirty = dao.getDirtyForBookAndProvider(book.id, book.connectionId, provider)
    var pushed = 0
    if (dirty.isNotEmpty()) {
        val result = adapter.pushAnnotations(book, dirty).getOrThrow()
        result.accepted.forEach { accepted ->
            val local = dirty.firstOrNull { it.id == accepted.id } ?: return@forEach
            if (dao.getById(local.id) != local) {
                dao.acknowledgePushed(listOf(local), listOf(accepted))
            } else if (local.deletedAt != null) {
                dao.purge(accepted.id)
            } else {
                dao.markClean(accepted.id, accepted.etag, accepted.serverId)
            }
        }
        pushed = result.accepted.size
    }

    val remote = adapter.fetchAnnotations(book).getOrThrow()
        .map { it.copy(connectionId = book.connectionId, connectionUnresolved = false) }
    val reconciled = remote.mapNotNull { record ->
        val serverId = record.serverId
        val existing = serverId?.let {
            dao.getByServerIdForBook(it, provider, book.id, book.connectionId)
        }
        val sameId = dao.getById(record.id)
        when {
            existing != null && existing.syncDirty -> null
            existing != null -> record.copy(id = existing.id)
            sameId != null -> record.copy(id = UUID.randomUUID().toString())
            else -> record
        }
    }
    if (reconciled.isNotEmpty()) dao.upsertAll(reconciled)
    val serverIds = remote.mapNotNull(ReaderAnnotation::serverId).distinct()
    if (serverIds.isNotEmpty()) {
        dao.purgeCleanProviderRowsMissing(book.id, book.connectionId, provider, serverIds)
    } else if (book.source == BookSource.ENVE_LIBRARY) {
        dao.purgeCleanProviderRows(book.id, book.connectionId, provider)
    }
    return BookOrbitReaderArtifactSyncResult(pulled = reconciled.size, pushed = pushed)
}

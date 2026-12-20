package com.enve.app.data.sync

import com.enve.app.data.backup.WebDavSettingsBackupStore
import com.enve.app.playback.PlayerBookmarkService
import com.enve.core.data.local.BookCacheDao
import com.enve.core.data.local.ConnectionRegistry
import com.enve.core.data.local.DEFAULT_ADULT_PROFILE_ID
import com.enve.core.data.local.ProfileServerSyncStore
import com.enve.core.data.local.ProfileStorageLocations
import com.enve.core.data.local.toBook
import com.enve.core.data.model.AppMediaType
import com.enve.core.data.model.Book
import com.enve.core.data.model.BookSource
import com.enve.core.data.model.ReaderAnnotation
import com.enve.core.data.remote.ConnectionScope
import com.enve.core.data.sync.AcceptedAnnotation
import com.enve.core.data.sync.AnnotationsPushResult
import com.enve.core.data.sync.SyncSnapshot
import com.enve.core.data.sync.SupersededReadingProgress
import com.enve.core.data.sync.SupersededAudioProgress
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class WebDavActivitySync @Inject constructor(
    private val options: WebDavSettingsBackupStore,
    private val connections: ConnectionRegistry,
    private val sync: ProfileServerSyncStore,
    private val storage: ProfileStorageLocations,
    private val cache: BookCacheDao,
    private val bookmarks: PlayerBookmarkService,
    client: OkHttpClient,
) {
    private val transport = WebDavActivityTransport(client)
    private val lock = Mutex()

    private suspend fun exchange(
        book: Book,
        position: WebDavActivity.Position? = null,
        marks: List<WebDavActivity.Mark> = emptyList(),
    ): WebDavActivity? {
        if (storage.profileId != DEFAULT_ADULT_PROFILE_ID || !sync.isEnabled || !options.activitySync.first()) return null
        val id = book.connectionId ?: return null
        val source = connections.connections.first().firstOrNull {
            it.enabled && it.source == BookSource.WEBDAV && it.id == id && !it.needsReauth
        } ?: return null
        val root = source.serverUrl.toHttpUrlOrNull() ?: return null
        val target = activitySidecar(root, book.id.toHttpUrlOrNull() ?: return null) ?: return null
        val audio = book.mediaType == AppMediaType.AUDIOBOOK
        return lock.withLock {
            withContext(Dispatchers.IO + ConnectionScope.asContextElement(id)) {
                if (!sync.isEnabled || !options.activitySync.first()) return@withContext null
                val localAudio = if (audio) bookmarks.webDavMarks(book) else emptyList()
                val payload = WebDavActivity(1, if (audio) "audio" else "ebook", position, if (audio) localAudio else marks)
                val merged = transport.exchange(target, payload)
                if (!sync.isEnabled || !options.activitySync.first()) return@withContext null
                if (audio) bookmarks.reconcileWebDav(book, localAudio, merged.marks)
                merged
            }
        }
    }

    private fun WebDavActivity.Position.snapshot(audio: Boolean) = SyncSnapshot(
        percentage = fraction.toFloat(),
        positionMs = if (audio) (seconds * 1000).toLong() else null,
        locatorJson = if (audio) null else locator,
        source = "webdav",
        updatedAt = updated,
        finished = finished,
        isReset = !finished && fraction == 0.0 && seconds == 0.0 && locator == null,
    )

    suspend fun fetch(book: Book): SyncSnapshot? =
        exchange(book)?.position?.snapshot(book.mediaType == AppMediaType.AUDIOBOOK)

    suspend fun saveAudio(book: Book, seconds: Long, fraction: Float) {
        val stamp = cache.getByIdAndConnection(book.id, book.connectionId)?.lastReadTime?.takeIf { it > 0 }
            ?: book.lastReadTime.takeIf { it > 0 } ?: System.currentTimeMillis()
        if (!sync.accepts(stamp)) return
        val local = WebDavActivity.Position(stamp, fraction.toDouble(), seconds.toDouble(), fraction >= 1f)
        val remote = exchange(book, local)?.position ?: return
        if (remote.updated > stamp) throw SupersededAudioProgress(remote.snapshot(true))
    }

    suspend fun saveReading(bookId: String, fraction: Float, locator: String?, observedAt: Long) {
        if (!sync.accepts(observedAt)) return
        val row = cache.getByIdAndConnection(bookId, ConnectionScope.getConnectionId()) ?: return
        if (row.source != BookSource.WEBDAV.name || row.lastReadTime > observedAt) return
        val local = WebDavActivity.Position(observedAt, fraction.toDouble(), 0.0, fraction >= 1f, locator)
        val remote = exchange(row.toBook(), local)?.position ?: return
        if (remote.updated > observedAt) throw SupersededReadingProgress(bookId, remote.snapshot(false))
    }

    suspend fun fetchAnnotations(book: Book): List<ReaderAnnotation> {
        if (book.mediaType != AppMediaType.EBOOK) return emptyList()
        return exchange(book)?.marks.orEmpty().map { it.annotation(book) }
    }

    suspend fun push(book: Book, rows: List<ReaderAnnotation>): AnnotationsPushResult {
        if (book.mediaType != AppMediaType.EBOOK) return AnnotationsPushResult()
        val local = rows.filter { it.providerSource == "webdav" }.associateBy({ it.id }, { it.wireMark() })
        val merged = exchange(book, marks = local.values.toList()) ?: return AnnotationsPushResult()
        val byId = merged.marks.associateBy { it.id }
        return AnnotationsPushResult(
            accepted = local.mapNotNull { (id, mark) ->
                val result = byId[mark.id] ?: return@mapNotNull null
                if (result == mark || result.updated > mark.updated || (result.deleted && result.updated == mark.updated)) {
                    AcceptedAnnotation(id, mark.id)
                } else null
            },
            conflicts = local.values.mapNotNull { mark -> byId[mark.id]?.takeUnless { it == mark }?.annotation(book) },
        )
    }
}

internal fun ReaderAnnotation.wireMark() = WebDavActivity.Mark(
    id = serverId ?: id, kind = kind.lowercase(), updated = deletedAt ?: updatedAt,
    created = createdAt, position = totalProgression ?: 0.0,
    text = if (deletedAt == null) selectedText else "", note = note.takeIf { deletedAt == null },
    locator = locatorJson.takeIf { deletedAt == null }, chapter = chapterId.takeIf { deletedAt == null }, color = colorHex, style = style.lowercase(), deleted = deletedAt != null,
)

internal fun WebDavActivity.Mark.annotation(book: Book) = ReaderAnnotation(
    id = id, bookId = book.id, connectionId = book.connectionId, serverId = id, providerSource = "webdav",
    syncDirty = false, kind = kind.uppercase(), style = style?.uppercase() ?: if (kind == "bookmark") "NONE" else "HIGHLIGHT",
    colorHex = color ?: "#FFF59D", locatorJson = locator, chapterId = chapter,
    totalProgression = position, selectedText = text, note = note.orEmpty(),
    createdAt = created, updatedAt = updated, deletedAt = updated.takeIf { deleted },
)

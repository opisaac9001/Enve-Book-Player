package com.enve.app.hearth

import android.content.Context
import android.net.Uri
import androidx.room.withTransaction
import com.enve.app.data.fileimport.CompletedFileImporter
import com.enve.app.data.fileimport.ImportFile
import com.enve.app.data.fileimport.ImportItem
import com.enve.app.data.local.ReaderDatabase
import com.enve.app.data.offline.ComicOfflineService
import com.enve.app.data.offline.ComicOfflineStorage
import com.enve.app.data.offline.OfflineAudioStorage
import com.enve.app.data.offline.OfflineDownloadManager
import com.enve.app.data.offline.offlineDownloadKey
import com.enve.app.data.reader.ReaderPlacesStore
import com.enve.core.data.local.ConnectionRegistry
import com.enve.core.data.local.ProfileServerSyncStore
import com.enve.core.data.local.ProfileStorageLocations
import com.enve.core.data.local.pendingBookMutationAccountKey
import com.enve.core.data.local.toBook
import com.enve.core.data.local.toCachedBook
import com.enve.core.data.model.AppMediaType
import com.enve.core.data.model.Book
import com.enve.core.data.model.BookSource
import com.enve.core.data.model.ReaderAnnotation
import com.enve.core.data.remote.ConnectionScope
import com.enve.core.reader.EpubBridgeCheckpointCodec
import com.enve.engine.library.BookCopyFailure
import com.enve.engine.library.CopyDestination
import com.enve.engine.library.StorytellerBookCopy
import com.enve.storyteller.StorytellerRepository
import com.enve.storyteller.StorytellerUploadAsset
import com.enve.storyteller.StorytellerUploadFormat
import com.enve.storyteller.StorytellerUploader
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.IOException
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

class StorytellerBookCopyImpl @Inject constructor(
    @ApplicationContext private val context: Context,
    locations: ProfileStorageLocations,
    private val registry: ConnectionRegistry,
    private val db: ReaderDatabase,
    private val places: ReaderPlacesStore,
    private val sync: ProfileServerSyncStore,
    private val storyteller: StorytellerRepository,
    private val uploader: StorytellerUploader,
    private val audio: OfflineAudioStorage,
    private val ebooks: ComicOfflineService,
    audioDownloads: OfflineDownloadManager,
    documents: ComicOfflineStorage,
) : StorytellerBookCopy {
    private val receipts = context.getSharedPreferences("storyteller_copy_${locations.profileId}", Context.MODE_PRIVATE)
    private val active = ConcurrentHashMap.newKeySet<String>()
    private val importer = CompletedFileImporter(audio, documents, db, locations, places) {
        audioDownloads.refreshCompletedDownloads()
        ebooks.refreshCompletedDownloads()
    }

    override fun destinations(book: Book): Flow<List<CopyDestination>> = registry.connections.map { connections ->
        buildList {
            if (book.mediaType != AppMediaType.EBOOK && book.mediaType != AppMediaType.AUDIOBOOK) return@buildList
            if (book.id.startsWith("storyalign_")) return@buildList
            if (book.source == BookSource.STORYTELLER) add(CopyDestination(null, "Local Files"))
            connections.filter { it.enabled && !it.needsReauth && it.source == BookSource.STORYTELLER && it.id != book.connectionId }
                .forEach { connection ->
                    val uri = Uri.parse(connection.serverUrl)
                    val port = if (uri.port >= 0) ":${uri.port}" else ""
                    val label = uri.host?.let { "${connection.name} · $it$port" } ?: connection.name
                    add(CopyDestination(connection.id, label))
                }
        }
    }

    override suspend fun copy(book: Book, destination: CopyDestination, includePlaces: Boolean): String =
        withContext(Dispatchers.IO) {
            if (destination !in destinations(book).first()) throw BookCopyFailure("This destination is unavailable.")
            val id = destination.connectionId
            val account = id?.let { registry.connections.first().single { it.id == id }.pendingBookMutationAccountKey() }
            val key = "${book.uniqueKey}|$id|$account"
            if (!active.add(key)) throw BookCopyFailure("This copy is already in progress.")
            try {
                val result = if (id == null) {
                    val files = assets(book).map { ImportFile(it.filename, it.size, null, open = it.open) }
                    val item = if (book.mediaType == AppMediaType.EBOOK) ImportItem.Document(files.single())
                        else ImportItem.Audiobook(book.title, files)
                    transfer(book, importer.import(item), includePlaces)
                } else withContext(ConnectionScope.asContextElement(id)) {
                    val uuid = receipts.getString(key, null) ?: uploader.uploadAssets(id, assets(book)).also {
                        receipts.edit().putString(key, it).commit()
                    }
                    val target = indexedBook(book, uuid, id)
                    if (registry.connections.first().none { it.enabled && it.id == id && it.pendingBookMutationAccountKey() == account }) {
                        throw BookCopyFailure("The Storyteller account changed. Check the destination before retrying.")
                    }
                    transfer(book, target, includePlaces)
                }
                receipts.edit().remove(key).apply()
                result
            } finally {
                active.remove(key)
            }
        }

    private suspend fun indexedBook(book: Book, uuid: String, id: String): Book {
        repeat(8) { attempt ->
            if (attempt > 0) delay(2000)
            val target = storyteller.getBook(uuid).getOrNull()
            if (target != null && target.id.equals(uuid, true) && target.mediaType == book.mediaType &&
                (!book.readAlongAvailable || target.readAlongAvailable)
            ) return target.copy(connectionId = id)
        }
        throw BookCopyFailure("Uploaded. Storyteller hasn’t confirmed this edition yet. Try Copy again to check without uploading twice.")
    }

    private fun assets(book: Book): List<StorytellerUploadAsset> {
        if (book.mediaType == AppMediaType.EBOOK) {
            val format = if (book.readAlongAvailable) StorytellerUploadFormat.READALOUD else StorytellerUploadFormat.EBOOK
            val file = ebooks.getLocalFile(book.offlineDownloadKey)
            if (file != null && file.extension.equals("epub", true) && file.length() > 0) {
                return listOf(StorytellerUploadAsset(file, format))
            }
            if (book.source == BookSource.LOCAL && book.id.startsWith("content://") && book.primaryFileType.equals("EPUB", true)) {
                val uri = Uri.parse(book.id)
                val resolver = context.contentResolver
                val size = resolver.openAssetFileDescriptor(uri, "r")?.use { it.length } ?: 0
                if (size > 0) return listOf(StorytellerUploadAsset("Book.epub", format, size) {
                    resolver.openInputStream(uri) ?: throw IOException()
                })
            }
        } else {
            val manifest = audio.getManifest(book.offlineDownloadKey)
            if (manifest != null && manifest.bookId == book.id && manifest.tracks.isNotEmpty()) {
                return manifest.tracks.sortedBy { it.index }.map {
                    val file = audio.absolutePath(it.relativePath)
                    if (!file.isFile || it.bytes > 0 && file.length() != it.bytes) throw BookCopyFailure("Download all tracks first.")
                    StorytellerUploadAsset(file, StorytellerUploadFormat.AUDIOBOOK)
                }
            }
        }
        throw BookCopyFailure("Download the EPUB or audiobook first. Only compatible files can be copied.")
    }

    private suspend fun transfer(book: Book, target: Book, includePlaces: Boolean): String {
        if (target.uniqueKey == book.uniqueKey || target.mediaType != book.mediaType) {
            throw BookCopyFailure("Couldn’t confirm the new copy. No reading data was transferred.")
        }
        val cache = db.bookCacheDao()
        cache.insertIfAbsent(target.toCachedBook())
        if (!includePlaces) return "Copied the book without reading data."
        val source = cache.getByCacheKey(book.uniqueKey)?.toBook()?.takeIf { it.lastReadTime > book.lastReadTime } ?: book
        val reading = source.mediaType == AppMediaType.EBOOK
        val fraction = if (reading) source.epubProgress ?: source.readProgress else source.readProgress
        val now = source.lastReadTime.takeIf { it > 0 } ?: System.currentTimeMillis()
        var save = !target.hasPosition() && cache.getByCacheKey(target.uniqueKey)?.toBook()?.hasPosition() == false
        if (save && source.hasPosition() && target.source == BookSource.STORYTELLER && sync.accepts(now)) {
            try {
                if (storyteller.fetchEbookProgress(target).getOrThrow() != null) {
                    save = false
                } else if (reading) {
                    val locator = EpubBridgeCheckpointCodec.decode(source.epubLocator)
                        ?.let(EpubBridgeCheckpointCodec::toReadiumLocatorJson) ?: source.epubLocator
                    storyteller.syncEbookProgress(target.id, fraction, locator, now).getOrThrow()
                } else {
                    storyteller.syncAudiobookProgress(target.copy(lastReadTime = now), source.currentTime, fraction).getOrThrow()
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                save = false
            }
        }
        db.withTransaction {
            if (cache.getByCacheKey(target.uniqueKey)?.toBook()?.hasPosition() != false) save = false
            if (save && source.hasPosition()) {
                if (reading) {
                    cache.updateReadingCommand(target.uniqueKey, fraction, source.epubLocator, source.isFinished, null, now)
                } else {
                    cache.updateAudiobookCommand(target.uniqueKey, fraction, source.currentTime, source.isFinished, false, null, now)
                }
            }
            val marks = db.annotationDao()
            val copies = marks.getByBook(source.id, source.connectionId).mapNotNull { it.detachedCopy(target) }
            if (copies.isNotEmpty()) marks.upsertAll(copies)
        }
        if (places.places(target.offlineDownloadKey).isEmpty()) {
            places.save(target.offlineDownloadKey, places.places(source.offlineDownloadKey))
        }
        return if (save) "Copied the book and its Enve reading data."
        else "Copied the book and marks. The destination position was left unchanged."
    }
}

internal fun Book.hasPosition(): Boolean = isFinished || currentTime > 0 || readProgress > 0 ||
    (epubProgress ?: 0f) > 0 || !epubLocator.isNullOrEmpty()

internal fun ReaderAnnotation.detachedCopy(target: Book): ReaderAnnotation? {
    if (deletedAt != null || connectionUnresolved) return null
    return copy(
        id = UUID.randomUUID().toString(), bookId = target.id, connectionId = target.connectionId,
        providerSource = "local", serverId = null, syncEtag = null, syncDirty = false,
        attachmentUriString = null, attachmentKind = null,
    )
}

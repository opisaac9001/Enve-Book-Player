package com.enve.app.data.sync

import android.content.Context
import com.enve.app.data.remote.GrimmoryApi
import com.enve.app.data.remote.dto.GrimmoryProgressRequest
import com.enve.app.data.repository.GrimmoryRepository
import com.enve.app.data.repository.grimmory.catalogResponse
import com.enve.app.data.repository.grimmoryEbookFileProgress
import com.enve.core.data.local.ConnectionRegistry
import com.enve.core.data.local.DEFAULT_ADULT_PROFILE_ID
import com.enve.core.data.local.ProfileServerSyncStore
import com.enve.core.data.local.ProfileStorageLocations
import com.enve.core.data.local.pendingBookMutationAccountKey
import com.enve.core.data.model.AppMediaType
import com.enve.core.data.model.Book
import com.enve.core.data.model.BookSource
import com.enve.core.data.remote.ConnectionScope
import com.enve.core.data.sync.SyncSnapshot
import com.enve.core.data.util.runSuspendCatching
import com.enve.core.di.ApplicationScope
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.IOException
import java.security.MessageDigest
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneOffset
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.ResponseBody
import retrofit2.HttpException
import retrofit2.Response

@Singleton
class GrimmoryUploadLinks @Inject constructor(
    @ApplicationContext context: Context,
    locations: ProfileStorageLocations,
    private val registry: ConnectionRegistry,
    private val api: GrimmoryApi,
    private val grimmory: GrimmoryRepository,
    private val serverSync: ProfileServerSyncStore,
    @ApplicationScope private val scope: CoroutineScope,
) {
    private val preferences = context.getSharedPreferences(
        if (locations.profileId == DEFAULT_ADULT_PROFILE_ID) "grimmory_uploads" else "grimmory_uploads_profile_${locations.profileId}",
        Context.MODE_PRIVATE,
    )
    private val storage = Mutex()
    private val reconciliation = Mutex()
    private val rejected = android.util.LruCache<Pair<String, String>, Boolean>(100)

    @Serializable
    private data class Position(val percentage: Float, val locator: String?, val observedAt: Long)

    @Serializable
    private data class Link(
        val connection: String, val account: String, val library: String, val path: String, val sha256: String,
        val bytes: Long, val since: Long, val title: String = "", val remoteId: String? = null, val fileId: Long? = null, val pending: Position? = null,
    )

    fun has(book: Book): Boolean = load(key(book.uniqueKey))?.let(::enabled) == true

    suspend fun uploaded(book: Book, connection: String, account: String, library: String, path: String, sha256: String,
                         bytes: Long, since: Long) {
        storage.withLock {
            val position = if (serverSync.accepts(book.lastReadTime) && book.lastReadTime > 0) {
                Position(book.epubProgress ?: book.readProgress, book.epubLocator, book.lastReadTime)
            } else null
            save(key(book.uniqueKey), Link(connection, account, library, path, sha256, bytes, since, title = book.title, pending = position))
        }
        scope.launch(Dispatchers.IO) {
            for (waitMs in listOf(0L, 2_000L, 5_000L, 15_000L, 60_000L)) {
                delay(waitMs)
                if (runSuspendCatching { reconcile(key(book.uniqueKey)) }.getOrDefault(false)) break
            }
        }
    }

    suspend fun stage(book: Book, progress: Float, locator: String?, observedAt: Long): Boolean {
        val key = key(book.uniqueKey)
        if (!preferences.contains(key)) return false
        return withContext(Dispatchers.IO) {
            storage.withLock {
                val link = load(key) ?: return@withLock false
                val position = Position(progress, locator, observedAt)
                if (link.pending != position && (link.pending == null || observedAt >= link.pending.observedAt)) {
                    save(key, link.copy(pending = position))
                }
                true
            }
        }
    }

    suspend fun record(book: Book, progress: Float, locator: String?, observedAt: Long): Result<Unit>? {
        if (!stage(book, progress, locator, observedAt)) return null
        return runSuspendCatching { reconcile(key(book.uniqueKey)); Unit }
    }

    suspend fun snapshot(book: Book): SyncSnapshot? {
        val key = key(book.uniqueKey)
        if (!serverSync.isEnabled || !preferences.contains(key)) return null
        return runSuspendCatching {
            reconcile(key)
            val link = storage.withLock { load(key) } ?: return@runSuspendCatching null
            val id = link.remoteId ?: return@runSuspendCatching null
            if (!enabled(link)) return@runSuspendCatching null
            withContext(Dispatchers.IO + ConnectionScope.asContextElement(link.connection)) {
                grimmory.fetchEbookProgress(remoteBook(link, id)).getOrThrow()
            }
        }.getOrNull()
    }

    suspend fun replay() {
        for ((key, value) in preferences.all) {
            if (key.startsWith(PREFIX) && value is String) {
                val link = Json.decodeFromString<Link>(value)
                if (link.pending != null || link.remoteId == null) runSuspendCatching { reconcile(key) }
            }
        }
    }

    private suspend fun reconcile(key: String): Boolean = withContext(Dispatchers.IO) {
        reconciliation.withLock {
            var link = storage.withLock { load(key) } ?: return@withLock true
            if (!enabled(link)) return@withLock false
            withContext(ConnectionScope.asContextElement(link.connection)) scoped@{
                if (link.remoteId == null) {
                    val match = findUploaded(link) ?: return@scoped false
                    link = storage.withLock {
                        val current = requireNotNull(load(key))
                        current.copy(remoteId = match.first, fileId = match.second).also { save(key, it) }
                    }
                }
                val checkpoint = link.pending ?: return@scoped true
                if (serverSync.accepts(checkpoint.observedAt)) {
                    val id = requireNotNull(link.remoteId)
                    val remote = grimmory.fetchEbookProgress(remoteBook(link, id)).getOrThrow()
                    if ((remote?.updatedAt ?: 0L) <= checkpoint.observedAt && serverSync.accepts(checkpoint.observedAt)) {
                        val payload = GrimmoryProgressRequest(bookId = id.toLong(), fileProgress =
                            grimmoryEbookFileProgress(requireNotNull(link.fileId), checkpoint.percentage, checkpoint.locator, "EPUB"))
                        val response = api.writeUploadProgress(payload).catalogResponse()
                        if (!response.isSuccessful) throw HttpException(response)
                    }
                }
                storage.withLock {
                    val current = load(key)
                    if (current?.pending == checkpoint) save(key, current.copy(pending = null))
                }
                true
            }
        }
    }

    private suspend fun findUploaded(link: Link): Pair<String, Long>? {
        var page = 0
        var comparisons = 0
        var onlyPath: String? = null
        do {
            val batch = api.getUploadCandidates(listOf("library:${link.library}"), page++).catalogResponse().requiredBody()
            for (book in batch.content) {
                val added = book.addedOn?.let { stamp ->
                    runCatching { Instant.parse(stamp) }.recoverCatching { LocalDateTime.parse(stamp).toInstant(ZoneOffset.UTC) }.getOrNull()
                }
                if (added != null && added.toEpochMilli() < link.since) return null
                if (book.libraryId != link.library || book.libraryPath?.id?.let { it != link.path } == true) continue
                val candidateKey = link.sha256 to "${link.connection}:${book.id}"
                if (rejected.get(candidateKey) == true) continue
                val detail = if (book.primaryFile?.id == null || book.libraryPath == null) {
                    api.getUploadMatchFiles(book.id).catalogResponse().requiredBody()
                } else book
                if (detail.libraryId != link.library) continue
                if (detail.libraryPath == null && onlyPath == null) {
                    onlyPath = api.getCatalogLibraries().catalogResponse().requiredBody()
                        .find { it.id == link.library }?.paths?.singleOrNull()?.id.orEmpty()
                }
                if ((detail.libraryPath?.id ?: onlyPath) != link.path) continue
                val file = detail.primaryFile ?: continue
                if (!file.bookType.equals("EPUB", true) && !file.fileName.orEmpty().endsWith(".epub", true)) continue
                val fileId = file.id?.toLongOrNull() ?: continue
                if (file.fileSizeKb?.let { kotlin.math.abs(it - link.bytes / 1024L) > 1 } == true) continue
                if (added == null && file.fileSizeKb == null && !detail.title.equals(link.title, true) &&
                    !file.fileName.orEmpty().substringBeforeLast('.').equals(link.title, true)) continue
                if (++comparisons > 4) return null
                val body = api.downloadUploadedEpub(book.id).catalogResponse().requiredBody()
                if (body.use { it.matches(link.sha256, link.bytes) }) return book.id to fileId
                rejected.put(candidateKey, true)
            }
        } while (batch.page.hasNext && page < 3)
        return null
    }

    private fun ResponseBody.matches(hash: String, bytes: Long): Boolean {
        if (contentLength() >= 0 && contentLength() != bytes) return false
        val digest = MessageDigest.getInstance("SHA-256")
        val stream = byteStream()
        val buffer = ByteArray(65536)
        var count = 0L
        while (true) {
            val n = stream.read(buffer)
            if (n == -1) break
            count += n
            if (count > bytes) return false
            digest.update(buffer, 0, n)
        }
        return count == bytes && okio.ByteString.of(*digest.digest()).hex() == hash
    }

    private fun <T> Response<T>.requiredBody(): T {
        if (!isSuccessful) throw HttpException(this)
        return body() ?: throw IOException("Grimmory returned an empty response")
    }

    private fun enabled(link: Link) = registry.getConnectionsSync().any {
        it.id == link.connection && it.source == BookSource.GRIMMORY && it.enabled && it.pendingBookMutationAccountKey() == link.account
    }

    private fun remoteBook(link: Link, id: String) = Book(id, "", source = BookSource.GRIMMORY,
        mediaType = AppMediaType.EBOOK, connectionId = link.connection)
    private fun key(origin: String) = PREFIX + origin
    private fun load(key: String): Link? = preferences.getString(key, null)?.let { Json.decodeFromString<Link>(it) }
    private fun save(key: String, link: Link) {
        check(preferences.edit().putString(key, Json.encodeToString(link)).commit())
    }

    private companion object { const val PREFIX = "uploaded-epub/" }
}

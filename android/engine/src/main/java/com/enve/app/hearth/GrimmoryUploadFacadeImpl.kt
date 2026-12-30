package com.enve.app.hearth

import android.content.Context
import android.net.Uri
import com.enve.app.data.duplicates.DuplicateGroupStore
import com.enve.app.data.offline.ComicOfflineService
import com.enve.app.data.offline.offlineDownloadKey
import com.enve.app.data.remote.GrimmoryApi
import com.enve.app.data.repository.LibraryCacheRepository
import com.enve.app.data.repository.grimmory.catalogResponse
import com.enve.app.data.repository.grimmory.grimmoryServerBookId
import com.enve.app.data.repository.grimmory.resolvedType
import com.enve.core.data.local.DEFAULT_ADULT_PROFILE_ID
import com.enve.core.data.local.BookCacheDao
import com.enve.core.data.local.GrimmoryFormatCandidate
import com.enve.core.data.local.ConnectionRegistry
import com.enve.core.data.local.ProfileStorageLocations
import com.enve.core.data.model.AppMediaType
import com.enve.core.data.model.Book
import com.enve.core.data.model.BookIdentity
import com.enve.core.data.model.BookSource
import com.enve.core.data.remote.ConnectionScope
import com.enve.engine.library.GrimmoryUploadException
import com.enve.engine.library.GrimmoryUploadFacade
import com.enve.engine.library.GrimmoryUploadLibrary
import com.enve.engine.library.GrimmoryUploadPath
import com.enve.engine.library.GrimmoryUploadServer
import dagger.hilt.android.qualifiers.ApplicationContext
import com.enve.app.data.sync.GrimmoryUploadLinks
import com.enve.core.data.local.pendingBookMutationAccountKey
import java.security.MessageDigest
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.RequestBody
import okio.BufferedSink
import retrofit2.Response

class GrimmoryUploadFacadeImpl @Inject constructor(
    @ApplicationContext private val context: Context,
    locations: ProfileStorageLocations,
    private val registry: ConnectionRegistry,
    private val books: BookCacheDao,
    private val groups: DuplicateGroupStore,
    private val downloads: ComicOfflineService,
    private val api: GrimmoryApi,
    private val cache: LibraryCacheRepository,
    private val links: GrimmoryUploadLinks,
) : GrimmoryUploadFacade {
    private val receipts = context.getSharedPreferences(
        if (locations.profileId == DEFAULT_ADULT_PROFILE_ID) "grimmory_uploads" else "grimmory_uploads_profile_${locations.profileId}",
        Context.MODE_PRIVATE,
    )
    private val receiptRevision = MutableStateFlow(0L)
    private val uploading = ConcurrentHashMap.newKeySet<String>()

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    override fun servers(book: Book): Flow<List<GrimmoryUploadServer>> {
        if (book.source == BookSource.GRIMMORY || book.mediaType != AppMediaType.EBOOK && !book.readAlongAvailable) {
            return flowOf(emptyList())
        }
        if (links.has(book)) return flowOf(emptyList())
        val work = book.copy(mediaType = AppMediaType.EBOOK)
        val workKey = BookIdentity.workKey(work)
        val token = BookIdentity.workTitle(work.title).split(' ').maxByOrNull { it.length }.orEmpty()
        val candidates = groups.groups.flatMapLatest { grouped ->
            val keeper = grouped[work.uniqueKey] ?: work.uniqueKey
            val keys = grouped.filterValues { it == keeper }.keys + keeper
            books.observeGrimmoryFormatCandidates(keys.toList(), work.title, token, BookIdentity.normalizeIsbn(work.isbn13))
                .map { rows -> rows.filter { it.matchesUpload(work, workKey, grouped) } }
                .distinctUntilChanged()
        }
        return combine(registry.connections, downloads.downloadedKeys, receiptRevision) { connections, _, _ ->
            if (localFile(book) == null) emptyList() else connections.filter { it.source == BookSource.GRIMMORY && it.enabled }
        }.flatMapLatest { targets ->
            if (targets.isEmpty()) return@flatMapLatest flowOf(emptyList())
            candidates.map { rows ->
                val targetIds = targets.mapTo(mutableSetOf()) { it.id }
                val matches = rows.filter { it.connectionId == null || it.connectionId in targetIds }
                val matched = matches.any { it.primaryFileType.isEpub() } || matches
                    .distinctBy { it.connectionId to it.id.grimmoryServerBookId() }
                    .any { candidate ->
                        val connectionId = candidate.connectionId ?: targets.singleOrNull()?.id ?: return@any false
                        hasAlternateEpub(connectionId, candidate.id.grimmoryServerBookId())
                    }
                val key = receiptKey(work)
                if (matched) {
                    if (receipts.contains(key)) receipts.edit().remove(key).apply()
                    return@map emptyList()
                }
                if (receipts.getLong(key, 0) > System.currentTimeMillis()) return@map emptyList()
                targets.map { GrimmoryUploadServer(it.id, it.name) }
            }
        }.distinctUntilChanged().flowOn(Dispatchers.IO)
    }

    private suspend fun hasAlternateEpub(connectionId: String, bookId: String): Boolean =
        withContext(ConnectionScope.asContextElement(connectionId)) {
            try {
                val response = api.getUploadMatchFiles(bookId).catalogResponse()
                response.errorBody()?.close()
                val detail = response.body() ?: return@withContext false
                (listOfNotNull(detail.primaryFile) + detail.alternativeFormats.orEmpty()).any {
                    it.resolvedType().isEpub() || it.fileName?.substringAfterLast('.').isEpub()
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: IOException) {
                false
            } catch (_: kotlinx.serialization.SerializationException) {
                false
            }
        }

    override suspend fun libraries(connectionId: String): List<GrimmoryUploadLibrary> = scoped(connectionId) {
        val response = api.getCatalogLibraries().catalogResponse()
        checkResponse(response)
        response.body().orEmpty().filter { lib ->
            lib.allowedFormats.isNullOrEmpty() || lib.allowedFormats.any { it.equals("EPUB", true) }
        }.mapNotNull { lib ->
            val paths = lib.paths.orEmpty().map { GrimmoryUploadPath(it.id, it.path) }
            if (paths.isEmpty()) null else GrimmoryUploadLibrary(lib.id, lib.name, paths)
        }
    }

    override suspend fun upload(
        book: Book, connectionId: String, libraryId: String, pathId: String, onProgress: (Float) -> Unit,
    ) = scoped(connectionId) {
        val key = receiptKey(book.copy(mediaType = AppMediaType.EBOOK))
        if (!uploading.add(key)) throw GrimmoryUploadException("An upload for this book is already in progress.")
        try {
            if (servers(book).first().none { it.id == connectionId }) {
                throw GrimmoryUploadException("This EPUB is no longer available to upload.")
            }
            val file = localFile(book) ?: throw GrimmoryUploadException("Download this EPUB again to upload it.")
            val name = book.title.replace(Regex("""[\p{Cntrl}/\\:"*?<>|]"""), "_").trim().take(120).ifBlank { "Book" }
            val body = EpubUploadBody(file.length, file.open, onProgress)
            val part = MultipartBody.Part.createFormData("file", "$name.epub", body)
            val account = registry.connections.first().single { it.id == connectionId }.pendingBookMutationAccountKey()
            val start = System.currentTimeMillis()
            val response = api.uploadEpub(libraryId, pathId, part).catalogResponse()
            checkResponse(response, expectedStatus = 204)
            val serverDate = response.headers().getDate("Date")?.time
            val since = (serverDate?.minus(System.currentTimeMillis() - start) ?: start) - 60_000
            links.uploaded(book, connectionId, account, libraryId, pathId, body.sha256, body.bytesWritten, since)
            receipts.edit().putLong(key, System.currentTimeMillis() + 86_400_000L).apply()
            receiptRevision.update { it + 1 }
            com.enve.core.data.util.runSuspendCatching {
                val target = api.getCatalogLibraries().catalogResponse().body()?.find { it.id == libraryId }
                if (target?.watch == false) api.scanUploadLibrary(libraryId).catalogResponse().errorBody()?.close()
            }
            cache.ingestConnectionsInBackground(listOf(connectionId))
        } finally {
            uploading.remove(key)
        }
    }

    private fun receiptKey(book: Book): String = BookIdentity.workKey(book).ifEmpty { book.uniqueKey }

    private suspend fun <T> scoped(connectionId: String, block: suspend () -> T): T =
        withContext(Dispatchers.IO + ConnectionScope.asContextElement(connectionId)) {
            if (registry.connections.first().none { it.id == connectionId && it.source == BookSource.GRIMMORY && it.enabled }) {
                throw GrimmoryUploadException("This Grimmory connection is unavailable.")
            }
            try {
                block()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: GrimmoryUploadException) {
                throw failure
            } catch (_: IOException) {
                throw GrimmoryUploadException("The transfer was interrupted. Check Grimmory before trying again.")
            } catch (_: Exception) {
                throw GrimmoryUploadException("Enve could not complete the request to Grimmory.")
            }
        }

    private fun checkResponse(response: Response<*>, expectedStatus: Int = 200) {
        if (response.code() == expectedStatus) return
        response.errorBody()?.close()
        val message = when (response.code()) {
            401 -> "Sign in to Grimmory again."
            403 -> "Your Grimmory account lacks permission for this action."
            409 -> "A file with this name already exists in Grimmory."
            413 -> "This EPUB exceeds the server’s upload size limit."
            else -> "Grimmory returned HTTP ${response.code()}."
        }
        throw GrimmoryUploadException(message)
    }

    private data class LocalEpub(val length: Long, val open: () -> InputStream)

    private fun localFile(book: Book): LocalEpub? {
        downloads.getLocalFile(book.offlineDownloadKey)?.let { file ->
            return if (file.isFile && file.length() > 0 && file.extension.isEpub()) {
                LocalEpub(file.length(), file::inputStream)
            } else null
        }
        if (book.source != BookSource.LOCAL || !book.id.startsWith("content://") ||
            book.primaryFileType?.uppercase() !in setOf("EPUB", "KEPUB")) return null
        val uri = Uri.parse(book.id)
        val resolver = context.contentResolver
        val length = try {
            resolver.openAssetFileDescriptor(uri, "r")?.use { it.length }
        } catch (_: IOException) {
            null
        } catch (_: SecurityException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        } ?: return null
        if (length == 0L) return null
        return LocalEpub(length) { resolver.openInputStream(uri) ?: throw IOException() }
    }
}

private fun String?.isEpub(): Boolean = equals("EPUB", true) || equals("KEPUB", true)

internal fun GrimmoryFormatCandidate.matchesUpload(book: Book, workKey: String, groups: Map<String, String>): Boolean {
    if ((groups[cacheKey] ?: cacheKey) == (groups[book.uniqueKey] ?: book.uniqueKey)) return true
    val isbn = BookIdentity.normalizeIsbn(isbn13)
    if (isbn.isNotEmpty() && isbn == BookIdentity.normalizeIsbn(book.isbn13)) return true
    val edition = Book(
        id = cacheKey, title = title, author = author, mediaType = AppMediaType.EBOOK,
        seriesName = seriesName, seriesNumber = seriesNumber,
    )
    return workKey.isNotEmpty() && BookIdentity.workKey(edition) == workKey
}

internal class EpubUploadBody(
    private val length: Long,
    private val open: () -> InputStream,
    private val progress: (Float) -> Unit,
) : RequestBody() {
    lateinit var sha256: String
        private set
    var bytesWritten = 0L
        private set
    override fun contentLength() = length
    override fun contentType() = "application/epub+zip".toMediaType()
    override fun isOneShot() = true

    override fun writeTo(sink: BufferedSink) {
        open().use { stream ->
            val digest = MessageDigest.getInstance("SHA-256")
            val buffer = ByteArray(64 * 1024)
            var written = 0L
            var lastPercent = -1
            while (true) {
                val count = stream.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
                sink.write(buffer, 0, count)
                written += count
                if (length > 0) {
                    val percent = (written * 100 / length).toInt().coerceIn(0, 100)
                    if (percent != lastPercent) progress(percent / 100f)
                    lastPercent = percent
                }
            }
            if (written == 0L || length >= 0 && written != length) throw IOException("Incomplete EPUB")
            sha256 = okio.ByteString.of(*digest.digest()).hex()
            bytesWritten = written
        }
    }
}

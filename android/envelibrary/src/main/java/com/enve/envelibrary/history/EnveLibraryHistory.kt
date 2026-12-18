package com.enve.envelibrary.history

import android.content.Context
import android.util.Log
import com.enve.core.data.history.EnveHistorySync
import com.enve.core.data.history.HistorySessionRepository
import com.enve.core.data.local.DEFAULT_ADULT_PROFILE_ID
import com.enve.core.data.local.ProfileServerSyncStore
import com.enve.core.data.local.ProfileStorageLocations
import com.enve.core.data.model.AppMediaType
import com.enve.core.data.model.Book
import com.enve.core.data.model.BookSource
import com.enve.core.data.model.HistorySession
import com.enve.core.data.model.HistorySessionOrigin
import com.enve.core.data.remote.ConnectionScope
import com.enve.envelibrary.EnveLibraryEndpoints
import com.enve.envelibrary.api.EnveLibraryApi
import com.enve.envelibrary.dto.EnveBookFileDto
import com.enve.envelibrary.enveDateMillis
import com.enve.envelibrary.enveHttpMessage
import com.enve.envelibrary.preferredEnveEbook
import com.enve.envelibrary.reading.EnveLibraryReading
import com.enve.envelibrary.reading.readingFileID
import dagger.hilt.android.qualifiers.ApplicationContext
import java.time.Instant
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import retrofit2.Response
import retrofit2.Retrofit
import retrofit2.http.Body
import retrofit2.http.GET
import retrofit2.http.POST
import retrofit2.http.Path
import retrofit2.http.Query

private const val TAG = "EnveLibrarySessions"
private const val PAGE_SIZE = 100

private interface EnveHistoryApi {
    @POST("api/v1/books/files/{fileId}/sessions")
    suspend fun log(@Path("fileId") fileId: Int, @Body request: EnveSessionRequest): Response<Unit>

    @GET("api/v1/books/{bookId}/sessions")
    suspend fun sessions(
        @Path("bookId") bookId: Int,
        @Query("page") page: Int,
        @Query("pageSize") pageSize: Int,
        @Query("sortDir") sortDir: String = "asc",
    ): Response<EnveSessionsPage>
}

@Serializable
internal class EnveSessionRequest(
    val sessionId: String,
    val source: String,
    val sessionType: String,
    val startedAt: String,
    val endedAt: String,
    val durationSeconds: Int,
    val progressDelta: Double? = null,
    val endProgress: Double? = null,
)

@Serializable
internal class EnveSessionDto(
    val id: Int,
    val bookFileId: Int? = null,
    val startedAt: String,
    val endedAt: String,
    val durationSeconds: Int,
    val progressDelta: Double? = null,
    val endProgress: Double? = null,
)

@Serializable
internal class EnveSessionsPage(
    val items: List<EnveSessionDto> = emptyList(),
    val total: Int = 0,
)

@Singleton
class EnveLibraryHistory @Inject constructor(
    retrofit: Retrofit,
    @ApplicationContext context: Context,
    private val catalog: EnveLibraryApi,
    private val reading: EnveLibraryReading,
    private val endpoints: EnveLibraryEndpoints,
    private val history: HistorySessionRepository,
    private val serverSync: ProfileServerSyncStore,
    locations: ProfileStorageLocations,
) : EnveHistorySync {
    private val api = retrofit.create(EnveHistoryApi::class.java)
    private val receipts = context.getSharedPreferences(
        if (locations.profileId == DEFAULT_ADULT_PROFILE_ID) RECEIPTS_FILE else "${RECEIPTS_FILE}_profile_${locations.profileId}",
        Context.MODE_PRIVATE,
    )

    override suspend fun submit(book: Book, session: HistorySession): Boolean {
        if (!serverSync.accepts(session.startTimeMs)) return false
        val connectionId = session.connectionId ?: return false
        if (session.source != BookSource.ENVE_LIBRARY || book.source != session.source || book.id != session.bookId ||
            book.connectionId?.let { it != connectionId } == true ||
            session.mediaType == AppMediaType.PODCAST || session.origin != HistorySessionOrigin.LOCAL ||
            session.activeDurationSeconds < 10L
        ) return false
        val receipt = "$connectionId:${session.id}"
        if (receipts.contains(receipt)) return false
        val sent = try {
            val startedAt = System.currentTimeMillis()
            scoped(connectionId, book.id) { number ->
                val fileId = when (session.mediaType) {
                    AppMediaType.AUDIOBOOK -> {
                        val detail = catalog.book(number)
                        if (!detail.isSuccessful) error(enveHttpMessage("Could not load the listening edition", detail))
                        checkNotNull(enveAudioHistoryFile(requireNotNull(detail.body()).files)) { "Audiobook file unavailable" }.id
                    }
                    else -> ebookFileId(book)
                }
                if (!serverSync.accepts(startedAt)) return@scoped false
                val response = api.log(fileId, session.toRequest())
                if (!response.isSuccessful) error(enveHttpMessage("Reading-session sync failed", response))
                true
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Session upload failed (${e.javaClass.simpleName})")
            return false
        }
        if (!sent) return false
        receipts.edit().putBoolean(receipt, true).apply()
        trimReceipts()
        return true
    }

    override suspend fun retry(connectionId: String, booksByKey: Map<String, Book>): Int {
        var pushed = 0
        for (session in history.sessions.value.asReversed()) {
            if (session.connectionId != connectionId || session.source != BookSource.ENVE_LIBRARY ||
                session.origin != HistorySessionOrigin.LOCAL
            ) continue
            val book = booksByKey[session.bookKey] ?: continue
            if (submit(book, session)) pushed += 1
        }
        return pushed
    }

    override suspend fun pull(connectionId: String, book: Book): Int {
        val syncStartedAt = System.currentTimeMillis()
        if (!serverSync.isEnabled) return 0
        require(book.source == BookSource.ENVE_LIBRARY) { "Not an Enve Library book" }
        val remote = scoped(connectionId, book.id) { number ->
            val detail = catalog.book(number)
            if (!detail.isSuccessful) error(enveHttpMessage("Could not load the library book", detail))
            val files = enveHistoryFiles(book.id, requireNotNull(detail.body()).files, readingFileID(book.epubLocator))
            val records = mutableListOf<EnveSessionDto>()
            var page = 1
            while (true) {
                if (!serverSync.accepts(syncStartedAt)) return@scoped emptyList()
                val response = api.sessions(number, page, PAGE_SIZE)
                if (!response.isSuccessful) error(enveHttpMessage("Reading sessions failed", response))
                val body = requireNotNull(response.body())
                records += body.items
                if (records.size >= body.total || body.items.isEmpty()) break
                page += 1
            }
            records.mapNotNull { record -> record.toHistorySession(connectionId, book, record.bookFileId?.let(files::get)) }
        }
        if (!serverSync.accepts(syncStartedAt)) return 0
        return history.replaceBookOrbitSessions(connectionId = connectionId, bookKey = book.uniqueKey, sessions = remote)
    }

    private suspend fun ebookFileId(book: Book): Int {
        val file = checkNotNull(reading.edition(book.id, book.epubLocator)) { "Reading edition unavailable" }
        val chosenByPreference = readingFileID(book.epubLocator) == null && "_ebook_" !in book.id
        check(!chosenByPreference || file.mediaOverlay?.available != true) {
            "Open this narrated ebook online before syncing its sessions"
        }
        return file.id
    }

    private suspend fun <T> scoped(connectionId: String, bookId: String, action: suspend (Int) -> T): T {
        val scope = ConnectionScope.getConnectionId()
        check(scope == null || scope == connectionId) { "Library connection changed" }
        val number = bookId.substringBefore("_ebook_").toIntOrNull()?.takeIf { it > 0 } ?: error("Invalid book id")
        return withContext(ConnectionScope.asContextElement(connectionId)) {
            val connection = endpoints.currentConnection()
            check(connection != null && connection.id == connectionId && connection.enabled) { "Enve Library connection unavailable" }
            action(number).also { check(endpoints.currentConnection() == connection) { "Library connection changed" } }
        }
    }

    private fun trimReceipts() {
        if (receipts.all.size <= MAX_RECEIPTS) return
        val retained = receipts.all.keys.sorted().takeLast(MAX_RECEIPTS)
        receipts.edit().clear().apply {
            retained.forEach { putBoolean(it, true) }
        }.apply()
    }

    private companion object {
        const val RECEIPTS_FILE = "bookorbit_history_session_receipts"
        const val MAX_RECEIPTS = 5_000
    }
}

internal fun enveAudioHistoryFile(files: List<EnveBookFileDto>): EnveBookFileDto? {
    val audio = files.filter { it.isContent && it.isAudio }
    return audio.firstOrNull { it.role.equals("content", ignoreCase = true) } ?: audio.firstOrNull()
}

internal fun enveHistoryFiles(bookId: String, files: List<EnveBookFileDto>, activeFileId: Int? = null): Map<Int, AppMediaType> {
    val named = bookId.substringAfter("_ebook_", "").toIntOrNull()
    if (named != null) {
        return files.filter { it.id == named && it.isContent && it.isReadable }.associate { it.id to AppMediaType.EBOOK }
    }
    val scope = files.filter { it.isContent && it.isAudio }.associate { it.id to AppMediaType.AUDIOBOOK }.toMutableMap()
    val ebook = if (activeFileId == null) preferredEnveEbook(files)
        else files.singleOrNull { it.id == activeFileId && it.isContent && it.isReadable }
    ebook?.let { scope[it.id] = AppMediaType.EBOOK }
    return scope
}

private fun HistorySession.toRequest(): EnveSessionRequest {
    val start = startProgress
    val end = endProgress
    return EnveSessionRequest(
        sessionId = "enve-$id".take(64),
        source = "android",
        sessionType = if (mediaType == AppMediaType.AUDIOBOOK) "listen" else "read",
        startedAt = Instant.ofEpochMilli(startTimeMs).toString(),
        endedAt = Instant.ofEpochMilli(endTimeMs).toString(),
        durationSeconds = activeDurationSeconds.coerceAtMost(Int.MAX_VALUE.toLong()).toInt(),
        progressDelta = if (start != null && end != null) ((end - start) * 100.0).coerceIn(-100.0, 100.0) else null,
        endProgress = end?.let { (it * 100.0).coerceIn(0.0, 100.0) },
    )
}

private fun EnveSessionDto.toHistorySession(connectionId: String, book: Book, mediaType: AppMediaType?): HistorySession? {
    if (mediaType == null || durationSeconds <= 0) return null
    val started = enveDateMillis(startedAt) ?: return null
    val ended = enveDateMillis(endedAt) ?: return null
    val end = endProgress?.div(100.0)?.toFloat()?.coerceIn(0f, 1f)
    return HistorySession(
        id = "${book.source.name.lowercase()}:$connectionId:$id",
        bookId = book.id,
        bookKey = book.uniqueKey,
        connectionId = connectionId,
        source = book.source,
        mediaType = mediaType,
        startTimeMs = started,
        endTimeMs = ended,
        activeDurationSeconds = durationSeconds.toLong(),
        startProgress = end?.let { value -> progressDelta?.div(100.0)?.toFloat()?.let { value - it } },
        endProgress = end,
        origin = HistorySessionOrigin.BOOKORBIT,
    )
}

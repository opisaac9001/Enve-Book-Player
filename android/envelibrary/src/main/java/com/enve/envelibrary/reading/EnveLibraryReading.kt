package com.enve.envelibrary.reading

import com.enve.core.data.local.ProfileServerSyncStore
import com.enve.core.data.local.readerLocatorTime
import com.enve.core.data.model.Book
import com.enve.core.data.model.BookSource
import com.enve.core.data.remote.ConnectionScope
import com.enve.core.data.sync.SupersededReadingProgress
import com.enve.core.data.sync.SyncSnapshot
import com.enve.core.data.util.runSuspendCatching
import com.enve.core.reader.EpubBridgeCheckpointCodec
import com.enve.core.reader.EpubNarrationPosition
import com.enve.core.reader.enveLocalReadiumLocator
import com.enve.core.reader.enveReadiumLocator
import com.enve.core.reader.sanitizeReadiumLocator
import com.enve.envelibrary.EnveLibraryEndpoints
import com.enve.envelibrary.api.EnveLibraryApi
import com.enve.envelibrary.dto.EnveBookFileDto
import com.enve.envelibrary.enveHttpMessage
import com.enve.envelibrary.preferredEnveEbook
import java.time.Instant
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.roundToLong
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import retrofit2.Response
import retrofit2.Retrofit
import retrofit2.http.Body
import retrofit2.http.GET
import retrofit2.http.PUT
import retrofit2.http.Query

private interface EnveReadingApi {
    @GET("api/v1/reading-progress")
    suspend fun position(@Query("fileId") fileId: Int): Response<EnveReadingProgressList>

    @PUT("api/v1/reading-progress")
    suspend fun save(@Body request: EnveReadingProgressRequest): Response<EnveReadingProgressResponse>
}

@Singleton
class EnveLibraryReading @Inject constructor(
    retrofit: Retrofit,
    private val catalog: EnveLibraryApi,
    private val endpoints: EnveLibraryEndpoints,
    private val serverSync: ProfileServerSyncStore,
) {
    private val api = retrofit.create(EnveReadingApi::class.java)

    suspend fun save(
        bookId: String,
        percentage: Float,
        locator: String?,
        page: Int?,
        observedAt: Long,
    ): Result<Unit> = runSuspendCatching {
        val startedAt = System.currentTimeMillis()
        if (!serverSync.isEnabled) return@runSuspendCatching
        val connection = requireNotNull(endpoints.currentConnection())
        val file = checkNotNull(edition(bookId, locator)) { "Open this edition online before syncing its position" }
        val write = file.toWrite(percentage, locator, page, observedAt)
        if (!serverSync.accepts(startedAt)) return@runSuspendCatching
        check(endpoints.currentConnection() == connection) { "Library connection changed" }
        val response = api.save(EnveReadingProgressRequest(listOf(write)))
        if (!response.isSuccessful) error(enveHttpMessage("Could not save the reading position", response))
        val result = requireNotNull(response.body()).results.single()
        check(result.fileId == file.id && result.progress.fileId == file.id) { "Unexpected reading edition" }
        when (result.status) {
            "saved" -> Unit
            "superseded" -> throw SupersededReadingProgress(file.id.toString(), result.progress.snapshot(authoritative = true))
            else -> error("Unexpected reading progress result")
        }
    }

    suspend fun load(book: Book): Result<SyncSnapshot?> = runSuspendCatching {
        if (!serverSync.isEnabled) return@runSuspendCatching null
        require(book.source == BookSource.ENVE_LIBRARY)
        val scope = ConnectionScope.getConnectionId()
        val id = book.connectionId ?: scope ?: error("Missing Enve Library connection")
        check(scope == null || scope == id) { "Library connection changed" }
        withContext(ConnectionScope.asContextElement(id)) {
            val connection = requireNotNull(endpoints.currentConnection())
            val file = edition(book.id, book.epubLocator) ?: return@withContext null
            val response = api.position(file.id)
            if (!response.isSuccessful) error(enveHttpMessage("Could not load the reading position", response))
            check(endpoints.currentConnection() == connection) { "Library connection changed" }
            requireNotNull(response.body()).items.singleOrNull { it.fileId == file.id }?.snapshot()
        }
    }

    internal suspend fun edition(bookId: String, locator: String?): EnveBookFileDto? {
        val number = bookId.substringBefore("_ebook_").toIntOrNull()?.takeIf { it > 0 } ?: return null
        val explicitID = readingFileID(locator)
        val namedEdition = bookId.substringAfter("_ebook_", "").toIntOrNull()
        if (explicitID != null && namedEdition != null && explicitID != namedEdition) return null
        if (explicitID == null && EpubBridgeCheckpointCodec.decode(locator) != null) return null
        val response = catalog.book(number)
        if (!response.isSuccessful) error(enveHttpMessage("Could not load the reading edition", response))
        val book = requireNotNull(response.body())
        check(book.id == number) { "Unexpected catalog book" }
        val selected = namedEdition ?: explicitID
        return if (selected != null) book.files.singleOrNull { it.id == selected && it.isContent && it.isReadable }
        else preferredEnveEbook(book.files)
    }
}

internal fun readingFileID(locator: String?): Int? =
    EpubBridgeCheckpointCodec.decode(locator)?.providerFileId?.toIntOrNull()
        ?: runCatching { Json.parseToJsonElement(locator.orEmpty()).jsonObject["providerFileId"]?.jsonPrimitive?.intOrNull }.getOrNull()

private fun EnveBookFileDto.toWrite(
    progress: Float,
    locator: String?,
    page: Int?,
    observedAt: Long,
): EnveReadingProgressWrite {
    val editedAt = readerLocatorTime(locator)?.takeIf { it <= observedAt } ?: observedAt
    val filePage = if (format?.lowercase() in setOf("pdf", "cbz", "cbr", "cb7", "djvu")) {
        val stored = locator?.let { raw ->
            if (raw.startsWith("cb")) raw.substringAfter("-page:").toIntOrNull()
            else runCatching { Json.parseToJsonElement(raw).jsonObject["page"]?.jsonPrimitive?.intOrNull }.getOrNull()
        }
        (stored ?: page)?.takeIf { it > 0 }
    } else null
    val clean = if (filePage == null && readingFileID(locator) == id) enveReadiumLocator(locator) else null
    val text = if (filePage != null || clean != null) EnveReadingText(page = filePage, locator = clean) else null
    val narration = EpubBridgeCheckpointCodec.narration(locator)?.let {
        val href = EpubBridgeCheckpointCodec.href(locator) ?: return@let null
        EnveReadingNarration(it.audioTimeMs?.div(1000.0), "$href#${it.fragment}", it.spineIndex)
    }
    return EnveReadingProgressWrite(
        id, if (narration != null) "narration" else "text", (progress * 100.0).coerceIn(0.0, 100.0),
        Instant.ofEpochMilli(editedAt).toString(), text, narration,
    )
}

internal fun EnveReadingProgress.snapshot(authoritative: Boolean = false): SyncSnapshot? {
    val source = BookSource.ENVE_LIBRARY.displayName
    val empty = percentage == 0.0 && updatedAt == null && text == EnveReadingText() && narration == EnveReadingNarration()
    if (empty) {
        val reset = readInstant(resetAt)
        if (authoritative && resetAt != null) check(reset != null) { "Invalid reading reset timestamp" }
        return reset?.let { SyncSnapshot(0f, locatorJson = positionAnchor(fileId, 0f, it), updatedAt = it, source = source, isReset = true) }
    }
    if (authoritative) check(percentage in 0.0..100.0 && (narration.percentage ?: 0.0) in 0.0..100.0)
    val readAt = readInstant(text.updatedAt ?: updatedAt.takeIf { narration.updatedAt == null })
    val textProgress = (percentage / 100).toFloat().coerceIn(0f, 1f)
    val page = text.page?.takeIf { it > 0 }
    if (page != null) {
        if (authoritative) check(readAt != null) { "Missing reading progress timestamp" }
        return SyncSnapshot(textProgress, locatorJson = buildJsonObject {
            put("providerFileId", fileId.toString())
            put("page", page)
            readAt?.let { put("observedAt", it) }
        }.toString(), updatedAt = readAt, source = source)
    }
    val heardAt = readInstant(narration.updatedAt)?.takeIf { readAt == null || it >= readAt }
    val narrated = heardAt?.let {
        val section = narration.sectionIndex?.takeIf { it >= 0 } ?: return@let null
        val fragment = narration.fragment?.substringAfterLast('#')?.takeIf { it.isNotBlank() } ?: return@let null
        val position = narration.seconds?.takeIf { it.isFinite() && it >= 0 }?.let { (it * 1000).roundToLong() }
        EpubNarrationPosition(section, fragment, position)
    }
    val at = if (narrated != null) heardAt else readAt
    if (authoritative) check(at != null) { "Missing reading progress timestamp" }
    val progress = if (narrated != null) (narration.percentage?.div(100)?.toFloat() ?: textProgress).coerceIn(0f, 1f) else textProgress
    val locator = text.locator?.let(::sanitizeReadiumLocator)?.let { enveLocalReadiumLocator(it, progress, fileId, at, narrated) }
        ?: positionAnchor(fileId, progress, at).let { value -> narrated?.let { EpubBridgeCheckpointCodec.withNarration(Json.parseToJsonElement(value).jsonObject, it).toString() } ?: value }
    return SyncSnapshot(progress, locatorJson = locator, updatedAt = at, source = source)
}

private fun positionAnchor(fileId: Int, progress: Float, at: Long?): String = buildJsonObject {
    put("providerFileId", fileId.toString())
    at?.let { put("observedAt", it) }
    put("href", "")
    put("type", "application/xhtml+xml")
    put("locations", buildJsonObject { put("totalProgression", progress) })
}.toString()

internal fun readInstant(raw: String?): Long? = raw?.let {
    runCatching { Instant.parse(it).toEpochMilli() }.getOrNull()
}

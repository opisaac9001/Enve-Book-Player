package com.enve.envelibrary.delivery

import com.enve.core.data.model.ProviderConnection
import com.enve.envelibrary.EnveLibraryEndpoints
import com.enve.envelibrary.api.EnveLibraryApi
import com.enve.envelibrary.dto.EnveBookDetailDto
import com.enve.envelibrary.dto.EnveRoomDestinationsDto
import com.enve.envelibrary.dto.EnveRoomReceiptsDto
import com.enve.envelibrary.dto.EnveRoomRequestsDto
import com.enve.envelibrary.dto.EnveRoomSendItem
import com.enve.envelibrary.dto.EnveRoomSendRequest
import java.io.IOException
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

const val ENVE_ROOM_DELIVERY_FEATURE = "room-delivery-v1"
const val ENVE_ROOM_ITEM_LIMIT = 50
internal const val ENVE_ROOM_PAGE_LIMIT = 24
private const val KOREADER_KIND = "koreader"
private const val LABEL_LIMIT = 80
private const val TITLE_LIMIT = 300
private const val FILENAME_LIMIT = 255
private const val REASON_LIMIT = 200
private const val FORMAT_LIMIT = 16
private val CONTENT_ROLES = setOf("primary", "content")

enum class EnveRoomError { UNSUPPORTED, SIGNED_OUT, DENIED, MISSING, CONFLICT, WRONG_SERVER, FAILED }

class EnveRoomException(val error: EnveRoomError) : IOException("Enve Library room delivery: $error")

data class EnveRoomDestination(val id: Int, val label: String, val active: Int)

data class EnveRoomOptions(
    val canSend: Boolean,
    val destinations: List<EnveRoomDestination>,
    val itemLimit: Int,
    val formats: Set<String>,
)

data class EnveRoomFile(
    val bookId: Int,
    val fileId: Int,
    val title: String,
    val filename: String?,
    val format: String,
)

data class EnveRoomItem(val key: String, val bookId: Int, val fileId: Int)

enum class EnveRoomReceiptStatus { QUEUED, DUPLICATE, REJECTED }

data class EnveRoomReceipt(val key: String, val status: EnveRoomReceiptStatus, val reason: String?)

enum class EnveRoomState { PENDING, TRANSFERRING, ACKNOWLEDGED, FAILED, CANCELLED, EXPIRED }

data class EnveRoomRequest(
    val id: Int,
    val device: String?,
    val bookId: Int,
    val title: String?,
    val filename: String?,
    val format: String,
    val state: EnveRoomState,
    val reason: String?,
    val available: Boolean,
)

data class EnveRoomRequests(val items: List<EnveRoomRequest>, val more: Boolean)

@Singleton
class EnveRoomDelivery @Inject constructor(
    private val api: EnveLibraryApi,
    private val endpoints: EnveLibraryEndpoints,
) {
    suspend fun isAvailable(connectionId: String): Boolean = onConnection(connectionId) { advertised() }

    suspend fun options(connectionId: String): EnveRoomOptions = onConnection(connectionId) {
        if (!advertised()) throw EnveRoomException(EnveRoomError.UNSUPPORTED)
        val response = api.roomDestinations()
        when (val failure = enveRoomFailure(response.code())) {
            null -> Unit
            EnveRoomError.MISSING -> throw EnveRoomException(EnveRoomError.UNSUPPORTED)
            else -> throw EnveRoomException(failure)
        }
        enveRoomOptions(response.body() ?: throw EnveRoomException(EnveRoomError.FAILED))
    }

    suspend fun files(connectionId: String, bookId: Int, formats: Set<String>): List<EnveRoomFile> =
        onConnection(connectionId) {
            val response = api.book(bookId)
            when (val failure = enveRoomFailure(response.code())) {
                null -> enveRoomFiles(response.body() ?: throw EnveRoomException(EnveRoomError.FAILED), formats)
                EnveRoomError.MISSING -> emptyList()
                else -> throw EnveRoomException(failure)
            }
        }

    suspend fun send(connectionId: String, deviceId: Int, items: List<EnveRoomItem>): List<EnveRoomReceipt> {
        require(deviceId > 0 && items.size in 1..ENVE_ROOM_ITEM_LIMIT)
        require(items.all { it.bookId > 0 && it.fileId > 0 && it.key.isRequestKey() })
        require(items.distinctBy { it.key }.size == items.size)
        return onConnection(connectionId) {
            val response = api.sendToRoom(
                EnveRoomSendRequest(deviceId, items.map { EnveRoomSendItem(it.key, it.bookId, it.fileId) }),
            )
            enveRoomFailure(response.code())?.let { throw EnveRoomException(it) }
            enveRoomReceipts(response.body() ?: throw EnveRoomException(EnveRoomError.FAILED), items)
        }
    }

    suspend fun requests(connectionId: String, bookId: Int?): EnveRoomRequests = onConnection(connectionId) {
        val response = api.roomRequests(ENVE_ROOM_PAGE_LIMIT, bookId)
        when (val failure = enveRoomFailure(response.code())) {
            null -> Unit
            EnveRoomError.MISSING -> throw EnveRoomException(EnveRoomError.UNSUPPORTED)
            else -> throw EnveRoomException(failure)
        }
        enveRoomRequests(response.body() ?: throw EnveRoomException(EnveRoomError.FAILED), bookId)
    }

    suspend fun cancel(connectionId: String, requestId: Int) {
        val code = onConnection(connectionId) { api.cancelRoomRequest(requestId).code() }
        enveRoomFailure(code)?.let { throw EnveRoomException(it) }
    }

    suspend fun retry(connectionId: String, requestId: Int) {
        val code = onConnection(connectionId) { api.retryRoomRequest(requestId).code() }
        enveRoomFailure(code)?.let { throw EnveRoomException(it) }
    }

    private suspend fun advertised(): Boolean {
        val response = api.features()
        return response.isSuccessful && ENVE_ROOM_DELIVERY_FEATURE in response.body()?.features.orEmpty()
    }

    private suspend fun <T> onConnection(connectionId: String, block: suspend () -> T): T {
        val session = session(connectionId)
        val result = block()
        if (session(connectionId) != session) throw EnveRoomException(EnveRoomError.WRONG_SERVER)
        return result
    }

    private fun session(connectionId: String): EnveRoomSession {
        val connection = endpoints.currentConnection()?.takeIf { it.id == connectionId }
            ?: throw EnveRoomException(EnveRoomError.WRONG_SERVER)
        return enveRoomSession(connection) ?: throw EnveRoomException(EnveRoomError.SIGNED_OUT)
    }
}

internal data class EnveRoomSession(val id: String, val server: String, val username: String)

internal fun enveRoomSession(connection: ProviderConnection): EnveRoomSession? =
    if (connection.enabled && !connection.needsReauth) {
        EnveRoomSession(connection.id, connection.serverUrl.trimEnd('/'), connection.username)
    } else null

internal fun enveRoomFailure(code: Int): EnveRoomError? = when (code) {
    in 200..299 -> null
    401 -> EnveRoomError.SIGNED_OUT
    403 -> EnveRoomError.DENIED
    404, 410 -> EnveRoomError.MISSING
    409 -> EnveRoomError.CONFLICT
    else -> EnveRoomError.FAILED
}

internal fun enveRoomOptions(dto: EnveRoomDestinationsDto): EnveRoomOptions {
    val destinations = dto.items.asSequence()
        .filter { it.id > 0 && it.kind == KOREADER_KIND }
        .mapNotNull { item ->
            item.label.cleaned(LABEL_LIMIT)?.let { EnveRoomDestination(item.id, it, item.active.coerceAtLeast(0)) }
        }
        .distinctBy { it.id }
        .toList()
    return EnveRoomOptions(
        canSend = dto.canSend,
        destinations = destinations,
        itemLimit = dto.limits.items.coerceIn(0, ENVE_ROOM_ITEM_LIMIT),
        formats = dto.limits.formats.mapNotNullTo(mutableSetOf()) { it.formatCode() },
    )
}

internal fun enveRoomFiles(dto: EnveBookDetailDto, formats: Set<String>): List<EnveRoomFile> {
    if (dto.id <= 0) return emptyList()
    return dto.files.asSequence()
        .filter { it.id > 0 && it.role in CONTENT_ROLES }
        .mapNotNull { file ->
            val format = file.format?.formatCode()?.takeIf { it in formats } ?: return@mapNotNull null
            val filename = file.filename?.cleaned(FILENAME_LIMIT)
            val title = dto.title?.cleaned(TITLE_LIMIT) ?: filename ?: return@mapNotNull null
            EnveRoomFile(dto.id, file.id, title, filename, format)
        }
        .distinctBy { it.fileId }
        .toList()
}

internal fun enveRoomReceipts(dto: EnveRoomReceiptsDto, sent: List<EnveRoomItem>): List<EnveRoomReceipt> {
    val keys = sent.mapTo(mutableSetOf()) { it.key }
    return dto.items.asSequence()
        .filter { it.key in keys }
        .mapNotNull { item ->
            val status = EnveRoomReceiptStatus.entries.firstOrNull { it.name.lowercase() == item.status }
                ?: return@mapNotNull null
            EnveRoomReceipt(item.key, status, item.reason?.cleaned(REASON_LIMIT))
        }
        .distinctBy { it.key }
        .toList()
}

internal fun enveRoomRequests(dto: EnveRoomRequestsDto, bookId: Int?): EnveRoomRequests {
    val items = dto.items.asSequence()
        .filter { it.id > 0 && it.bookId > 0 && (bookId == null || it.bookId == bookId) }
        .mapNotNull { item ->
            val state = EnveRoomState.entries.firstOrNull { it.name.lowercase() == item.state }
                ?: return@mapNotNull null
            EnveRoomRequest(
                id = item.id,
                device = item.device?.cleaned(LABEL_LIMIT),
                bookId = item.bookId,
                title = item.title?.cleaned(TITLE_LIMIT),
                filename = item.filename?.cleaned(FILENAME_LIMIT),
                format = item.format.formatCode().orEmpty(),
                state = state,
                reason = item.reason?.cleaned(REASON_LIMIT),
                available = item.available,
            )
        }
        .distinctBy { it.id }
        .take(ENVE_ROOM_PAGE_LIMIT)
        .toList()
    return EnveRoomRequests(items, more = dto.next != null)
}

private fun String.isRequestKey(): Boolean = try {
    UUID.fromString(this).toString() == this
} catch (_: IllegalArgumentException) {
    false
}

private fun String.formatCode(): String? =
    trim().lowercase().takeIf { it.length in 1..FORMAT_LIMIT && it.all(Char::isLetterOrDigit) }

private fun String.cleaned(limit: Int): String? =
    filterNot(Char::isISOControl).trim().take(limit).takeIf(String::isNotEmpty)

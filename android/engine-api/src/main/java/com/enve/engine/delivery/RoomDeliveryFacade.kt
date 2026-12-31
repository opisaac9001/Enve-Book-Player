package com.enve.engine.delivery

import com.enve.core.data.model.Book

enum class RoomDeliveryFailure { UNSUPPORTED, SIGNED_OUT, DENIED, MISSING, CHANGED, WRONG_SERVER, OFFLINE, FAILED }

class RoomDeliveryException(val failure: RoomDeliveryFailure) : Exception(failure.name)

data class RoomDestination(val id: Int, val label: String, val activeRequests: Int)

data class RoomDeliveryFile(
    val bookKey: String,
    val bookId: Int,
    val fileId: Int,
    val title: String,
    val filename: String?,
    val format: String,
)

data class RoomDeliveryOptions(
    val canSend: Boolean,
    val destinations: List<RoomDestination>,
    val files: List<RoomDeliveryFile>,
    val itemLimit: Int,
    val lastDestinationId: Int?,
)

enum class RoomSendStatus { QUEUED, DUPLICATE, REJECTED, UNCONFIRMED }

data class RoomSendResult(val file: RoomDeliveryFile, val status: RoomSendStatus, val reason: String?)

enum class RoomRequestState { PENDING, TRANSFERRING, ACKNOWLEDGED, FAILED, CANCELLED, EXPIRED }

data class RoomRequest(
    val id: Int,
    val destination: String?,
    val title: String?,
    val filename: String?,
    val format: String,
    val state: RoomRequestState,
    val reason: String?,
    val available: Boolean,
) {
    val canCancel: Boolean get() = state == RoomRequestState.PENDING || state == RoomRequestState.TRANSFERRING

    val canRetry: Boolean
        get() = available && state in setOf(RoomRequestState.FAILED, RoomRequestState.CANCELLED, RoomRequestState.EXPIRED)
}

data class RoomInbox(val requests: List<RoomRequest>, val truncated: Boolean)

interface RoomDeliveryFacade {
    suspend fun isAvailable(books: List<Book>): Boolean
    suspend fun options(books: List<Book>): RoomDeliveryOptions
    suspend fun send(books: List<Book>, destinationId: Int, files: List<RoomDeliveryFile>): List<RoomSendResult>
    suspend fun inbox(books: List<Book>, accountWide: Boolean = false): RoomInbox
    suspend fun cancel(books: List<Book>, requestId: Int)
    suspend fun retry(books: List<Book>, requestId: Int)
}

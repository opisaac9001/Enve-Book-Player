package com.enve.app.hearth

import com.enve.app.data.local.RoomDeliveryItem
import com.enve.app.data.local.RoomDeliveryStore
import com.enve.core.data.model.Book
import com.enve.core.data.model.BookSource
import com.enve.core.data.remote.ConnectionScope
import com.enve.engine.delivery.RoomDeliveryException
import com.enve.engine.delivery.RoomDeliveryFacade
import com.enve.engine.delivery.RoomDeliveryFailure
import com.enve.engine.delivery.RoomDeliveryFile
import com.enve.engine.delivery.RoomDeliveryOptions
import com.enve.engine.delivery.RoomDestination
import com.enve.engine.delivery.RoomInbox
import com.enve.engine.delivery.RoomRequest
import com.enve.engine.delivery.RoomRequestState
import com.enve.engine.delivery.RoomSendResult
import com.enve.engine.delivery.RoomSendStatus
import com.enve.envelibrary.delivery.ENVE_ROOM_ITEM_LIMIT
import com.enve.envelibrary.delivery.EnveRoomDelivery
import com.enve.envelibrary.delivery.EnveRoomError
import com.enve.envelibrary.delivery.EnveRoomException
import com.enve.envelibrary.delivery.EnveRoomItem
import com.enve.envelibrary.delivery.EnveRoomReceipt
import com.enve.envelibrary.delivery.EnveRoomReceiptStatus
import com.enve.envelibrary.delivery.EnveRoomRequest
import com.enve.envelibrary.delivery.EnveRoomState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import java.io.IOException
import javax.inject.Inject

class RoomDeliveryFacadeImpl @Inject constructor(
    private val delivery: EnveRoomDelivery,
    private val store: RoomDeliveryStore,
) : RoomDeliveryFacade {
    override suspend fun isAvailable(books: List<Book>): Boolean {
        val source = roomDeliverySource(books) ?: return false
        return try {
            scoped(source.connectionId) { delivery.isAvailable(source.connectionId) }
        } catch (_: RoomDeliveryException) {
            false
        }
    }

    override suspend fun options(books: List<Book>): RoomDeliveryOptions {
        val source = requireSource(books)
        val connectionId = source.connectionId
        return scoped(connectionId) {
            val options = delivery.options(connectionId)
            val files = if (!options.canSend || options.destinations.isEmpty() || options.itemLimit == 0) {
                emptyList()
            } else coroutineScope {
                source.books.entries.chunked(4).flatMap { batch ->
                    batch.map { (bookId, book) ->
                        async {
                            delivery.files(connectionId, bookId, options.formats).map {
                                RoomDeliveryFile(book.uniqueKey, it.bookId, it.fileId, it.title, it.filename, it.format)
                            }
                        }
                    }.awaitAll().flatten()
                }
            }
            RoomDeliveryOptions(
                canSend = options.canSend,
                destinations = options.destinations.map { RoomDestination(it.id, it.label, it.active) },
                files = files,
                itemLimit = options.itemLimit,
                lastDestinationId = store.lastDestination(connectionId)
                    ?.takeIf { last -> options.destinations.any { it.id == last } },
            )
        }
    }

    override suspend fun send(
        books: List<Book>,
        destinationId: Int,
        files: List<RoomDeliveryFile>,
    ): List<RoomSendResult> {
        val source = requireSource(books)
        val connectionId = source.connectionId
        val chosen = files.distinctBy { it.bookId to it.fileId }
        if (chosen.isEmpty() || chosen.size > ENVE_ROOM_ITEM_LIMIT || chosen.any { it.bookId !in source.books }) {
            throw RoomDeliveryException(RoomDeliveryFailure.MISSING)
        }
        val items = chosen.associateWith { RoomDeliveryItem(it.bookId, it.fileId) }
        return scoped(connectionId) {
            val keys = store.requestKeys(connectionId, destinationId, items.values.toList())
            val receipts = delivery.send(
                connectionId,
                destinationId,
                items.values.map { EnveRoomItem(keys.getValue(it), it.bookId, it.fileId) },
            ).associateBy(EnveRoomReceipt::key)
            store.settle(connectionId, destinationId, items.values.filter { keys.getValue(it) in receipts })
            store.rememberDestination(connectionId, destinationId)
            chosen.map { file ->
                val receipt = receipts[keys.getValue(items.getValue(file))]
                RoomSendResult(file, receipt?.status.toSendStatus(), receipt?.reason)
            }
        }
    }

    override suspend fun inbox(books: List<Book>, accountWide: Boolean): RoomInbox {
        val source = requireSource(books)
        val page = scoped(source.connectionId) {
            if (accountWide && !delivery.isAvailable(source.connectionId)) {
                throw RoomDeliveryException(RoomDeliveryFailure.UNSUPPORTED)
            }
            val filter = source.books.keys.singleOrNull()?.takeUnless { accountWide }
            delivery.requests(source.connectionId, filter)
        }
        return RoomInbox(
            requests = page.items.distinctBy { it.id }.sortedByDescending { it.id }.map { it.toRequest() },
            truncated = page.more,
        )
    }

    override suspend fun cancel(books: List<Book>, requestId: Int) {
        val connectionId = requireSource(books).connectionId
        scoped(connectionId) { delivery.cancel(connectionId, requestId) }
    }

    override suspend fun retry(books: List<Book>, requestId: Int) {
        val connectionId = requireSource(books).connectionId
        scoped(connectionId) { delivery.retry(connectionId, requestId) }
    }

    private fun requireSource(books: List<Book>): RoomDeliverySource =
        roomDeliverySource(books) ?: throw RoomDeliveryException(RoomDeliveryFailure.UNSUPPORTED)

    private suspend fun <T> scoped(connectionId: String, block: suspend () -> T): T = try {
        withContext(ConnectionScope.asContextElement(connectionId)) { block() }
    } catch (e: CancellationException) {
        throw e
    } catch (e: RoomDeliveryException) {
        throw e
    } catch (e: EnveRoomException) {
        throw RoomDeliveryException(e.error.toFailure())
    } catch (_: IOException) {
        throw RoomDeliveryException(RoomDeliveryFailure.OFFLINE)
    } catch (_: Exception) {
        throw RoomDeliveryException(RoomDeliveryFailure.FAILED)
    }
}

internal data class RoomDeliverySource(val connectionId: String, val books: Map<Int, Book>)

internal fun roomDeliverySource(books: List<Book>): RoomDeliverySource? {
    val catalog = books.mapNotNull { book ->
        val id = book.id.toIntOrNull()?.takeIf { it > 0 } ?: return@mapNotNull null
        if (book.source == BookSource.ENVE_LIBRARY && !book.connectionId.isNullOrBlank()) id to book else null
    }
    val connectionId = catalog.firstOrNull()?.second?.connectionId ?: return null
    val owned = LinkedHashMap<Int, Book>()
    for ((id, book) in catalog) {
        if (book.connectionId == connectionId && owned.size < ENVE_ROOM_ITEM_LIMIT) owned.putIfAbsent(id, book)
    }
    return RoomDeliverySource(connectionId, owned)
}

internal fun EnveRoomError.toFailure(): RoomDeliveryFailure = when (this) {
    EnveRoomError.UNSUPPORTED -> RoomDeliveryFailure.UNSUPPORTED
    EnveRoomError.SIGNED_OUT -> RoomDeliveryFailure.SIGNED_OUT
    EnveRoomError.DENIED -> RoomDeliveryFailure.DENIED
    EnveRoomError.MISSING -> RoomDeliveryFailure.MISSING
    EnveRoomError.CONFLICT -> RoomDeliveryFailure.CHANGED
    EnveRoomError.WRONG_SERVER -> RoomDeliveryFailure.WRONG_SERVER
    EnveRoomError.FAILED -> RoomDeliveryFailure.FAILED
}

internal fun EnveRoomReceiptStatus?.toSendStatus(): RoomSendStatus = when (this) {
    EnveRoomReceiptStatus.QUEUED -> RoomSendStatus.QUEUED
    EnveRoomReceiptStatus.DUPLICATE -> RoomSendStatus.DUPLICATE
    EnveRoomReceiptStatus.REJECTED -> RoomSendStatus.REJECTED
    null -> RoomSendStatus.UNCONFIRMED
}

internal fun EnveRoomRequest.toRequest(): RoomRequest = RoomRequest(
    id = id,
    destination = device,
    title = title,
    filename = filename,
    format = format,
    state = when (state) {
        EnveRoomState.PENDING -> RoomRequestState.PENDING
        EnveRoomState.TRANSFERRING -> RoomRequestState.TRANSFERRING
        EnveRoomState.ACKNOWLEDGED -> RoomRequestState.ACKNOWLEDGED
        EnveRoomState.FAILED -> RoomRequestState.FAILED
        EnveRoomState.CANCELLED -> RoomRequestState.CANCELLED
        EnveRoomState.EXPIRED -> RoomRequestState.EXPIRED
    },
    reason = reason,
    available = available,
)

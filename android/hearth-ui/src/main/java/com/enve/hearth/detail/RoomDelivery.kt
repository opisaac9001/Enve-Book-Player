package com.enve.hearth.detail

import com.enve.core.data.model.Book
import com.enve.core.data.model.BookSource
import com.enve.engine.delivery.RoomDeliveryException
import com.enve.engine.delivery.RoomDeliveryFacade
import com.enve.engine.delivery.RoomDeliveryFailure
import com.enve.engine.delivery.RoomDeliveryFile
import com.enve.engine.delivery.RoomDeliveryOptions
import com.enve.engine.delivery.RoomInbox
import com.enve.engine.delivery.RoomRequest
import com.enve.engine.delivery.RoomRequestState
import com.enve.engine.delivery.RoomSendResult
import com.enve.engine.delivery.RoomSendStatus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

internal data class RoomFileId(val bookId: Int, val fileId: Int)

internal val RoomDeliveryFile.id: RoomFileId get() = RoomFileId(bookId, fileId)

internal data class RoomDeliveryUiState(
    val sourceKeys: List<String> = emptyList(),
    val loading: Boolean = false,
    val options: RoomDeliveryOptions? = null,
    val inbox: RoomInbox? = null,
    val loadFailure: RoomDeliveryFailure? = null,
    val inboxFailure: RoomDeliveryFailure? = null,
    val destinationId: Int? = null,
    val selected: Set<RoomFileId> = emptySet(),
    val sending: Boolean = false,
    val results: List<RoomSendResult> = emptyList(),
    val sendFailure: RoomDeliveryFailure? = null,
    val acting: Set<Int> = emptySet(),
    val actionFailure: RoomDeliveryFailure? = null,
) {
    val selectedFiles: List<RoomDeliveryFile>
        get() = options?.files.orEmpty().filter { it.id in selected }

    val overLimit: Boolean get() = options != null && selected.size > options.itemLimit

    val canSend: Boolean
        get() = options?.canSend == true && !loading && !sending && !overLimit && selectedFiles.isNotEmpty() &&
            options.destinations.any { it.id == destinationId }
}

internal class RoomDelivery(
    private val facade: RoomDeliveryFacade,
    private val scope: CoroutineScope,
) {
    private val mutableState = MutableStateFlow(RoomDeliveryUiState())
    val state: StateFlow<RoomDeliveryUiState> = mutableState.asStateFlow()
    private var books: List<Book> = emptyList()
    private var loadJob: Job? = null

    private var accountWide = false

    fun open(source: List<Book>, inboxOnly: Boolean = false) {
        accountWide = inboxOnly
        val keys = source.map(Book::uniqueKey)
        val current = mutableState.value
        if (current.sourceKeys == keys && (current.loading || current.sending)) return
        books = source
        if (current.sourceKeys != keys) mutableState.value = RoomDeliveryUiState(sourceKeys = keys)
        refresh()
    }

    fun refresh() {
        val source = books
        if (source.isEmpty() || mutableState.value.sending) return
        loadJob?.cancel()
        mutableState.update { it.copy(loading = true, loadFailure = null, inboxFailure = null, actionFailure = null) }
        loadJob = scope.launch {
            if (accountWide) {
                loadInbox(source)
                mutableState.update { it.copy(loading = false) }
                return@launch
            }
            val options = try {
                facade.options(source)
            } catch (e: RoomDeliveryException) {
                mutableState.update { it.copy(loading = false, options = null, inbox = null, loadFailure = e.failure) }
                return@launch
            }
            mutableState.update { it.withOptions(options) }
            loadInbox(source)
            mutableState.update { it.copy(loading = false) }
        }
    }

    fun chooseDestination(id: Int) {
        mutableState.update { state ->
            if (state.sending || state.options?.destinations?.none { it.id == id } != false) state
            else state.copy(destinationId = id, results = emptyList(), sendFailure = null)
        }
    }

    fun toggle(file: RoomDeliveryFile) {
        mutableState.update { state ->
            if (state.sending) state
            else state.copy(
                selected = if (file.id in state.selected) state.selected - file.id else state.selected + file.id,
                results = emptyList(),
                sendFailure = null,
            )
        }
    }

    fun send() {
        val source = books
        val current = mutableState.value
        val destination = current.destinationId
        if (!current.canSend || destination == null) return
        val files = current.selectedFiles
        mutableState.update { it.copy(sending = true, results = emptyList(), sendFailure = null) }
        scope.launch {
            try {
                val results = facade.send(source, destination, files)
                val settled = results.filter { it.status != RoomSendStatus.UNCONFIRMED }.mapTo(mutableSetOf()) { it.file.id }
                mutableState.update {
                    if (books === source) it.copy(results = results, selected = it.selected - settled) else it
                }
                loadInbox(source)
            } catch (e: RoomDeliveryException) {
                mutableState.update { if (books === source) it.copy(sendFailure = e.failure) else it }
            } finally {
                mutableState.update { if (books === source) it.copy(sending = false) else it }
            }
        }
    }

    fun cancel(request: RoomRequest) = act(request, request.canCancel) { facade.cancel(it, request.id) }

    fun retry(request: RoomRequest) = act(request, request.canRetry) { facade.retry(it, request.id) }

    private fun act(request: RoomRequest, allowed: Boolean, action: suspend (List<Book>) -> Unit) {
        val source = books
        if (!allowed || source.isEmpty() || request.id in mutableState.value.acting) return
        mutableState.update { it.copy(acting = it.acting + request.id, actionFailure = null) }
        scope.launch {
            try {
                action(source)
            } catch (e: RoomDeliveryException) {
                mutableState.update { it.copy(actionFailure = e.failure) }
            } finally {
                mutableState.update { if (books === source) it.copy(acting = it.acting - request.id) else it }
            }
            loadInbox(source)
        }
    }

    private suspend fun loadInbox(source: List<Book>) {
        try {
            val inbox = facade.inbox(source, accountWide)
            mutableState.update { if (books === source) it.copy(inbox = inbox, inboxFailure = null) else it }
        } catch (e: RoomDeliveryException) {
            mutableState.update { if (books === source) it.copy(inboxFailure = e.failure) else it }
        }
    }
}

internal fun roomDeliveryBooks(book: Book, series: List<Book>): List<Book> =
    (listOf(book) + series.filter { it.source == BookSource.ENVE_LIBRARY && it.connectionId == book.connectionId })
        .distinctBy(Book::uniqueKey)

internal fun RoomDeliveryUiState.withOptions(options: RoomDeliveryOptions): RoomDeliveryUiState {
    val offered = options.files.mapTo(mutableSetOf()) { it.id }
    val kept = selected intersect offered
    val primary = options.files.firstOrNull { it.bookKey == sourceKeys.firstOrNull() }
    return copy(
        options = options,
        loadFailure = null,
        destinationId = destinationId?.takeIf { id -> options.destinations.any { it.id == id } }
            ?: options.lastDestinationId
            ?: options.destinations.singleOrNull()?.id,
        selected = if (this.options == null) setOfNotNull(primary?.id) else kept,
    )
}

internal fun roomRequestStatus(request: RoomRequest): String = when (request.state) {
    RoomRequestState.PENDING -> "Waiting on the server. The reader hasn’t collected it yet."
    RoomRequestState.TRANSFERRING -> "The reader started downloading."
    RoomRequestState.ACKNOWLEDGED -> "The reader confirmed the download."
    RoomRequestState.FAILED -> "Failed."
    RoomRequestState.CANCELLED -> "Cancelled."
    RoomRequestState.EXPIRED -> "Expired before the reader collected it."
}

internal fun roomSendStatus(result: RoomSendResult): String = when (result.status) {
    RoomSendStatus.QUEUED -> "Queued on the server. It isn’t on the reader yet."
    RoomSendStatus.DUPLICATE -> "Already requested. Nothing new was queued."
    RoomSendStatus.REJECTED -> "Not accepted" + (roomReason(result.reason)?.let { ": $it" } ?: ".")
    RoomSendStatus.UNCONFIRMED -> "The server didn’t answer for this file. Sending again reuses the same request."
}

internal fun roomReason(reason: String?): String? =
    reason?.replace('_', ' ')?.replace('-', ' ')?.trim()?.takeIf(String::isNotEmpty)
        ?.replaceFirstChar(Char::uppercaseChar)

internal fun roomFailureMessage(failure: RoomDeliveryFailure): String = when (failure) {
    RoomDeliveryFailure.UNSUPPORTED -> "This Enve Library server doesn’t offer Send to reader."
    RoomDeliveryFailure.SIGNED_OUT -> "Sign in to this Enve Library again to send to a reader."
    RoomDeliveryFailure.DENIED -> "Your account isn’t allowed to do this on this server."
    RoomDeliveryFailure.MISSING -> "That file or request is no longer on the server."
    RoomDeliveryFailure.CHANGED -> "That request changed on the server. Refresh to see its current state."
    RoomDeliveryFailure.WRONG_SERVER -> "This library connection changed. Reopen the book and try again."
    RoomDeliveryFailure.OFFLINE -> "Couldn’t reach Enve Library."
    RoomDeliveryFailure.FAILED -> "Enve Library couldn’t complete this."
}

internal fun roomSendFailureMessage(failure: RoomDeliveryFailure): String = when (failure) {
    RoomDeliveryFailure.OFFLINE, RoomDeliveryFailure.FAILED, RoomDeliveryFailure.WRONG_SERVER ->
        roomFailureMessage(failure) + " Nothing is confirmed. Sending again reuses the same request, so it can’t queue twice."
    else -> roomFailureMessage(failure)
}

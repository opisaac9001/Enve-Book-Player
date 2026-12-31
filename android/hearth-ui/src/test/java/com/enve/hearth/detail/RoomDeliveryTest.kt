package com.enve.hearth.detail

import com.enve.core.data.model.Book
import com.enve.core.data.model.BookSource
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
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RoomDeliveryTest {
    private fun book(id: String, connection: String? = "home", source: BookSource = BookSource.ENVE_LIBRARY) =
        Book(id = id, title = "Volume $id", source = source, connectionId = connection)

    private fun file(bookId: Int, fileId: Int, format: String = "epub") =
        RoomDeliveryFile("home:$bookId", bookId, fileId, "Volume $bookId", "volume-$bookId.$format", format)

    private fun request(id: Int, state: RoomRequestState, available: Boolean = true) =
        RoomRequest(id, "Den", "Volume 1", "volume-1.epub", "epub", state, null, available)

    private class Facade(
        var options: RoomDeliveryOptions,
        var inbox: RoomInbox = RoomInbox(emptyList(), false),
    ) : RoomDeliveryFacade {
        val sent = mutableListOf<Pair<Int, List<RoomDeliveryFile>>>()
        val cancelled = mutableListOf<Int>()
        val retried = mutableListOf<Int>()
        var inboxLoads = 0
        var optionsFailure: RoomDeliveryFailure? = null
        var gate: CompletableDeferred<Unit>? = null
        var answer: (List<RoomDeliveryFile>) -> List<RoomSendResult> = { files ->
            files.map { RoomSendResult(it, RoomSendStatus.QUEUED, null) }
        }

        override suspend fun isAvailable(books: List<Book>): Boolean = true

        override suspend fun options(books: List<Book>): RoomDeliveryOptions {
            optionsFailure?.let { throw RoomDeliveryException(it) }
            return options
        }

        override suspend fun send(
            books: List<Book>,
            destinationId: Int,
            files: List<RoomDeliveryFile>,
        ): List<RoomSendResult> {
            sent += destinationId to files
            gate?.await()
            return answer(files)
        }

        override suspend fun inbox(books: List<Book>, accountWide: Boolean): RoomInbox {
            inboxLoads++
            return inbox
        }

        override suspend fun cancel(books: List<Book>, requestId: Int) {
            cancelled += requestId
        }

        override suspend fun retry(books: List<Book>, requestId: Int) {
            retried += requestId
        }
    }

    private val den = RoomDestination(3, "Den", 0)
    private val study = RoomDestination(4, "Study", 1)

    private fun options(
        destinations: List<RoomDestination> = listOf(den),
        files: List<RoomDeliveryFile> = listOf(file(1, 10), file(1, 11, "pdf"), file(2, 20)),
        canSend: Boolean = true,
        itemLimit: Int = 50,
        last: Int? = null,
    ) = RoomDeliveryOptions(canSend, destinations, files, itemLimit, last)

    private fun delivery(facade: Facade) = RoomDelivery(facade, CoroutineScope(Dispatchers.Unconfined))

    @Test
    fun openingSelectsTheOnlyReaderAndTheFirstFileOfTheOpenBook() {
        val facade = Facade(options())
        val delivery = delivery(facade)

        delivery.open(listOf(book("1"), book("2")))

        val state = delivery.state.value
        assertFalse(state.loading)
        assertEquals(3, state.destinationId)
        assertEquals(setOf(RoomFileId(1, 10)), state.selected)
        assertEquals(1, facade.inboxLoads)
        assertTrue(state.canSend)
    }

    @Test
    fun theRememberedReaderWinsAndSeveralReadersNeedAChoice() {
        val remembered = delivery(Facade(options(destinations = listOf(den, study), last = 4)))
        remembered.open(listOf(book("1")))
        assertEquals(4, remembered.state.value.destinationId)

        val undecided = delivery(Facade(options(destinations = listOf(den, study))))
        undecided.open(listOf(book("1")))
        assertNull(undecided.state.value.destinationId)
        assertFalse(undecided.state.value.canSend)
        undecided.chooseDestination(99)
        assertNull(undecided.state.value.destinationId)
        undecided.chooseDestination(3)
        assertTrue(undecided.state.value.canSend)
    }

    @Test
    fun aSecondTapWhileSendingDoesNotSendAgain() {
        val facade = Facade(options())
        val delivery = delivery(facade)
        delivery.open(listOf(book("1"), book("2")))
        delivery.toggle(file(2, 20))
        facade.gate = CompletableDeferred()

        delivery.send()
        delivery.send()
        delivery.toggle(file(1, 11, "pdf"))
        delivery.refresh()

        assertTrue(delivery.state.value.sending)
        assertEquals(1, facade.sent.size)
        assertEquals(3 to listOf(file(1, 10), file(2, 20)), facade.sent.single())

        facade.gate?.complete(Unit)

        val state = delivery.state.value
        assertFalse(state.sending)
        assertEquals(listOf(RoomSendStatus.QUEUED, RoomSendStatus.QUEUED), state.results.map { it.status })
        assertTrue(state.selected.isEmpty())
        assertEquals(2, facade.inboxLoads)
    }

    @Test
    fun anInterruptedSendKeepsTheSelectionForTheSameRequest() {
        val facade = Facade(options())
        val delivery = delivery(facade)
        delivery.open(listOf(book("1")))
        facade.answer = { throw RoomDeliveryException(RoomDeliveryFailure.OFFLINE) }

        delivery.send()

        assertEquals(RoomDeliveryFailure.OFFLINE, delivery.state.value.sendFailure)
        assertEquals(setOf(RoomFileId(1, 10)), delivery.state.value.selected)
        assertTrue(delivery.state.value.canSend)

        facade.answer = { files -> files.map { RoomSendResult(it, RoomSendStatus.DUPLICATE, null) } }
        delivery.send()

        assertNull(delivery.state.value.sendFailure)
        assertEquals(facade.sent[0], facade.sent[1])
        assertEquals(RoomSendStatus.DUPLICATE, delivery.state.value.results.single().status)
    }

    @Test
    fun unansweredFilesStaySelectedWhileAnsweredOnesAreCleared() {
        val facade = Facade(options())
        val delivery = delivery(facade)
        delivery.open(listOf(book("1"), book("2")))
        delivery.toggle(file(2, 20))
        facade.answer = { files ->
            listOf(
                RoomSendResult(files[0], RoomSendStatus.REJECTED, "stale_edition"),
                RoomSendResult(files[1], RoomSendStatus.UNCONFIRMED, null),
            )
        }

        delivery.send()

        assertEquals(setOf(RoomFileId(2, 20)), delivery.state.value.selected)
        assertEquals("Not accepted: Stale edition", roomSendStatus(delivery.state.value.results[0]))
    }

    @Test
    fun sendingNeedsPermissionAReaderAndASelectionWithinTheLimit() {
        val denied = delivery(Facade(options(canSend = false)))
        denied.open(listOf(book("1")))
        assertFalse(denied.state.value.canSend)

        val limited = delivery(Facade(options(itemLimit = 1)))
        limited.open(listOf(book("1"), book("2")))
        limited.toggle(file(2, 20))
        assertTrue(limited.state.value.overLimit)
        assertFalse(limited.state.value.canSend)
        limited.toggle(file(1, 10))
        assertTrue(limited.state.value.canSend)
        limited.toggle(file(2, 20))
        assertFalse(limited.state.value.canSend)
    }

    @Test
    fun aRevokedReaderIsDroppedOnRefresh() {
        val facade = Facade(options(destinations = listOf(den, study)))
        val delivery = delivery(facade)
        delivery.open(listOf(book("1")))
        delivery.chooseDestination(4)
        facade.options = options(destinations = listOf(den), files = listOf(file(1, 11, "pdf")))

        delivery.refresh()

        assertEquals(3, delivery.state.value.destinationId)
        assertTrue(delivery.state.value.selected.isEmpty())
        assertFalse(delivery.state.value.canSend)
    }

    @Test
    fun aFailedLoadCanBeRetriedAndAnotherBookStartsClean() {
        val facade = Facade(options())
        facade.optionsFailure = RoomDeliveryFailure.SIGNED_OUT
        val delivery = delivery(facade)

        delivery.open(listOf(book("1")))
        assertEquals(RoomDeliveryFailure.SIGNED_OUT, delivery.state.value.loadFailure)
        assertNull(delivery.state.value.options)
        assertEquals(0, facade.inboxLoads)

        facade.optionsFailure = null
        delivery.refresh()
        assertNull(delivery.state.value.loadFailure)
        assertEquals(setOf(RoomFileId(1, 10)), delivery.state.value.selected)

        delivery.send()
        delivery.open(listOf(book("2")))
        assertEquals(listOf("home:2"), delivery.state.value.sourceKeys)
        assertTrue(delivery.state.value.results.isEmpty())
        assertEquals(setOf(RoomFileId(2, 20)), delivery.state.value.selected)
    }

    @Test
    fun cancelAndRetryFollowTheRequestStateAndReloadTheList() {
        val facade = Facade(options())
        val delivery = delivery(facade)
        delivery.open(listOf(book("1")))

        delivery.cancel(request(1, RoomRequestState.PENDING))
        delivery.cancel(request(2, RoomRequestState.ACKNOWLEDGED))
        delivery.retry(request(3, RoomRequestState.FAILED))
        delivery.retry(request(4, RoomRequestState.EXPIRED, available = false))
        delivery.retry(request(5, RoomRequestState.TRANSFERRING))

        assertEquals(listOf(1), facade.cancelled)
        assertEquals(listOf(3), facade.retried)
        assertEquals(3, facade.inboxLoads)
        assertTrue(delivery.state.value.acting.isEmpty())
    }

    @Test
    fun seriesVolumesComeFromTheSameEnveLibraryConnection() {
        val open = book("1")
        val volumes = roomDeliveryBooks(
            open,
            listOf(book("2"), book("3", connection = "work"), book("4", source = BookSource.GRIMMORY), book("1")),
        )

        assertEquals(listOf("home:1", "home:2"), volumes.map(Book::uniqueKey))
    }

    @Test
    fun statusTextNeverClaimsMoreThanTheReaderConfirmed() {
        val queued = roomSendStatus(RoomSendResult(file(1, 10), RoomSendStatus.QUEUED, null))
        val pending = roomRequestStatus(request(1, RoomRequestState.PENDING))

        assertTrue(queued.contains("isn’t on the reader yet"))
        assertTrue(pending.contains("hasn’t collected"))
        assertEquals("The reader confirmed the download.", roomRequestStatus(request(1, RoomRequestState.ACKNOWLEDGED)))
        for (state in RoomRequestState.entries) assertFalse(roomRequestStatus(request(1, state)).contains("install", ignoreCase = true))
        assertTrue(roomSendFailureMessage(RoomDeliveryFailure.OFFLINE).contains("reuses the same request"))
        assertNull(roomReason("  "))
        assertEquals("Full disk", roomReason("full_disk"))
    }
}

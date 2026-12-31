package com.enve.app.hearth

import com.enve.core.data.model.Book
import com.enve.core.data.model.BookSource
import com.enve.engine.delivery.RoomDeliveryFailure
import com.enve.engine.delivery.RoomRequestState
import com.enve.engine.delivery.RoomSendStatus
import com.enve.envelibrary.delivery.ENVE_ROOM_ITEM_LIMIT
import com.enve.envelibrary.delivery.EnveRoomError
import com.enve.envelibrary.delivery.EnveRoomReceiptStatus
import com.enve.envelibrary.delivery.EnveRoomRequest
import com.enve.envelibrary.delivery.EnveRoomState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RoomDeliverySourceTest {
    private fun book(id: String, connection: String? = "home", source: BookSource = BookSource.ENVE_LIBRARY) =
        Book(id = id, title = "Book $id", source = source, connectionId = connection)

    @Test
    fun onlySignedCatalogBooksFromOneEnveLibraryConnectionAreUsed() {
        val source = roomDeliverySource(
            listOf(
                book("42"),
                book("43", connection = "work"),
                book("44", source = BookSource.GRIMMORY),
                book("local-file"),
                book("0"),
                book("45"),
                book("42"),
            ),
        )

        assertEquals("home", source?.connectionId)
        assertEquals(listOf(42, 45), source?.books?.keys?.toList())
    }

    @Test
    fun otherSourcesAndUnscopedBooksHaveNoDelivery() {
        assertNull(roomDeliverySource(emptyList()))
        assertNull(roomDeliverySource(listOf(book("42", source = BookSource.GRIMMORY))))
        assertNull(roomDeliverySource(listOf(book("42", connection = null), book("43", connection = " "))))
    }

    @Test
    fun aSeriesIsBoundedByTheContractLimit() {
        val source = roomDeliverySource((1..80).map { book(it.toString()) })

        assertEquals(ENVE_ROOM_ITEM_LIMIT, source?.books?.size)
        assertEquals(1, source?.books?.keys?.first())
    }

    @Test
    fun providerOutcomesKeepTheirMeaning() {
        assertEquals(RoomDeliveryFailure.WRONG_SERVER, EnveRoomError.WRONG_SERVER.toFailure())
        assertEquals(RoomDeliveryFailure.SIGNED_OUT, EnveRoomError.SIGNED_OUT.toFailure())
        assertEquals(RoomDeliveryFailure.CHANGED, EnveRoomError.CONFLICT.toFailure())
        assertEquals(RoomDeliveryFailure.UNSUPPORTED, EnveRoomError.UNSUPPORTED.toFailure())
        assertEquals(RoomSendStatus.DUPLICATE, EnveRoomReceiptStatus.DUPLICATE.toSendStatus())
        assertEquals(RoomSendStatus.UNCONFIRMED, (null as EnveRoomReceiptStatus?).toSendStatus())
    }

    @Test
    fun requestsExposeOnlyTheActionsTheirStateAllows() {
        fun request(state: EnveRoomState, available: Boolean = true) =
            EnveRoomRequest(9, "Den", 42, "Dune", "dune.epub", "epub", state, null, available).toRequest()

        assertEquals(RoomRequestState.ACKNOWLEDGED, request(EnveRoomState.ACKNOWLEDGED).state)
        assertTrue(request(EnveRoomState.PENDING).canCancel)
        assertTrue(request(EnveRoomState.TRANSFERRING).canCancel)
        assertFalse(request(EnveRoomState.PENDING).canRetry)
        assertTrue(request(EnveRoomState.FAILED).canRetry)
        assertTrue(request(EnveRoomState.EXPIRED).canRetry)
        assertTrue(request(EnveRoomState.CANCELLED).canRetry)
        assertFalse(request(EnveRoomState.FAILED, available = false).canRetry)
        assertFalse(request(EnveRoomState.ACKNOWLEDGED).canCancel)
        assertFalse(request(EnveRoomState.ACKNOWLEDGED).canRetry)
    }
}

package com.enve.app.ui.screens.reader

import com.enve.app.data.reader.ReaderPlace
import com.enve.app.ui.screens.ReaderPlaceKeyCommand
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LinkedReadingPlacesTest {
    private fun route(
        command: ReaderPlaceKeyCommand,
        pending: LinkedJump? = null,
        liveActive: Boolean = true,
        following: Boolean = false,
        hasHeldPlace: Boolean = true,
    ) = LinkedPlaceRouting.route(command, pending, liveActive, following, hasHeldPlace)

    @Test
    fun saveAlwaysHoldsThePlace() {
        assertEquals(LinkedPlaceOutcome.Save, route(ReaderPlaceKeyCommand.SAVE_PLACE, liveActive = false, hasHeldPlace = false))
        assertEquals(LinkedPlaceOutcome.Save, route(ReaderPlaceKeyCommand.SAVE_PLACE, pending = LinkedJump.LIVE_AUDIO))
    }

    @Test
    fun returnWithoutLiveSessionAppliesImmediately() {
        assertEquals(LinkedPlaceOutcome.Apply(LinkedJump.HELD_PLACE), route(ReaderPlaceKeyCommand.RETURN_TO_PLACE, liveActive = false))
    }

    @Test
    fun returnDuringLiveSessionPreviewsBeforeApplying() {
        assertEquals(LinkedPlaceOutcome.Preview(LinkedJump.HELD_PLACE), route(ReaderPlaceKeyCommand.RETURN_TO_PLACE))
        assertEquals(
            LinkedPlaceOutcome.Apply(LinkedJump.HELD_PLACE),
            route(ReaderPlaceKeyCommand.RETURN_TO_PLACE, pending = LinkedJump.HELD_PLACE),
        )
        assertEquals(
            LinkedPlaceOutcome.Preview(LinkedJump.HELD_PLACE),
            route(ReaderPlaceKeyCommand.RETURN_TO_PLACE, pending = LinkedJump.LIVE_AUDIO),
        )
    }

    @Test
    fun returnWithoutSavedPlaceIsUnavailable() {
        assertTrue(route(ReaderPlaceKeyCommand.RETURN_TO_PLACE, hasHeldPlace = false) is LinkedPlaceOutcome.Unavailable)
    }

    @Test
    fun catchUpNeedsABrowsingLiveSession() {
        assertTrue(route(ReaderPlaceKeyCommand.CATCH_UP_TO_AUDIO, liveActive = false) is LinkedPlaceOutcome.Unavailable)
        assertTrue(route(ReaderPlaceKeyCommand.CATCH_UP_TO_AUDIO, following = true) is LinkedPlaceOutcome.Unavailable)
        assertEquals(LinkedPlaceOutcome.Preview(LinkedJump.LIVE_AUDIO), route(ReaderPlaceKeyCommand.CATCH_UP_TO_AUDIO, hasHeldPlace = false))
        assertEquals(
            LinkedPlaceOutcome.Apply(LinkedJump.LIVE_AUDIO),
            route(ReaderPlaceKeyCommand.CATCH_UP_TO_AUDIO, pending = LinkedJump.LIVE_AUDIO),
        )
    }

    @Test
    fun confirmAppliesPendingAndCancelDismisses() {
        assertEquals(LinkedPlaceOutcome.Apply(LinkedJump.LIVE_AUDIO), route(ReaderPlaceKeyCommand.CONFIRM, pending = LinkedJump.LIVE_AUDIO))
        assertEquals(LinkedPlaceOutcome.Dismiss, route(ReaderPlaceKeyCommand.CONFIRM))
        assertEquals(LinkedPlaceOutcome.Dismiss, route(ReaderPlaceKeyCommand.CANCEL, pending = LinkedJump.HELD_PLACE))
    }

    @Test
    fun destinationsNameChapterAndEdition() {
        val place = ReaderPlace("{}", 0.42, "Chapter 7", 0L)
        assertEquals(
            LinkedDestination("Chapter 7", "Ebook · your saved place"),
            LinkedPlaceRouting.destination(LinkedJump.HELD_PLACE, place, "Chapter 9"),
        )
        assertEquals(
            LinkedDestination("42%", "Ebook · your saved place"),
            LinkedPlaceRouting.destination(LinkedJump.HELD_PLACE, place.copy(label = " "), ""),
        )
        assertEquals(
            LinkedDestination("Chapter 9", "Audiobook · live narration"),
            LinkedPlaceRouting.destination(LinkedJump.LIVE_AUDIO, place, "Chapter 9"),
        )
        assertEquals("Current narration", LinkedPlaceRouting.destination(LinkedJump.LIVE_AUDIO, null, "").chapter)
    }

    @Test
    fun liveChapterTracksOnlyWhileFollowing() {
        assertEquals("Chapter 2", LinkedPlaceRouting.nextLiveChapter("Chapter 1", liveActive = true, following = true, section = "Chapter 2"))
        assertEquals("Chapter 2", LinkedPlaceRouting.nextLiveChapter("Chapter 2", liveActive = true, following = false, section = "Chapter 8"))
        assertEquals("Chapter 2", LinkedPlaceRouting.nextLiveChapter("Chapter 2", liveActive = true, following = true, section = ""))
        assertEquals("", LinkedPlaceRouting.nextLiveChapter("Chapter 2", liveActive = false, following = true, section = "Chapter 3"))
    }
}

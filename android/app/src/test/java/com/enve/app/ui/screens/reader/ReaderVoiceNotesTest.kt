package com.enve.app.ui.screens.reader

import com.enve.engine.playback.PlaybackTransport
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReaderVoiceNotesTest {
    private val playing = PlaybackTransport(hasMedia = true, isPlaying = true, positionMs = 90_000, durationMs = 600_000, speed = 1f, bookId = "audio")

    @Test
    fun aPlayingAudiobookResumesOnlyWhenTheSameBookIsStillPaused() {
        val hold = ListeningHold.capture(playing, readAlongPlaying = false)

        assertEquals(90_000L, hold.audiobookPositionMs)
        assertTrue(hold.resumeAudiobook(playing.copy(isPlaying = false)))
        assertFalse(hold.resumeAudiobook(playing))
        assertFalse(hold.resumeAudiobook(playing.copy(isPlaying = false, bookId = "other")))
    }

    @Test
    fun aPausedAudiobookStaysPaused() {
        val hold = ListeningHold.capture(playing.copy(isPlaying = false), readAlongPlaying = true)

        assertFalse(hold.resumeAudiobook(playing.copy(isPlaying = false)))
        assertTrue(hold.resumeReadAlong(stillPlaying = false))
        assertFalse(hold.resumeReadAlong(stillPlaying = true))
    }

    @Test
    fun withoutMediaNoTimeIsLinked() {
        val hold = ListeningHold.capture(PlaybackTransport.Empty, readAlongPlaying = false)

        assertNull(hold.audiobookId)
        assertNull(hold.audiobookPositionMs)
        assertFalse(hold.resumeAudiobook(PlaybackTransport.Empty))
    }

    @Test
    fun levelsAndClockAreBounded() {
        assertEquals(0f, VoiceNoteFormat.level(-5), 0f)
        assertEquals(1f, VoiceNoteFormat.level(40_000), 0f)
        assertEquals(0.5f, VoiceNoteFormat.level(32_767 / 4), 0.01f)
        assertEquals("0:00", VoiceNoteFormat.clock(-1))
        assertEquals("1:05", VoiceNoteFormat.clock(65_400))
        assertEquals("1:01:01", VoiceNoteFormat.clock(3_661_000))
    }

    @Test
    fun paletteSitsAboveTheSelectionWhenItFits() {
        val y = SelectionPalettePlacement.y(500, 560, 100, 2000, 60, 60, 12, 28)

        assertEquals(388, y)
    }

    @Test
    fun paletteMovesBelowRatherThanCoveringTheSentence() {
        val y = SelectionPalettePlacement.y(120, 180, 100, 2000, 60, 60, 12, 28)

        assertEquals(208, y)
        assertTrue(y >= 180)
    }

    @Test
    fun paletteUsesTheRoomierSideWhenNeitherFits() {
        assertEquals(60, SelectionPalettePlacement.y(100, 1950, 100, 2000, 60, 60, 12, 28))
        assertEquals(1840, SelectionPalettePlacement.y(80, 1900, 100, 2000, 60, 60, 12, 28))
    }
}

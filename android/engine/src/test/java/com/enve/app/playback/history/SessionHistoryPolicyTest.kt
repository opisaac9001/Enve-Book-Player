package com.enve.app.playback.history

import com.enve.app.playback.resolveCheckpointPositionMs
import com.enve.engine.sessionhistory.SessionHistoryKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SessionHistoryPolicyTest {
    private fun mark(
        id: String,
        positionMs: Long,
        recordedAtMs: Long,
        bookKey: String = "conn-a:book-1",
        profileId: String = "owner",
    ) = SessionHistoryMark(id, profileId, bookKey, bookKey.substringAfter(':'), SessionHistoryKind.SEEK, positionMs, recordedAtMs)

    @Test
    fun rapidSeeksOnSameBookContinueOneScrub() {
        val previous = SeekEvent("conn-a:book-1", 10_000L)
        assertTrue(SessionHistoryPolicy.continuesScrub(previous, "conn-a:book-1", 12_000L))
        assertFalse(SessionHistoryPolicy.continuesScrub(previous, "conn-a:book-1", 10_000L + SessionHistoryPolicy.SCRUB_WINDOW_MS))
        assertFalse(SessionHistoryPolicy.continuesScrub(previous, "conn-b:book-1", 12_000L))
        assertFalse(SessionHistoryPolicy.continuesScrub(null, "conn-a:book-1", 12_000L))
    }

    @Test
    fun repeatedLoopPositionIsDuplicateOnlyForSameProfileAndBook() {
        val existing = listOf(mark("a", 60_000L, 1_000L))
        assertTrue(SessionHistoryPolicy.isDuplicate(existing, mark("b", 61_500L, 20_000L)))
        assertFalse(SessionHistoryPolicy.isDuplicate(existing, mark("c", 64_000L, 20_000L)))
        assertFalse(SessionHistoryPolicy.isDuplicate(existing, mark("d", 60_000L, 20_000L, bookKey = "conn-b:book-1")))
        assertFalse(SessionHistoryPolicy.isDuplicate(existing, mark("e", 60_000L, 20_000L, profileId = "child")))
        assertFalse(
            SessionHistoryPolicy.isDuplicate(existing, mark("f", 60_000L, 1_000L + SessionHistoryPolicy.DUPLICATE_WINDOW_MS + 1)),
        )
    }

    @Test
    fun appendBoundsEachBookWithoutTouchingOthers() {
        val other = mark("other", 5_000L, 0L, bookKey = "conn-b:book-2")
        val full = listOf(other) + (0 until SessionHistoryPolicy.MAX_MARKS_PER_BOOK).map { mark("m$it", it * 10_000L, it.toLong()) }

        val updated = SessionHistoryPolicy.append(full, mark("new", 9_999_000L, 9_999L))

        assertEquals(SessionHistoryPolicy.MAX_MARKS_PER_BOOK, updated.count { it.bookKey == "conn-a:book-1" })
        assertFalse(updated.any { it.id == "m0" })
        assertTrue(updated.any { it.id == "other" })
        assertEquals("new", updated.last().id)
        assertEquals(full.single { it.id == "m1" }, updated.single { it.id == "m1" })
    }

    @Test
    fun appendCapsTotalMarks() {
        val many = (0 until SessionHistoryPolicy.MAX_MARKS).map { mark("m$it", 0L, it.toLong(), bookKey = "conn:book-$it") }
        val updated = SessionHistoryPolicy.append(many, mark("new", 0L, 1L, bookKey = "conn:fresh"))
        assertEquals(SessionHistoryPolicy.MAX_MARKS, updated.size)
        assertEquals("m1", updated.first().id)
    }

    @Test
    fun playingBookKeyRequiresMatchingBook() {
        assertEquals("conn-a:book-1", playingBookKey("book-1", "conn-a:book-1"))
        assertNull(playingBookKey("book-2", "conn-a:book-1"))
        assertNull(playingBookKey(null, "conn-a:book-1"))
        assertNull(playingBookKey("book-1", null))
    }

    @Test
    fun multiTrackHistoryPositionIsWholeBookAndUnknownWhenTrackLengthsAreMissing() {
        assertEquals(
            1_800_000L + 900_000L + 15_000L,
            resolveCheckpointPositionMs(15_000L, currentIndex = 2, itemCount = 3, trackDurationsMs = listOf(1_800_000L, 900_000L, 600_000L)),
        )
        assertNull(resolveCheckpointPositionMs(15_000L, currentIndex = 2, itemCount = 3, trackDurationsMs = listOf(1_800_000L, 0L, 600_000L)))
        assertEquals(42_000L, resolveCheckpointPositionMs(42_000L, currentIndex = 0, itemCount = 1, trackDurationsMs = emptyList()))
    }
}

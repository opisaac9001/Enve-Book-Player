package com.enve.hearth.player

import com.enve.core.data.model.AudiobookBookmark
import com.enve.engine.playback.AudiobookClip
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayerTimelinePolicyTest {
    private val bookmarks = listOf(
        AudiobookBookmark(id = "plain", bookId = "b", position = 10, title = "Opening"),
        AudiobookBookmark(id = "noted", bookId = "b", position = 50, title = "Mark", note = "  Great line "),
        AudiobookBookmark(id = "clipped", bookId = "b", position = 100, title = "Duel"),
        AudiobookBookmark(id = "ghost", bookId = "b", position = 70, title = "Remote", isRemotePlaceholder = true),
    )
    private val clips = listOf(
        AudiobookClip(bookmarkId = "clipped", bookKey = "book", startMs = 95_000, endMs = 110_000, createdAtMs = 0),
    )

    @Test
    fun landmarksSeparateCategoriesForCurrentBookOnly() {
        val marks = PlayerTimelinePolicy.landmarks(
            "book",
            bookmarks,
            clips,
            "book",
            listOf(BookPosition("book", 200_000), BookPosition("other", 300_000)),
            listOf(StopPoint("own-150000", 150_000, "Pause here")),
        )
        assertEquals(
            listOf(LandmarkKind.BOOKMARK, LandmarkKind.NOTE, LandmarkKind.CLIP, LandmarkKind.STOP, LandmarkKind.SLEEP),
            marks.map { it.kind },
        )
        assertEquals("Great line", marks[1].label)
        assertEquals("Duel", marks[2].label)
        assertEquals(110_000L, marks[2].endMs)
        assertTrue(marks.none { it.startMs == 300_000L })
    }

    @Test
    fun clipsFromAnotherBookAreIgnored() {
        val marks = PlayerTimelinePolicy.landmarks("book", bookmarks, clips, "other", emptyList(), emptyList())
        assertTrue(marks.none { it.kind == LandmarkKind.CLIP })
        assertEquals(LandmarkKind.BOOKMARK, marks.first { it.id == "clipped" }.kind)
        assertTrue(PlayerTimelinePolicy.landmarks(null, bookmarks, clips, "book", emptyList(), emptyList()).isEmpty())
    }

    @Test
    fun crowdedRibbonCollapsesLowerPriorityCategories() {
        val marks = listOf(
            mark(LandmarkKind.BOOKMARK, 100_000),
            mark(LandmarkKind.SLEEP, 100_500),
            mark(LandmarkKind.NOTE, 101_000),
            mark(LandmarkKind.CLIP, 400_000),
        )
        val result = PlayerTimelinePolicy.visible(marks, emptySet(), 0, 1_000_000, 5_000)
        assertEquals(setOf(LandmarkKind.SLEEP, LandmarkKind.NOTE), result.collapsed)
        assertEquals(listOf(LandmarkKind.BOOKMARK, LandmarkKind.CLIP), result.shown.map { it.kind })
    }

    @Test
    fun stopPointsOutrankOtherLandmarksWhenCrowded() {
        val marks = listOf(mark(LandmarkKind.STOP, 100_000), mark(LandmarkKind.BOOKMARK, 100_400))
        val result = PlayerTimelinePolicy.visible(marks, emptySet(), 0, 1_000_000, 5_000)
        assertEquals(setOf(LandmarkKind.BOOKMARK), result.collapsed)
        assertEquals(listOf(LandmarkKind.STOP), result.shown.map { it.kind })
    }

    @Test
    fun sameCategoryCollisionsNeverHideEverything() {
        val marks = listOf(mark(LandmarkKind.BOOKMARK, 100_000), mark(LandmarkKind.BOOKMARK, 100_200))
        val result = PlayerTimelinePolicy.visible(marks, emptySet(), 0, 1_000_000, 5_000)
        assertTrue(result.collapsed.isEmpty())
        assertEquals(2, result.shown.size)
    }

    @Test
    fun hiddenAndOutOfSpanLandmarksAreDropped() {
        val marks = listOf(
            mark(LandmarkKind.NOTE, 20_000),
            mark(LandmarkKind.BOOKMARK, 5_000),
            TimelineLandmark(LandmarkKind.CLIP, "c", 55_000, 65_000, "clip"),
            mark(LandmarkKind.SLEEP, 200_000),
        )
        val result = PlayerTimelinePolicy.visible(marks, setOf(LandmarkKind.NOTE), 60_000, 100_000, 1_000)
        assertEquals(listOf("c"), result.shown.map { it.id })
    }

    @Test
    fun landmarkStepsAreDirectionAware() {
        val marks = listOf(mark(LandmarkKind.BOOKMARK, 10_000), mark(LandmarkKind.NOTE, 30_000), mark(LandmarkKind.SLEEP, 60_000))
        assertEquals(60_000L, PlayerTimelinePolicy.nextLandmark(marks, 30_500)?.startMs)
        assertEquals(10_000L, PlayerTimelinePolicy.previousLandmark(marks, 30_500)?.startMs)
        assertEquals(30_000L, PlayerTimelinePolicy.previousLandmark(marks, 40_000)?.startMs)
        assertNull(PlayerTimelinePolicy.nextLandmark(marks, 60_000))
    }

    @Test
    fun largeJumpsHoldOriginalPlaceOnce() {
        assertNull(PlayerTimelinePolicy.holdBeforeJump(null, "book", 100_000, 105_000))
        val held = PlayerTimelinePolicy.holdBeforeJump(null, "book", 100_000, 400_000)
        assertEquals(BookPosition("book", 100_000), held)
        assertEquals(held, PlayerTimelinePolicy.holdBeforeJump(held, "book", 400_000, 900_000))
        assertEquals(
            BookPosition("book", 400_000),
            PlayerTimelinePolicy.holdBeforeJump(BookPosition("other", 5), "book", 400_000, 900_000),
        )
    }

    @Test
    fun returnChoicesNeedSameBookAndDistance() {
        val held = BookPosition("book", 100_000)
        assertEquals(ReturnChoices(100_000, 300_000), PlayerTimelinePolicy.returnChoices(held, "book", 300_000))
        assertNull(PlayerTimelinePolicy.returnChoices(held, "book", 105_000))
        assertNull(PlayerTimelinePolicy.returnChoices(held, "other", 300_000))
        assertNull(PlayerTimelinePolicy.returnChoices(null, "book", 300_000))
    }

    private fun mark(kind: LandmarkKind, atMs: Long) = TimelineLandmark(kind, "${kind.name}-$atMs", atMs, atMs, kind.singular)
}

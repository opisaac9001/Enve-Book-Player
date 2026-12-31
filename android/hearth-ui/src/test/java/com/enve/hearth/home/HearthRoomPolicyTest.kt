package com.enve.hearth.home

import com.enve.core.data.model.AppMediaType
import com.enve.core.data.model.Book
import com.enve.core.data.model.BookSource
import com.enve.core.data.model.HistorySession
import com.enve.engine.room.RoomDesign
import com.enve.engine.room.RoomFocus
import com.enve.engine.room.RoomLighting
import com.enve.engine.room.RoomMaterial
import com.enve.engine.room.RoomObject
import com.enve.engine.room.RoomPlacement
import com.enve.engine.room.RoomRow
import com.enve.engine.room.RoomSeason
import com.enve.engine.room.RoomShelves
import com.enve.engine.room.RoomSide
import java.time.LocalDate
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HearthRoomPolicyTest {
    private val minute = 60_000L
    private val start = 1_700_000_000_000L

    private fun session(id: String, fromMinute: Long, toMinute: Long, media: AppMediaType = AppMediaType.EBOOK) = HistorySession(
        id = id,
        bookId = "b",
        bookKey = "local:b",
        source = BookSource.LOCAL,
        mediaType = media,
        startTimeMs = start + fromMinute * minute,
        endTimeMs = start + toMinute * minute,
        activeDurationSeconds = (toMinute - fromMinute) * 60,
    )

    @Test
    fun automaticSeasonFollowsTheCalendarAndExplicitChoicesWin() {
        assertEquals(RoomSeason.SPRING, HearthRoomPolicy.season(RoomSeason.AUTOMATIC, LocalDate.of(2026, 4, 2)))
        assertEquals(RoomSeason.WINTER, HearthRoomPolicy.season(RoomSeason.AUTOMATIC, LocalDate.of(2026, 12, 31)))
        assertEquals(RoomSeason.SUMMER, HearthRoomPolicy.season(RoomSeason.SUMMER, LocalDate.of(2026, 12, 31)))
        assertEquals(RoomSeason.OFF, HearthRoomPolicy.season(RoomSeason.OFF, LocalDate.of(2026, 7, 1)))
    }

    @Test
    fun lightingCyclesThroughEveryOption() {
        val seen = generateSequence(RoomLighting.WARM, HearthRoomPolicy::nextLighting).take(RoomLighting.entries.size + 1).toList()
        assertEquals(RoomLighting.entries.toSet(), seen.toSet())
        assertEquals(RoomLighting.WARM, seen.last())
    }

    @Test
    fun placingOnAFullEndSwapsTheFirstOccupantBack() {
        val design = RoomDesign()
        val moved = HearthRoomPolicy.place(design, RoomObject.STACK, RoomRow.DESK, RoomSide.LEFT)
        assertEquals(RoomPlacement(RoomRow.DESK, RoomSide.LEFT), moved.placementOf(RoomObject.STACK))
        assertEquals(RoomPlacement(RoomRow.DESK, RoomSide.RIGHT), moved.placementOf(RoomObject.LAMP))
        assertEquals(ROOM_END_CAPACITY, HearthRoomPolicy.objectsAt(moved, RoomRow.DESK, RoomSide.LEFT).size)
    }

    @Test
    fun placementNeverMovesTheEnvelope() {
        val design = RoomDesign()
        assertEquals(design, HearthRoomPolicy.place(design, RoomObject.ENVELOPE, RoomRow.DESK, RoomSide.LEFT))
        val cleared = HearthRoomPolicy.clear(design)
        assertTrue(HearthRoomPolicy.visibleObjects(cleared).isEmpty())
        assertEquals(design.placementOf(RoomObject.ENVELOPE), cleared.placementOf(RoomObject.ENVELOPE))
        assertEquals(RoomRow.FINISHED, cleared.placementOf(RoomObject.PLANT).row)
    }

    @Test
    fun keyboardNudgesStayOnTheShelves() {
        val design = RoomDesign()
        val up = HearthRoomPolicy.nudge(design, RoomObject.LAMP, -1, null)
        assertEquals(design, up)
        val down = HearthRoomPolicy.nudge(design, RoomObject.LAMP, 1, RoomSide.RIGHT)
        assertEquals(RoomPlacement(RoomRow.ARRIVALS, RoomSide.RIGHT), down.placementOf(RoomObject.LAMP))
        val away = HearthRoomPolicy.nudge(down, RoomObject.LAMP, 0, RoomSide.HIDDEN)
        assertEquals(RoomPlacement(RoomRow.ARRIVALS, RoomSide.HIDDEN), away.placementOf(RoomObject.LAMP))
    }

    @Test
    fun resetAndConflictMergesPreserveWebOnlyFields() {
        val account = RoomDesign(
            shelves = RoomShelves.GLASS,
            ornament = "hourglass",
            furniture = "minimal",
            architecture = "abbey",
            featured = listOf(3, 8),
            placement = RoomDesign.DefaultPlacement + (RoomObject.ENVELOPE to RoomPlacement(RoomRow.FINISHED, RoomSide.RIGHT)),
        )
        val reset = HearthRoomPolicy.reset(account)
        assertEquals(RoomShelves.WALNUT, reset.shelves)
        assertEquals("hourglass", reset.ornament)
        assertEquals(listOf(3, 8), reset.featured)
        assertEquals(RoomPlacement(RoomRow.FINISHED, RoomSide.RIGHT), reset.placementOf(RoomObject.ENVELOPE))

        val mine = RoomDesign(material = RoomMaterial.LEATHER)
        val merged = mine.keepingAccountFields(account)
        assertEquals(RoomMaterial.LEATHER, merged.material)
        assertEquals(RoomShelves.WALNUT, merged.shelves)
        assertEquals("abbey", merged.architecture)
        assertEquals("minimal", merged.furniture)
        assertEquals(account.placementOf(RoomObject.ENVELOPE), merged.placementOf(RoomObject.ENVELOPE))
    }

    @Test
    fun narrowRoomsCollapseObjectsIntoDeskTools() {
        val design = RoomDesign()
        val narrow = HearthRoomPolicy.layout(design, ROOM_NARROW_WIDTH_DP - 1)
        assertTrue(narrow.ends.values.all { it.isEmpty() })
        assertEquals(HearthRoomPolicy.visibleObjects(design), narrow.tools)

        val medium = HearthRoomPolicy.layout(design, ROOM_NARROW_WIDTH_DP)
        assertEquals(listOf(RoomObject.LAMP), medium.at(RoomRow.DESK, RoomSide.LEFT))
        assertEquals(listOf(RoomObject.HOURGLASS), medium.tools)

        val roomy = HearthRoomPolicy.layout(design, ROOM_ROOMY_WIDTH_DP)
        assertEquals(listOf(RoomObject.LAMP, RoomObject.HOURGLASS), roomy.at(RoomRow.DESK, RoomSide.LEFT))
        assertTrue(roomy.tools.isEmpty())

        val listeningOnly = HearthRoomPolicy.layout(design, ROOM_ROOMY_WIDTH_DP, RoomPlaceableObjects - RoomObject.QUOTE)
        assertFalse(RoomObject.QUOTE in listeningOnly.ends.values.flatten() + listeningOnly.tools)
    }

    @Test
    fun focusTimerPausesResumesAndFinishesOnItsOwnClock() {
        val running = RoomFocusPolicy.start(25, start)
        assertEquals(RoomFocusPhase.RUNNING, RoomFocusPolicy.phase(running, start + 10 * minute))
        assertEquals(15 * minute, RoomFocusPolicy.remainingMs(running, start + 10 * minute))

        val paused = RoomFocusPolicy.pause(running, start + 10 * minute)
        assertEquals(RoomFocusPhase.PAUSED, RoomFocusPolicy.phase(paused, start + 40 * minute))
        assertEquals(15 * minute, RoomFocusPolicy.remainingMs(paused, start + 40 * minute))

        val resumed = RoomFocusPolicy.resume(paused, start + 40 * minute)
        assertEquals(RoomFocusPhase.FINISHED, RoomFocusPolicy.phase(resumed, start + 55 * minute))
        val settled = RoomFocusPolicy.settle(resumed, start + 90 * minute)
        assertTrue(settled.finished)
        assertNull(settled.runningSinceMs)
        assertEquals(start + 55 * minute, settled.windows.last().endMs)
        assertEquals(RoomFocus(minutes = 25), RoomFocusPolicy.reset(settled))
    }

    @Test
    fun focusTimerCreditsOnlyRealSessionTimeInsideItsWindows() {
        val timer = RoomFocusPolicy.stop(
            RoomFocusPolicy.resume(RoomFocusPolicy.pause(RoomFocusPolicy.start(60, start), start + 10 * minute), start + 20 * minute),
            start + 40 * minute,
        )
        val now = start + 120 * minute
        assertEquals(0L, RoomFocusPolicy.creditedSeconds(timer, emptyList(), now))
        val sessions = listOf(
            session("before", -30, -5),
            session("read", 5, 25),
            session("listen", 22, 30, AppMediaType.AUDIOBOOK),
            session("podcast", 30, 40, AppMediaType.PODCAST),
            session("after", 50, 70),
        )
        assertEquals(15 * 60L, RoomFocusPolicy.creditedSeconds(timer, sessions, now))
        assertEquals(RoomFocusPhase.IDLE, RoomFocusPolicy.phase(RoomFocus(), now))
        assertEquals(RoomFocus(), RoomFocusPolicy.stop(RoomFocus(), now))
    }

    @Test
    fun trophiesCoverFinishSeriesListeningAndGoalMilestones() {
        val books = listOf(
            Book(id = "1", title = "One", mediaType = AppMediaType.EBOOK, isFinished = true, seriesName = "Saga"),
            Book(id = "2", title = "Two", mediaType = AppMediaType.EBOOK, isFinished = true, seriesName = "Saga"),
            Book(id = "3", title = "Three", mediaType = AppMediaType.EBOOK, isFinished = true, seriesName = "Open"),
            Book(id = "4", title = "Four", mediaType = AppMediaType.EBOOK, seriesName = "Open"),
        )
        val listening = listOf(session("long", 0, 11 * 60, AppMediaType.AUDIOBOOK))
        val earned = RoomTrophyPolicy.earned(books, listening, goalStreak = 8, zone = ZoneOffset.UTC)
        val keys = earned.map { it.key }
        assertTrue("finished-1" in keys)
        assertTrue("series:saga" in keys)
        assertFalse("series:open" in keys)
        assertTrue("listening-10" in keys)
        assertTrue("goal-streak-7" in keys)
        assertFalse("goal-streak-30" in keys)
        assertEquals(RoomTrophyKind.entries.toSet(), earned.map { it.kind }.toSet())
        assertEquals("series:saga", RoomTrophyPolicy.selected(earned, "series:saga")?.key)
        assertNull(RoomTrophyPolicy.selected(earned, "series:open"))
        assertTrue(RoomTrophyPolicy.earned(emptyList(), emptyList(), goalStreak = 0, zone = ZoneOffset.UTC).isEmpty())
    }
}

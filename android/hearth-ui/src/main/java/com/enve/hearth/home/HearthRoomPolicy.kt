package com.enve.hearth.home

import com.enve.core.data.model.AppMediaType
import com.enve.core.data.model.Book
import com.enve.core.data.model.HistorySession
import com.enve.engine.room.RoomDesign
import com.enve.engine.room.RoomFocus
import com.enve.engine.room.RoomFocusWindow
import com.enve.engine.room.RoomLighting
import com.enve.engine.room.RoomObject
import com.enve.engine.room.RoomPlacement
import com.enve.engine.room.RoomRow
import com.enve.engine.room.RoomSeason
import com.enve.engine.room.RoomSide
import com.enve.hearth.journal.JournalAchievementPolicy
import com.enve.hearth.journal.ReadingHistory
import java.time.LocalDate
import java.time.Month
import java.time.ZoneId

internal const val ROOM_END_CAPACITY = 2
internal const val ROOM_NARROW_WIDTH_DP = 340
internal const val ROOM_ROOMY_WIDTH_DP = 480

internal val RoomPlaceableObjects: List<RoomObject> = RoomObject.entries - RoomObject.ENVELOPE

internal data class RoomLayout(
    val ends: Map<RoomPlacement, List<RoomObject>>,
    val tools: List<RoomObject>,
) {
    fun at(row: RoomRow, side: RoomSide): List<RoomObject> = ends[RoomPlacement(row, side)].orEmpty()
}

internal object HearthRoomPolicy {

    fun season(choice: RoomSeason, day: LocalDate): RoomSeason = when (choice) {
        RoomSeason.AUTOMATIC -> when (day.month) {
            Month.MARCH, Month.APRIL, Month.MAY -> RoomSeason.SPRING
            Month.JUNE, Month.JULY, Month.AUGUST -> RoomSeason.SUMMER
            Month.SEPTEMBER, Month.OCTOBER, Month.NOVEMBER -> RoomSeason.AUTUMN
            else -> RoomSeason.WINTER
        }
        else -> choice
    }

    fun nextLighting(current: RoomLighting): RoomLighting =
        RoomLighting.entries[(current.ordinal + 1) % RoomLighting.entries.size]

    fun objectsAt(design: RoomDesign, row: RoomRow, side: RoomSide): List<RoomObject> =
        RoomPlaceableObjects.filter { design.placementOf(it) == RoomPlacement(row, side) }

    fun visibleObjects(design: RoomDesign): List<RoomObject> =
        RoomPlaceableObjects.filter { design.placementOf(it).side != RoomSide.HIDDEN }

    fun layout(design: RoomDesign, widthDp: Int, available: List<RoomObject> = RoomPlaceableObjects): RoomLayout {
        val perEnd = when {
            widthDp < ROOM_NARROW_WIDTH_DP -> 0
            widthDp < ROOM_ROOMY_WIDTH_DP -> 1
            else -> ROOM_END_CAPACITY
        }
        val ends = RoomRow.entries.flatMap { row ->
            listOf(RoomSide.LEFT, RoomSide.RIGHT).map { side ->
                RoomPlacement(row, side) to objectsAt(design, row, side).filter { it in available }.take(perEnd)
            }
        }.toMap()
        val shelved = ends.values.flatten().toSet()
        return RoomLayout(ends, visibleObjects(design).filter { it in available && it !in shelved })
    }

    fun place(design: RoomDesign, target: RoomObject, row: RoomRow, side: RoomSide): RoomDesign {
        if (target !in RoomPlaceableObjects) return design
        val from = design.placementOf(target)
        val to = RoomPlacement(row, side)
        if (from == to) return design
        val moved = design.placement + (target to to)
        if (side == RoomSide.HIDDEN) return design.copy(placement = moved)
        val occupants = objectsAt(design, row, side).filter { it != target }
        if (occupants.size < ROOM_END_CAPACITY) return design.copy(placement = moved)
        return design.copy(placement = moved + (occupants.first() to from))
    }

    fun nudge(design: RoomDesign, target: RoomObject, rows: Int, side: RoomSide?): RoomDesign {
        val from = design.placementOf(target)
        val row = RoomRow.entries[(from.row.ordinal + rows).coerceIn(0, RoomRow.entries.lastIndex)]
        val nextSide = side ?: from.side
        return place(design, target, row, nextSide)
    }

    fun clear(design: RoomDesign): RoomDesign = design.copy(
        placement = design.placement + RoomPlaceableObjects.associateWith {
            RoomPlacement(design.placementOf(it).row, RoomSide.HIDDEN)
        },
    )

    fun reset(design: RoomDesign): RoomDesign = RoomDesign().keepingAccountFields(design)

    fun describe(placement: RoomPlacement): String =
        if (placement.side == RoomSide.HIDDEN) "Put away" else "${placement.row.label} shelf, ${placement.side.label.lowercase()} end"
}

internal enum class RoomFocusPhase { IDLE, RUNNING, PAUSED, FINISHED }

internal object RoomFocusPolicy {

    fun targetMs(focus: RoomFocus): Long = focus.minutes * 60_000L

    fun elapsedMs(focus: RoomFocus, nowMs: Long): Long {
        val closed = focus.windows.sumOf { it.endMs - it.startMs }
        val open = focus.runningSinceMs?.let { (nowMs - it).coerceAtLeast(0L) } ?: 0L
        return (closed + open).coerceAtMost(targetMs(focus))
    }

    fun remainingMs(focus: RoomFocus, nowMs: Long): Long = targetMs(focus) - elapsedMs(focus, nowMs)

    fun phase(focus: RoomFocus, nowMs: Long): RoomFocusPhase = when {
        focus.finished -> RoomFocusPhase.FINISHED
        focus.runningSinceMs != null ->
            if (remainingMs(focus, nowMs) <= 0L) RoomFocusPhase.FINISHED else RoomFocusPhase.RUNNING
        focus.windows.isNotEmpty() -> RoomFocusPhase.PAUSED
        else -> RoomFocusPhase.IDLE
    }

    fun start(minutes: Int, nowMs: Long): RoomFocus =
        RoomFocus(minutes = minutes.coerceIn(RoomFocus.MIN_MINUTES, RoomFocus.MAX_MINUTES), runningSinceMs = nowMs)

    fun pause(focus: RoomFocus, nowMs: Long): RoomFocus =
        if (phase(focus, nowMs) == RoomFocusPhase.RUNNING) close(focus, nowMs) else settle(focus, nowMs)

    fun resume(focus: RoomFocus, nowMs: Long): RoomFocus =
        if (phase(focus, nowMs) == RoomFocusPhase.PAUSED) focus.copy(runningSinceMs = nowMs) else focus

    fun stop(focus: RoomFocus, nowMs: Long): RoomFocus = when (phase(focus, nowMs)) {
        RoomFocusPhase.IDLE -> focus
        else -> close(focus, nowMs).copy(finished = true)
    }

    fun settle(focus: RoomFocus, nowMs: Long): RoomFocus =
        if (!focus.finished && focus.runningSinceMs != null && remainingMs(focus, nowMs) <= 0L) {
            close(focus, nowMs).copy(finished = true)
        } else {
            focus
        }

    fun reset(focus: RoomFocus): RoomFocus = RoomFocus(minutes = focus.minutes)

    fun creditedSeconds(focus: RoomFocus, sessions: List<HistorySession>, nowMs: Long): Long {
        val windows = close(focus, nowMs).windows
        if (windows.isEmpty()) return 0L
        val spans = merged(
            ReadingHistory.validSessions(sessions, nowMs)
                .filter { it.mediaType != AppMediaType.PODCAST }
                .map { (it.endTimeMs - it.activeDurationSeconds * 1_000L) to it.endTimeMs },
        )
        val creditedMs = windows.sumOf { window ->
            spans.sumOf { (from, to) -> (minOf(to, window.endMs) - maxOf(from, window.startMs)).coerceAtLeast(0L) }
        }
        return creditedMs / 1_000L
    }

    private fun close(focus: RoomFocus, nowMs: Long): RoomFocus {
        val start = focus.runningSinceMs ?: return focus
        val closed = focus.windows.sumOf { it.endMs - it.startMs }
        val end = minOf(nowMs, start + (targetMs(focus) - closed).coerceAtLeast(0L))
        val windows = if (end > start) focus.windows + RoomFocusWindow(start, end) else focus.windows
        return focus.copy(runningSinceMs = null, windows = windows)
    }

    private fun merged(spans: List<Pair<Long, Long>>): List<Pair<Long, Long>> {
        val result = ArrayList<Pair<Long, Long>>()
        for ((from, to) in spans.filter { it.second > it.first }.sortedBy { it.first }) {
            val last = result.lastOrNull()
            if (last != null && from <= last.second) {
                if (to > last.second) result[result.lastIndex] = last.first to to
            } else {
                result.add(from to to)
            }
        }
        return result
    }
}

internal enum class RoomTrophyKind(val label: String) {
    FINISH("Finishes"),
    SERIES("Series"),
    LISTENING("Listening"),
    GOAL("Goals"),
}

internal data class RoomTrophy(
    val key: String,
    val kind: RoomTrophyKind,
    val title: String,
    val detail: String,
)

internal object RoomTrophyPolicy {
    private val LISTENING_HOURS = listOf(10L, 50L, 200L)
    private val GOAL_STREAKS = listOf(3, 7, 30, 100)

    fun earned(
        books: List<Book>,
        sessions: List<HistorySession>,
        goalStreak: Int,
        zone: ZoneId = ZoneId.systemDefault(),
    ): List<RoomTrophy> {
        val journal = JournalAchievementPolicy.achievements(books, sessions, zone).topEarned.mapNotNull { achievement ->
            val kind = when (achievement.key.substringBefore('-')) {
                "finished", "ebooks" -> RoomTrophyKind.FINISH
                "audiobooks" -> RoomTrophyKind.LISTENING
                else -> return@mapNotNull null
            }
            RoomTrophy(achievement.key, kind, achievement.name, achievement.description)
        }
        val listenedHours = sessions.distinctBy(HistorySession::id)
            .filter { it.mediaType == AppMediaType.AUDIOBOOK && it.activeDurationSeconds > 0L }
            .sumOf(HistorySession::activeDurationSeconds) / 3_600L
        val listening = LISTENING_HOURS.filter { listenedHours >= it }.sortedDescending().map {
            RoomTrophy("listening-$it", RoomTrophyKind.LISTENING, "$it hours listened", "Spend $it hours with audiobooks")
        }
        val series = books.distinctBy(Book::uniqueKey)
            .filter { !it.seriesName.isNullOrBlank() }
            .groupBy { it.seriesName.orEmpty().trim() }
            .filter { (_, volumes) -> volumes.size >= 2 && volumes.all(Book::isFinished) }
            .map { (name, volumes) ->
                RoomTrophy("series:${name.lowercase()}", RoomTrophyKind.SERIES, name, "Finished all ${volumes.size} books on your shelves")
            }
            .sortedBy { it.title }
        val goals = GOAL_STREAKS.filter { goalStreak >= it }.sortedDescending().map {
            RoomTrophy("goal-streak-$it", RoomTrophyKind.GOAL, "$it-day goal streak", "Meet your reading goal $it days running")
        }
        return (journal + listening + series + goals).distinctBy(RoomTrophy::key).sortedBy { it.kind.ordinal }
    }

    fun selected(trophies: List<RoomTrophy>, key: String?): RoomTrophy? = trophies.firstOrNull { it.key == key }
}

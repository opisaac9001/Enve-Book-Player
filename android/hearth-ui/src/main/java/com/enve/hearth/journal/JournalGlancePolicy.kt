package com.enve.hearth.journal

import com.enve.core.data.local.ReadingGoalMedia
import com.enve.core.data.local.ReadingGoalPeriod
import com.enve.core.data.local.ReadingGoalTimeline
import com.enve.core.data.model.HistorySession
import java.time.LocalDate
import java.time.ZoneId

data class JournalGoalGlance(
    val day: LocalDate,
    val title: String,
    val detail: String,
    val fraction: Float,
    val complete: Boolean,
    val streak: Int,
)

object JournalGlancePolicy {
    const val PASSAGE_LENGTH = 220

    fun goal(timeline: ReadingGoalTimeline, sessions: List<HistorySession>, nowMs: Long, zone: ZoneId): JournalGoalGlance? {
        val goal = timeline.goal
        if (!goal.enabled) return null
        val progress = ReadingGoalPolicy.progress(goal, sessions, nowMs, zone, timeline.changes, timeline.rules)
        val cadence = when (goal.period) {
            ReadingGoalPeriod.DAILY -> "Today"
            ReadingGoalPeriod.WEEKLY -> "This week"
            ReadingGoalPeriod.MONTHLY -> "This month"
        }
        val activity = when (goal.media) {
            ReadingGoalMedia.READING -> "reading"
            ReadingGoalMedia.LISTENING -> "listening"
            ReadingGoalMedia.BOTH -> "reading and listening"
        }
        val detail = when {
            !progress.scheduledToday -> "Rest day"
            progress.complete -> "Goal met · ${ReadingRecapFormat.duration(progress.progressSeconds)}"
            else -> "${progress.readMinutes} of ${goal.targetMinutes} min"
        }
        return JournalGoalGlance(
            day = progress.day,
            title = "$cadence's $activity",
            detail = detail,
            fraction = (progress.fraction * 100).toInt() / 100f,
            complete = progress.complete,
            streak = progress.streak,
        )
    }

    fun passageText(passage: DailyPassage): String {
        val text = passage.text.replace(Regex("\\s+"), " ")
        return if (text.length > PASSAGE_LENGTH) text.take(PASSAGE_LENGTH).trimEnd() + "…" else text
    }

    fun passageAttribution(passage: DailyPassage): String = listOfNotNull(
        passage.book.title.takeIf(String::isNotBlank),
        passage.book.author?.takeIf(String::isNotBlank),
    ).joinToString(" · ")
}

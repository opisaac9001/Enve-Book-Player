package com.enve.app.widgets

import android.content.Context
import androidx.glance.appwidget.updateAll
import com.enve.app.profiles.ActiveProfileRuntime
import com.enve.core.data.local.DailyPassagePreferences
import com.enve.core.data.local.DailyPassageSource
import com.enve.core.data.local.ReadingGoalTimeline
import com.enve.core.data.model.Book
import com.enve.core.data.model.HistorySession
import com.enve.core.data.model.ReaderAnnotation
import com.enve.hearth.journal.DailyPassage
import com.enve.hearth.journal.DailyPassagePolicy
import com.enve.hearth.journal.JournalGlancePolicy
import com.enve.hearth.journal.JournalGoalGlance
import com.enve.hearth.journal.JournalPassageSources
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
internal data class WidgetGoalGlance(
    val title: String,
    val detail: String,
    val fraction: Float,
    val complete: Boolean,
    val streak: Int,
)

@Serializable
internal data class WidgetPassageGlance(val text: String, val attribution: String)

@Serializable
internal data class WidgetJournalSnapshot(
    val profileId: String? = null,
    val generation: Long = 0L,
    val day: String? = null,
    val goal: WidgetGoalGlance? = null,
    val passage: WidgetPassageGlance? = null,
) {
    fun visibleFor(profileId: String?, today: LocalDate): Boolean =
        profileId != null && this.profileId == profileId && day == today.toString()
}

internal data class WidgetJournalInputs(
    val timeline: ReadingGoalTimeline? = null,
    val sessions: List<HistorySession> = emptyList(),
    val entries: List<Pair<Book, List<ReaderAnnotation>>> = emptyList(),
    val preferences: DailyPassagePreferences = DailyPassagePreferences(),
)

internal fun widgetPassageSource(source: DailyPassageSource): DailyPassageSource =
    if (source == DailyPassageSource.ON_THIS_DAY) source else DailyPassageSource.HIGHLIGHTS

internal fun buildWidgetJournal(
    demand: WidgetDemand,
    inputs: WidgetJournalInputs,
    nowMs: Long,
    zone: ZoneId,
): WidgetJournalSnapshot {
    val day = Instant.ofEpochMilli(nowMs).atZone(zone).toLocalDate()
    val goal = inputs.timeline?.takeIf { demand.needsGoal }?.let { JournalGlancePolicy.goal(it, inputs.sessions, nowMs, zone) }
    val passage = if (demand.needsHighlight) {
        DailyPassagePolicy.select(
            inputs.preferences.copy(source = widgetPassageSource(inputs.preferences.source)),
            day,
            zone,
            inputs.entries,
        )
    } else {
        null
    }
    return WidgetJournalSnapshot(
        day = day.toString(),
        goal = goal?.let(::goalGlance),
        passage = passage?.let(::passageGlance),
    )
}

private fun goalGlance(goal: JournalGoalGlance) =
    WidgetGoalGlance(goal.title, goal.detail, goal.fraction, goal.complete, goal.streak)

private fun passageGlance(passage: DailyPassage) =
    WidgetPassageGlance(JournalGlancePolicy.passageText(passage), JournalGlancePolicy.passageAttribution(passage))

internal object WidgetJournalStore {
    const val PREFS = "enve_widget_journal"
    private const val SNAPSHOT = "snapshot"
    private val json = Json { ignoreUnknownKeys = true }

    fun save(context: Context, snapshot: WidgetJournalSnapshot) {
        if (snapshot.profileId != null && !widgetProfileIsActive(context, snapshot.profileId, snapshot.generation, strict = true)) return
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(SNAPSHOT, json.encodeToString(WidgetJournalSnapshot.serializer(), snapshot))
            .apply()
    }

    fun load(context: Context): WidgetJournalSnapshot {
        val stored = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(SNAPSHOT, null)
            ?.let { runCatching { json.decodeFromString(WidgetJournalSnapshot.serializer(), it) }.getOrNull() }
            ?: return WidgetJournalSnapshot()
        return stored.takeIf { widgetProfileIsActive(context, it.profileId, it.generation, strict = false) }
            ?: WidgetJournalSnapshot()
    }
}

internal class WidgetJournalPublication(private val context: Context) {
    fun clear() {
        WidgetJournalStore.save(context, WidgetJournalSnapshot())
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    suspend fun run(runtime: ActiveProfileRuntime) {
        val component = runtime.component
        val goals = component.readingGoalStore()
        widgetSnapshots(context, WidgetConfigStore.PREFS) { WidgetConfigStore.demand(context, runtime.profileId) }
            .map { WidgetDemand(shelves = it.shelves.filter { shelf -> shelf.content != ShelfWidgetContent.BOOKS }) }
            .distinctUntilChanged { old, new -> old.needsGoal == new.needsGoal && old.needsHighlight == new.needsHighlight }
            .flatMapLatest { demand ->
                if (!demand.needsGoal && !demand.needsHighlight) {
                    flowOf(WidgetJournalSnapshot())
                } else {
                    val goal = if (demand.needsGoal) {
                        combine(
                            goals.timeline,
                            component.library().historySessions,
                            component.preferencesFacade().readingEnabled,
                        ) { timeline, sessions, enabled -> if (enabled) timeline to sessions else null }
                    } else {
                        flowOf<Pair<ReadingGoalTimeline, List<HistorySession>>?>(null)
                    }
                    val entries = if (demand.needsHighlight) {
                        JournalPassageSources.entries(component.library(), component.annotations())
                    } else {
                        flowOf(emptyList<Pair<Book, List<ReaderAnnotation>>>())
                    }
                    combine(goal, entries, goals.dailyPassage, localDays()) { goalInputs, passages, preferences, zone ->
                        buildWidgetJournal(
                            demand,
                            WidgetJournalInputs(goalInputs?.first, goalInputs?.second.orEmpty(), passages, preferences),
                            System.currentTimeMillis(),
                            zone,
                        )
                    }
                }
            }
            .map { it.copy(profileId = runtime.profileId, generation = runtime.generation) }
            .distinctUntilChanged()
            .flowOn(Dispatchers.Default)
            .collect { snapshot ->
                WidgetJournalStore.save(context, snapshot)
                ShelfWidget().updateAll(context)
            }
    }

    private fun localDays(): Flow<ZoneId> = flow<Pair<ZoneId, LocalDate>> {
        while (true) {
            val zone = ZoneId.systemDefault()
            val now = ZonedDateTime.now(zone)
            emit(zone to now.toLocalDate())
            val midnight = now.toLocalDate().plusDays(1).atStartOfDay(zone)
            delay(Duration.between(now, midnight).toMillis().coerceIn(MIN_CLOCK_DELAY_MS, MAX_CLOCK_DELAY_MS))
        }
    }.distinctUntilChanged().map { it.first }

    private companion object {
        const val MIN_CLOCK_DELAY_MS = 1_000L
        const val MAX_CLOCK_DELAY_MS = 15 * 60_000L
    }
}

package com.enve.core.data.local

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import java.time.DayOfWeek
import java.time.LocalDate
import java.util.UUID
import kotlinx.coroutines.flow.onStart
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

enum class ReadingGoalPeriod { DAILY, WEEKLY, MONTHLY }

enum class ReadingGoalMedia { READING, LISTENING, BOTH }

data class DailyReadingGoal(
    val enabled: Boolean = false,
    val minutes: Int = DEFAULT_MINUTES,
    val period: ReadingGoalPeriod = ReadingGoalPeriod.DAILY,
    val weeklyMinutes: Int = DEFAULT_WEEKLY_MINUTES,
    val monthlyMinutes: Int = DEFAULT_MONTHLY_MINUTES,
    val weekdays: Set<DayOfWeek> = DayOfWeek.entries.toSet(),
    val media: ReadingGoalMedia = ReadingGoalMedia.READING,
) {
    val seconds: Long get() = minutes * 60L

    val targetMinutes: Int
        get() = when (period) {
            ReadingGoalPeriod.DAILY -> minutes
            ReadingGoalPeriod.WEEKLY -> weeklyMinutes
            ReadingGoalPeriod.MONTHLY -> monthlyMinutes
        }

    companion object {
        const val MIN_MINUTES = 1
        const val MAX_MINUTES = 240
        const val DEFAULT_MINUTES = 20
        const val MIN_WEEKLY_MINUTES = 10
        const val MAX_WEEKLY_MINUTES = 1_680
        const val DEFAULT_WEEKLY_MINUTES = 140
        const val MIN_MONTHLY_MINUTES = 30
        const val MAX_MONTHLY_MINUTES = 7_200
        const val DEFAULT_MONTHLY_MINUTES = 600
    }
}

data class ReadingGoalRule(val weekdays: Set<DayOfWeek>, val media: ReadingGoalMedia)

data class ReadingGoalReminder(
    val enabled: Boolean = false,
    val minuteOfDay: Int = DEFAULT_MINUTE_OF_DAY,
    val pausedThrough: LocalDate? = null,
) {
    fun pausedOn(day: LocalDate): Boolean = pausedThrough != null && !day.isAfter(pausedThrough)

    companion object {
        const val DEFAULT_MINUTE_OF_DAY = 19 * 60
        const val MINUTES_PER_DAY = 24 * 60
    }
}

data class FinishedBookReflection(val rating: Int? = null, val note: String = "") {
    val isEmpty: Boolean get() = rating == null && note.isBlank()

    companion object {
        const val MAX_RATING = 5
        const val MAX_NOTE_LENGTH = 4_000
    }
}

enum class DailyPassageSource { QUOTES, HIGHLIGHTS, ON_THIS_DAY }

data class DailyPassagePreferences(
    val source: DailyPassageSource = DailyPassageSource.QUOTES,
    val seed: String = "",
    val dismissedDay: LocalDate? = null,
    val excludedPassageIds: Set<String> = emptySet(),
    val excludedBookKeys: Set<String> = emptySet(),
) {
    fun dismissedOn(day: LocalDate): Boolean = dismissedDay == day
}

data class ReadingGoalTimeline(
    val goal: DailyReadingGoal,
    val changes: Map<LocalDate, Int>,
    val rules: Map<LocalDate, ReadingGoalRule> = emptyMap(),
    val reminder: ReadingGoalReminder = ReadingGoalReminder(),
)

@Singleton
class ReadingGoalStore(private val dataStore: DataStore<Preferences>) {
    @Inject
    constructor(@ApplicationContext context: Context) : this(context.enveDataStore)

    val timeline: Flow<ReadingGoalTimeline> = dataStore.data
        .onStart {
            dataStore.edit { preferences ->
                if (preferences[ENABLED] == true && preferences[CHANGES] == null) {
                    val minutes = preferences[MINUTES] ?: DailyReadingGoal.DEFAULT_MINUTES
                    preferences[CHANGES] = setOf(LocalDate.now().toString() + ":" + minutes)
                }
            }
        }
        .map { preferences ->
            val goal = DailyReadingGoal(
                enabled = preferences[ENABLED] == true,
                minutes = (preferences[MINUTES] ?: DailyReadingGoal.DEFAULT_MINUTES)
                    .coerceIn(DailyReadingGoal.MIN_MINUTES, DailyReadingGoal.MAX_MINUTES),
                period = ReadingGoalPeriod.entries.firstOrNull { it.name == preferences[PERIOD] }
                    ?: ReadingGoalPeriod.DAILY,
                weeklyMinutes = (preferences[WEEKLY_MINUTES] ?: DailyReadingGoal.DEFAULT_WEEKLY_MINUTES)
                    .coerceIn(DailyReadingGoal.MIN_WEEKLY_MINUTES, DailyReadingGoal.MAX_WEEKLY_MINUTES),
                monthlyMinutes = (preferences[MONTHLY_MINUTES] ?: DailyReadingGoal.DEFAULT_MONTHLY_MINUTES)
                    .coerceIn(DailyReadingGoal.MIN_MONTHLY_MINUTES, DailyReadingGoal.MAX_MONTHLY_MINUTES),
                weekdays = weekdays(preferences[WEEKDAYS] ?: ALL_WEEKDAYS),
                media = media(preferences[MEDIA]),
            )
            val changes = preferences[CHANGES].orEmpty().associate {
                LocalDate.parse(it.substringBefore(':')) to it.substringAfter(':').toInt()
            }
            val rules = preferences[RULES].orEmpty().associate {
                val (day, mask, mediaName) = it.split(':')
                LocalDate.parse(day) to ReadingGoalRule(weekdays(mask.toInt()), media(mediaName))
            }
            val reminder = ReadingGoalReminder(
                enabled = preferences[REMINDER_ENABLED] == true,
                minuteOfDay = (preferences[REMINDER_MINUTE] ?: ReadingGoalReminder.DEFAULT_MINUTE_OF_DAY)
                    .coerceIn(0, ReadingGoalReminder.MINUTES_PER_DAY - 1),
                pausedThrough = preferences[REMINDER_PAUSED_THROUGH]?.let(LocalDate::parse),
            )
            ReadingGoalTimeline(goal, changes, rules, reminder)
        }
        .distinctUntilChanged()

    val goal = timeline.map { it.goal }.distinctUntilChanged()

    val dailyPassage: Flow<DailyPassagePreferences> = dataStore.data
        .onStart {
            dataStore.edit { preferences ->
                if (preferences[PASSAGE_SEED] == null) preferences[PASSAGE_SEED] = UUID.randomUUID().toString()
            }
        }
        .map { preferences ->
            DailyPassagePreferences(
                source = DailyPassageSource.entries.firstOrNull { it.name == preferences[PASSAGE_SOURCE] }
                    ?: DailyPassageSource.QUOTES,
                seed = preferences[PASSAGE_SEED].orEmpty(),
                dismissedDay = preferences[PASSAGE_DISMISSED_DAY]?.let { runCatching { LocalDate.parse(it) }.getOrNull() },
                excludedPassageIds = preferences[PASSAGE_EXCLUDED_IDS].orEmpty(),
                excludedBookKeys = preferences[PASSAGE_EXCLUDED_BOOKS].orEmpty(),
            )
        }
        .distinctUntilChanged()

    suspend fun saveDailyPassageSource(source: DailyPassageSource) {
        dataStore.edit { preferences ->
            preferences[PASSAGE_SOURCE] = source.name
            preferences.remove(PASSAGE_DISMISSED_DAY)
        }
    }

    suspend fun dismissDailyPassage(day: LocalDate) {
        dataStore.edit { it[PASSAGE_DISMISSED_DAY] = day.toString() }
    }

    suspend fun excludeDailyPassage(passageId: String) {
        require(passageId.isNotBlank())
        dataStore.edit { it[PASSAGE_EXCLUDED_IDS] = it[PASSAGE_EXCLUDED_IDS].orEmpty() + passageId }
    }

    suspend fun excludeDailyPassageBook(bookKey: String) {
        require(bookKey.isNotBlank())
        dataStore.edit { it[PASSAGE_EXCLUDED_BOOKS] = it[PASSAGE_EXCLUDED_BOOKS].orEmpty() + bookKey }
    }

    suspend fun restoreDailyPassages() {
        dataStore.edit { preferences ->
            preferences.remove(PASSAGE_EXCLUDED_IDS)
            preferences.remove(PASSAGE_EXCLUDED_BOOKS)
            preferences.remove(PASSAGE_DISMISSED_DAY)
        }
    }

    fun reflection(bookKey: String): Flow<FinishedBookReflection> = dataStore.data
        .map { preferences ->
            FinishedBookReflection(
                rating = preferences[ratingKey(bookKey)]?.takeIf { it in 1..FinishedBookReflection.MAX_RATING },
                note = preferences[noteKey(bookKey)].orEmpty(),
            )
        }
        .distinctUntilChanged()

    suspend fun saveReflection(bookKey: String, reflection: FinishedBookReflection) {
        require(reflection.rating == null || reflection.rating in 1..FinishedBookReflection.MAX_RATING)
        require(reflection.note.length <= FinishedBookReflection.MAX_NOTE_LENGTH)
        dataStore.edit { preferences ->
            val rating = ratingKey(bookKey)
            val note = noteKey(bookKey)
            if (reflection.rating == null) preferences.remove(rating) else preferences[rating] = reflection.rating
            if (reflection.note.isBlank()) preferences.remove(note) else preferences[note] = reflection.note.trim()
        }
    }

    suspend fun saveReminder(enabled: Boolean, minuteOfDay: Int) {
        require(minuteOfDay in 0 until ReadingGoalReminder.MINUTES_PER_DAY)
        dataStore.edit { preferences ->
            preferences[REMINDER_ENABLED] = enabled
            preferences[REMINDER_MINUTE] = minuteOfDay
        }
    }

    suspend fun pauseReminders(through: LocalDate) {
        dataStore.edit { it[REMINDER_PAUSED_THROUGH] = through.toString() }
    }

    suspend fun resumeReminders() {
        dataStore.edit { it.remove(REMINDER_PAUSED_THROUGH) }
    }

    suspend fun save(minutes: Int, day: LocalDate = LocalDate.now()) {
        require(minutes in DailyReadingGoal.MIN_MINUTES..DailyReadingGoal.MAX_MINUTES)
        dataStore.edit { preferences ->
            preferences[CHANGES] = changed(preferences[CHANGES], day, minutes.toString())
            preferences[ENABLED] = true
            preferences[MINUTES] = minutes
            preferences[PERIOD] = ReadingGoalPeriod.DAILY.name
        }
    }

    suspend fun save(goal: DailyReadingGoal, day: LocalDate = LocalDate.now()) {
        require(goal.minutes in DailyReadingGoal.MIN_MINUTES..DailyReadingGoal.MAX_MINUTES)
        require(goal.weeklyMinutes in DailyReadingGoal.MIN_WEEKLY_MINUTES..DailyReadingGoal.MAX_WEEKLY_MINUTES)
        require(goal.monthlyMinutes in DailyReadingGoal.MIN_MONTHLY_MINUTES..DailyReadingGoal.MAX_MONTHLY_MINUTES)
        require(goal.weekdays.isNotEmpty())
        val weekdayMask = mask(goal.weekdays)
        dataStore.edit { preferences ->
            val dailyMinutes = if (goal.period == ReadingGoalPeriod.DAILY) goal.minutes else 0
            preferences[CHANGES] = changed(preferences[CHANGES], day, dailyMinutes.toString())
            preferences[RULES] = changed(preferences[RULES], day, "$weekdayMask:${goal.media.name}")
            preferences[ENABLED] = true
            preferences[MINUTES] = goal.minutes
            preferences[PERIOD] = goal.period.name
            preferences[WEEKLY_MINUTES] = goal.weeklyMinutes
            preferences[MONTHLY_MINUTES] = goal.monthlyMinutes
            preferences[WEEKDAYS] = weekdayMask
            preferences[MEDIA] = goal.media.name
        }
    }

    suspend fun disable(day: LocalDate = LocalDate.now()) {
        dataStore.edit { preferences ->
            preferences[CHANGES] = changed(preferences[CHANGES], day, "0")
            preferences[ENABLED] = false
        }
    }

    private fun changed(entries: Set<String>?, day: LocalDate, value: String): Set<String> {
        val prefix = day.toString() + ":"
        return entries.orEmpty().filterNot { it.startsWith(prefix) }.toSet() + (prefix + value)
    }

    private fun mask(days: Set<DayOfWeek>): Int = days.fold(0) { mask, day -> mask or (1 shl (day.value - 1)) }

    private fun weekdays(mask: Int): Set<DayOfWeek> =
        DayOfWeek.entries.filter { mask and (1 shl (it.value - 1)) != 0 }.toSet().ifEmpty { DayOfWeek.entries.toSet() }

    private fun media(value: String?): ReadingGoalMedia =
        ReadingGoalMedia.entries.firstOrNull { it.name == value } ?: ReadingGoalMedia.READING

    private fun ratingKey(bookKey: String) = intPreferencesKey("enve.finished.rating.$bookKey")

    private fun noteKey(bookKey: String) = stringPreferencesKey("enve.finished.note.$bookKey")

    private companion object {
        val PASSAGE_SOURCE = stringPreferencesKey("enve.dailyPassage.source")
        val PASSAGE_SEED = stringPreferencesKey("enve.dailyPassage.seed")
        val PASSAGE_DISMISSED_DAY = stringPreferencesKey("enve.dailyPassage.dismissedDay")
        val PASSAGE_EXCLUDED_IDS = stringSetPreferencesKey("enve.dailyPassage.excludedPassages")
        val PASSAGE_EXCLUDED_BOOKS = stringSetPreferencesKey("enve.dailyPassage.excludedBooks")
        val REMINDER_ENABLED =booleanPreferencesKey("enve.readingGoal.reminderEnabled")
        val REMINDER_MINUTE = intPreferencesKey("enve.readingGoal.reminderMinute")
        val REMINDER_PAUSED_THROUGH = stringPreferencesKey("enve.readingGoal.reminderPausedThrough")
        const val ALL_WEEKDAYS = 0b111_1111
        val CHANGES = stringSetPreferencesKey("enve.readingGoal.changes")
        val RULES = stringSetPreferencesKey("enve.readingGoal.ruleChanges")
        val ENABLED = booleanPreferencesKey("enve.readingGoal.enabled")
        val MINUTES = intPreferencesKey("enve.readingGoal.dailyMinutes")
        val PERIOD = stringPreferencesKey("enve.readingGoal.period")
        val WEEKLY_MINUTES = intPreferencesKey("enve.readingGoal.weeklyMinutes")
        val MONTHLY_MINUTES = intPreferencesKey("enve.readingGoal.monthlyMinutes")
        val WEEKDAYS = intPreferencesKey("enve.readingGoal.weekdays")
        val MEDIA = stringPreferencesKey("enve.readingGoal.media")
    }
}

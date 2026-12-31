package com.enve.core.data.local

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.time.DayOfWeek
import java.time.LocalDate

class ReadingGoalStoreTest {
    @Test
    fun goalIsOptionalAndDefaultsToTwentyMinutes() = runBlocking {
        val directory = Files.createTempDirectory("reading-goal-default").toFile()
        val job = SupervisorJob()
        try {
            val store = ReadingGoalStore(dataStore(job, directory.resolve("settings.preferences_pb")))
            assertEquals(DailyReadingGoal(enabled = false, minutes = 20), store.goal.first())
        } finally {
            job.cancelAndJoin()
            directory.deleteRecursively()
        }
    }

    @Test
    fun savedGoalSurvivesReopeningAndDisableKeepsMinutes() = runBlocking {
        val directory = Files.createTempDirectory("reading-goal-persist").toFile()
        val file = directory.resolve("settings.preferences_pb")
        var job = SupervisorJob()
        try {
            var store = ReadingGoalStore(dataStore(job, file))
            store.save(45)
            job.cancelAndJoin()

            job = SupervisorJob()
            store = ReadingGoalStore(dataStore(job, file))
            assertEquals(DailyReadingGoal(enabled = true, minutes = 45), store.goal.first())

            store.disable()
            assertEquals(DailyReadingGoal(enabled = false, minutes = 45), store.goal.first())

            store.save(240)
            assertEquals(DailyReadingGoal(enabled = true, minutes = 240), store.goal.first())
        } finally {
            job.cancelAndJoin()
            directory.deleteRecursively()
        }
    }

    @Test
    fun rejectsMinutesOutsideTheSupportedRange() = runBlocking {
        val directory = Files.createTempDirectory("reading-goal-range").toFile()
        val job = SupervisorJob()
        try {
            val store = ReadingGoalStore(dataStore(job, directory.resolve("settings.preferences_pb")))
            assertThrows(IllegalArgumentException::class.java) { runBlocking { store.save(0) } }
            assertThrows(IllegalArgumentException::class.java) { runBlocking { store.save(241) } }
            store.save(1)
            assertEquals(DailyReadingGoal(enabled = true, minutes = 1), store.goal.first())
        } finally {
            job.cancelAndJoin()
            directory.deleteRecursively()
        }
    }

    @Test
    fun clampsCorruptStoredMinutes() = runBlocking {
        val directory = Files.createTempDirectory("reading-goal-corrupt").toFile()
        val job = SupervisorJob()
        try {
            val dataStore = dataStore(job, directory.resolve("settings.preferences_pb"))
            val store = ReadingGoalStore(dataStore)
            store.save(30)
            dataStore.edit { it[intPreferencesKey("enve.readingGoal.dailyMinutes")] = 900 }
            assertEquals(DailyReadingGoal(enabled = true, minutes = 240), store.goal.first())
            dataStore.edit { it[intPreferencesKey("enve.readingGoal.dailyMinutes")] = -5 }
            assertEquals(DailyReadingGoal(enabled = true, minutes = 1), store.goal.first())
        } finally {
            job.cancelAndJoin()
            directory.deleteRecursively()
        }
    }

    @Test
    fun profilesWithSeparatePreferenceFilesKeepSeparateGoals() = runBlocking {
        val directory = Files.createTempDirectory("reading-goal-profiles").toFile()
        val job = SupervisorJob()
        try {
            val adult = ReadingGoalStore(dataStore(job, directory.resolve("adult.preferences_pb")))
            val child = ReadingGoalStore(dataStore(job, directory.resolve("child.preferences_pb")))
            adult.save(60)
            assertEquals(DailyReadingGoal(enabled = true, minutes = 60), adult.goal.first())
            assertEquals(DailyReadingGoal(), child.goal.first())

            child.save(10)
            adult.disable()
            assertEquals(DailyReadingGoal(enabled = false, minutes = 60), adult.goal.first())
            assertEquals(DailyReadingGoal(enabled = true, minutes = 10), child.goal.first())
        } finally {
            job.cancelAndJoin()
            directory.deleteRecursively()
        }
    }

    @Test
    fun timelineKeepsOnlyTheLastSettingForEachDay() = runBlocking {
        val directory = Files.createTempDirectory("reading-goal-history").toFile()
        val job = SupervisorJob()
        try {
            val settings = dataStore(job, directory.resolve("settings.preferences_pb"))
            val store = ReadingGoalStore(settings)
            val start = LocalDate.of(2026, 12, 5)
            store.save(10, start)
            store.save(30, start.plusDays(2))
            store.save(20, start.plusDays(2))
            store.disable(start.plusDays(3))
            val changes = ReadingGoalStore(settings).timeline.first().changes
            assertEquals(mapOf(start to 10, start.plusDays(2) to 20, start.plusDays(3) to 0), changes)
        } finally {
            job.cancelAndJoin()
            directory.deleteRecursively()
        }
    }

    @Test
    fun flexibleGoalSurvivesReopeningAndRecordsItsRules() = runBlocking<Unit> {
        val directory = Files.createTempDirectory("reading-goal-flexible").toFile()
        val file = directory.resolve("settings.preferences_pb")
        var job = SupervisorJob()
        try {
            val day = LocalDate.of(2026, 12, 7)
            val weekly = DailyReadingGoal(
                enabled = true,
                minutes = 25,
                period = ReadingGoalPeriod.WEEKLY,
                weeklyMinutes = 180,
                monthlyMinutes = 900,
                weekdays = setOf(DayOfWeek.MONDAY, DayOfWeek.THURSDAY),
                media = ReadingGoalMedia.BOTH,
            )
            ReadingGoalStore(dataStore(job, file)).save(weekly, day)
            job.cancelAndJoin()

            job = SupervisorJob()
            val store = ReadingGoalStore(dataStore(job, file))
            val timeline = store.timeline.first()
            assertEquals(weekly, timeline.goal)
            assertEquals(mapOf(day to 0), timeline.changes)
            assertEquals(mapOf(day to ReadingGoalRule(weekly.weekdays, ReadingGoalMedia.BOTH)), timeline.rules)

            store.save(weekly.copy(period = ReadingGoalPeriod.DAILY, media = ReadingGoalMedia.LISTENING), day.plusDays(1))
            assertEquals(25, store.timeline.first().changes[day.plusDays(1)])

            store.save(30)
            assertEquals(ReadingGoalPeriod.DAILY, store.goal.first().period)
            assertEquals(ReadingGoalMedia.LISTENING, store.goal.first().media)

            assertThrows(IllegalArgumentException::class.java) {
                runBlocking { store.save(weekly.copy(weekdays = emptySet())) }
            }
            assertThrows(IllegalArgumentException::class.java) {
                runBlocking { store.save(weekly.copy(weeklyMinutes = DailyReadingGoal.MAX_WEEKLY_MINUTES + 1)) }
            }
        } finally {
            job.cancelAndJoin()
            directory.deleteRecursively()
        }
    }

    @Test
    fun reminderSettingsAndPausesSurviveReopeningWithoutTouchingTheGoal() = runBlocking<Unit> {
        val directory = Files.createTempDirectory("reading-goal-reminder").toFile()
        val file = directory.resolve("settings.preferences_pb")
        var job = SupervisorJob()
        try {
            var store = ReadingGoalStore(dataStore(job, file))
            assertEquals(ReadingGoalReminder(), store.timeline.first().reminder)
            store.save(25)
            store.saveReminder(enabled = true, minuteOfDay = 7 * 60 + 30)
            store.pauseReminders(LocalDate.of(2026, 12, 20))
            job.cancelAndJoin()

            job = SupervisorJob()
            store = ReadingGoalStore(dataStore(job, file))
            val timeline = store.timeline.first()
            assertEquals(ReadingGoalReminder(true, 450, LocalDate.of(2026, 12, 20)), timeline.reminder)
            assertEquals(DailyReadingGoal(enabled = true, minutes = 25), timeline.goal)
            assertTrue(timeline.reminder.pausedOn(LocalDate.of(2026, 12, 20)))
            assertFalse(timeline.reminder.pausedOn(LocalDate.of(2026, 12, 21)))

            store.resumeReminders()
            assertNull(store.timeline.first().reminder.pausedThrough)
            assertThrows(IllegalArgumentException::class.java) {
                runBlocking { store.saveReminder(true, ReadingGoalReminder.MINUTES_PER_DAY) }
            }
        } finally {
            job.cancelAndJoin()
            directory.deleteRecursively()
        }
    }

    @Test
    fun finishedBookReflectionsArePerBookAndClearWhenEmptied() = runBlocking<Unit> {
        val directory = Files.createTempDirectory("reading-goal-reflection").toFile()
        val job = SupervisorJob()
        try {
            val store = ReadingGoalStore(dataStore(job, directory.resolve("settings.preferences_pb")))
            store.saveReflection("LOCAL:a", FinishedBookReflection(rating = 4, note = "  Quiet ending.  "))
            assertEquals(FinishedBookReflection(4, "Quiet ending."), store.reflection("LOCAL:a").first())
            assertTrue(store.reflection("LOCAL:b").first().isEmpty)

            store.saveReflection("LOCAL:a", FinishedBookReflection())
            assertTrue(store.reflection("LOCAL:a").first().isEmpty)
            assertThrows(IllegalArgumentException::class.java) {
                runBlocking { store.saveReflection("LOCAL:a", FinishedBookReflection(rating = 6)) }
            }
        } finally {
            job.cancelAndJoin()
            directory.deleteRecursively()
        }
    }

    @Test
    fun dailyPassageDefaultsToQuotesAndKeepsOneSeedPerProfileStore() = runBlocking {
        val directory = Files.createTempDirectory("daily-passage").toFile()
        val file = directory.resolve("settings.preferences_pb")
        val otherFile = directory.resolve("other.preferences_pb")
        var job = SupervisorJob()
        val otherJob = SupervisorJob()
        try {
            var store = ReadingGoalStore(dataStore(job, file))
            val initial = store.dailyPassage.first()
            assertEquals(DailyPassageSource.QUOTES, initial.source)
            assertTrue(initial.seed.isNotBlank())
            assertNull(initial.dismissedDay)
            assertTrue(initial.excludedPassageIds.isEmpty())

            val today = LocalDate.of(2026, 7, 29)
            store.saveDailyPassageSource(DailyPassageSource.ON_THIS_DAY)
            store.dismissDailyPassage(today)
            store.excludeDailyPassage("passage-1")
            store.excludeDailyPassageBook("LOCAL:atlas")
            job.cancelAndJoin()

            job = SupervisorJob()
            store = ReadingGoalStore(dataStore(job, file))
            val saved = store.dailyPassage.first()
            assertEquals(DailyPassageSource.ON_THIS_DAY, saved.source)
            assertEquals(initial.seed, saved.seed)
            assertTrue(saved.dismissedOn(today))
            assertFalse(saved.dismissedOn(today.plusDays(1)))
            assertEquals(setOf("passage-1"), saved.excludedPassageIds)
            assertEquals(setOf("LOCAL:atlas"), saved.excludedBookKeys)

            store.saveDailyPassageSource(DailyPassageSource.HIGHLIGHTS)
            assertNull(store.dailyPassage.first().dismissedDay)
            store.restoreDailyPassages()
            val restored = store.dailyPassage.first()
            assertTrue(restored.excludedPassageIds.isEmpty())
            assertTrue(restored.excludedBookKeys.isEmpty())
            assertEquals(DailyPassageSource.HIGHLIGHTS, restored.source)

            val other = ReadingGoalStore(dataStore(otherJob, otherFile)).dailyPassage.first()
            assertEquals(DailyPassageSource.QUOTES, other.source)
            assertFalse(other.seed == initial.seed)
        } finally {
            job.cancelAndJoin()
            otherJob.cancelAndJoin()
            directory.deleteRecursively()
        }
    }

    private fun dataStore(job: Job, file: File) =
        PreferenceDataStoreFactory.create(scope = CoroutineScope(job + Dispatchers.IO)) { file }
}

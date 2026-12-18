package com.enve.core.data.local

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import java.nio.file.Files
import java.time.LocalDate

class VocabPracticeStoreTest {
    @Test
    fun practiceIsSeparatePerProfileAndResetsOnTheNextDay() = runBlocking {
        val directory = Files.createTempDirectory("vocab-practice").toFile()
        val job = SupervisorJob()
        fun profile(name: String) = VocabPracticeStore(
            PreferenceDataStoreFactory.create(scope = CoroutineScope(job + Dispatchers.IO)) {
                directory.resolve("$name.preferences_pb")
            },
        )
        try {
            val first = profile("first")
            val second = profile("second")
            val today = LocalDate.of(2026, 12, 6)
            val tomorrow = today.plusDays(1)
            repeat(2) { first.record(today) }
            assertEquals(2, first.dailyCount.first().on(today))
            assertEquals(0, second.dailyCount.first().on(today))
            assertEquals(0, first.dailyCount.first().on(tomorrow))
            first.record(tomorrow)
            assertEquals(1, first.dailyCount.first().on(tomorrow))
        } finally {
            job.cancelAndJoin()
            directory.deleteRecursively()
        }
    }
}

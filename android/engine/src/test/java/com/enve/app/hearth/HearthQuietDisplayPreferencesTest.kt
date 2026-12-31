package com.enve.app.hearth

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import com.enve.engine.eink.QuietDisplayPreferences
import com.enve.engine.eink.QuietIdleContent
import com.enve.engine.eink.QuietPassage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.nio.file.Files

class HearthQuietDisplayPreferencesTest {
    @Test
    fun quietDisplayChoicesPersistAndStayInTheirProfile() = runBlocking {
        val directory = Files.createTempDirectory("hearth-quiet").toFile()
        var job = SupervisorJob()
        try {
            fun open(name: String) = HearthPreferencesStore(
                PreferenceDataStoreFactory.create(scope = CoroutineScope(job + Dispatchers.IO)) {
                    directory.resolve("$name.preferences_pb")
                },
            )
            var adult = open("adult")
            val child = open("child")
            assertEquals(QuietDisplayPreferences(), adult.quietDisplay.first())

            val passage = QuietPassage("A chosen line.", "Book · Author", connectionId = "kavita")
            adult.setQuietHighlightsShown(true)
            adult.setQuietIdleScreenEnabled(true)
            adult.setQuietIdleContent(QuietIdleContent.PASSAGE)
            adult.setQuietIdleDelayMinutes(10)
            adult.setQuietPassage(passage)

            assertEquals(QuietDisplayPreferences(), child.quietDisplay.first())
            job.cancelAndJoin()

            job = SupervisorJob()
            adult = open("adult")
            assertEquals(
                QuietDisplayPreferences(
                    showHighlights = true,
                    idleScreenEnabled = true,
                    idleContent = QuietIdleContent.PASSAGE,
                    idleDelayMinutes = 10,
                    passage = passage,
                ),
                adult.quietDisplay.first(),
            )
        } finally {
            job.cancelAndJoin()
            directory.deleteRecursively()
        }
    }

    @Test
    fun quietDisplayRejectsUnsupportedDelaysAndClearsThePassage() = runBlocking {
        val directory = Files.createTempDirectory("hearth-quiet").toFile()
        val job = SupervisorJob()
        try {
            val store = HearthPreferencesStore(
                PreferenceDataStoreFactory.create(scope = CoroutineScope(job + Dispatchers.IO)) {
                    directory.resolve("quiet.preferences_pb")
                },
            )
            store.setQuietIdleDelayMinutes(2)
            store.setQuietIdleDelayMinutes(45)
            assertEquals(2, store.quietDisplay.first().idleDelayMinutes)

            store.setQuietPassage(QuietPassage("  " + "x".repeat(900) + "  ", "  Book  "))
            val saved = store.quietDisplay.first().passage
            assertEquals(QuietDisplayPreferences.MAX_PASSAGE_LENGTH, saved?.text?.length)
            assertEquals("Book", saved?.attribution)
            assertNull(saved?.connectionId)

            store.setQuietPassage(QuietPassage("   ", "Book", connectionId = "kavita"))
            assertNull(store.quietDisplay.first().passage)

            store.setQuietPassage(QuietPassage("A line.", "Book", connectionId = "kavita"))
            store.setQuietPassage(null)
            assertNull(store.quietDisplay.first().passage)
        } finally {
            job.cancelAndJoin()
            directory.deleteRecursively()
        }
    }
}

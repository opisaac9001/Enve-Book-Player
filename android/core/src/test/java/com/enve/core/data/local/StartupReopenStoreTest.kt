package com.enve.core.data.local

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import com.enve.core.data.model.AppMediaType
import com.enve.core.data.model.Book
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
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class StartupReopenStoreTest {
    private val ebook = Book(id = "startup-ebook", title = "Startup", mediaType = AppMediaType.EBOOK)
    private val audiobook = Book(id = "startup-audiobook", title = "Startup", mediaType = AppMediaType.AUDIOBOOK)

    private fun target(
        last: Book,
        counterpart: Book?,
        format: StartupReopenFormat,
        readable: Set<String>,
        playing: String?,
    ) = StartupReopenStore.target(
        lastOpened = last,
        counterpart = counterpart,
        format = format,
        canRead = { it.uniqueKey in readable },
        canPresentPlayer = { it.uniqueKey == playing },
    )

    @Test
    fun defaultsToDisabledLastUsed() = withStore("defaults") { store, _ ->
        assertFalse(store.enabled.first())
        assertEquals(StartupReopenFormat.LAST_USED, store.format.first())
    }

    @Test
    fun persistsAcrossReopening() = runBlocking {
        val directory = Files.createTempDirectory("startup-reopen").toFile()
        val file = directory.resolve("settings.preferences_pb")
        var job = SupervisorJob()
        try {
            StartupReopenStore(dataStore(job, file)).apply {
                setEnabled(true)
                setFormat(StartupReopenFormat.AUDIOBOOK)
            }
            job.cancelAndJoin()
            job = SupervisorJob()
            val reloaded = StartupReopenStore(dataStore(job, file))
            assertTrue(reloaded.enabled.first())
            assertEquals(StartupReopenFormat.AUDIOBOOK, reloaded.format.first())
        } finally {
            job.cancelAndJoin()
            directory.deleteRecursively()
        }
    }

    @Test
    fun profilesWithSeparatePreferenceFilesDoNotShareSettings() = runBlocking {
        val directory = Files.createTempDirectory("startup-reopen-profiles").toFile()
        val job = SupervisorJob()
        try {
            val adult = StartupReopenStore(dataStore(job, directory.resolve("adult.preferences_pb")))
            val child = StartupReopenStore(dataStore(job, directory.resolve("child.preferences_pb")))
            adult.setEnabled(true)
            adult.setFormat(StartupReopenFormat.EBOOK)
            assertTrue(adult.beginAttempt(ebook.uniqueKey))
            assertFalse(child.enabled.first())
            assertEquals(StartupReopenFormat.LAST_USED, child.format.first())
            assertTrue(child.beginAttempt(ebook.uniqueKey))
        } finally {
            job.cancelAndJoin()
            directory.deleteRecursively()
        }
    }

    @Test
    fun unknownStoredFormatFallsBackToLastUsed() = withStore("unknown") { store, dataStore ->
        dataStore.edit { it[stringPreferencesKey("startupReopen.format")] = "COMIC" }
        assertEquals(StartupReopenFormat.LAST_USED, store.format.first())
    }

    @Test
    fun unsettledAttemptSkipsOneLaunch() = withStore("attempt") { store, _ ->
        assertTrue(store.beginAttempt(ebook.uniqueKey))
        assertFalse(store.beginAttempt(ebook.uniqueKey))
        assertTrue(store.beginAttempt(ebook.uniqueKey))
        store.finishAttempt()
        assertTrue(store.beginAttempt(ebook.uniqueKey))
    }

    @Test
    fun lastUsedFormatWinsWhenAvailable() {
        val result = target(ebook, audiobook, StartupReopenFormat.LAST_USED, setOf(ebook.uniqueKey), audiobook.uniqueKey)
        assertEquals(StartupReopenTarget.Reader(ebook), result)
    }

    @Test
    fun preferredFormatOverridesLastUsed() {
        assertEquals(
            StartupReopenTarget.Player(audiobook),
            target(ebook, audiobook, StartupReopenFormat.AUDIOBOOK, setOf(ebook.uniqueKey), audiobook.uniqueKey),
        )
        assertEquals(
            StartupReopenTarget.Reader(ebook),
            target(audiobook, ebook, StartupReopenFormat.EBOOK, setOf(ebook.uniqueKey), audiobook.uniqueKey),
        )
    }

    @Test
    fun fallsBackWhenPreferredFormatIsUnavailable() {
        assertEquals(
            StartupReopenTarget.Player(audiobook),
            target(audiobook, ebook, StartupReopenFormat.EBOOK, emptySet(), audiobook.uniqueKey),
        )
        assertEquals(
            StartupReopenTarget.Reader(ebook),
            target(audiobook, ebook, StartupReopenFormat.AUDIOBOOK, setOf(ebook.uniqueKey), null),
        )
    }

    @Test
    fun audiobookWithoutActiveSessionOpensDetailInsteadOfPlaying() {
        assertEquals(
            StartupReopenTarget.Detail(audiobook),
            target(audiobook, null, StartupReopenFormat.AUDIOBOOK, emptySet(), "another-book"),
        )
    }

    @Test
    fun ebookThatIsNotOnDeviceDoesNotReopen() {
        assertNull(target(ebook, null, StartupReopenFormat.LAST_USED, emptySet(), null))
    }

    @Test
    fun podcastWithoutActiveSessionDoesNotReopen() {
        val episode = Book(id = "startup-episode", title = "Startup", mediaType = AppMediaType.PODCAST, episodeId = "1")
        assertNull(target(episode, null, StartupReopenFormat.LAST_USED, emptySet(), null))
    }

    private fun withStore(
        name: String,
        block: suspend (StartupReopenStore, DataStore<Preferences>) -> Unit,
    ) = runBlocking {
        val directory = Files.createTempDirectory("startup-reopen-$name").toFile()
        val job = SupervisorJob()
        try {
            val dataStore = dataStore(job, directory.resolve("settings.preferences_pb"))
            block(StartupReopenStore(dataStore), dataStore)
        } finally {
            job.cancelAndJoin()
            directory.deleteRecursively()
        }
    }

    private fun dataStore(job: Job, file: File) =
        PreferenceDataStoreFactory.create(scope = CoroutineScope(job + Dispatchers.IO)) { file }
}

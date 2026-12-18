package com.enve.app.ui.screens.reader

import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files

class ReaderNotebookStoreTest {
    private lateinit var root: File

    @Before
    fun setUp() {
        root = Files.createTempDirectory("notebook").toFile()
    }

    @After
    fun tearDown() {
        root.deleteRecursively()
    }

    private fun store() = ReaderNotebookStore(File(root, "notebook"), File(root, "share"))

    @Test
    fun stateSurvivesANewStoreForTheSameProfileDirectory() = runBlocking {
        val first = store()
        first.rememberInk("#a5d6a7")
        first.saveMeanings(listOf(InkMeaning("#a5d6a7", "  Character ", InkShape.SQUARE), InkMeaning("#FFF59D", " ", InkShape.CIRCLE)))

        val second = store()
        second.load()

        assertEquals(listOf("#A5D6A7"), second.state.value.recentInks)
        assertEquals(listOf(InkMeaning("#A5D6A7", "Character", InkShape.SQUARE)), second.state.value.meanings)
    }

    @Test
    fun committedRecordingsAreKeptAndDeletedWithTheirFile() = runBlocking {
        val store = store()
        store.load()
        val pending = store.newRecordingFile().apply { writeBytes(byteArrayOf(1, 2, 3)) }
        val saved = store.commitRecording(pending, VoiceNote("n1", "|book", pending.name, 2_000, 1L))

        assertEquals("n1.m4a", saved.fileName)
        assertFalse(pending.exists())
        assertTrue(store.recordingFile(saved).exists())
        assertEquals(listOf(saved), store.state.value.voiceNotes)

        store.deleteVoiceNote("n1")

        assertTrue(store.state.value.voiceNotes.isEmpty())
        assertFalse(store.recordingFile(saved).exists())
    }

    @Test
    fun abandonedRecordingsAreRemovedOnLoad() = runBlocking {
        val leftover = store().newRecordingFile().apply { writeBytes(byteArrayOf(1)) }

        store().load()

        assertFalse(leftover.exists())
    }

    @Test
    fun trailsLinkThePendingStartToTheChosenEnd() = runBlocking {
        val store = store()
        val start = TrailEnd("a", null, "A", "{}", "first", 0.1)
        val end = TrailEnd("b", "conn", "B", "{}", "second", 0.7)

        store.startTrail(start)
        store.finishTrail(start)
        assertNull(store.state.value.pendingTrail)
        assertTrue(store.state.value.trails.isEmpty())

        store.startTrail(start)
        store.finishTrail(end, now = 42L)
        val trail = store.state.value.trails.single()
        assertEquals(start, trail.from)
        assertEquals(end, trail.to)
        assertEquals(42L, trail.createdAt)
        assertNull(store.state.value.pendingTrail)

        store.deleteTrail(trail.id)
        assertTrue(store.state.value.trails.isEmpty())
    }

    @Test
    fun unreadableStateIsSetAsideInsteadOfOverwritten() = runBlocking {
        val directory = File(root, "notebook").apply { mkdirs() }
        File(directory, "notebook.json").writeText("{not json")

        val store = store()
        store.load()

        assertEquals(NotebookState(), store.state.value)
        assertTrue(File(directory, "notebook.json.unreadable").exists())
    }
}

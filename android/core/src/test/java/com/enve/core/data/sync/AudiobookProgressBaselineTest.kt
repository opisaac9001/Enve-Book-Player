package com.enve.core.data.sync

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class AudiobookProgressBaselineTest {
    @get:Rule val folder = TemporaryFolder()
    private val base = AudiobookProgressPoint(600.0, .1f)
    private val phone = AudiobookProgressPoint(1800.0, .3f)
    private val server = AudiobookProgressPoint(1200.0, .2f)

    @Test fun compareToSharedPositionRegardlessOfClock() {
        assertEquals(AudiobookProgressDivergence.CONFLICT, AudiobookProgressDivergence.evaluate(base, phone, server))
        assertEquals(AudiobookProgressDivergence.CONFLICT, AudiobookProgressDivergence.evaluate(null, phone, server))
        assertEquals(AudiobookProgressDivergence.PUSH_LOCAL, AudiobookProgressDivergence.evaluate(base, phone, base))
        assertEquals(AudiobookProgressDivergence.ADOPT_REMOTE, AudiobookProgressDivergence.evaluate(base, base, server))
        assertEquals(AudiobookProgressDivergence.IN_SYNC, AudiobookProgressDivergence.evaluate(base, phone, phone))
    }

    @Test fun conflictsSurviveRestartAndStayWithTheirConnection() = runBlocking {
        val file = folder.root.resolve("sync.json")
        val key = AudiobookProgressKey("AUDIOBOOKSHELF", "home", "1")
        val store = AudiobookProgressBaselineStore(file)
        store.confirm(key, base)
        val conflict = AudiobookProgressConflict(phone, server, 1, "Audiobookshelf", 2)
        store.recordConflict(key, conflict)
        val restored = AudiobookProgressBaselineStore(file)
        assertNull(restored.conflict(key.copy(connectionKey = "work")))
        assertEquals(conflict, restored.conflict(key))
        restored.resolve(key, conflict, server)
        assertEquals(AudiobookProgressBaseline(server), AudiobookProgressBaselineStore(file).get(key))
    }
}

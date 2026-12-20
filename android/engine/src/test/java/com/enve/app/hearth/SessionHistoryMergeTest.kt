package com.enve.app.hearth

import com.enve.app.playback.history.SessionHistoryMark
import com.enve.audiobookshelf.AbsItemListeningSession
import com.enve.engine.sessionhistory.ServerHistoryStatus
import com.enve.engine.sessionhistory.SessionHistoryKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SessionHistoryMergeTest {
    private val key = "conn-a:li_1"

    private fun local(id: String, bookKey: String, recordedAtMs: Long) =
        SessionHistoryMark(id, "owner", bookKey, bookKey.substringAfter(':'), SessionHistoryKind.PAUSE, 30_000L, recordedAtMs)

    @Test
    fun serverSessionUsesWholeBookSecondsAndClampsToDuration() {
        val session = AbsItemListeningSession("s1", 120.5, 4_000.25, 1_700_000_000_000L, 1_700_000_600_000L, "Pixel 7")

        val entry = session.toHistoryEntry(key, durationMs = 3_600_000L)!!

        assertEquals("abs:s1", entry.id)
        assertEquals(SessionHistoryKind.SERVER_SESSION, entry.kind)
        assertEquals(3_600_000L, entry.positionMs)
        assertEquals(120_500L, entry.sessionStartMs)
        assertEquals(1_700_000_600_000L, entry.recordedAtMs)
        assertEquals("Pixel 7", entry.device)
    }

    @Test
    fun serverSessionWithoutTimestampsIsSkipped() {
        assertNull(AbsItemListeningSession("s1", 0.0, 10.0, null, null, null).toHistoryEntry(key, 0L))
    }

    @Test
    fun mergeKeepsOnlyCurrentBookAndSortsNewestFirst() {
        val remote = ServerSessions(
            bookKey = key,
            status = ServerHistoryStatus.LOADED,
            entries = listOfNotNull(AbsItemListeningSession("s1", 0.0, 90.0, 5_000L, 15_000L, null).toHistoryEntry(key, 0L)),
        )

        val merged = mergeSessionHistory(
            key,
            listOf(local("old", key, 10_000L), local("new", key, 20_000L), local("other", "conn-b:li_1", 30_000L)),
            remote,
        )

        assertEquals(listOf("new", "abs:s1", "old"), merged.entries.map { it.id })
        assertEquals(ServerHistoryStatus.LOADED, merged.server)
    }

    @Test
    fun staleServerResultForAnotherBookIsIgnored() {
        val remote = ServerSessions(
            bookKey = "conn-a:li_2",
            status = ServerHistoryStatus.LOADED,
            entries = listOfNotNull(AbsItemListeningSession("s9", 0.0, 90.0, 5_000L, 15_000L, null).toHistoryEntry("conn-a:li_2", 0L)),
        )

        val merged = mergeSessionHistory(key, listOf(local("mine", key, 1_000L)), remote)

        assertEquals(listOf("mine"), merged.entries.map { it.id })
        assertEquals(ServerHistoryStatus.UNAVAILABLE, merged.server)
    }
}

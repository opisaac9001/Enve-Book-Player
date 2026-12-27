package com.enve.audiobookshelf

import com.enve.audiobookshelf.dto.AbsLocalSessionsResponse
import com.enve.audiobookshelf.listening.AbsListeningEntry
import com.enve.audiobookshelf.listening.AbsLocalListeningLedger
import com.enve.audiobookshelf.listening.AbsLocalListeningSession
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class AbsLocalListeningLedgerTest {
    private val day = LocalDate.of(2026, 10, 2)
    private fun entry(listenedMs: Long, item: String = "item-1") = AbsListeningEntry(
        connectionId = "conn",
        libraryItemId = item,
        episodeId = null,
        displayTitle = "Title",
        displayAuthor = "Author",
        durationSec = 3_600.0,
        currentTimeSec = 120.0,
        listenedMs = listenedMs,
    )

    @Test
    fun sameItemSameDayAccumulatesIntoOneSession() {
        var sessions = AbsLocalListeningLedger.record(emptyList(), entry(42_000), nowMs = 1_000_000, today = day) { "a" }
        sessions = AbsLocalListeningLedger.record(sessions, entry(8_000), nowMs = 1_010_000, today = day) { "b" }

        assertEquals(1, sessions.size)
        assertEquals("a", sessions.single().id)
        assertEquals(50.0, sessions.single().timeListeningSec, 0.001)
        assertEquals("Friday", sessions.single().dayOfWeek)
        assertEquals("2026-10-02", sessions.single().day)
    }

    @Test
    fun nativeListeningDoesNotMutateCrossProviderReceipt() {
        val transferred = AbsLocalListeningSession(
            id = "receipt", connectionId = "conn", libraryItemId = "item-1",
            displayTitle = "Title", day = day.toString(), dayOfWeek = "Friday",
            durationSec = 3_600.0, timeListeningSec = 20.0, currentTimeSec = 120.0,
            startedAtMs = 1L, updatedAtMs = 2L, accountId = "account", sourceBookKey = "source:book",
        )
        val sessions = AbsLocalListeningLedger.record(listOf(transferred), entry(10_000), nowMs = 10_000, today = day) { "native" }

        assertEquals(2, sessions.size)
        assertEquals(20.0, sessions.first().timeListeningSec, 0.001)
        assertEquals("native", sessions.last().id)
    }

    @Test
    fun newDayStartsANewSession() {
        var sessions = AbsLocalListeningLedger.record(emptyList(), entry(10_000), nowMs = 1, today = day) { "a" }
        sessions = AbsLocalListeningLedger.record(sessions, entry(10_000), nowMs = 2, today = day.plusDays(1)) { "b" }

        assertEquals(listOf("a", "b"), sessions.map { it.id })
    }

    @Test
    fun uploadAcknowledgesOnlyTheVersionThatWasSent() {
        var sessions = AbsLocalListeningLedger.record(emptyList(), entry(10_000), nowMs = 1, today = day) { "a" }
        val sent = sessions
        sessions = AbsLocalListeningLedger.record(sessions, entry(5_000), nowMs = 2, today = day) { "unused" }

        sessions = AbsLocalListeningLedger.markUploaded(sessions, sent, rejectedIds = emptySet())
        assertTrue(sessions.single().needsUpload)

        sessions = AbsLocalListeningLedger.markUploaded(sessions, sessions, rejectedIds = emptySet())
        assertFalse(sessions.single().needsUpload)
    }

    @Test
    fun mixedBatchKeepsForbiddenListeningUntilAccessReturns() {
        val results = Json.decodeFromString<AbsLocalSessionsResponse>(
            """{"results":[{"id":"ok","success":true},{"id":"gone","success":false,"error":"Media item not found"},
               {"id":"held","success":false,"statusCode":403,"error":"User does not have access to this library item"}]}""",
        ).results
        val sessions = results.map { result ->
            val entry = entry(12_000, result.id).copy(recordedAccountId = "reader")
            AbsLocalListeningLedger.record(emptyList(), entry, 100_000, day) { result.id }.single()
        }
        val uploaded = sessions.filter { session -> results.any { it.id == session.id && it.success } }
        val rejected = results.filter { it.permanentlyRejected }.mapTo(mutableSetOf()) { it.id }
        val remaining = AbsLocalListeningLedger.markUploaded(sessions, uploaded, rejected)
        assertEquals(listOf("ok", "held"), remaining.map { it.id })
        assertTrue(AbsLocalListeningLedger.pendingFor(remaining, "conn", "other").isEmpty())
        val retry = AbsLocalListeningLedger.pendingFor(remaining, "conn", "reader")
        assertEquals(sessions.last(), retry.single())
        assertTrue(AbsLocalListeningLedger.markUploaded(remaining, retry, emptySet()).none { it.needsUpload })
    }

    @Test
    fun rejectedSessionsAreDropped() {
        val sessions = AbsLocalListeningLedger.record(emptyList(), entry(10_000), nowMs = 1, today = day) { "gone" }

        assertTrue(AbsLocalListeningLedger.markUploaded(sessions, emptyList(), rejectedIds = setOf("gone")).isEmpty())
    }

    @Test
    fun zeroListeningIsIgnored() {
        assertTrue(AbsLocalListeningLedger.record(emptyList(), entry(0), nowMs = 1, today = day).isEmpty())
    }

    @Test
    fun uploadsOnlyEntriesStampedWithTheSignedInAccount() {
        var sessions = AbsLocalListeningLedger.record(emptyList(), entry(10_000).copy(recordedAccountId = "alice"), nowMs = 1, today = day) { "alice-1" }
        sessions = AbsLocalListeningLedger.record(sessions, entry(10_000).copy(recordedAccountId = "bob"), nowMs = 2, today = day) { "bob-1" }

        assertEquals(2, sessions.size)
        assertEquals(listOf("alice-1"), AbsLocalListeningLedger.pendingFor(sessions, "conn", "alice").map { it.id })
        assertEquals(listOf("bob-1"), AbsLocalListeningLedger.pendingFor(sessions, "conn", "bob").map { it.id })
        assertTrue(AbsLocalListeningLedger.pendingFor(sessions, "conn", null).isEmpty())
        assertTrue(AbsLocalListeningLedger.pendingFor(sessions, "other", "alice").isEmpty())
    }

    @Test
    fun legacyEntriesUploadOnlyToTheConnectionTheyWereRecordedUnder() {
        val legacy = AbsLocalListeningLedger.record(emptyList(), entry(10_000), nowMs = 1, today = day) { "legacy" }
        val unscoped = AbsLocalListeningLedger.record(emptyList(), entry(10_000).copy(connectionId = ""), nowMs = 1, today = day) { "unscoped" }

        assertEquals(listOf("legacy"), AbsLocalListeningLedger.pendingFor(legacy, "conn", "anyone").map { it.id })
        assertTrue(AbsLocalListeningLedger.pendingFor(legacy, "other", "anyone").isEmpty())
        assertTrue(AbsLocalListeningLedger.pendingFor(unscoped, "", "anyone").isEmpty())
        assertEquals(1, unscoped.size)
    }

    @Test
    fun crossProviderReceiptsStillMatchTheirTargetAccount() {
        val receipt = AbsLocalListeningSession(
            id = "receipt", connectionId = "conn", libraryItemId = "item-1",
            displayTitle = "Title", day = day.toString(), dayOfWeek = "Friday",
            durationSec = 3_600.0, timeListeningSec = 20.0, currentTimeSec = 120.0,
            startedAtMs = 1L, updatedAtMs = 2L, accountId = "account", sourceBookKey = "source:book",
        )

        assertEquals(listOf(receipt), AbsLocalListeningLedger.pendingFor(listOf(receipt), "conn", "account"))
        assertTrue(AbsLocalListeningLedger.pendingFor(listOf(receipt), "conn", "someone-else").isEmpty())
    }
}

package com.enve.bookorbit

import com.enve.bookorbit.api.BookOrbitApi
import com.enve.bookorbit.dto.BookOrbitAudiobookAssetDto
import com.enve.bookorbit.dto.BookOrbitAudiobookManifestDto
import com.enve.bookorbit.dto.BookOrbitAudiobookPlaybackStateDto
import com.enve.bookorbit.dto.BookOrbitAudiobookPlaybackStateRequest
import com.enve.core.data.model.AudioTrack
import com.enve.core.data.model.Book
import com.enve.core.data.model.BookSource
import com.enve.core.data.model.ProviderConnection
import com.enve.core.data.sync.SupersededAudioProgress
import kotlinx.coroutines.runBlocking
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test
import retrofit2.Response
import java.lang.reflect.Proxy
import java.time.Instant

class EnveAudioProgressWriterTest {
    private val connection = ProviderConnection("a", BookSource.ENVE_LIBRARY, "Home", "https://home.invalid", "reader")
    private val now = Instant.parse("2026-12-12T09:30:00.123Z").toEpochMilli()
    private val book = Book("4", "Test", source = connection.source, connectionId = connection.id, lastReadTime = now)
    private val first = BookOrbitAudiobookAssetDto("one", 1, "mp3", 60_000, fileId = 11)
    private val second = BookOrbitAudiobookAssetDto("two", 2, "mp3", null, fileId = 12)
    private var manifest = BookOrbitAudiobookManifestDto("v1", listOf(first, second))
    private var state: BookOrbitAudiobookPlaybackStateDto? = null
    private var manifestReads = 0
    private var stateReads = 0
    private var conflict: Int? = null
    private var conflictBody = ""
    private val writes = mutableListOf<BookOrbitAudiobookPlaybackStateRequest>()
    private val api = Proxy.newProxyInstance(
        BookOrbitApi::class.java.classLoader,
        arrayOf(BookOrbitApi::class.java),
    ) { _, method, args ->
        when (method.name) {
            "audiobookManifest" -> Response.success(manifest.also { manifestReads++ })
            "audiobookPlaybackState" -> {
                stateReads++
                state?.let { Response.success(it) } ?: Response.success<BookOrbitAudiobookPlaybackStateDto>(204, null)
            }
            "updateAudiobookPlaybackState" -> save(args[1] as BookOrbitAudiobookPlaybackStateRequest)
            else -> error("Unexpected API call: ${method.name}")
        }
    } as BookOrbitApi
    private val writer = EnveAudioProgressWriter(api)

    private fun save(request: BookOrbitAudiobookPlaybackStateRequest): Response<BookOrbitAudiobookPlaybackStateDto> {
        writes += request
        conflict?.let {
            conflict = null
            return Response.error(it, conflictBody.toResponseBody())
        }
        val saved = BookOrbitAudiobookPlaybackStateDto(
            request.assetId,
            positionMs = request.positionMs,
            revision = request.baseRevision + 1,
            manifestRevision = request.manifestRevision,
            capturedAt = request.capturedAt,
        )
        state = saved
        return Response.success(saved)
    }

    private suspend fun push(item: Book = book, server: ProviderConnection = connection, position: Long = 61_500L) =
        writer.write(server, item, position, now + 100_000) { true }

    @Test fun acceptedRevisionAllowsSingleRequestUntilInvalidation() = runBlocking {
        push()
        push()
        push(book.copy(lastReadTime = now + 1), position = 62_750L)
        assertEquals(1, manifestReads)
        assertEquals(1, stateReads)
        assertEquals(listOf(0, 1), writes.map { it.baseRevision })
        assertEquals(listOf(1_500L, 2_750L), writes.map { it.positionMs })
        assertTrue(writes.all { it.assetId == "two" })
        writer.invalidate()
        push(book.copy(lastReadTime = now + 2))
        assertEquals(2, manifestReads)
        assertEquals(2, stateReads)
    }

    @Test fun logoutIsScopedAndBooksNeverBorrowAnotherConnectionsRevision() = runBlocking {
        push()
        val other = connection.copy(id = "b")
        state = null
        push(book.copy(connectionId = other.id), other)
        assertEquals(0, writes.last().baseRevision)
        writer.invalidate(other.id)
        push(book.copy(lastReadTime = now + 1))
        assertEquals(2, stateReads)
        push(book.copy(connectionId = other.id, lastReadTime = now + 2), other)
        assertEquals(3, stateReads)
        assertTrue(runCatching { push(book, other) }.isFailure)
        assertEquals(4, writes.size)
    }

    @Test fun conflictRebasesOnlyTheOriginalNewerCapture() = runBlocking {
        push()
        state = requireNotNull(state).copy(revision = 8, capturedAt = Instant.ofEpochMilli(now + 100).toString())
        conflict = 409
        push(book.copy(lastReadTime = now + 200), position = 71_000)
        val before = writes[1]
        assertEquals(Instant.ofEpochMilli(now + 200).toString(), before.capturedAt)
        assertEquals(before.copy(baseRevision = 8), writes[2])
        assertEquals(1, manifestReads)
        assertEquals(2, stateReads)
        state = requireNotNull(state).copy(revision = 10, capturedAt = Instant.ofEpochMilli(now + 400).toString())
        conflict = 409
        val error = runCatching { push(book.copy(lastReadTime = now + 300)) }.exceptionOrNull()
        val remote = (error as SupersededAudioProgress).progress
        assertEquals(71_000L, remote.positionMs)
        assertEquals(now + 400, remote.updatedAt)
        assertEquals(4, writes.size)
        push(book.copy(lastReadTime = now + 500))
        assertEquals(2, manifestReads)
        assertEquals(10, writes.last().baseRevision)
    }

    @Test fun resetMarkerCoversEqualOrEarlierCapturesWithoutAPullOrRetry() = runBlocking {
        for (resetAt in listOf(now, now + 10)) {
            conflict = 409
            conflictBody = """{"errorCode":"PLAYBACK_RESET","errorMeta":{"resetAt":"${Instant.ofEpochMilli(resetAt)}"}}"""
            val error = runCatching { push() }.exceptionOrNull()
            val reset = (error as SupersededAudioProgress).progress
            assertEquals(resetAt, reset.updatedAt)
            assertEquals(0L, reset.positionMs)
            assertEquals(0f, reset.percentage, 0f)
            assertFalse(reset.finished)
        }
        assertEquals(2, writes.size)
        assertEquals(2, stateReads)
    }

    @Test fun unknownConflictAndInvalidOrOlderResetStayRetryable() = runBlocking {
        for (body in listOf(
            "",
            """{"errorCode":"PLAYBACK_RESET"}""",
            """{"errorCode":"PLAYBACK_RESET","errorMeta":{"resetAt":"yesterday"}}""",
            """{"errorCode":"PLAYBACK_RESET","errorMeta":{"resetAt":"${Instant.ofEpochMilli(now - 1)}"}}""",
            """{"errorCode":"CONFLICT","errorMeta":{"resetAt":"${Instant.ofEpochMilli(now + 1)}"}}""",
        )) {
            conflict = 409
            conflictBody = body
            val error = runCatching { push() }.exceptionOrNull()
            assertNotNull(error)
            assertFalse(error is SupersededAudioProgress)
        }
        assertEquals(5, writes.size)
    }

    @Test fun aVerifiedNewerRemoteIsFinalOnlyWhenItsAssetCanBeLocated() = runBlocking {
        val newer = BookOrbitAudiobookPlaybackStateDto("two", 1_500L, 45.0, 5, "v1", Instant.ofEpochMilli(now + 1).toString())
        state = newer
        val error = runCatching { push(position = 30_000L) }.exceptionOrNull()
        assertEquals(61_500L, (error as SupersededAudioProgress).progress.positionMs)
        for (invalid in listOf(newer.copy(assetId = "unknown"), newer.copy(manifestRevision = "stale"),
            newer.copy(revision = 0), newer.copy(capturedAt = null))) {
            state = invalid
            val failure = runCatching { push(position = 30_000L) }.exceptionOrNull()
            assertNotNull(failure)
            assertFalse(failure is SupersededAudioProgress)
        }
        assertTrue(writes.isEmpty())
    }

    @Test fun conflictWithNoRealCaptureTimeNeverRetries() = runBlocking {
        conflict = 409
        assertTrue(runCatching { push(book.copy(lastReadTime = 0L)) }.isFailure)
        assertEquals(1, writes.size)
        assertEquals(1, stateReads)
    }

    @Test fun manifestChangeMustKeepBothAssetAndOffsetToRetry() = runBlocking {
        push()
        manifest = manifest.copy(revision = "v2")
        conflict = 412
        push(book.copy(lastReadTime = now + 1))
        assertEquals(writes[1].copy(manifestRevision = "v2"), writes[2])
        manifest = manifest.copy(revision = "v3", assets = listOf(first.copy(durationMs = 59_000), second))
        conflict = 412
        assertTrue(runCatching { push(book.copy(lastReadTime = now + 2)) }.isFailure)
        assertEquals(4, writes.size)
    }

    @Test fun missingDurationsUseOnlyTracksWithMatchingIdentities() = runBlocking {
        manifest = manifest.copy(assets = listOf(first.copy(durationMs = null), second))
        val track = AudioTrack(
            index = 0, fileName = "part.mp3", durationMs = 60_000, cumulativeStartMs = 0,
            fileId = "11", contentUrl = null, format = "mp3",
        )
        assertTrue(runCatching { push(book.copy(audioTracks = listOf(track.copy(fileId = "12")))) }.isFailure)
        assertTrue(writes.isEmpty())
        push(book.copy(audioTracks = listOf(track)))
        assertEquals("two", writes.single().assetId)
        assertEquals(1_500L, writes.single().positionMs)
    }
}

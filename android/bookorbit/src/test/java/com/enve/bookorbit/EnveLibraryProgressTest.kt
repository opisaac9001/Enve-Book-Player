package com.enve.bookorbit

import com.enve.bookorbit.dto.BookOrbitAudiobookAssetDto
import com.enve.bookorbit.dto.BookOrbitAudiobookManifestDto
import com.enve.bookorbit.dto.BookOrbitAudiobookPlaybackStateDto
import com.enve.bookorbit.dto.BookOrbitCurrentlyReadingBookDto
import com.enve.bookorbit.dto.BookOrbitCurrentlyReadingWidgetDto
import com.enve.bookorbit.dto.BookOrbitFileDto
import com.enve.bookorbit.dto.BookOrbitFileProgressDto
import com.enve.bookorbit.dto.EnveAudioPositionDto
import com.enve.bookorbit.dto.EnveAudioBookmark
import com.enve.bookorbit.dto.EnveReadingNarration
import com.enve.bookorbit.dto.EnveReadingProgress
import com.enve.bookorbit.dto.EnveReadingProgressRequest
import com.enve.bookorbit.dto.EnveReadingText
import com.enve.core.data.local.readerPercentage
import com.enve.core.data.local.readerUpdatedAt
import com.enve.core.data.local.toCachedBook
import com.enve.core.data.model.AppMediaType
import com.enve.core.data.model.AudioTrack
import com.enve.core.data.model.Book
import com.enve.core.data.model.BookSource
import com.enve.core.data.model.ReaderAnnotation
import com.enve.core.reader.enveLocalReadiumLocator
import com.enve.core.reader.enveReadiumLocator
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test
import java.time.Instant

class EnveLibraryProgressTest {
    private val now = "2026-12-12T17:00:00Z"
    private val timestamp = Instant.parse(now).toEpochMilli()
    private val first = BookOrbitAudiobookAssetDto("a", 1, "mp3", 60_000L)
    private val second = BookOrbitAudiobookAssetDto("b", 2, "mp3", 90_000L)
    private val manifest = BookOrbitAudiobookManifestDto("revision", listOf(second, first), totalDurationMs = 150_000)
    private val epub = BookOrbitFileDto(42, "epub", "primary")
    private val pdf = BookOrbitFileDto(84, "pdf", "content")
    private val json = Json { encodeDefaults = true }
    private val location = requireNotNull(enveReadiumLocator(
        """{"href":"chapter.xhtml","type":"application/xhtml+xml","locations":{"progression":0.4,"totalProgression":0.42}}""",
    ))

    @Test fun hearthResetsStaySeparateFromContinueEvenWhenTheShelfIsEmpty() {
        val widget = json.decodeFromString<BookOrbitCurrentlyReadingWidgetDto>("""{
            "books": [],
            "resets": [
                {"bookId":4,"fileIds":[42],"kind":"text","resetAt":"$now"},
                {"bookId":4,"fileIds":[42],"kind":"text","resetAt":"2026-12-11T17:00:00Z"},
                {"bookId":4,"fileIds":[1,2],"kind":"audio","resetAt":"$now"}
            ]
        }""")
        assertTrue(widget.books.isEmpty())
        val resets = widget.progressResets()
        assertEquals(2, resets.size)
        assertTrue(resets.all { it.bookId == "4" && it.snapshot.isReset && it.snapshot.updatedAt == timestamp })
        assertEquals(42, bookOrbitActiveEpubFileId(resets.single { it.snapshot.positionMs == null }.snapshot.locatorJson))
        val audio = resets.single { it.snapshot.positionMs == 0L }
        assertNull(audio.snapshot.locatorJson)
        val one = AudioTrack(0, "one", durationMs = 1000, fileId = "1")
        assertTrue(audio.matchesTracks(listOf(one.copy(fileId = "2"), one)))
        assertFalse(audio.matchesTracks(listOf(one, one.copy(fileId = "3"))))
        assertFalse(audio.matchesTracks(listOf(one)))

        val live = BookOrbitCurrentlyReadingBookDto(4, positions = listOf(BookOrbitFileProgressDto(fileId = 42, percentage = 60.0)))
        assertEquals(0L, widget.copy(books = listOf(live)).progressResets().single().snapshot.positionMs)
        val listening = live.copy(positions = emptyList(), audioPosition = EnveAudioPositionDto(globalPositionMs = 900))
        assertEquals(42, bookOrbitActiveEpubFileId(widget.copy(books = listOf(listening)).progressResets().single().snapshot.locatorJson))
        assertTrue(widget.copy(books = listOf(live, listening)).progressResets().isEmpty())
    }

    @Test fun malformedOrMissingHearthResetsLeaveLiveBooksAlone() {
        val widget = json.decodeFromString<BookOrbitCurrentlyReadingWidgetDto>("""{
            "books":[{"bookId":4,"progress":44.0}],
            "resets":[
                null, false,
                {"bookId":"2","fileIds":[2],"kind":"text","resetAt":"$now"},
                {"bookId":2,"fileIds":[1,2],"kind":"text","resetAt":"$now"},
                {"bookId":2,"fileIds":[],"kind":"audio","resetAt":"$now"},
                {"bookId":2,"fileIds":[1,0],"kind":"audio","resetAt":"$now"},
                {"bookId":2,"fileIds":[1,1],"kind":"audio","resetAt":"$now"},
                {"bookId":2,"fileIds":[1],"kind":"audio","resetAt":"yesterday"},
                {"bookId":2,"fileIds":[1],"kind":"unknown","resetAt":"$now"},
                {"bookId":4,"fileIds":[1],"kind":"text","resetAt":"$now"},
                {"bookId":5,"fileIds":[5],"kind":"text","resetAt":"$now"}
            ]
        }""")
        assertEquals(4, widget.books.single().bookId)
        assertEquals("5", widget.progressResets().single().bookId)
        assertTrue(widget.copy(resets = null).progressResets().isEmpty())
        assertTrue(widget.copy(resets = Json.parseToJsonElement("{}")).progressResets().isEmpty())
    }

    @Test fun datedHearthEdgesAreSyncedWithoutBecomingContinueEntries() {
        val book = Book("4", "Atlas", source = BookSource.ENVE_LIBRARY, hasEbook = true, hasAudio = true)
        for (percent in listOf(0.0, 0.05, 99.99, 100.0)) {
            val text = BookOrbitFileProgressDto(fileId = 42, percentage = percent, locator = location, textUpdatedAt = now)
            val audio = EnveAudioPositionDto((percent * 1000).toLong(), percent, now)
            val row = BookOrbitCurrentlyReadingBookDto(4, positions = listOf(text), audioPosition = audio)
            val both = row.continueFeed(book, 42)
            assertTrue(both.books.isEmpty())
            assertEquals(2, both.updates.size)
            val reading = both.updates.single { it.snapshot.locatorJson != null }.snapshot
            assertEquals(location, enveReadiumLocator(reading.locatorJson))
            assertEquals(42, bookOrbitActiveEpubFileId(reading.locatorJson))
            assertEquals(audio.globalPositionMs, both.updates.single { it.snapshot.positionMs != null }.snapshot.positionMs)
            for (update in both.updates) {
                assertEquals((percent / 100).toFloat(), update.snapshot.percentage, 0f)
                assertEquals(timestamp, update.snapshot.updatedAt)
                assertEquals(percent > 99.9, update.snapshot.finished)
                assertFalse(update.snapshot.isReset)
            }
            val listening = row.copy(audioPosition = audio.copy(globalPositionMs = 30_000L, percentage = 30.0)).continueFeed(book, 42)
            assertEquals(AppMediaType.AUDIOBOOK, listening.books.single().mediaType)
            assertEquals(reading, listening.updates.single().snapshot)
            val readingOnly = row.copy(positions = listOf(text.copy(percentage = 42.0))).continueFeed(book, 42)
            assertEquals(AppMediaType.EBOOK, readingOnly.books.single().mediaType)
            assertEquals(audio.globalPositionMs, readingOnly.updates.single().snapshot.positionMs)
            assertTrue(row.continueFeed(book.copy(source = BookSource.BOOKORBIT), 42).updates.isEmpty())
        }
    }

    @Test fun hearthEdgesRequireAnExplicitValidDatedPositionAndMatchingEdition() {
        val book = Book("4", "Atlas", source = BookSource.ENVE_LIBRARY, hasEbook = true, hasAudio = true)
        val text = BookOrbitFileProgressDto(fileId = 42, percentage = 0.0, pageNumber = 1, textUpdatedAt = now)
        val row = BookOrbitCurrentlyReadingBookDto(4, positions = listOf(text))
        assertTrue(row.continueFeed(book, 84).updates.isEmpty())
        assertTrue(row.continueFeed(book.copy(id = "8"), 42).updates.isEmpty())
        assertTrue(requireNotNull(row.continueFeed(book, 42).updates.single().snapshot.locatorJson).contains("\"page\":1"))
        for (date in listOf(null, "bad", "2026-12-12")) {
            val undated = row.copy(positions = listOf(text.copy(textUpdatedAt = date)),
                audioPosition = EnveAudioPositionDto(0L, 0.0, date))
            assertTrue(undated.continueFeed(book, 42).updates.isEmpty())
        }
        for (percent in listOf(null, -1.0, 101.0)) {
            val malformed = row.copy(positions = listOf(text.copy(percentage = percent)),
                audioPosition = EnveAudioPositionDto(0L, percent, now))
            assertTrue(malformed.continueFeed(book, 42).updates.isEmpty())
        }
    }

    @Test fun secondaryAudioTracksMustBelongToBothKnownTrackLists() {
        val tracks = listOf(AudioTrack(0, "one", durationMs = 1000, fileId = "7"),
            AudioTrack(1, "two", durationMs = 1000, fileId = "8"))
        val book = Book("4", "Atlas", source = BookSource.ENVE_LIBRARY, hasEbook = true, hasAudio = true, audioTracks = tracks)
        val row = json.decodeFromString<BookOrbitCurrentlyReadingBookDto>("""{
            "bookId":4,"positions":[{"fileId":42,"percentage":42,"textUpdatedAt":"$now"}],
            "audioFile":{"id":8},"audioPosition":{"currentFileId":8,"percentage":100,"globalPositionMs":2000,"updatedAt":"$now"}
        }""")
        val position = requireNotNull(row.audioPosition)
        assertEquals(2000L, row.continueFeed(book, 42, tracks).updates.single().snapshot.positionMs)
        assertTrue(row.continueFeed(book, 42, tracks.take(1)).updates.isEmpty())
        assertTrue(row.continueFeed(book.copy(audioTracks = tracks.take(1)), 42, tracks).updates.isEmpty())
        for (wrong in listOf(row.copy(audioFile = BookOrbitFileDto(99)), row.copy(audioPosition = position.copy(currentFileId = 99)))) {
            assertTrue(wrong.continueFeed(book, 42).updates.isEmpty())
            val mid = wrong.copy(audioPosition = requireNotNull(wrong.audioPosition).copy(percentage = 50.0))
            assertEquals(AppMediaType.EBOOK, mid.continueFeed(book, 42).books.single().mediaType)
        }
    }

    @Test fun aMixedBookReopensAtItsOwnTextAnchorRegardlessOfWhichDeviceWasNewer() {
        val book = Book("4", "Winter Atlas", source = BookSource.ENVE_LIBRARY,
            connectionId = "home", duration = 18, hasAudio = true, hasEbook = true)
        for (audioTime in listOf(timestamp - 40, timestamp + 40)) {
            val row = BookOrbitCurrentlyReadingBookDto(
                bookId = 4, fileId = 42, progress = 17.777779,
                positions = listOf(BookOrbitFileProgressDto(fileId = 42, percentage = 42.0, locator = location, textUpdatedAt = now)),
                audioPosition = EnveAudioPositionDto(globalPositionMs = 3_200, percentage = 17.777779,
                    updatedAt = Instant.ofEpochMilli(audioTime).toString()),
            )
            val resumes = row.continueFeed(book, 42).books
            val audio = resumes.single { it.mediaType == AppMediaType.AUDIOBOOK }
            val text = resumes.single { it.mediaType == AppMediaType.EBOOK }
            val cached = audio.copy(epubProgress = text.epubProgress, epubLocator = text.epubLocator).toCachedBook()
            assertEquals(audioTime, cached.lastReadTime)
            assertEquals(timestamp, cached.readerUpdatedAt)
            assertEquals(0.42f, cached.readerPercentage, 0.0001f)
            assertEquals(0.177778f, cached.readProgress, 0.0001f)
            val retry = epub.readingWrite(cached.readerPercentage, cached.epubLocator, null, timestamp + 10_000)
            assertEquals(location, retry.text?.locator)
            assertEquals(now, retry.editedAt)
            assertEquals(42.0, retry.percentage, 0.0001)
        }
    }

    @Test fun percentageOnlyReadingKeepsItsEditionAndListeningAloneDoesNotStartTheReader() {
        val audio = Book("4", "Winter Atlas", source = BookSource.ENVE_LIBRARY, hasEbook = true,
            hasAudio = true, lastReadTime = timestamp + 40, readProgress = 0.8f).toCachedBook()
        assertEquals(0f, audio.readerPercentage, 0f)
        assertEquals(0L, audio.readerUpdatedAt)
        val reading = requireNotNull(BookOrbitFileProgressDto(percentage = 20.0, textUpdatedAt = now).toEnveSnapshot(42))
        assertEquals(42, bookOrbitActiveEpubFileId(reading.locatorJson))
        assertEquals(timestamp, audio.copy(epubLocator = reading.locatorJson).readerUpdatedAt)
        val orbit = audio.copy(source = BookSource.BOOKORBIT.name)
        assertEquals(orbit.lastReadTime, orbit.readerUpdatedAt)
        assertEquals(0.8f, orbit.readerPercentage, 0f)
    }

    @Test fun orderedAssetsRoundTripBetweenGlobalAndTrackPositions() {
        assertEquals(LibraryAudioPosition("a", 59_999), manifest.assetAt(59_999))
        assertEquals(LibraryAudioPosition("b", 0), manifest.assetAt(60_000))
        assertEquals(LibraryAudioPosition("b", 90_000), manifest.assetAt(180_000))
        val state = BookOrbitAudiobookPlaybackStateDto("b", positionMs = 12_450, capturedAt = now)
        val result = requireNotNull(manifest.snapshot(state, BookSource.ENVE_LIBRARY))
        assertEquals(timestamp, result.updatedAt)
        assertEquals(72_450L, result.positionMs)
        assertEquals(0.483f, result.percentage, 0.0001f)
        assertEquals(LibraryAudioPosition("b", 12_450), manifest.assetAt(requireNotNull(result.positionMs)))
    }

    @Test fun missingDurationsNeverBecomeZeroLengthTracks() {
        val incomplete = manifest.copy(assets = listOf(first.copy(durationMs = null), second))
        assertThrows(IllegalStateException::class.java) { incomplete.assetAt(10_000) }
        assertNull(incomplete.snapshot(BookOrbitAudiobookPlaybackStateDto("b"), BookSource.ENVE_LIBRARY))
        assertNull(manifest.snapshot(BookOrbitAudiobookPlaybackStateDto("removed"), BookSource.ENVE_LIBRARY))
    }

    @Test fun pdfProgressRoundTripsAnExactOneBasedPageWithoutEpubFields() {
        val saved = EnveReadingProgress(84, 25.0, now, EnveReadingText(page = 4), EnveReadingNarration())
        val snapshot = requireNotNull(saved.snapshot())
        assertEquals(84, bookOrbitActiveEpubFileId(snapshot.locatorJson))
        val write = pdf.readingWrite(snapshot.percentage, snapshot.locatorJson, null, timestamp)
        assertEquals(4, write.text?.page)
        assertNull(write.text?.locator)
        assertEquals("text", write.kind)
        assertEquals(now, write.editedAt)
        assertEquals(1, pdf.readingWrite(0.01f, null, 1, timestamp).text?.page)
        val payload = json.encodeToString(EnveReadingProgressRequest(listOf(write)))
        assertFalse(payload.contains("updatedAt"))
        assertFalse(payload.contains("narration"))
    }

    @Test fun authoritativeResponsesDistinguishExplicitResetsFromMalformedPositions() {
        val empty = EnveReadingProgress(42, 0.0, text = EnveReadingText(), narration = EnveReadingNarration())
        assertNull(empty.authoritativeSnapshot())
        assertNull(empty.snapshot())
        val reset = requireNotNull(empty.copy(resetAt = now).snapshot())
        assertTrue(reset.isReset)
        assertEquals(timestamp, reset.updatedAt)
        assertEquals(42, bookOrbitActiveEpubFileId(reset.locatorJson))
        assertEquals(reset, empty.copy(resetAt = now).authoritativeSnapshot())
        assertNull(empty.copy(resetAt = "yesterday").snapshot())
        assertThrows(IllegalStateException::class.java) { empty.copy(resetAt = "bad-date").authoritativeSnapshot() }
        val position = empty.copy(percentage = 42.0, text = EnveReadingText(locator = location, updatedAt = now))
        assertEquals(location, enveReadiumLocator(position.authoritativeSnapshot()?.locatorJson))
        assertEquals(timestamp, position.authoritativeSnapshot()?.updatedAt)
        assertThrows(IllegalStateException::class.java) { empty.copy(percentage = 20.0).authoritativeSnapshot() }
        assertThrows(IllegalStateException::class.java) { position.copy(percentage = 110.0).authoritativeSnapshot() }
        assertThrows(IllegalStateException::class.java) { empty.copy(updatedAt = "bad-date").authoritativeSnapshot() }
    }

    @Test fun invalidOrForeignAnchorsCannotCrossEditions() {
        val files = listOf(epub, pdf, BookOrbitFileDto(5, "mp3", "content"))
        assertEquals(pdf, enveReadingFile(files, """{"providerFileId":"84"}"""))
        assertNull(enveReadingFile(files, """{"providerFileId":"5"}"""))
        assertNull(enveReadingFile(files, """{"providerFileId":"999"}"""))
        val native = """{"href":"chapter.xhtml","locations":{"totalProgression":0.65}}"""
        assertNull(epub.readingWrite(0.65f, native, 12, timestamp).text)
        assertNull(ReaderAnnotation("id", "book", cfi = native).bookOrbitCfi())
        val locator = enveLocalReadiumLocator(location, 0.65f, 42, timestamp)
        val write = epub.readingWrite(0.65f, locator, 12, timestamp)
        assertEquals(location, write.text?.locator)
        assertNull(write.text?.page)
    }

    @Test fun audioBookmarksUseASeparateIdentityAndPreserveMillisecondsAndNotes() {
        val id = "1389978b-d96b-4766-85f3-376501db4148"
        val row = EnveAudioBookmark(id, 8, 12345, "Chapter 2", "Take a look", null, now, now).toReaderAnnotation()
        assertEquals("audio-bookmark:$id", row.serverId)
        assertEquals("enve_library", row.providerSource)
        assertEquals(12345L, row.audioPositionMs)
        assertEquals("Take a look", row.note)
        assertFalse(row.syncDirty)
    }
}

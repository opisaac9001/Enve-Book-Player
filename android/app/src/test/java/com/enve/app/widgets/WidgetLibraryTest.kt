package com.enve.app.widgets

import androidx.compose.ui.unit.dp
import com.enve.app.readium.ReadAloudPlaybackState
import com.enve.core.data.model.AppMediaType
import com.enve.core.data.model.Book
import com.enve.core.data.model.BookSource
import com.enve.engine.library.LibraryEditionLink
import com.enve.engine.playback.NowPlaying
import com.enve.engine.playback.PlaybackQueueItem
import com.enve.engine.playback.PlaybackQueueOrigin
import com.enve.engine.playback.PlaybackTransport
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WidgetLibraryTest {
    private val ebook = book("ebook", AppMediaType.EBOOK)
    private val audio = book("audio", AppMediaType.AUDIOBOOK).copy(duration = 7_200L, currentTime = 1_800L,
        coverUrl = "https://library.example/covers/audio?token=secret")
    private val other = book("other", AppMediaType.AUDIOBOOK).copy(duration = 3_600L)
    private val followCover = WidgetDemand(covers = listOf(CoverWidgetConfig()))

    @Test fun noPlacedWidgetsPublishesNothing() {
        val build = buildWidgetLibrary(WidgetDemand(), listOf(audio), emptyList(), emptyList(), listOf(audio), WidgetLiveAudio())
        assertTrue(build.snapshot.entries.isEmpty())
        assertTrue(build.coverUrls.isEmpty())
    }

    @Test fun followingCoverUsesTheSameBookAsYourHearth() {
        val build = buildWidgetLibrary(followCover, listOf(ebook, audio), listOf(queued(other)), emptyList(),
            listOf(ebook, audio, other), WidgetLiveAudio())
        assertEquals(selectWidgetBook(listOf(ebook, audio), listOf(queued(other)), emptyList(), listOf(ebook, audio, other)).book?.uniqueKey,
            build.snapshot.currentKey)
        assertEquals(setOf(ebook.uniqueKey), build.snapshot.entries.keys)
    }

    @Test fun currentCoverAndShelfFollowNewlyOpenedBooksBeforeProgressIsRecorded() {
        val demand = WidgetDemand(covers = listOf(CoverWidgetConfig()), shelves = listOf(ShelfWidgetConfig()))
        val library = listOf(audio, ebook)
        val reading = buildWidgetLibrary(demand, emptyList(), emptyList(), emptyList(), library, WidgetLiveAudio(), ebook.uniqueKey)
        assertEquals(ebook.uniqueKey, reading.snapshot.currentKey)
        assertEquals(listOf(ebook.uniqueKey), reading.snapshot.shelf)
        val playing = buildWidgetLibrary(demand, emptyList(), emptyList(), emptyList(), library,
            WidgetLiveAudio(audio.uniqueKey, isPlaying = true), ebook.uniqueKey)
        assertEquals(audio.uniqueKey, playing.snapshot.currentKey)
        assertEquals(listOf(audio.uniqueKey, ebook.uniqueKey), playing.snapshot.shelf)
    }

    @Test fun pinnedCoverResolvesAnyLibraryBookWithoutFollowingCurrent() {
        val demand = WidgetDemand(covers = listOf(CoverWidgetConfig(pinnedKey = other.uniqueKey)))
        val build = buildWidgetLibrary(demand, listOf(audio), emptyList(), emptyList(), listOf(audio, other), WidgetLiveAudio())
        assertNull(build.snapshot.currentKey)
        assertEquals(setOf(other.uniqueKey), build.snapshot.entries.keys)
        assertEquals(3_600L, build.snapshot.entries.getValue(other.uniqueKey).remainingSeconds)
    }

    @Test fun automaticShelfKeepsContinueOrderThenListeningQueueWithoutDuplicates() {
        val next = book("next", AppMediaType.AUDIOBOOK)
        val shelf = automaticShelf(listOf(audio, ebook), listOf(queued(ebook), queued(audio), queued(next), queued(next)))
        assertEquals(listOf(audio.uniqueKey, ebook.uniqueKey, next.uniqueKey), shelf)
    }

    @Test fun automaticShelfIsCapped() {
        val many = (0 until 20).map { book("b$it", AppMediaType.AUDIOBOOK) }
        assertEquals(MAX_SHELF_BOOKS, automaticShelf(many, emptyList()).size)
    }

    @Test fun pinnedShelfDoesNotComputeAutomaticShelf() {
        val demand = WidgetDemand(shelves = listOf(ShelfWidgetConfig(listOf(other.uniqueKey, ebook.uniqueKey))))
        val build = buildWidgetLibrary(demand, listOf(audio), emptyList(), emptyList(), listOf(audio, other, ebook), WidgetLiveAudio())
        assertTrue(build.snapshot.shelf.isEmpty())
        assertEquals(setOf(other.uniqueKey, ebook.uniqueKey), build.snapshot.entries.keys)
    }

    @Test fun entriesNeverPersistCoverUrlsOrTokens() {
        val build = buildWidgetLibrary(followCover, listOf(audio), emptyList(), emptyList(), listOf(audio), WidgetLiveAudio())
        val entry = build.snapshot.entries.getValue(audio.uniqueKey)
        assertNull(entry.book.coverUrl)
        assertEquals(sha256(audio.coverUrl!!), entry.coverIdentity)
        assertEquals(audio.coverUrl, build.coverUrls[audio.uniqueKey])
    }

    @Test fun liveAudioDrivesProgressAndRemainingTimeForTheExactBookOnly() {
        val live = WidgetLiveAudio(audio.uniqueKey, isPlaying = true, positionMs = 3_600_000L, durationMs = 7_200_000L)
        val demand = WidgetDemand(shelves = listOf(ShelfWidgetConfig()))
        val build = buildWidgetLibrary(demand, listOf(audio, other), emptyList(), emptyList(), listOf(audio, other), live)
        val playing = build.snapshot.entries.getValue(audio.uniqueKey)
        assertEquals(0.5f, playing.progress, 0.001f)
        assertEquals(3_600L, playing.remainingSeconds)
        assertTrue(build.snapshot.showsPause(playing))
        assertFalse(build.snapshot.showsPause(build.snapshot.entries.getValue(other.uniqueKey)))
    }

    @Test fun remainingTimeIsRoundedToMinutesAndEbooksHaveNone() {
        val live = WidgetLiveAudio(audio.uniqueKey, positionMs = 1_000L, durationMs = 7_200_000L)
        val demand = WidgetDemand(shelves = listOf(ShelfWidgetConfig()))
        val build = buildWidgetLibrary(demand, listOf(audio, ebook), emptyList(), emptyList(), listOf(audio, ebook), live)
        assertEquals(7_140L, build.snapshot.entries.getValue(audio.uniqueKey).remainingSeconds)
        assertNull(build.snapshot.entries.getValue(ebook.uniqueKey).remainingSeconds)
        assertEquals("1h 59m left", formatRemaining(7_140L))
        assertEquals("<1m left", formatRemaining(30L))
    }

    @Test fun liveAudioRequiresLoadedMediaForTheSameBook() {
        val now = NowPlaying(audio.id, audio.uniqueKey, audio.title, null, null)
        val idle = ReadAloudPlaybackState()
        assertEquals(audio.uniqueKey, liveAudio(now, PlaybackTransport(true, true, 1L, 2L, 1f, audio.id), idle).key)
        assertNull(liveAudio(now, PlaybackTransport(false, false, 0L, 0L, 1f, audio.id), idle).key)
        assertNull(liveAudio(now, PlaybackTransport(true, true, 1L, 2L, 1f, "different"), idle).key)
    }

    @Test fun activeNarrationIsTheLiveAudioAndKeepsItsSession() {
        val readAlong = ebook.copy(readAlongAvailable = true)
        val narration = ReadAloudPlaybackState(sessionId = "session", bookKey = readAlong.uniqueKey, hasMediaItem = true)
        val live = liveAudio(null, PlaybackTransport.Empty, narration)
        assertEquals(readAlong.uniqueKey, live.key)
        assertEquals("session", live.readAlongSessionId)
        val snapshot = WidgetLibrarySnapshot(liveKey = live.key, readAlongSessionId = live.readAlongSessionId)
        assertTrue(snapshot.playsAudio(WidgetBookEntry(readAlong, readerBook = readAlong)))
        assertFalse(WidgetLibrarySnapshot().playsAudio(WidgetBookEntry(readAlong, readerBook = readAlong)))
    }

    @Test fun tapRoutingPlaysAudioAndReadsEbooks() {
        val snapshot = WidgetLibrarySnapshot()
        val ebookEntry = WidgetBookEntry(ebook, readerBook = ebook)
        val paired = WidgetBookEntry(audio.copy(hasEbook = true), readerBook = audio.copy(hasEbook = true))
        assertFalse(snapshot.playsAudio(ebookEntry))
        assertTrue(snapshot.playsAudio(WidgetBookEntry(audio)))
        assertTrue(snapshot.playsAudio(paired))
        assertTrue(snapshot.accessibilityLabel(ebookEntry).startsWith("Read ebook"))
        assertTrue(snapshot.accessibilityLabel(WidgetBookEntry(audio)).startsWith("Play audio"))
    }

    @Test fun linkedEditionSuppliesTheReaderBook() {
        val byKey = listOf(audio, ebook).associateBy { it.uniqueKey }
        assertEquals(ebook, readerBookFor(audio, listOf(LibraryEditionLink(ebook.uniqueKey, audio.uniqueKey)), byKey))
        assertNull(readerBookFor(audio, emptyList(), byKey))
    }

    @Test fun configKeysAreScopedByProfileAndExactWidgetId() {
        val owner = WidgetConfigStore.key(WidgetKind.COVER, "owner", 12)
        val child = WidgetConfigStore.key(WidgetKind.COVER, "child", 12)
        val unrelated = WidgetConfigStore.key(WidgetKind.SHELF, "owner", 112)
        assertTrue(owner != child)
        assertEquals(setOf(owner, child),
            WidgetConfigStore.keysForWidgets(listOf(owner, child, unrelated, "placements"), setOf(12)).toSet())
    }

    @Test fun restoredWidgetIdsAreRemappedWithoutCollisions() {
        val five = WidgetConfigStore.key(WidgetKind.COVER, "owner", 5)
        val seven = WidgetConfigStore.key(WidgetKind.SHELF, "owner", 7)
        val renamed = WidgetConfigStore.remappedKeys(listOf(five, seven, "placements"), mapOf(5 to 7, 7 to 9))
        assertEquals(mapOf(five to WidgetConfigStore.key(WidgetKind.COVER, "owner", 7),
            seven to WidgetConfigStore.key(WidgetKind.SHELF, "owner", 9)), renamed)
    }

    @Test fun corruptOrMissingConfigFallsBackToFollowingCurrent() {
        assertEquals(CoverWidgetConfig(), WidgetConfigStore.decodeCover(null))
        assertEquals(CoverWidgetConfig(), WidgetConfigStore.decodeCover("{not json"))
        assertEquals(ShelfWidgetConfig(), WidgetConfigStore.decodeShelf("[]"))
        val keys = (0 until 20).map { "k$it" }
        assertEquals(MAX_SHELF_BOOKS,
            WidgetConfigStore.decodeShelf("""{"pinnedKeys":[${keys.joinToString { "\"$it\"" }}]}""").pinnedKeys.size)
    }

    @Test fun demandTracksWhatEachPlacedWidgetNeeds() {
        val demand = WidgetDemand(
            covers = listOf(CoverWidgetConfig(pinnedKey = "a"), CoverWidgetConfig()),
            shelves = listOf(ShelfWidgetConfig(listOf("b", "a"))),
        )
        assertTrue(demand.needsCurrent)
        assertFalse(demand.needsAutomaticShelf)
        assertEquals(listOf("a", "b"), demand.pinnedKeys)
    }

    @Test fun searchMatchesEveryTermAcrossTitleAuthorAndSeries() {
        val dune = book("dune", AppMediaType.AUDIOBOOK).copy(title = "Dune", author = "Frank Herbert", seriesName = "Dune Chronicles")
        val messiah = book("messiah", AppMediaType.EBOOK).copy(title = "Dune Messiah", author = "Frank Herbert")
        val hobbit = book("hobbit", AppMediaType.EBOOK).copy(title = "The Hobbit", author = "Tolkien")
        assertEquals(listOf(dune, messiah), searchWidgetBooks(listOf(hobbit, messiah, dune), "dune herbert"))
        assertEquals(listOf(hobbit), searchWidgetBooks(listOf(hobbit, messiah, dune), "  TOLKIEN "))
        assertEquals(3, searchWidgetBooks(listOf(hobbit, messiah, dune, dune), "").size)
    }

    @Test fun shelfGridFitsFourByTwoAndFourByFour() {
        val wide = shelfGrid(350.dp, 180.dp, 20.dp)
        assertEquals(1, wide.rows)
        assertEquals(4, wide.columns)
        assertFalse(wide.showTitles)
        val large = shelfGrid(350.dp, 380.dp, 20.dp)
        assertTrue(large.rows >= 2)
        assertTrue(large.showTitles)
    }

    private fun queued(book: Book) = PlaybackQueueItem(book, PlaybackQueueOrigin.MANUAL)
    private fun book(id: String, type: AppMediaType) = Book(id = id, title = id, source = BookSource.LOCAL, mediaType = type)
}

package com.enve.hearth.home

import com.enve.core.data.model.AppMediaType
import com.enve.core.data.model.Book
import com.enve.core.data.model.BookSource
import com.enve.core.data.model.Chapter
import com.enve.engine.library.LibraryEditionLink
import com.enve.hearth.library.SourceAction
import com.enve.hearth.library.SourceAttention
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HomeShelfPlanningTest {

    private val ebook = Book(id = "e", title = "Story", mediaType = AppMediaType.EBOOK, readProgress = 0.40f, isDownloaded = true)
    private val audiobook = Book(id = "a", title = "Story", mediaType = AppMediaType.AUDIOBOOK, duration = 1000, currentTime = 200)
    private val link = LibraryEditionLink(ebookKey = ebook.uniqueKey, audiobookKey = audiobook.uniqueKey)

    @Test
    fun linkedCompanionsPairBothEditionsOnlyWhenBothArePresent() {
        val companions = linkedCompanions(listOf(ebook, audiobook), listOf(link))
        assertEquals(audiobook, companions[ebook.uniqueKey])
        assertEquals(ebook, companions[audiobook.uniqueKey])
        assertTrue(linkedCompanions(listOf(ebook), listOf(link)).isEmpty())
    }

    @Test
    fun positionsDifferIgnoresTinyDrift() {
        assertTrue(positionsDiffer(ebook, audiobook))
        assertEquals(false, positionsDiffer(ebook, audiobook.copy(currentTime = 402)))
    }

    @Test
    fun offlineShelfListsReadyItemsFirstAndExplainsMissingLinkedEdition() {
        val ready = Book(id = "r", title = "Ready", mediaType = AppMediaType.AUDIOBOOK, isDownloaded = true)
        val items = offlineShelf(listOf(ebook, ready), listOf(ebook, audiobook, ready), listOf(link), readingEnabled = true)
        assertEquals(listOf(ready.uniqueKey, ebook.uniqueKey), items.map { it.book.uniqueKey })
        assertEquals(listOf(null, "Audiobook not downloaded"), items.map { it.missing })
    }

    @Test
    fun offlineShelfShowsLinkedPairOnceWhenBothAreDownloaded() {
        val downloadedAudio = audiobook.copy(isDownloaded = true)
        val items = offlineShelf(listOf(ebook, downloadedAudio), listOf(ebook, downloadedAudio), listOf(link), readingEnabled = true)
        assertEquals(listOf(OfflineItem(ebook, null)), items)
    }

    @Test
    fun offlineShelfIgnoresMissingEbookWhenReadingIsOff() {
        val downloadedAudio = audiobook.copy(isDownloaded = true)
        val items = offlineShelf(listOf(downloadedAudio), listOf(ebook.copy(isDownloaded = false), downloadedAudio), listOf(link), readingEnabled = false)
        assertEquals(listOf(OfflineItem(downloadedAudio, null)), items)
    }

    @Test
    fun timedChoicesCountWholeChaptersThatFitAtNarrationSpeed() {
        val book = audiobook.copy(
            currentTime = 300,
            chapters = listOf(
                Chapter(0, "One", 0, 600),
                Chapter(1, "Two", 600, 1200),
                Chapter(2, "Three", 1200, 3000),
            ),
        )
        assertEquals(listOf(TimedChoice(book, 1, 5, 1f)), timedChoices(listOf(book), 10, 1f))
        assertEquals(listOf(TimedChoice(book, 2, 8, 2f)), timedChoices(listOf(book), 10, 2f))
        assertEquals(listOf(TimedChoice(book, 2, 15, 1f)), timedChoices(listOf(book), 15, 1f))
        assertTrue(timedChoices(listOf(book), 4, 1f).isEmpty())
    }

    @Test
    fun timedChoicesPreferLiveSpeedForTheLoadedBook() {
        val chapters = listOf(Chapter(0, "One", 0, 600), Chapter(1, "Two", 600, 1200))
        val loaded = audiobook.copy(id = "loaded", currentTime = 0, chapters = chapters)
        val other = audiobook.copy(id = "other", currentTime = 0, chapters = chapters)
        val choices = timedChoices(listOf(loaded, other), 10, 1f, mapOf(loaded.uniqueKey to 2f))
        assertEquals(listOf(TimedChoice(loaded, 2, 10, 2f), TimedChoice(other, 1, 10, 1f)), choices)
    }

    @Test
    fun resumeActionsLeadWithTheCardEditionAndRespectReadingMode() {
        assertEquals(
            listOf(ResumeAction(ResumeMode.READ, ebook), ResumeAction(ResumeMode.LISTEN, audiobook)),
            resumeActions(ebook, audiobook, readingEnabled = true),
        )
        assertEquals(
            listOf(ResumeAction(ResumeMode.LISTEN, audiobook), ResumeAction(ResumeMode.READ, ebook)),
            resumeActions(audiobook, ebook, readingEnabled = true),
        )
        assertEquals(listOf(ResumeAction(ResumeMode.LISTEN, audiobook)), resumeActions(ebook, audiobook, readingEnabled = false))
        assertEquals(listOf(ResumeAction(ResumeMode.LISTEN, audiobook)), resumeActions(audiobook, null, readingEnabled = true))
    }

    @Test
    fun linkedEditionsAcrossProvidersCollapseIntoOneResumeCard() {
        val combinations = listOf(
            BookSource.KOMGA to BookSource.AUDIOBOOKSHELF,
            BookSource.GRIMMORY to BookSource.PLEX,
            BookSource.LOCAL to BookSource.AUDIOBOOKSHELF,
            BookSource.STORYTELLER to BookSource.LOCAL,
        )
        combinations.forEach { (ebookSource, audioSource) ->
            val e = ebook.copy(source = ebookSource, connectionId = "${ebookSource.name}-1")
            val a = audiobook.copy(source = audioSource, connectionId = "${audioSource.name}-1")
            val links = listOf(LibraryEditionLink(e.uniqueKey, a.uniqueKey))
            val (listening, reading) = splitContinueShelves(listOf(a, e), links)
            assertEquals("$ebookSource + $audioSource", listOf(e), reading)
            assertTrue(listening.isEmpty())
            val companions = linkedCompanions(listOf(a, e), links)
            assertEquals(2, resumeActions(e, companions[e.uniqueKey], readingEnabled = true).size)
        }
    }

    @Test
    fun linkedEditionsOnTwoConnectionsOfTheSameProviderStayDistinct() {
        val e = ebook.copy(source = BookSource.AUDIOBOOKSHELF, connectionId = "home")
        val a = audiobook.copy(id = "e", source = BookSource.AUDIOBOOKSHELF, connectionId = "work")
        val companions = linkedCompanions(listOf(e, a), listOf(LibraryEditionLink(e.uniqueKey, a.uniqueKey)))
        assertEquals(a, companions[e.uniqueKey])
        assertEquals(e, companions[a.uniqueKey])
    }

    @Test
    fun timedChoicesSkipEbooksFinishedBooksAndBooksWithoutChapters() {
        val chapters = listOf(Chapter(0, "One", 0, 60))
        val books = listOf(
            ebook.copy(chapters = chapters),
            audiobook.copy(currentTime = 0, isFinished = true, chapters = chapters),
            audiobook.copy(id = "plain", currentTime = 0),
        )
        assertTrue(timedCandidates(books).isEmpty())
        assertTrue(timedChoices(books, 60, 1f).isEmpty())
    }

    @Test
    fun serverActionsExplainOfflineAndSourceIssuesButAllowLocalFiles() {
        val remote = audiobook.copy(source = BookSource.AUDIOBOOKSHELF, connectionId = "abs")
        assertTrue(serverActions(remote, networkAvailable = false, attention = emptyList()) is ServerActions.Unavailable)
        val issue = SourceAttention("abs", "Home ABS", "Server is unreachable.", SourceAction.RETRY)
        assertEquals(
            ServerActions.Unavailable("Home ABS: Server is unreachable."),
            serverActions(remote, networkAvailable = true, attention = listOf(issue)),
        )
        assertEquals(ServerActions.Available, serverActions(remote, networkAvailable = true, attention = emptyList()))
        assertEquals(ServerActions.Available, serverActions(audiobook.copy(source = BookSource.LOCAL), networkAvailable = false, attention = emptyList()))
    }

    @Test
    fun downloadActionIsOfferedOnlyForReachableUndownloadedServerEditions() {
        val remote = audiobook.copy(source = BookSource.AUDIOBOOKSHELF, connectionId = "abs")
        val offline = ServerActions.Unavailable("You're offline.")
        assertEquals(DownloadAction.AVAILABLE, downloadAction(remote, supported = true, ServerActions.Available))
        assertEquals(DownloadAction.BLOCKED, downloadAction(remote, supported = true, offline))
        assertEquals(DownloadAction.NONE, downloadAction(remote, supported = false, ServerActions.Available))
        assertEquals(DownloadAction.NONE, downloadAction(remote.copy(isDownloaded = true), supported = true, ServerActions.Available))
        assertEquals(DownloadAction.NONE, downloadAction(remote.copy(source = BookSource.LOCAL), supported = true, offline))
    }
}

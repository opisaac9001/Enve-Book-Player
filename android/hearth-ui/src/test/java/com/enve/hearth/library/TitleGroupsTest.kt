package com.enve.hearth.library

import com.enve.core.data.model.AppMediaType
import com.enve.core.data.model.Book
import com.enve.core.data.model.BookSource
import com.enve.engine.library.LibraryEditionLink
import com.enve.engine.library.LibraryOfflineReadiness
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TitleGroupsTest {
    @Test fun playAllFollowsAuthorSectionsAndOnlyUsesReachableAudio() {
        val opening = audio("first", series = "Saga", number = "1")
        val linked = ebook("linked", series = "Saga", number = "1")
        val later = audio("second", series = "Saga", number = "2⅔")
        val offline = audio("other", series = "Saga", number = "2")
        val standalone = audio("single")
        val groups = groupEditions(listOf(standalone, later, offline, linked, opening, ebook("text")), listOf(link(linked, opening)))
        val sections = filterSections(BookFilter(BookFilterKind.AUTHOR, "Alba"), groups)
        val readiness = mapOf(
            opening.uniqueKey to LibraryOfflineReadiness(listen = true),
            later.uniqueKey to LibraryOfflineReadiness(server = true),
            standalone.uniqueKey to LibraryOfflineReadiness(server = true),
            offline.uniqueKey to LibraryOfflineReadiness(),
        )
        assertEquals(listOf(opening, later, standalone), sections.playableBooks(readiness))
        assertTrue(sections.playableBooks(emptyMap()).isEmpty())
    }

    @Test fun authorGroupsSeriesInReadingOrderBeforeStandaloneBooks() {
        val books = listOf(
            audio("a", series = "Saga", number = "10"),
            ebook("b", series = "Saga", number = "2.5"),
            ebook("c", series = "Saga", number = "2"),
            ebook("single"),
        )
        val sections = filterSections(BookFilter(BookFilterKind.AUTHOR, "Writer"), groupEditions(books, emptyList()))
        assertEquals(listOf("Saga", null), sections.map { it.series })
        assertEquals(listOf("c", "b", "a"), sections.first().groups.map { it.primary.id })
    }

    private fun audio(id: String, title: String = "Title $id", connection: String = "abs", series: String? = null, number: String? = null) =
        Book(id = id, title = title, source = BookSource.AUDIOBOOKSHELF, connectionId = connection, mediaType = AppMediaType.AUDIOBOOK, seriesName = series, seriesNumber = number)

    private fun ebook(id: String, title: String = "Title $id", connection: String = "grim", series: String? = null, number: String? = null) =
        Book(id = id, title = title, source = BookSource.GRIMMORY, connectionId = connection, mediaType = AppMediaType.EBOOK, seriesName = series, seriesNumber = number)

    private fun link(ebook: Book, audio: Book) = LibraryEditionLink(ebook.uniqueKey, audio.uniqueKey)

    @Test
    fun linkedEditionsShareOneTitleWithBothFormats() {
        val a = audio("1")
        val e = ebook("9")
        val groups = groupEditions(listOf(a, e), listOf(link(e, a)))
        assertEquals(1, groups.size)
        assertEquals(a.uniqueKey, groups.single().key)
        assertEquals(listOf(EditionFormat.LISTEN, EditionFormat.READ), groups.single().formats)
        assertEquals(listOf(a, e), groups.single().editions)
    }

    @Test
    fun ambiguousLinksStaySeparate() {
        val a = audio("1")
        val e1 = ebook("9")
        val e2 = ebook("10")
        val groups = groupEditions(listOf(a, e1, e2), listOf(link(e1, a), link(e2, a)))
        assertEquals(3, groups.size)
        assertTrue(groups.all { it.editions.size == 1 })
    }

    @Test
    fun matchingTitlesWithoutLinkStaySeparate() {
        val a = audio("1", title = "Dune")
        val e = ebook("9", title = "Dune")
        assertEquals(2, groupEditions(listOf(a, e), emptyList()).size)
    }

    @Test
    fun linkBetweenSameMediaTypeIsIgnored() {
        val first = audio("1")
        val second = audio("2", connection = "plex")
        assertEquals(2, groupEditions(listOf(first, second), listOf(LibraryEditionLink(first.uniqueKey, second.uniqueKey))).size)
    }

    @Test
    fun linkedPartnerOutsideResultsIsUsedFromPool() {
        val a = audio("1", series = "Saga", number = "1")
        val e = ebook("9")
        val groups = groupEditions(listOf(a), listOf(link(e, a)), mapOf(e.uniqueKey to e))
        assertEquals(listOf(a, e), groups.single().editions)
    }

    @Test
    fun seriesResultsAreOrderedAndDeduped() {
        val a2 = audio("2", series = "Saga", number = "2")
        val a1 = audio("1", series = "Saga", number = "1")
        val e1 = ebook("9", series = "saga", number = "1")
        val other = audio("3", series = "Other", number = "1")
        val groups = filterTitleGroups(BookFilter(BookFilterKind.SERIES, "Saga"), listOf(a2, other, e1, a1), listOf(link(e1, a1)))
        assertEquals(2, groups.size)
        assertEquals(listOf(1.0, 2.0), groups.map { it.seriesPosition })
        assertEquals(2, groups.first().editions.size)
    }

    @Test
    fun filtersMatchEachKind() {
        val book = audio("1", series = "Saga").copy(
            author = "Ann Leckie, Jo Walton",
            narrator = "Adjoa Andoh",
            categories = listOf("Science Fiction"),
        )
        assertTrue(BookFilter(BookFilterKind.AUTHOR, "jo walton").matches(book))
        assertFalse(BookFilter(BookFilterKind.AUTHOR, "Walton").matches(book))
        assertTrue(BookFilter(BookFilterKind.NARRATOR, "Adjoa Andoh").matches(book))
        assertTrue(BookFilter(BookFilterKind.SERIES, " saga ").matches(book))
        assertTrue(BookFilter(BookFilterKind.GENRE, "science fiction").matches(book))
        assertFalse(BookFilter(BookFilterKind.GENRE, "Fantasy").matches(book))
    }

    @Test
    fun nextAudioPrefersSameConnection() {
        val current = audio("1", series = "Saga", number = "1")
        val nextPlex = audio("20", connection = "plex", series = "Saga", number = "2")
        val nextAbs = audio("2", series = "Saga", number = "2")
        val groups = filterTitleGroups(BookFilter(BookFilterKind.SERIES, "Saga"), listOf(current, nextPlex, nextAbs), emptyList())
        val next = nextSeriesAudio(current, groups) { true }
        assertEquals(nextAbs, next?.book)
        assertEquals(2.0, next?.position)
    }

    @Test
    fun ambiguousNextNumberDoesNotDownloadAnArbitraryEdition() {
        val first = audio("1", series = "Saga", number = "1")
        val second = audio("2", series = "Saga", number = "2")
        val duplicate = second.copy(id = "other")
        val groups = groupEditions(listOf(first, second, duplicate), emptyList())
        assertNull(nextSeriesAudio(first, groups) { true })
    }

    @Test
    fun nextAudioSkipsDownloadedAndUndownloadable() {
        val current = audio("1", series = "Saga", number = "1")
        val downloaded = audio("2", series = "Saga", number = "2").copy(isDownloaded = true)
        val blocked = audio("3", connection = "plex", series = "Saga", number = "2")
        val groups = filterTitleGroups(BookFilter(BookFilterKind.SERIES, "Saga"), listOf(current, downloaded, blocked), emptyList())
        assertNull(nextSeriesAudio(current, groups) { it != blocked })
    }

    @Test
    fun nextAudioIgnoresEbookOnlyAndPicksLinkedAudio() {
        val current = audio("1", series = "Saga", number = "1")
        val nextEbook = ebook("9", series = "Saga", number = "2")
        val nextAudio = audio("2", connection = "plex", series = "Saga", number = "2")
        val groups = filterTitleGroups(
            BookFilter(BookFilterKind.SERIES, "Saga"),
            listOf(current, nextEbook, nextAudio),
            listOf(link(nextEbook, nextAudio)),
        )
        assertEquals(nextAudio, nextSeriesAudio(current, groups) { true }?.book)
        assertNull(nextSeriesAudio(current, filterTitleGroups(BookFilter(BookFilterKind.SERIES, "Saga"), listOf(current, nextEbook), emptyList())) { true })
    }

    @Test
    fun nextAudioIsNullAtSeriesEnd() {
        val first = audio("1", series = "Saga", number = "1")
        val last = audio("2", series = "Saga", number = "2")
        val groups = filterTitleGroups(BookFilter(BookFilterKind.SERIES, "Saga"), listOf(first, last), emptyList())
        assertNull(nextSeriesAudio(last, groups) { true })
    }

    @Test
    fun fractionalPositionsAdvanceToTheNearestEntry() {
        val current = audio("1", series = "Saga", number = "1")
        val novella = audio("15", series = "Saga", number = "1.5")
        val second = audio("2", series = "Saga", number = "2")
        val groups = filterTitleGroups(BookFilter(BookFilterKind.SERIES, "Saga"), listOf(second, novella, current), emptyList())
        val next = nextSeriesAudio(current, groups) { true }
        assertEquals(novella, next?.book)
        assertEquals("Saga · #1.5", seriesLabel("Saga", next?.position))
        assertEquals("#2", "#" + seriesPositionLabel(2.0))
    }
}

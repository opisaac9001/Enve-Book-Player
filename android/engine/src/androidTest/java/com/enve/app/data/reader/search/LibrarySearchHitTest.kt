package com.enve.app.data.reader.search

import com.enve.core.data.model.AppMediaType
import com.enve.core.data.model.Book
import com.enve.core.data.model.BookSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.readium.r2.shared.publication.Locator
import org.readium.r2.shared.util.Url
import org.readium.r2.shared.util.mediatype.MediaType

class LibrarySearchHitTest {

    @Test
    fun selectSurroundingMatchesPrioritizesNearestEarlierAndNearestAhead() {
        val before = listOf(
            match("ch10.xhtml", 0.50, EbookSearchPositionRelation.BEFORE_OR_AT, "b1"),
            match("ch13.xhtml", 0.70, EbookSearchPositionRelation.BEFORE_OR_AT, "b2"),
            match("ch14.xhtml", 0.74, EbookSearchPositionRelation.BEFORE_OR_AT, "b3"),
        )
        val ahead = listOf(
            match("ch15.xhtml", 0.78, EbookSearchPositionRelation.AHEAD, "a1"),
            match("ch17.xhtml", 0.85, EbookSearchPositionRelation.AHEAD, "a2"),
            match("ch19.xhtml", 0.95, EbookSearchPositionRelation.AHEAD, "a3"),
        )
        val unknown = listOf(
            match("ch1.xhtml", 0.05, EbookSearchPositionRelation.UNKNOWN, "u1"),
            match("ch2.xhtml", 0.10, EbookSearchPositionRelation.UNKNOWN, "u2"),
        )

        assertEquals(
            listOf("b2", "b3", "a1"),
            selectSurroundingMatches(before, ahead, unknown, limit = 3).map { it.key },
        )
        assertEquals(
            listOf("b3", "a1", "a2"),
            selectSurroundingMatches(listOf(before.last()), ahead, unknown, limit = 3).map { it.key },
        )
        assertEquals(
            listOf("b1", "b2", "b3"),
            selectSurroundingMatches(before, emptyList(), unknown, limit = 3).map { it.key },
        )
        assertEquals(
            listOf("a1", "a2", "a3"),
            selectSurroundingMatches(emptyList(), ahead, unknown, limit = 3).map { it.key },
        )
        assertEquals(
            listOf("u1", "u2"),
            selectSurroundingMatches(emptyList(), emptyList(), unknown, limit = 3).map { it.key },
        )
    }

    @Test
    fun hideUnreadHidesAheadAndUnknownSnippetsAndBooksSafely() {
        val bookMid = book("b1", "Late Book")
        val bookAheadOnly = book("b2", "Ahead Only")
        val bookUnopened = book("b3", "Unopened Book")
        val bookLegacy = book("b4", "Legacy Group")

        val groupMid = LibrarySearchGroup(
            book = bookMid,
            matches = emptyList(),
            hasMore = true,
            savedPlace = EbookSavedPlace(href = "ch14.xhtml", progression = 0.5, totalProgression = 0.75, sectionTitle = "Chapter 14"),
            beforeMatches = listOf(
                match("ch12.xhtml", 0.65, EbookSearchPositionRelation.BEFORE_OR_AT, "m-b1"),
                match("ch13.xhtml", 0.70, EbookSearchPositionRelation.BEFORE_OR_AT, "m-b2"),
                match("ch14.xhtml", 0.74, EbookSearchPositionRelation.BEFORE_OR_AT, "m-b3"),
            ),
            aheadMatches = listOf(
                match("ch15.xhtml", 0.79, EbookSearchPositionRelation.AHEAD, "m-a1"),
                match("ch16.xhtml", 0.84, EbookSearchPositionRelation.AHEAD, "m-a2"),
            ),
            hasMoreBefore = true,
            hasMoreAhead = true,
        )
        val groupAheadOnly = LibrarySearchGroup(
            book = bookAheadOnly,
            matches = emptyList(),
            hasMore = false,
            savedPlace = EbookSavedPlace(href = "ch1.xhtml", progression = 0.05, totalProgression = 0.05),
            aheadMatches = listOf(
                match("ch8.xhtml", 0.40, EbookSearchPositionRelation.AHEAD, "a-only-1"),
            ),
        )
        val groupUnopened = LibrarySearchGroup(
            book = bookUnopened,
            matches = emptyList(),
            hasMore = false,
            savedPlace = null,
            unknownMatches = listOf(
                match("ch1.xhtml", 0.02, EbookSearchPositionRelation.UNKNOWN, "u-1"),
                match("ch2.xhtml", 0.08, EbookSearchPositionRelation.UNKNOWN, "u-2"),
            ),
        )
        val groupLegacy = LibrarySearchGroup(
            book = bookLegacy,
            matches = listOf(locator("ch3.xhtml", 0.2)),
            hasMore = false,
        )

        val allGroups = listOf(groupMid, groupAheadOnly, groupUnopened, groupLegacy)

        val unfiltered = buildLibrarySearchPresentation(allGroups, hideUnread = false, perBook = 3)
        assertEquals(4, unfiltered.groups.size)
        assertEquals(listOf("m-b2", "m-b3", "m-a1"), unfiltered.groups.first().visibleMatches.map { it.key })
        assertEquals(0, unfiltered.hiddenMatchCount)
        assertNull(hiddenLibraryMatchesSummary(unfiltered))

        val filtered = buildLibrarySearchPresentation(allGroups, hideUnread = true, perBook = 3)
        assertEquals(1, filtered.groups.size)
        assertEquals(bookMid.id, filtered.groups.single().group.book.id)
        assertEquals(listOf("m-b1", "m-b2", "m-b3"), filtered.groups.single().visibleMatches.map { it.key })
        assertTrue(filtered.groups.single().visibleMatches.all { it.relation == EbookSearchPositionRelation.BEFORE_OR_AT })
        assertTrue(filtered.groups.single().hasMore)
        assertEquals(3, filtered.hiddenBookCount)
        assertEquals(3, filtered.hiddenAheadCount)
        assertTrue(filtered.hasMoreHiddenAhead)
        assertEquals(3, filtered.hiddenUnknownCount)
        assertFalse(filtered.hasMoreHiddenUnknown)
        assertEquals("3+ unread and 3 unknown-position matches hidden.", hiddenLibraryMatchesSummary(filtered))
    }

    @Test
    fun buildLibrarySearchGroupEnrichesSavedPlaceAndPopulatesSurroundingMatches() {
        val targetBook = book("late", "The Late Match")
        val found = EbookAroundPlaceResult(
            beforeMatches = listOf(
                EbookPositionedMatch(locator("ch18.xhtml", 0.80), EbookSearchPositionRelation.BEFORE_OR_AT, "18:100"),
                EbookPositionedMatch(locator("ch19.xhtml", 0.86), EbookSearchPositionRelation.BEFORE_OR_AT, "19:40"),
            ),
            aheadMatches = listOf(
                EbookPositionedMatch(locator("ch20.xhtml", 0.92), EbookSearchPositionRelation.AHEAD, "20:15"),
                EbookPositionedMatch(locator("ch21.xhtml", 0.97), EbookSearchPositionRelation.AHEAD, "21:80"),
            ),
            unknownMatches = emptyList(),
            hasMoreBefore = true,
            hasMoreAhead = false,
            hasMoreUnknown = false,
            totalBeforeCount = 12,
            totalAheadCount = 2,
            totalUnknownCount = 0,
            resolvedSectionTitle = "Chapter 19",
            resolvedTotalProgression = 0.88,
        )
        val group = buildLibrarySearchGroup(
            book = targetBook,
            found = found,
            savedPlace = EbookSavedPlace(href = "ch19.xhtml", progression = 0.75),
            perBook = 3,
        )

        assertEquals("Chapter 19", group.savedPlace?.sectionTitle)
        assertEquals(0.88, group.savedPlace?.totalProgression ?: 0.0, 1e-9)
        assertEquals(3, group.matches.size)
        assertTrue(group.hasMore)
        assertEquals(listOf("18:100", "19:40"), group.beforeMatches.map { it.key })
        assertEquals(listOf("20:15", "21:80"), group.aheadMatches.map { it.key })
    }

    private fun book(id: String, title: String, author: String? = null) = Book(
        id = id,
        title = title,
        author = author,
        source = BookSource.GRIMMORY,
        mediaType = AppMediaType.EBOOK,
        connectionId = "conn-1",
    )

    private fun locator(href: String, totalProgression: Double): Locator = Locator(
        href = Url(href)!!,
        mediaType = MediaType.XHTML,
        title = href.substringBefore('.'),
        locations = Locator.Locations(
            progression = 0.5,
            totalProgression = totalProgression,
        ),
        text = Locator.Text(
            before = "before ",
            highlight = "match",
            after = " after",
        ),
    )

    private fun match(
        href: String,
        totalProgression: Double,
        relation: EbookSearchPositionRelation,
        key: String,
    ): LibrarySearchMatch = LibrarySearchMatch(
        locator = locator(href, totalProgression),
        relation = relation,
        key = key,
    )
}

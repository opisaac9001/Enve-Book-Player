package com.enve.app.viewmodel

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.readium.r2.shared.publication.Locator
import org.readium.r2.shared.util.Url
import org.readium.r2.shared.util.mediatype.MediaType

class ReaderSearchPositionTest {

    private val order = ReaderSearchReadingOrder(
        listOf(
            "OEBPS/Text/ch1.xhtml",
            "OEBPS/Text/ch2.xhtml",
            "OEBPS/Text/ch3.xhtml",
            "OEBPS/Text/ch4.xhtml",
        ),
    )

    @Test
    fun normalizeSearchHrefCleansFragmentsQueriesSlashesDotsAndPercentEncoding() {
        assertEquals("OEBPS/Text/ch1.xhtml", normalizeSearchHref("/OEBPS/Text/ch1.xhtml#p4"))
        assertEquals("OEBPS/Text/ch1.xhtml", normalizeSearchHref("OEBPS/Text/../Text/./ch1.xhtml?ref=toc"))
        assertEquals("OEBPS/Part 1/ch+1.xhtml", normalizeSearchHref("OEBPS/Part%201/ch+1.xhtml"))
        assertNull(normalizeSearchHref("   "))
        assertNull(normalizeSearchHref("#fragment-only"))
    }

    @Test
    fun readingOrderMatchesExactPathAndUniqueBasenameOnly() {
        val mixedOrder = ReaderSearchReadingOrder(
            listOf(
                "part1/intro.xhtml",
                "part1/shared.xhtml",
                "part2/shared.xhtml",
                "part2/epilogue.xhtml",
            ),
        )
        assertEquals(0, mixedOrder.indexOf("intro.xhtml"))
        assertEquals(1, mixedOrder.indexOf("/part1/shared.xhtml"))
        assertEquals(2, mixedOrder.indexOf("part2/shared.xhtml#sec"))
        assertNull(mixedOrder.indexOf("shared.xhtml"))
        assertEquals(3, mixedOrder.indexOf("OEBPS/epilogue.xhtml"))
    }

    @Test
    fun classifySeparatesEarlierSameAndLaterSpineChapters() {
        val current = captureReadingPosition(
            locator = locator("OEBPS/Text/ch2.xhtml", progression = 0.5, totalProgression = 0.35),
            readingOrder = order,
            sectionTitle = "Chapter 2",
        )

        assertEquals(
            ReaderSearchPositionRelation.BEFORE_OR_AT,
            classifySearchResultPosition(locator("OEBPS/Text/ch1.xhtml"), current, order),
        )
        assertEquals(
            ReaderSearchPositionRelation.BEFORE_OR_AT,
            classifySearchResultPosition(locator("OEBPS/Text/ch2.xhtml", progression = 0.2), current, order),
        )
        assertEquals(
            ReaderSearchPositionRelation.BEFORE_OR_AT,
            classifySearchResultPosition(locator("OEBPS/Text/ch2.xhtml", progression = 0.5), current, order),
        )
        assertEquals(
            ReaderSearchPositionRelation.BEFORE_OR_AT,
            classifySearchResultPosition(locator("OEBPS/Text/ch2.xhtml", progression = 0.5000005), current, order),
        )
        assertEquals(
            ReaderSearchPositionRelation.AHEAD,
            classifySearchResultPosition(locator("OEBPS/Text/ch2.xhtml", progression = 0.51), current, order),
        )
        assertEquals(
            ReaderSearchPositionRelation.AHEAD,
            classifySearchResultPosition(locator("OEBPS/Text/ch3.xhtml"), current, order),
        )
    }

    @Test
    fun classifySameSpineWithoutProgressionFallsBackToTotalProgressionOrUnknown() {
        val currentWithTotal = captureReadingPosition(
            locator = locator("OEBPS/Text/ch2.xhtml", progression = 0.5, totalProgression = 0.4),
            readingOrder = order,
        )
        assertEquals(
            ReaderSearchPositionRelation.BEFORE_OR_AT,
            classifySearchResultPosition(
                locator("OEBPS/Text/ch2.xhtml", progression = null, totalProgression = 0.4),
                currentWithTotal,
                order,
            ),
        )
        assertEquals(
            ReaderSearchPositionRelation.AHEAD,
            classifySearchResultPosition(
                locator("OEBPS/Text/ch2.xhtml", progression = null, totalProgression = 0.45),
                currentWithTotal,
                order,
            ),
        )
        assertEquals(
            ReaderSearchPositionRelation.UNKNOWN,
            classifySearchResultPosition(
                locator("OEBPS/Text/ch2.xhtml", progression = null, totalProgression = null),
                currentWithTotal,
                order,
            ),
        )
    }

    @Test
    fun classifyHandlesOutOfSpineAndInvalidProgressionsSafely() {
        val current = captureReadingPosition(
            locator = locator("OEBPS/Text/ch2.xhtml", progression = 0.5, totalProgression = 0.4),
            readingOrder = order,
        )
        assertEquals(
            ReaderSearchPositionRelation.BEFORE_OR_AT,
            classifySearchResultPosition(locator("extra/appendix.xhtml", totalProgression = 0.4), current, order),
        )
        assertEquals(
            ReaderSearchPositionRelation.AHEAD,
            classifySearchResultPosition(locator("extra/appendix.xhtml", totalProgression = 0.8), current, order),
        )
        assertEquals(
            ReaderSearchPositionRelation.UNKNOWN,
            classifySearchResultPosition(locator("extra/appendix.xhtml", totalProgression = null), current, order),
        )
        assertEquals(
            ReaderSearchPositionRelation.UNKNOWN,
            classifySearchResultPosition(
                locator("OEBPS/Text/ch2.xhtml", progression = Double.NaN, totalProgression = Double.POSITIVE_INFINITY),
                current,
                order,
            ),
        )
        assertEquals(
            ReaderSearchPositionRelation.UNKNOWN,
            classifySearchResultPosition(
                locator("extra/appendix.xhtml", totalProgression = -0.1),
                current,
                order,
            ),
        )
        assertEquals(
            ReaderSearchPositionRelation.UNKNOWN,
            classifySearchResultPosition(
                locator("OEBPS/Text/ch1.xhtml", progression = 0.1, totalProgression = 0.1),
                null,
                order,
            ),
        )
    }

    @Test
    fun classifySupportsSameHrefWithoutReadingOrderAndBookBoundaries() {
        val emptyOrder = ReaderSearchReadingOrder(emptyList())
        val start = captureReadingPosition(
            locator = locator("book.xhtml", progression = 0.0, totalProgression = 0.0),
            readingOrder = emptyOrder,
        )
        assertEquals(
            ReaderSearchPositionRelation.BEFORE_OR_AT,
            classifySearchResultPosition(locator("book.xhtml", progression = 0.0), start, emptyOrder),
        )
        assertEquals(
            ReaderSearchPositionRelation.AHEAD,
            classifySearchResultPosition(locator("book.xhtml", progression = 0.01), start, emptyOrder),
        )

        val end = captureReadingPosition(
            locator = locator("OEBPS/Text/ch4.xhtml", progression = 1.0, totalProgression = 1.0),
            readingOrder = order,
        )
        assertEquals(
            ReaderSearchPositionRelation.BEFORE_OR_AT,
            classifySearchResultPosition(locator("OEBPS/Text/ch4.xhtml", progression = 1.0), end, order),
        )
    }

    @Test
    fun presentationGroupsAroundYourPlaceAndOpensNearCurrentPosition() {
        val position = ReaderSearchReadingPosition(
            href = "OEBPS/Text/ch2.xhtml",
            spineIndex = 1,
            progression = 0.5,
            totalProgression = 0.42,
            sectionTitle = "Chapter 2",
        )
        val results = listOf(
            result("b1", "OEBPS/Text/ch1.xhtml", ReaderSearchPositionRelation.BEFORE_OR_AT),
            result("a1", "OEBPS/Text/ch3.xhtml", ReaderSearchPositionRelation.AHEAD),
            result("b2", "OEBPS/Text/ch2.xhtml", ReaderSearchPositionRelation.BEFORE_OR_AT),
            result("u1", "extra/unknown.xhtml", ReaderSearchPositionRelation.UNKNOWN),
            result("a2", "OEBPS/Text/ch4.xhtml", ReaderSearchPositionRelation.AHEAD),
        )

        val presentation = buildReaderSearchPresentation(results, position, hideUnread = false)

        assertEquals(2, presentation.beforeCount)
        assertEquals(2, presentation.aheadCount)
        assertEquals(1, presentation.unknownCount)
        assertEquals(0, presentation.hiddenCount)
        assertEquals(5, presentation.visibleResultCount)
        assertEquals(
            listOf(
                "b1",
                "b2",
                "reader-search-your-place",
                "a1",
                "a2",
                "reader-search-unknown-position",
                "u1",
            ),
            presentation.items.map { it.key },
        )
        val divider = presentation.items[2] as ReaderSearchListItem.PlaceDivider
        assertEquals("Chapter 2 · 42%", divider.detail)
        assertEquals(1, presentation.initialScrollIndex)
    }

    @Test
    fun presentationHideUnreadFiltersAheadAndUnknownResultsSafely() {
        val position = ReaderSearchReadingPosition(
            href = "OEBPS/Text/ch2.xhtml",
            spineIndex = 1,
            progression = 0.5,
            totalProgression = 0.42,
            sectionTitle = "Chapter 2",
        )
        val results = listOf(
            result("b1", "OEBPS/Text/ch1.xhtml", ReaderSearchPositionRelation.BEFORE_OR_AT),
            result("b2", "OEBPS/Text/ch2.xhtml", ReaderSearchPositionRelation.BEFORE_OR_AT),
            result("a1", "OEBPS/Text/ch3.xhtml", ReaderSearchPositionRelation.AHEAD),
            result("u1", "extra/unknown.xhtml", ReaderSearchPositionRelation.UNKNOWN),
        )

        val presentation = buildReaderSearchPresentation(results, position, hideUnread = true)

        assertEquals(listOf("b1", "b2", "reader-search-your-place"), presentation.items.map { it.key })
        assertEquals(1, presentation.hiddenAheadCount)
        assertEquals(1, presentation.hiddenUnknownCount)
        assertEquals(2, presentation.hiddenCount)
        assertEquals(2, presentation.visibleResultCount)
        val divider = presentation.items.last() as ReaderSearchListItem.PlaceDivider
        assertEquals(2, divider.hiddenCount)
        assertEquals(0, presentation.initialScrollIndex)
    }

    @Test
    fun presentationHideUnreadWithNoBeforeMatchesOrMissingPositionReturnsEmptySafely() {
        val position = ReaderSearchReadingPosition(spineIndex = 0, progression = 0.1, totalProgression = 0.05)
        val aheadAndUnknown = listOf(
            result("a1", "OEBPS/Text/ch2.xhtml", ReaderSearchPositionRelation.AHEAD),
            result("u1", "extra/unknown.xhtml", ReaderSearchPositionRelation.UNKNOWN),
        )

        val hiddenWithPosition = buildReaderSearchPresentation(aheadAndUnknown, position, hideUnread = true)
        assertTrue(hiddenWithPosition.items.isEmpty())
        assertEquals(1, hiddenWithPosition.hiddenAheadCount)
        assertEquals(1, hiddenWithPosition.hiddenUnknownCount)
        assertEquals(0, hiddenWithPosition.visibleResultCount)

        val unknownOnly = listOf(
            result("u1", "OEBPS/Text/ch1.xhtml", ReaderSearchPositionRelation.UNKNOWN),
            result("u2", "OEBPS/Text/ch2.xhtml", ReaderSearchPositionRelation.UNKNOWN),
        )
        val hiddenWithoutPosition = buildReaderSearchPresentation(unknownOnly, readingPosition = null, hideUnread = true)
        assertTrue(hiddenWithoutPosition.items.isEmpty())
        assertEquals(0, hiddenWithoutPosition.hiddenAheadCount)
        assertEquals(2, hiddenWithoutPosition.hiddenUnknownCount)

        val shownWithoutPosition = buildReaderSearchPresentation(unknownOnly, readingPosition = null, hideUnread = false)
        assertEquals(listOf("u1", "u2"), shownWithoutPosition.items.map { it.key })
        assertEquals(0, shownWithoutPosition.initialScrollIndex)
    }

    @Test
    fun presentationHandlesAllBeforeAndAllAheadBoundaries() {
        val position = ReaderSearchReadingPosition(spineIndex = 1, progression = 0.5)
        val allAhead = listOf(
            result("a1", "OEBPS/Text/ch3.xhtml", ReaderSearchPositionRelation.AHEAD),
            result("a2", "OEBPS/Text/ch4.xhtml", ReaderSearchPositionRelation.AHEAD),
        )
        val aheadOnly = buildReaderSearchPresentation(allAhead, position, hideUnread = false)
        assertEquals(listOf("reader-search-your-place", "a1", "a2"), aheadOnly.items.map { it.key })
        assertEquals(0, aheadOnly.initialScrollIndex)

        val allBefore = listOf(
            result("b1", "OEBPS/Text/ch1.xhtml", ReaderSearchPositionRelation.BEFORE_OR_AT),
            result("b2", "OEBPS/Text/ch1.xhtml", ReaderSearchPositionRelation.BEFORE_OR_AT),
            result("b3", "OEBPS/Text/ch2.xhtml", ReaderSearchPositionRelation.BEFORE_OR_AT),
        )
        val beforeOnly = buildReaderSearchPresentation(allBefore, position, hideUnread = false)
        assertEquals(listOf("b1", "b2", "b3", "reader-search-your-place"), beforeOnly.items.map { it.key })
        assertEquals(1, beforeOnly.initialScrollIndex)
    }

    @Test
    fun hiddenSummaryFormatsCountsAndUnknownPositionStates() {
        assertNull(hiddenSearchMatchesSummary(0, 0, hasReadingPosition = true))
        assertEquals(
            "1 unread match hidden.",
            hiddenSearchMatchesSummary(1, 0, hasReadingPosition = true),
        )
        assertEquals(
            "3 unread matches hidden.",
            hiddenSearchMatchesSummary(3, 0, hasReadingPosition = true),
        )
        assertEquals(
            "1 unknown-position match hidden.",
            hiddenSearchMatchesSummary(0, 1, hasReadingPosition = true),
        )
        assertEquals(
            "2 unread and 1 unknown-position matches hidden.",
            hiddenSearchMatchesSummary(2, 1, hasReadingPosition = true),
        )
        assertEquals(
            "Current reading position isn't available; 2 matches hidden.",
            hiddenSearchMatchesSummary(0, 2, hasReadingPosition = false),
        )
    }

    private fun locator(
        href: String,
        progression: Double? = null,
        totalProgression: Double? = null,
        title: String? = null,
    ): Locator = Locator(
        href = requireNotNull(Url(href)),
        mediaType = MediaType.XHTML,
        title = title,
        locations = Locator.Locations(
            progression = progression,
            totalProgression = totalProgression,
        ),
    )

    private fun result(
        id: String,
        href: String,
        position: ReaderSearchPositionRelation,
    ): ReaderSearchResult = ReaderSearchResult(
        id = id,
        locator = locator(href),
        title = id,
        position = position,
    )
}

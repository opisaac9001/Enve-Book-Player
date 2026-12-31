package com.enve.app.data.reader

import com.enve.core.data.model.AppMediaType
import com.enve.core.data.model.Book
import com.enve.core.data.model.BookSource
import com.enve.core.data.model.ComicMetadata
import com.enve.core.data.model.ComicSection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ComicContinuationPolicyTest {

    private fun issue(
        number: Int,
        id: String = "issue-$number",
        source: BookSource = BookSource.KOMGA,
        connectionId: String? = "komga-home",
        section: ComicSection = ComicSection.ISSUES,
        downloaded: Boolean = false,
    ) = Book(
        id = id,
        title = "Run #$number",
        source = source,
        connectionId = connectionId,
        mediaType = AppMediaType.EBOOK,
        primaryFileType = "CBZ",
        isDownloaded = downloaded,
        comic = ComicMetadata("run", section = section, issueOrder = number.toDouble()),
    )

    private val ready = ComicContinuationFacts(online = true, nextDownloaded = false, nextAccessible = true)
    private val goodConditions = ComicPrefetchConditions(
        online = true,
        metered = false,
        dataSaver = false,
        lowMemory = false,
        powerSave = false,
    )

    private fun decide(run: List<Book>, facts: ComicContinuationFacts = ready): Pair<SeriesContinuation, ComicContinuationDecision> {
        val plan = planComicContinuation(run.first(), run)!!
        return plan to decideComicContinuation(plan, run, facts)
    }

    @Test
    fun adjacentIssueOnTheSameShelfOpensOnlyAfterOptIn() {
        val (_, decision) = decide(listOf(issue(1), issue(2)))
        assertTrue(decision.stops.isEmpty())
        assertTrue(decision.canOpen)
        assertFalse(decision.opensWithoutAsking(optedIn = false))
        assertTrue(decision.opensWithoutAsking(optedIn = true))
    }

    @Test
    fun gapSpecialAndDuplicateEditionsEachStop() {
        assertEquals(listOf(ComicContinuationStop.GAP), decide(listOf(issue(1), issue(3))).second.stops)
        assertEquals(
            listOf(ComicContinuationStop.SPECIAL),
            decide(listOf(issue(1), issue(2, section = ComicSection.SPECIALS))).second.stops,
        )
        assertEquals(
            listOf(ComicContinuationStop.AMBIGUOUS_EDITION),
            decide(listOf(issue(1), issue(2), issue(2, id = "issue-2-variant"))).second.stops,
        )
    }

    @Test
    fun anotherSourceDeniedAccessAndDownloadsStop() {
        val crossing = decide(listOf(issue(1), issue(2, source = BookSource.GRIMMORY, connectionId = "shelf", downloaded = true)))
        assertEquals(listOf(ComicContinuationStop.NEW_SOURCE), crossing.second.stops)

        val denied = decide(listOf(issue(1), issue(2)), ready.copy(nextAccessible = false)).second
        assertEquals(listOf(ComicContinuationStop.DENIED_ACCESS), denied.stops)
        assertFalse(denied.canOpen)

        val archive = listOf(
            issue(1, source = BookSource.GRIMMORY, connectionId = "shelf"),
            issue(2, source = BookSource.GRIMMORY, connectionId = "shelf"),
        )
        val (plan, download) = decide(archive)
        assertTrue(plan.needsDownload)
        assertEquals(listOf(ComicContinuationStop.REQUIRED_DOWNLOAD), download.stops)
        assertFalse(download.opensWithoutAsking(optedIn = true))
    }

    @Test
    fun offlineContinuationStaysWithinDownloadedFiles() {
        val run = listOf(issue(1), issue(2))
        val streamed = decide(run, ComicContinuationFacts(online = false, nextDownloaded = false, nextAccessible = true)).second
        assertEquals(listOf(ComicContinuationStop.REQUIRED_DOWNLOAD), streamed.stops)
        assertFalse(streamed.canOpen)

        val (plan, downloaded) = decide(run, ComicContinuationFacts(online = false, nextDownloaded = true, nextAccessible = true))
        assertTrue(downloaded.opensWithoutAsking(optedIn = true))
        assertFalse(wantsOpeningPagePrefetch(true, plan, downloaded, pagesLeft = 0, attemptedKey = null))
    }

    @Test
    fun prefetchNeedsOptInAClearRunTheLastPagesAndOneAttempt() {
        val (plan, decision) = decide(listOf(issue(1), issue(2)))
        assertTrue(wantsOpeningPagePrefetch(true, plan, decision, pagesLeft = COMIC_PREFETCH_PAGES_LEFT, attemptedKey = null))
        assertFalse(wantsOpeningPagePrefetch(false, plan, decision, pagesLeft = 0, attemptedKey = null))
        assertFalse(wantsOpeningPagePrefetch(true, plan, decision, pagesLeft = COMIC_PREFETCH_PAGES_LEFT + 1, attemptedKey = null))
        assertFalse(wantsOpeningPagePrefetch(true, plan, decision, pagesLeft = 0, attemptedKey = plan.next!!.uniqueKey))
        val gap = decide(listOf(issue(1), issue(3)))
        assertFalse(wantsOpeningPagePrefetch(true, gap.first, gap.second, pagesLeft = 0, attemptedKey = null))
    }

    @Test
    fun prefetchConditionsRespectDataMemoryAndPower() {
        assertTrue(goodConditions.allowed)
        assertFalse(goodConditions.copy(online = false).allowed)
        assertFalse(goodConditions.copy(metered = true).allowed)
        assertFalse(goodConditions.copy(dataSaver = true).allowed)
        assertFalse(goodConditions.copy(lowMemory = true).allowed)
        assertFalse(goodConditions.copy(powerSave = true).allowed)
    }

    @Test
    fun notesAddOnlyWhatTheSeriesPlanDoesNotAlreadySay() {
        val (gapPlan, gapDecision) = decide(listOf(issue(1), issue(3)))
        assertEquals(listOf("Issue 2 is not in your library"), comicContinuationNotes(gapPlan, gapDecision))

        val (plan, offline) = decide(
            listOf(issue(1), issue(2, section = ComicSection.SPECIALS)),
            ComicContinuationFacts(online = false, nextDownloaded = false, nextAccessible = true),
        )
        assertEquals(
            listOf(
                ComicContinuationStop.SPECIAL.note,
                "${ComicContinuationStop.REQUIRED_DOWNLOAD.note}. Reconnect to read it.",
            ),
            comicContinuationNotes(plan, offline),
        )
    }

    @Test
    fun deniedResponsesAreRecognisedWithoutMatchingOtherFailures() {
        assertTrue(isComicAccessDenied(IllegalStateException("getBookPage HTTP 403")))
        assertTrue(isComicAccessDenied(IllegalStateException("getBookPage HTTP 401")))
        assertTrue(isComicAccessDenied(IllegalStateException("Requested provider connection is unavailable")))
        assertFalse(isComicAccessDenied(IllegalStateException("getBookPage HTTP 500")))
        assertFalse(isComicAccessDenied(java.io.IOException("timeout")))
    }
}

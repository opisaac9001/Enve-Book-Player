package com.enve.app.data.reader

import com.enve.core.data.model.Book
import com.enve.core.data.model.BookSource
import com.enve.core.data.model.ComicMetadata
import com.enve.core.data.model.ComicSection

enum class ComicContinuationStop(val note: String) {
    GAP("An issue is missing before the next one"),
    SPECIAL("The next entry is a special or sits in another section"),
    AMBIGUOUS_EDITION("More than one edition of the next issue is in your library"),
    NEW_SOURCE("The next issue comes from another source"),
    DENIED_ACCESS("The next issue's source is not available right now"),
    REQUIRED_DOWNLOAD("The next issue is not downloaded"),
}

data class ComicContinuationFacts(
    val online: Boolean,
    val nextDownloaded: Boolean,
    val nextAccessible: Boolean,
)

data class ComicContinuationDecision(
    val stops: List<ComicContinuationStop> = emptyList(),
    val canOpen: Boolean = false,
    val nextDownloaded: Boolean = false,
) {
    fun opensWithoutAsking(optedIn: Boolean): Boolean = optedIn && canOpen && stops.isEmpty()
}

data class ComicPrefetchConditions(
    val online: Boolean,
    val metered: Boolean,
    val dataSaver: Boolean,
    val lowMemory: Boolean,
    val powerSave: Boolean,
) {
    val allowed: Boolean get() = online && !metered && !dataSaver && !lowMemory && !powerSave
}

internal const val COMIC_PREFETCH_PAGES_LEFT = 2

internal fun decideComicContinuation(
    plan: SeriesContinuation,
    run: List<Book>,
    facts: ComicContinuationFacts,
): ComicContinuationDecision {
    val next = plan.next
        ?: return ComicContinuationDecision(if (plan.gaps.isEmpty()) emptyList() else listOf(ComicContinuationStop.GAP))
    val from = plan.current.comic
    val to = next.comic
    val stops = buildList {
        if (plan.gaps.isNotEmpty()) add(ComicContinuationStop.GAP)
        if (to?.section == ComicSection.SPECIALS || (from != null && to != null && from.section != to.section)) {
            add(ComicContinuationStop.SPECIAL)
        }
        if (to != null && run.count { !it.isReadForNextInSeries() && it.comic.isSameIssueAs(to) } > 1) {
            add(ComicContinuationStop.AMBIGUOUS_EDITION)
        }
        if (plan.crossesSource) add(ComicContinuationStop.NEW_SOURCE)
        if (!facts.nextAccessible) add(ComicContinuationStop.DENIED_ACCESS)
        if (!facts.nextDownloaded && (plan.needsDownload || !facts.online)) add(ComicContinuationStop.REQUIRED_DOWNLOAD)
    }
    return ComicContinuationDecision(
        stops = stops,
        canOpen = facts.nextAccessible && (facts.online || facts.nextDownloaded),
        nextDownloaded = facts.nextDownloaded,
    )
}

internal fun comicContinuationNotes(plan: SeriesContinuation?, decision: ComicContinuationDecision): List<String> {
    val covered = buildSet {
        add(ComicContinuationStop.GAP)
        add(ComicContinuationStop.NEW_SOURCE)
        if (plan?.needsDownload == true) add(ComicContinuationStop.REQUIRED_DOWNLOAD)
    }
    return plan?.notes.orEmpty() + decision.stops.filterNot { it in covered }.map { stop ->
        if (stop == ComicContinuationStop.REQUIRED_DOWNLOAD) "${stop.note}. Reconnect to read it." else stop.note
    }
}

internal fun wantsOpeningPagePrefetch(
    optedIn: Boolean,
    plan: SeriesContinuation?,
    decision: ComicContinuationDecision,
    pagesLeft: Int,
    attemptedKey: String?,
): Boolean {
    val next = plan?.next ?: return false
    return decision.opensWithoutAsking(optedIn) &&
        !decision.nextDownloaded &&
        next.source == BookSource.KOMGA &&
        next.uniqueKey != attemptedKey &&
        pagesLeft in 0..COMIC_PREFETCH_PAGES_LEFT
}

internal fun isComicAccessDenied(error: Throwable): Boolean {
    val message = error.message.orEmpty()
    return DeniedStatus.containsMatchIn(message) || message.contains("connection is unavailable", ignoreCase = true)
}

private val DeniedStatus = Regex("""HTTP (401|403)\b""")

private fun ComicMetadata?.isSameIssueAs(other: ComicMetadata): Boolean =
    this != null && issueOrder != null && issueOrder == other.issueOrder &&
        section == other.section && volumeId == other.volumeId

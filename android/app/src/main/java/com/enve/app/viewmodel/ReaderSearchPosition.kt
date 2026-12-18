package com.enve.app.viewmodel

import org.readium.r2.shared.publication.Locator
import java.io.ByteArrayOutputStream
import kotlin.math.roundToInt

private const val POSITION_EPSILON = 1e-6
private const val YOUR_PLACE_KEY = "reader-search-your-place"
private const val UNKNOWN_POSITION_KEY = "reader-search-unknown-position"

enum class ReaderSearchPositionRelation {
    BEFORE_OR_AT,
    AHEAD,
    UNKNOWN,
}

data class ReaderSearchReadingPosition(
    val href: String? = null,
    val spineIndex: Int? = null,
    val progression: Double? = null,
    val totalProgression: Double? = null,
    val sectionTitle: String? = null,
) {
    val isKnown: Boolean
        get() = spineIndex != null || totalProgression.validProgression() != null
}

sealed interface ReaderSearchListItem {
    val key: String

    data class Result(
        val result: ReaderSearchResult,
    ) : ReaderSearchListItem {
        override val key: String get() = result.id
    }

    data class PlaceDivider(
        val detail: String? = null,
        val hiddenCount: Int = 0,
    ) : ReaderSearchListItem {
        override val key: String get() = YOUR_PLACE_KEY
    }

    data class SectionHeader(
        override val key: String,
        val title: String,
    ) : ReaderSearchListItem
}

data class ReaderSearchPresentation(
    val items: List<ReaderSearchListItem> = emptyList(),
    val initialScrollIndex: Int = 0,
    val beforeCount: Int = 0,
    val aheadCount: Int = 0,
    val unknownCount: Int = 0,
    val hiddenAheadCount: Int = 0,
    val hiddenUnknownCount: Int = 0,
) {
    val hiddenCount: Int get() = hiddenAheadCount + hiddenUnknownCount
    val visibleResultCount: Int
        get() = beforeCount + (aheadCount - hiddenAheadCount) + (unknownCount - hiddenUnknownCount)
}

internal class ReaderSearchReadingOrder(readingOrderHrefs: List<String>) {
    private val byPath: Map<String, Int>
    private val uniqueByName: Map<String, Int>

    init {
        val paths = LinkedHashMap<String, Int>(readingOrderHrefs.size)
        val names = HashMap<String, Int>()
        val duplicateNames = HashSet<String>()
        readingOrderHrefs.forEachIndexed { index, rawHref ->
            val normalized = normalizeSearchHref(rawHref) ?: return@forEachIndexed
            paths.putIfAbsent(normalized, index)
            val name = normalized.substringAfterLast('/')
            if (name.isNotEmpty() && name !in duplicateNames) {
                val existing = names[name]
                if (existing == null) {
                    names[name] = index
                } else if (existing != index) {
                    names.remove(name)
                    duplicateNames.add(name)
                }
            }
        }
        byPath = paths
        uniqueByName = names
    }

    fun indexOf(href: String?): Int? {
        val normalized = normalizeSearchHref(href) ?: return null
        byPath[normalized]?.let { return it }
        val name = normalized.substringAfterLast('/')
        return uniqueByName[name]
    }
}

internal fun Double?.validProgression(): Double? =
    this?.takeIf { it.isFinite() && it in 0.0..1.0 }

internal fun normalizeSearchHref(href: String?): String? {
    val raw = href?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    val withoutFragment = raw.substringBefore('#').substringBefore('?')
    if (withoutFragment.isBlank()) return null
    val decoded = decodePercentEscapes(withoutFragment)
    val segments = ArrayList<String>()
    for (part in decoded.replace('\\', '/').split('/')) {
        when {
            part.isEmpty() || part == "." -> continue
            part == ".." -> if (segments.isNotEmpty()) segments.removeAt(segments.lastIndex)
            else -> segments.add(part)
        }
    }
    return segments.joinToString("/").takeIf { it.isNotEmpty() }
}

private fun decodePercentEscapes(input: String): String {
    if ('%' !in input) return input
    val out = ByteArrayOutputStream(input.length)
    var i = 0
    while (i < input.length) {
        val ch = input[i]
        if (ch == '%' && i + 2 < input.length) {
            val hi = Character.digit(input[i + 1], 16)
            val lo = Character.digit(input[i + 2], 16)
            if (hi >= 0 && lo >= 0) {
                out.write((hi shl 4) or lo)
                i += 3
                continue
            }
        }
        out.write(ch.toString().toByteArray(Charsets.UTF_8))
        i++
    }
    return String(out.toByteArray(), Charsets.UTF_8)
}

internal fun captureReadingPosition(
    locator: Locator?,
    readingOrder: ReaderSearchReadingOrder,
    sectionTitle: String? = null,
): ReaderSearchReadingPosition? {
    if (locator == null) return null
    val normalizedHref = normalizeSearchHref(locator.href.toString())
    val spineIndex = readingOrder.indexOf(normalizedHref)
    val progression = locator.locations.progression.validProgression()
    val totalProgression = locator.locations.totalProgression.validProgression()
    val title = sectionTitle?.trim()?.takeIf { it.isNotEmpty() }
        ?: locator.title?.trim()?.takeIf { it.isNotEmpty() }
    val position = ReaderSearchReadingPosition(
        href = normalizedHref,
        spineIndex = spineIndex,
        progression = progression,
        totalProgression = totalProgression,
        sectionTitle = title,
    )
    return position.takeIf { it.isKnown || (it.href != null && it.progression != null) }
}

internal fun classifySearchResultPosition(
    resultLocator: Locator,
    readingPosition: ReaderSearchReadingPosition?,
    readingOrder: ReaderSearchReadingOrder,
): ReaderSearchPositionRelation {
    if (readingPosition == null) return ReaderSearchPositionRelation.UNKNOWN

    val resultHref = normalizeSearchHref(resultLocator.href.toString())
    val resultSpine = readingOrder.indexOf(resultHref)
    val currentSpine = readingPosition.spineIndex ?: readingOrder.indexOf(readingPosition.href)
    val resultProgression = resultLocator.locations.progression.validProgression()
    val currentProgression = readingPosition.progression.validProgression()
    val resultTotal = resultLocator.locations.totalProgression.validProgression()
    val currentTotal = readingPosition.totalProgression.validProgression()

    if (resultSpine != null && currentSpine != null) {
        if (resultSpine < currentSpine) return ReaderSearchPositionRelation.BEFORE_OR_AT
        if (resultSpine > currentSpine) return ReaderSearchPositionRelation.AHEAD
        return compareProgressions(resultProgression, currentProgression)
            ?: compareProgressions(resultTotal, currentTotal)
            ?: ReaderSearchPositionRelation.UNKNOWN
    }

    val currentHref = normalizeSearchHref(readingPosition.href)
    if (resultHref != null && currentHref != null && resultHref == currentHref) {
        compareProgressions(resultProgression, currentProgression)?.let { return it }
    }

    return compareProgressions(resultTotal, currentTotal) ?: ReaderSearchPositionRelation.UNKNOWN
}

private fun compareProgressions(
    result: Double?,
    current: Double?,
): ReaderSearchPositionRelation? {
    if (result == null || current == null) return null
    return if (result <= current + POSITION_EPSILON) {
        ReaderSearchPositionRelation.BEFORE_OR_AT
    } else {
        ReaderSearchPositionRelation.AHEAD
    }
}

internal fun buildReaderSearchPresentation(
    results: List<ReaderSearchResult>,
    readingPosition: ReaderSearchReadingPosition?,
    hideUnread: Boolean,
): ReaderSearchPresentation {
    if (results.isEmpty()) return ReaderSearchPresentation()

    val before = ArrayList<ReaderSearchResult>()
    val ahead = ArrayList<ReaderSearchResult>()
    val unknown = ArrayList<ReaderSearchResult>()
    for (result in results) {
        when (result.position) {
            ReaderSearchPositionRelation.BEFORE_OR_AT -> before.add(result)
            ReaderSearchPositionRelation.AHEAD -> ahead.add(result)
            ReaderSearchPositionRelation.UNKNOWN -> unknown.add(result)
        }
    }

    val placeDetail = formatReadingPositionDetail(readingPosition)

    if (hideUnread) {
        val hiddenAhead = ahead.size
        val hiddenUnknown = unknown.size
        if (before.isEmpty()) {
            return ReaderSearchPresentation(
                items = emptyList(),
                initialScrollIndex = 0,
                beforeCount = 0,
                aheadCount = ahead.size,
                unknownCount = unknown.size,
                hiddenAheadCount = hiddenAhead,
                hiddenUnknownCount = hiddenUnknown,
            )
        }
        val items = ArrayList<ReaderSearchListItem>(before.size + 1)
        before.forEach { items.add(ReaderSearchListItem.Result(it)) }
        val dividerIndex = items.size
        items.add(
            ReaderSearchListItem.PlaceDivider(
                detail = placeDetail,
                hiddenCount = hiddenAhead + hiddenUnknown,
            ),
        )
        return ReaderSearchPresentation(
            items = items,
            initialScrollIndex = (dividerIndex - 2).coerceAtLeast(0),
            beforeCount = before.size,
            aheadCount = ahead.size,
            unknownCount = unknown.size,
            hiddenAheadCount = hiddenAhead,
            hiddenUnknownCount = hiddenUnknown,
        )
    }

    if (readingPosition == null) {
        return ReaderSearchPresentation(
            items = results.map { ReaderSearchListItem.Result(it) },
            initialScrollIndex = 0,
            beforeCount = before.size,
            aheadCount = ahead.size,
            unknownCount = unknown.size,
        )
    }

    val items = ArrayList<ReaderSearchListItem>(results.size + 2)
    before.forEach { items.add(ReaderSearchListItem.Result(it)) }
    val dividerIndex = if (before.isNotEmpty() || ahead.isNotEmpty()) {
        items.size.also {
            items.add(ReaderSearchListItem.PlaceDivider(detail = placeDetail))
        }
    } else {
        -1
    }
    ahead.forEach { items.add(ReaderSearchListItem.Result(it)) }
    if (unknown.isNotEmpty()) {
        items.add(
            ReaderSearchListItem.SectionHeader(
                key = UNKNOWN_POSITION_KEY,
                title = "Position unknown",
            ),
        )
        unknown.forEach { items.add(ReaderSearchListItem.Result(it)) }
    }

    val initialScrollIndex = when {
        dividerIndex < 0 -> 0
        before.isNotEmpty() && ahead.isNotEmpty() -> (dividerIndex - 1).coerceAtLeast(0)
        before.isNotEmpty() -> (dividerIndex - 2).coerceAtLeast(0)
        else -> dividerIndex
    }

    return ReaderSearchPresentation(
        items = items,
        initialScrollIndex = initialScrollIndex,
        beforeCount = before.size,
        aheadCount = ahead.size,
        unknownCount = unknown.size,
    )
}

internal fun hiddenSearchMatchesSummary(
    hiddenAheadCount: Int,
    hiddenUnknownCount: Int,
    hasReadingPosition: Boolean,
): String? {
    val totalHidden = hiddenAheadCount + hiddenUnknownCount
    if (totalHidden <= 0) return null
    if (!hasReadingPosition) {
        return "Current reading position isn't available; ${matchCount(totalHidden)} hidden."
    }
    return when {
        hiddenAheadCount > 0 && hiddenUnknownCount > 0 ->
            "$hiddenAheadCount unread and $hiddenUnknownCount unknown-position matches hidden."
        hiddenAheadCount > 0 ->
            "${matchCount(hiddenAheadCount, "unread")} hidden."
        else ->
            "${matchCount(hiddenUnknownCount, "unknown-position")} hidden."
    }
}

private fun formatReadingPositionDetail(position: ReaderSearchReadingPosition?): String? {
    if (position == null) return null
    val section = position.sectionTitle?.trim()?.takeIf { it.isNotEmpty() }
    val percent = position.totalProgression.validProgression()?.let { "${(it * 100.0).roundToInt()}%" }
    return listOfNotNull(section, percent).joinToString(" · ").takeIf { it.isNotEmpty() }
}

private fun matchCount(count: Int, qualifier: String? = null): String {
    val noun = if (count == 1) "match" else "matches"
    return if (qualifier == null) "$count $noun" else "$count $qualifier $noun"
}

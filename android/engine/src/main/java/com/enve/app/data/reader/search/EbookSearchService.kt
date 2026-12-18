package com.enve.app.data.reader.search

import android.os.SystemClock
import java.io.ByteArrayOutputStream
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.readium.r2.shared.publication.Link
import org.readium.r2.shared.publication.Locator
import org.readium.r2.shared.publication.Publication
import org.readium.r2.shared.publication.services.positionsByReadingOrder
import org.readium.r2.shared.util.mediatype.MediaType

private const val FINGERPRINT_FAILED = "Enve couldn't read this book's file."
private const val OPEN_FAILED = "Enve couldn't open this book's search index."
private const val INDEX_FAILED = "Enve couldn't build this book's search index."
private const val READ_FAILED = "Enve couldn't read this book's search index."

private const val SCAN_PAGE_SIZE = 64
private const val EMIT_INTERVAL_MS = 250L
private const val SNIPPET_BEFORE = 120
private const val SNIPPET_AFTER = 180
private const val POSITION_EPSILON = 1e-6

class EbookSearchException(message: String, cause: Throwable? = null) : Exception(message, cause)

enum class EbookSearchPositionRelation {
    BEFORE_OR_AT,
    AHEAD,
    UNKNOWN,
}

data class EbookSavedPlace(
    val href: String? = null,
    val progression: Double? = null,
    val totalProgression: Double? = null,
    val sectionTitle: String? = null,
)

data class EbookPositionedMatch(
    val locator: Locator,
    val relation: EbookSearchPositionRelation,
    val key: String = "",
)

data class EbookAroundPlaceResult(
    val beforeMatches: List<EbookPositionedMatch>,
    val aheadMatches: List<EbookPositionedMatch>,
    val unknownMatches: List<EbookPositionedMatch>,
    val hasMoreBefore: Boolean,
    val hasMoreAhead: Boolean,
    val hasMoreUnknown: Boolean,
    val totalBeforeCount: Int,
    val totalAheadCount: Int,
    val totalUnknownCount: Int,
    val resolvedSectionTitle: String? = null,
    val resolvedTotalProgression: Double? = null,
)

data class EbookSearchUpdate(
    val results: List<Locator>,
    val indexedSections: Int,
    val totalSections: Int,
    val indexing: Boolean,
    val hasMore: Boolean,
)

@Singleton
class EbookSearchService @Inject constructor(
    private val indexStore: EbookSearchIndexStore,
) {
    fun search(
        publication: Publication,
        epubFile: File,
        query: String,
        wholeWords: Boolean,
        limit: Int,
    ): Flow<EbookSearchUpdate> {
        require(limit >= 1) { "limit must be at least 1" }
        return flow {
            val trimmed = query.trim()
            if (trimmed.isEmpty() || trimmed.length > SearchText.MAX_QUERY_LENGTH) {
                throw EbookSearchException("Search for 1 to ${SearchText.MAX_QUERY_LENGTH} characters.")
            }
            if (publication.readingOrder.isEmpty()) {
                emit(EbookSearchUpdate(emptyList(), 0, 0, indexing = false, hasMore = false))
                return@flow
            }
            val fingerprint = friendlySearch(FINGERPRINT_FAILED) {
                EbookSearchFingerprint.compute(epubFile)
            }
            val handle = friendlySearch(OPEN_FAILED) { indexStore.acquire(fingerprint) }
            try {
                EbookSearchSession(publication, handle, trimmed, wholeWords, limit).run(this)
            } finally {
                withContext(NonCancellable) { indexStore.release(fingerprint) }
            }
        }.flowOn(Dispatchers.IO)
    }

    suspend fun searchAroundPlace(
        publication: Publication,
        epubFile: File,
        query: String,
        wholeWords: Boolean,
        limit: Int,
        savedPlace: EbookSavedPlace?,
    ): EbookAroundPlaceResult {
        require(limit >= 1) { "limit must be at least 1" }
        return withContext(Dispatchers.IO) {
            val trimmed = query.trim()
            if (trimmed.isEmpty() || trimmed.length > SearchText.MAX_QUERY_LENGTH) {
                throw EbookSearchException("Search for 1 to ${SearchText.MAX_QUERY_LENGTH} characters.")
            }
            if (publication.readingOrder.isEmpty()) {
                return@withContext EbookAroundPlaceResult(
                    beforeMatches = emptyList(),
                    aheadMatches = emptyList(),
                    unknownMatches = emptyList(),
                    hasMoreBefore = false,
                    hasMoreAhead = false,
                    hasMoreUnknown = false,
                    totalBeforeCount = 0,
                    totalAheadCount = 0,
                    totalUnknownCount = 0,
                )
            }
            val fingerprint = friendlySearch(FINGERPRINT_FAILED) {
                EbookSearchFingerprint.compute(epubFile)
            }
            val handle = friendlySearch(OPEN_FAILED) { indexStore.acquire(fingerprint) }
            try {
                EbookSearchSession(publication, handle, trimmed, wholeWords, limit).runAroundPlace(savedPlace)
            } finally {
                withContext(NonCancellable) { indexStore.release(fingerprint) }
            }
        }
    }
}

private inline fun <T> friendlySearch(message: String, block: () -> T): T =
    try {
        block()
    } catch (error: CancellationException) {
        throw error
    } catch (error: EbookSearchException) {
        throw error
    } catch (error: Exception) {
        throw EbookSearchException(message, error)
    }

internal fun Double?.validSearchProgress(): Double? =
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

internal class SearchReadingOrder(readingOrderHrefs: List<String>) {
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

internal fun classifyHitPosition(
    hitSectionIndex: Int,
    hitProgression: Double?,
    hitTotalProgression: Double?,
    savedSpineIndex: Int?,
    savedProgression: Double?,
    savedTotalProgression: Double?,
): EbookSearchPositionRelation {
    val validSavedProg = savedProgression.validSearchProgress()
    val validSavedTotal = savedTotalProgression.validSearchProgress()
    if (savedSpineIndex == null && validSavedTotal == null) {
        return EbookSearchPositionRelation.UNKNOWN
    }
    if (savedSpineIndex != null) {
        if (hitSectionIndex < savedSpineIndex) return EbookSearchPositionRelation.BEFORE_OR_AT
        if (hitSectionIndex > savedSpineIndex) return EbookSearchPositionRelation.AHEAD
        return compareSearchProgress(hitProgression, validSavedProg)
            ?: compareSearchProgress(hitTotalProgression, validSavedTotal)
            ?: EbookSearchPositionRelation.UNKNOWN
    }
    return compareSearchProgress(hitTotalProgression, validSavedTotal)
        ?: EbookSearchPositionRelation.UNKNOWN
}

private fun compareSearchProgress(hit: Double?, saved: Double?): EbookSearchPositionRelation? {
    val h = hit.validSearchProgress() ?: return null
    val s = saved.validSearchProgress() ?: return null
    return if (h <= s + POSITION_EPSILON) {
        EbookSearchPositionRelation.BEFORE_OR_AT
    } else {
        EbookSearchPositionRelation.AHEAD
    }
}

internal class AroundPlaceCollector<T>(private val limit: Int) {
    init {
        require(limit >= 1) { "limit must be at least 1" }
    }

    private val beforeTail = ArrayDeque<T>(limit)
    private val aheadHead = ArrayList<T>(limit)
    private val unknownHead = ArrayList<T>(limit)

    var totalBeforeCount: Int = 0
        private set
    var totalAheadCount: Int = 0
        private set
    var totalUnknownCount: Int = 0
        private set

    fun add(item: T, relation: EbookSearchPositionRelation) {
        when (relation) {
            EbookSearchPositionRelation.BEFORE_OR_AT -> {
                totalBeforeCount++
                if (beforeTail.size == limit) beforeTail.removeFirst()
                beforeTail.addLast(item)
            }
            EbookSearchPositionRelation.AHEAD -> {
                totalAheadCount++
                if (aheadHead.size < limit) aheadHead.add(item)
            }
            EbookSearchPositionRelation.UNKNOWN -> {
                totalUnknownCount++
                if (unknownHead.size < limit) unknownHead.add(item)
            }
        }
    }

    val before: List<T> get() = beforeTail.toList()
    val ahead: List<T> get() = aheadHead.toList()
    val unknown: List<T> get() = unknownHead.toList()
    val hasMoreBefore: Boolean get() = totalBeforeCount > limit
    val hasMoreAhead: Boolean get() = totalAheadCount > limit
    val hasMoreUnknown: Boolean get() = totalUnknownCount > limit
}

internal fun tocTitlesByReadingOrder(readingOrderHrefs: List<String>, toc: List<Pair<String, String>>): List<String?> {
    val firstTitleByHref = HashMap<String, String>()
    toc.forEach { (href, title) -> firstTitleByHref.putIfAbsent(href, title) }
    var chapter: String? = null
    return readingOrderHrefs.map { href -> firstTitleByHref[href]?.also { chapter = it } ?: chapter }
}

private fun Link.resourceHref(): String = url().removeFragment().normalize().toString()

private fun List<Link>.titledEntries(): List<Pair<String, String>> = flatMap { link ->
    val title = link.title?.trim()?.takeIf { it.isNotEmpty() }
    listOfNotNull(title?.let { link.resourceHref() to it }) + link.children.titledEntries()
}

private class SearchHit(val sectionIndex: Int, val start: Int, val end: Int) {
    val key: Long = (sectionIndex.toLong() shl 32) or (start.toLong() and 0xFFFF_FFFFL)
}

private class EbookSearchSession(
    private val publication: Publication,
    private val handle: EbookSearchIndexHandle,
    query: String,
    private val wholeWords: Boolean,
    private val limit: Int,
) {
    private val dao = handle.database.searchDao()
    private val indexer = EbookSearchIndexer(publication, handle.database)
    private val readingOrder = publication.readingOrder
    private val total = readingOrder.size
    private val sectionTitles by lazy {
        tocTitlesByReadingOrder(readingOrder.map { it.resourceHref() }, publication.tableOfContents.titledEntries())
    }
    private val cap = limit + 1

    private val foldedQuery = SearchText.fold(query)
    private val normalizedQuery = SearchText.collapse(foldedQuery)
    private val ftsMatch = ftsMatchOrNull()

    private var headingHits: List<SearchHit> = emptyList()
    private val bodyHits = mutableListOf<SearchHit>()
    private var cursorSection = -1
    private var cursorChunk = -1

    private val locatorCache = HashMap<Long, Locator>()
    private val sectionLengths = HashMap<Int, Int>()
    private var positions: List<List<Locator>>? = null
    private var lastEmitAt = 0L
    private var snippetSection = -1
    private var snippetRows: List<SearchChunkText> = emptyList()

    suspend fun run(collector: FlowCollector<EbookSearchUpdate>) {
        val complete = friendlySearch(READ_FAILED) {
            dao.meta(META_COMPLETE) == META_TRUE && dao.sectionCount() == total
        }
        if (complete) {
            refreshHeadings(total - 1)
            advanceBody(total - 1)
            collector.emit(update(total, indexing = false))
            return
        }
        handle.indexMutex.withLock {
            val present = friendlySearch(READ_FAILED) { dao.indexedSections() }.toHashSet()
            currentCoroutineContext().ensureActive()
            collector.emit(update(present.size, indexing = true))
            for (section in 0 until total) {
                currentCoroutineContext().ensureActive()
                if (present.add(section)) {
                    friendlySearch(INDEX_FAILED) { indexer.index(section) }
                }
                refreshHeadings(section)
                advanceBody(section)
                emitThrottled(collector, present.size)
            }
            friendlySearch(INDEX_FAILED) { indexer.markComplete(total) }
        }
        currentCoroutineContext().ensureActive()
        collector.emit(update(total, indexing = false))
    }

    suspend fun runAroundPlace(savedPlace: EbookSavedPlace?): EbookAroundPlaceResult {
        val complete = friendlySearch(READ_FAILED) {
            dao.meta(META_COMPLETE) == META_TRUE && dao.sectionCount() == total
        }
        if (!complete) {
            handle.indexMutex.withLock {
                val present = friendlySearch(READ_FAILED) { dao.indexedSections() }.toHashSet()
                for (section in 0 until total) {
                    currentCoroutineContext().ensureActive()
                    if (present.add(section)) {
                        friendlySearch(INDEX_FAILED) { indexer.index(section) }
                    }
                }
                friendlySearch(INDEX_FAILED) { indexer.markComplete(total) }
            }
        }
        currentCoroutineContext().ensureActive()
        val order = SearchReadingOrder(readingOrder.map { it.resourceHref() })
        val savedSpineIndex = savedPlace?.href?.let(order::indexOf)
        val savedProgression = savedPlace?.progression.validSearchProgress()
        val savedTotalProgression = savedPlace?.totalProgression.validSearchProgress()
        val collector = AroundPlaceCollector<SearchHit>(limit)
        scanAroundPlace(total - 1, savedSpineIndex, savedProgression, savedTotalProgression, collector)
        val before = collector.before.map { hit ->
            EbookPositionedMatch(locatorFor(hit), EbookSearchPositionRelation.BEFORE_OR_AT, "${hit.sectionIndex}:${hit.start}")
        }
        val ahead = collector.ahead.map { hit ->
            EbookPositionedMatch(locatorFor(hit), EbookSearchPositionRelation.AHEAD, "${hit.sectionIndex}:${hit.start}")
        }
        val unknown = collector.unknown.map { hit ->
            EbookPositionedMatch(locatorFor(hit), EbookSearchPositionRelation.UNKNOWN, "${hit.sectionIndex}:${hit.start}")
        }
        val resolvedTitle = savedPlace?.sectionTitle?.trim()?.takeIf { it.isNotEmpty() }
            ?: savedSpineIndex?.let { sectionTitles.getOrNull(it) }
        val resolvedTotal = savedTotalProgression ?: savedSpineIndex?.let { index ->
            val sectionPositions = positionsFor(index)
            val targetProgression = savedProgression ?: 0.0
            sectionPositions.lastOrNull { (it.locations.progression ?: 0.0) <= targetProgression }
                ?.locations?.totalProgression.validSearchProgress()
                ?: sectionPositions.firstOrNull()?.locations?.totalProgression.validSearchProgress()
        }
        return EbookAroundPlaceResult(
            beforeMatches = before,
            aheadMatches = ahead,
            unknownMatches = unknown,
            hasMoreBefore = collector.hasMoreBefore,
            hasMoreAhead = collector.hasMoreAhead,
            hasMoreUnknown = collector.hasMoreUnknown,
            totalBeforeCount = collector.totalBeforeCount,
            totalAheadCount = collector.totalAheadCount,
            totalUnknownCount = collector.totalUnknownCount,
            resolvedSectionTitle = resolvedTitle,
            resolvedTotalProgression = resolvedTotal,
        )
    }

    private suspend fun scanAroundPlace(
        maxSection: Int,
        savedSpineIndex: Int?,
        savedProgression: Double?,
        savedTotalProgression: Double?,
        collector: AroundPlaceCollector<SearchHit>,
    ) {
        var sectionCursor = -1
        var chunkCursor = -1
        val noSavedPlace = savedSpineIndex == null && savedTotalProgression == null
        while (true) {
            currentCoroutineContext().ensureActive()
            if (noSavedPlace && collector.hasMoreUnknown) return
            val page = friendlySearch(READ_FAILED) {
                if (ftsMatch != null) {
                    dao.matchedChunksAfter(ftsMatch, sectionCursor, chunkCursor, maxSection, SCAN_PAGE_SIZE)
                } else {
                    dao.chunksAfter(sectionCursor, chunkCursor, maxSection, SCAN_PAGE_SIZE)
                }
            }
            if (page.isEmpty()) return
            for (chunk in page) {
                currentCoroutineContext().ensureActive()
                sectionCursor = chunk.sectionIndex
                chunkCursor = chunk.chunkIndex
                if (canStopEarlyAtSection(chunk.sectionIndex, savedSpineIndex, savedTotalProgression, collector)) {
                    return
                }
                val offsets = SearchText.matches(
                    folded = chunk.folded,
                    foldedQuery = foldedQuery,
                    wholeWords = wholeWords,
                    minMatchEnd = 0,
                    limit = SearchText.CHUNK_SIZE,
                )
                if (offsets.isEmpty()) continue
                val normalized = SearchText.normalize(chunk.text)
                for (offset in offsets) {
                    val start = chunk.startOffset + normalized.starts[offset]
                    if (start >= chunk.ownedEnd) break
                    val end = chunk.startOffset + normalized.ends[offset + foldedQuery.length - 1]
                    if (wholeWords && start == chunk.startOffset && start > 0) {
                        val previous = textWindow(chunk.sectionIndex, (start - 2).coerceAtLeast(0), start)
                        if (previous.isNotEmpty() && Character.isLetterOrDigit(previous.codePointBefore(previous.length))) continue
                    }
                    val hit = SearchHit(chunk.sectionIndex, start, end)
                    val relation = classifyHit(hit, savedSpineIndex, savedProgression, savedTotalProgression)
                    collector.add(hit, relation)
                    if (noSavedPlace && collector.hasMoreUnknown) return
                    if (savedSpineIndex != null && chunk.sectionIndex == savedSpineIndex &&
                        relation == EbookSearchPositionRelation.AHEAD && collector.hasMoreAhead
                    ) {
                        return
                    }
                }
            }
            if (page.size < SCAN_PAGE_SIZE) return
        }
    }

    private suspend fun canStopEarlyAtSection(
        sectionIndex: Int,
        savedSpineIndex: Int?,
        savedTotalProgression: Double?,
        collector: AroundPlaceCollector<SearchHit>,
    ): Boolean {
        if (savedSpineIndex == null && savedTotalProgression == null) {
            return collector.hasMoreUnknown
        }
        if (!collector.hasMoreAhead) return false
        if (savedSpineIndex != null) {
            return sectionIndex > savedSpineIndex
        }
        val firstTotal = positionsFor(sectionIndex).firstOrNull()?.locations?.totalProgression.validSearchProgress()
        return firstTotal != null && savedTotalProgression != null && firstTotal > savedTotalProgression + POSITION_EPSILON
    }

    private suspend fun classifyHit(
        hit: SearchHit,
        savedSpineIndex: Int?,
        savedProgression: Double?,
        savedTotalProgression: Double?,
    ): EbookSearchPositionRelation {
        if (savedSpineIndex == null && savedTotalProgression == null) {
            return EbookSearchPositionRelation.UNKNOWN
        }
        if (savedSpineIndex != null) {
            if (hit.sectionIndex < savedSpineIndex) return EbookSearchPositionRelation.BEFORE_OR_AT
            if (hit.sectionIndex > savedSpineIndex) return EbookSearchPositionRelation.AHEAD
        }
        val textLength = sectionLength(hit.sectionIndex)
        val hitProgression = if (textLength > 0) {
            (hit.start.toDouble() / textLength).coerceIn(0.0, 1.0)
        } else {
            null
        }
        val hitTotalProgression = if (savedSpineIndex == null || savedProgression == null) {
            hitProgression?.let { prog ->
                positionsFor(hit.sectionIndex)
                    .lastOrNull { (it.locations.progression ?: 0.0) <= prog }
                    ?.locations?.totalProgression
            }
        } else {
            null
        }
        return classifyHitPosition(
            hitSectionIndex = hit.sectionIndex,
            hitProgression = hitProgression,
            hitTotalProgression = hitTotalProgression,
            savedSpineIndex = savedSpineIndex,
            savedProgression = savedProgression,
            savedTotalProgression = savedTotalProgression,
        )
    }

    private fun ftsMatchOrNull(): String? {
        if (!wholeWords || !SearchText.isAscii(foldedQuery)) return null
        val tokens = SearchText.asciiTokens(foldedQuery)
        return if (tokens.isEmpty()) null else SearchText.ftsPhrase(tokens)
    }

    private suspend fun refreshHeadings(maxSection: Int) {
        if (headingHits.size >= cap || normalizedQuery.isEmpty()) return
        headingHits = friendlySearch(READ_FAILED) {
            dao.headingMatches(normalizedQuery, maxSection, cap)
        }.map { SearchHit(it.sectionIndex, it.startOffset, it.endOffset) }
    }

    private suspend fun advanceBody(maxSection: Int) {
        while (bodyHits.size < cap) {
            currentCoroutineContext().ensureActive()
            val page = friendlySearch(READ_FAILED) {
                if (ftsMatch != null) {
                    dao.matchedChunksAfter(ftsMatch, cursorSection, cursorChunk, maxSection, SCAN_PAGE_SIZE)
                } else {
                    dao.chunksAfter(cursorSection, cursorChunk, maxSection, SCAN_PAGE_SIZE)
                }
            }
            if (page.isEmpty()) return
            for (chunk in page) {
                currentCoroutineContext().ensureActive()
                cursorSection = chunk.sectionIndex
                cursorChunk = chunk.chunkIndex
                val offsets = SearchText.matches(
                    folded = chunk.folded,
                    foldedQuery = foldedQuery,
                    wholeWords = wholeWords,
                    minMatchEnd = 0,
                    limit = SearchText.CHUNK_SIZE,
                )
                if (offsets.isEmpty()) continue
                val normalized = SearchText.normalize(chunk.text)
                for (offset in offsets) {
                    val start = chunk.startOffset + normalized.starts[offset]
                    if (start >= chunk.ownedEnd) break
                    val end = chunk.startOffset + normalized.ends[offset + foldedQuery.length - 1]
                    if (wholeWords && start == chunk.startOffset && start > 0) {
                        val previous = textWindow(chunk.sectionIndex, (start - 2).coerceAtLeast(0), start)
                        if (previous.isNotEmpty() && Character.isLetterOrDigit(previous.codePointBefore(previous.length))) continue
                    }
                    bodyHits += SearchHit(chunk.sectionIndex, start, end)
                    if (bodyHits.size >= cap) break
                }
                if (bodyHits.size >= cap) return
            }
            if (page.size < SCAN_PAGE_SIZE) return
        }
    }

    private suspend fun emitThrottled(collector: FlowCollector<EbookSearchUpdate>, indexedSections: Int) {
        val now = SystemClock.elapsedRealtime()
        if (now - lastEmitAt < EMIT_INTERVAL_MS) return
        lastEmitAt = now
        currentCoroutineContext().ensureActive()
        collector.emit(update(indexedSections, indexing = true))
    }

    private suspend fun update(indexedSections: Int, indexing: Boolean): EbookSearchUpdate {
        currentCoroutineContext().ensureActive()
        val merged = mutableListOf<SearchHit>()
        val seen = HashSet<Long>()
        for (hit in headingHits) {
            if (merged.size >= cap) break
            if (seen.add(hit.key)) merged += hit
        }
        for (hit in bodyHits) {
            if (merged.size >= cap) break
            if (seen.add(hit.key)) merged += hit
        }
        return EbookSearchUpdate(
            results = merged.take(limit).map { locatorFor(it) },
            indexedSections = indexedSections,
            totalSections = total,
            indexing = indexing,
            hasMore = merged.size > limit,
        )
    }

    private suspend fun locatorFor(hit: SearchHit): Locator {
        currentCoroutineContext().ensureActive()
        locatorCache[hit.key]?.let { return it }
        val link = readingOrder[hit.sectionIndex]
        val base = publication.locatorFromLink(link)
            ?: Locator(href = link.url(), mediaType = link.mediaType ?: MediaType.XHTML)
        val textLength = sectionLength(hit.sectionIndex)
        val progression = if (textLength > 0) {
            (hit.start.toDouble() / textLength).coerceIn(0.0, 1.0)
        } else {
            0.0
        }
        val anchor = positionsFor(hit.sectionIndex)
            .lastOrNull { (it.locations.progression ?: 0.0) <= progression }
        val windowStart = (hit.start - SNIPPET_BEFORE).coerceAtLeast(0)
        val windowEnd = (hit.end + SNIPPET_AFTER).coerceAtMost(textLength)
        val window = friendlySearch(READ_FAILED) { textWindow(hit.sectionIndex, windowStart, windowEnd) }
        val highlightStart = (hit.start - windowStart).coerceIn(0, window.length)
        val highlightEnd = (hit.end - windowStart).coerceIn(highlightStart, window.length)
        val locator = base.copy(
            title = sectionTitles[hit.sectionIndex]
                ?: base.title?.takeIf { it.isNotBlank() }
                ?: "Section ${hit.sectionIndex + 1}",
            locations = base.locations.copy(
                progression = progression,
                totalProgression = anchor?.locations?.totalProgression ?: base.locations.totalProgression,
                position = anchor?.locations?.position ?: base.locations.position,
            ),
            text = Locator.Text(
                before = window.substring(0, highlightStart).takeIf { it.isNotEmpty() },
                highlight = window.substring(highlightStart, highlightEnd).takeIf { it.isNotEmpty() },
                after = window.substring(highlightEnd).takeIf { it.isNotEmpty() },
            ),
        )
        locatorCache[hit.key] = locator
        return locator
    }

    private suspend fun textWindow(sectionIndex: Int, start: Int, end: Int): String {
        if (end <= start) return ""
        if (snippetSection != sectionIndex || snippetRows.isEmpty() ||
            snippetRows.first().startOffset > start || snippetRows.last().endOffset < end
        ) {
            snippetRows = dao.chunkText(sectionIndex, start, end + SearchText.CHUNK_SIZE * 2)
            snippetSection = sectionIndex
        }
        val builder = StringBuilder(end - start)
        var cursor = start
        for (row in snippetRows) {
            if (row.endOffset <= cursor) continue
            val from = maxOf(cursor, row.startOffset)
            val to = minOf(end, row.endOffset)
            if (to <= from) continue
            builder.append(row.text, from - row.startOffset, to - row.startOffset)
            cursor = to
            if (cursor >= end) break
        }
        return builder.toString()
    }

    private suspend fun sectionLength(sectionIndex: Int): Int {
        sectionLengths[sectionIndex]?.let { return it }
        val length = friendlySearch(READ_FAILED) { dao.sectionLength(sectionIndex) } ?: 0
        sectionLengths[sectionIndex] = length
        return length
    }

    private suspend fun positionsFor(sectionIndex: Int): List<Locator> {
        var all = positions
        if (all == null) {
            all = try {
                publication.positionsByReadingOrder()
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                emptyList()
            }
            positions = all
        }
        return all.getOrNull(sectionIndex).orEmpty()
    }
}

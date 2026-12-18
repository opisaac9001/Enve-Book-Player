package com.enve.app.data.reader.search

import com.enve.app.data.offline.ComicOfflineStorage
import com.enve.app.data.offline.offlineDownloadKey
import com.enve.app.data.repository.AnnotationRepository
import com.enve.app.data.repository.VocabRepository
import com.enve.app.readium.ReadiumManager
import com.enve.core.data.local.BookCacheDao
import com.enve.core.data.local.readerPercentage
import com.enve.core.data.local.toBook
import com.enve.core.data.model.AnnotationKind
import com.enve.core.data.model.AnnotationMedia
import com.enve.core.data.model.AppMediaType
import com.enve.core.data.model.Book
import com.enve.core.data.model.ReaderAnnotation
import com.enve.core.data.model.VocabEntry
import com.enve.core.reader.EpubBridgeCheckpointCodec
import java.io.File
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext
import org.json.JSONObject
import org.readium.r2.shared.publication.Locator
import org.readium.r2.shared.util.getOrElse

data class LibrarySearchMatch(
    val locator: Locator,
    val relation: EbookSearchPositionRelation = EbookSearchPositionRelation.UNKNOWN,
    val key: String = locatorMatchKey(locator),
)

data class LibrarySearchGroup(
    val book: Book,
    val matches: List<Locator>,
    val hasMore: Boolean,
    val savedPlace: EbookSavedPlace? = null,
    val beforeMatches: List<LibrarySearchMatch> = emptyList(),
    val aheadMatches: List<LibrarySearchMatch> = emptyList(),
    val unknownMatches: List<LibrarySearchMatch> = emptyList(),
    val hasMoreBefore: Boolean = false,
    val hasMoreAhead: Boolean = false,
    val hasMoreUnknown: Boolean = false,
    val totalBeforeCount: Int = beforeMatches.size,
    val totalAheadCount: Int = aheadMatches.size,
    val totalUnknownCount: Int = unknownMatches.size,
) {
    val hasAnyMatches: Boolean
        get() = beforeMatches.isNotEmpty() || aheadMatches.isNotEmpty() || unknownMatches.isNotEmpty() || matches.isNotEmpty()
}

data class LibrarySearchGroupPresentation(
    val group: LibrarySearchGroup,
    val visibleMatches: List<LibrarySearchMatch>,
    val hasMore: Boolean,
    val hiddenAheadCount: Int = 0,
    val hasMoreHiddenAhead: Boolean = false,
    val hiddenUnknownCount: Int = 0,
    val hasMoreHiddenUnknown: Boolean = false,
)

data class LibrarySearchPresentation(
    val groups: List<LibrarySearchGroupPresentation> = emptyList(),
    val visibleMatchCount: Int = 0,
    val hiddenBookCount: Int = 0,
    val hiddenAheadCount: Int = 0,
    val hasMoreHiddenAhead: Boolean = false,
    val hiddenUnknownCount: Int = 0,
    val hasMoreHiddenUnknown: Boolean = false,
) {
    val hiddenMatchCount: Int get() = hiddenAheadCount + hiddenUnknownCount
}

data class LibrarySearchUpdate(
    val groups: List<LibrarySearchGroup>,
    val searchedBooks: Int,
    val totalBooks: Int,
    val unreadableBooks: Int,
    val done: Boolean,
)

enum class PersonalMatchKind { TITLE, NOTE, HIGHLIGHT, SAVED_WORD }

data class PersonalMatch(
    val kind: PersonalMatchKind,
    val text: String,
    val context: String? = null,
    val locatorJson: String? = null,
)

data class PersonalSearchGroup(
    val book: Book,
    val matches: List<PersonalMatch>,
    val hiddenMatches: Int,
)

private val SEARCHABLE_EXTENSIONS = setOf("epub", "kepub")
private const val PERSONAL_MATCHES_PER_BOOK = 4

internal fun locatorMatchKey(locator: Locator): String {
    val href = normalizeSearchHref(locator.href.toString()).orEmpty()
    val prog = locator.locations.progression?.let { String.format(Locale.US, "%.6f", it) }.orEmpty()
    val total = locator.locations.totalProgression?.let { String.format(Locale.US, "%.6f", it) }.orEmpty()
    val highlight = locator.text.highlight.orEmpty().take(32)
    return "$href|$prog|$total|$highlight"
}

internal fun parseSavedReadingPlace(
    locatorJson: String?,
    cachedProgress: Double?,
): EbookSavedPlace? {
    val validCached = cachedProgress?.takeIf { it.isFinite() && it > 0.0 && it <= 1.0 }
    val raw = locatorJson?.trim()?.takeIf { it.isNotEmpty() }
    if (raw != null) {
        val checkpoint = try {
            EpubBridgeCheckpointCodec.decode(raw)
        } catch (_: Exception) {
            null
        }
        if (checkpoint != null) {
            val native = checkpoint.nativeReadiumLocatorJson?.let(::parseReadiumLocatorOrNull)
            val href = checkpoint.href?.trim()?.takeIf { it.isNotEmpty() }
                ?: native?.href?.toString()?.trim()?.takeIf { it.isNotEmpty() }
            val progression = checkpoint.resourceProgression.validSearchProgress()
                ?: native?.locations?.progression.validSearchProgress()
            val total = checkpoint.totalProgression.validSearchProgress()
                ?: native?.locations?.totalProgression.validSearchProgress()
                ?: validCached
            val title = native?.title?.trim()?.takeIf { it.isNotEmpty() }
            if (href != null || total != null) {
                return EbookSavedPlace(
                    href = href,
                    progression = progression,
                    totalProgression = total,
                    sectionTitle = title,
                )
            }
        }
        val locator = parseReadiumLocatorOrNull(raw)
        if (locator != null) {
            val href = locator.href.toString().trim().takeIf { it.isNotEmpty() }
            val progression = locator.locations.progression.validSearchProgress()
            val total = locator.locations.totalProgression.validSearchProgress() ?: validCached
            val title = locator.title?.trim()?.takeIf { it.isNotEmpty() }
            if (href != null || total != null) {
                return EbookSavedPlace(
                    href = href,
                    progression = progression,
                    totalProgression = total,
                    sectionTitle = title,
                )
            }
        }
        val fallbackHref = try {
            EpubBridgeCheckpointCodec.href(raw)?.trim()?.takeIf { it.isNotEmpty() }
        } catch (_: Exception) {
            null
        }
        if (fallbackHref != null) {
            return EbookSavedPlace(
                href = fallbackHref,
                totalProgression = validCached,
            )
        }
    }
    return validCached?.let { EbookSavedPlace(totalProgression = it) }
}

private fun parseReadiumLocatorOrNull(json: String): Locator? =
    if (!json.trimStart().startsWith("{")) {
        null
    } else {
        try {
            Locator.fromJSON(JSONObject(json))
        } catch (_: Exception) {
            null
        }
    }

internal fun selectSurroundingMatches(
    before: List<LibrarySearchMatch>,
    ahead: List<LibrarySearchMatch>,
    unknown: List<LibrarySearchMatch>,
    limit: Int,
): List<LibrarySearchMatch> {
    if (limit <= 0) return emptyList()
    val desiredAhead = if (limit <= 1) 0 else (limit / 2).coerceAtLeast(1)
    val desiredBefore = limit - desiredAhead
    var takeBefore = minOf(before.size, desiredBefore)
    var takeAhead = minOf(ahead.size, desiredAhead)
    var remaining = limit - takeBefore - takeAhead
    if (remaining > 0 && takeBefore < before.size) {
        val extra = minOf(remaining, before.size - takeBefore)
        takeBefore += extra
        remaining -= extra
    }
    if (remaining > 0 && takeAhead < ahead.size) {
        val extra = minOf(remaining, ahead.size - takeAhead)
        takeAhead += extra
        remaining -= extra
    }
    val takeUnknown = minOf(remaining, unknown.size)
    return ArrayList<LibrarySearchMatch>(takeBefore + takeAhead + takeUnknown).apply {
        addAll(before.takeLast(takeBefore))
        addAll(ahead.take(takeAhead))
        addAll(unknown.take(takeUnknown))
    }
}

fun buildLibrarySearchPresentation(
    groups: List<LibrarySearchGroup>,
    hideUnread: Boolean,
    perBook: Int,
): LibrarySearchPresentation {
    if (groups.isEmpty() || perBook <= 0) return LibrarySearchPresentation()
    val presented = ArrayList<LibrarySearchGroupPresentation>(groups.size)
    var visibleMatchCount = 0
    var hiddenBookCount = 0
    var hiddenAheadCount = 0
    var hasMoreHiddenAhead = false
    var hiddenUnknownCount = 0
    var hasMoreHiddenUnknown = false
    for (group in groups) {
        val structured = group.beforeMatches.isNotEmpty() || group.aheadMatches.isNotEmpty() || group.unknownMatches.isNotEmpty()
        val before = group.beforeMatches
        val ahead = group.aheadMatches
        val unknown = if (structured) {
            group.unknownMatches
        } else {
            group.matches.mapIndexed { index, locator ->
                LibrarySearchMatch(locator, EbookSearchPositionRelation.UNKNOWN, "legacy:$index:${locatorMatchKey(locator)}")
            }
        }
        val groupHasMoreUnknown = if (structured) group.hasMoreUnknown else group.hasMore
        if (hideUnread) {
            val visible = before.takeLast(perBook)
            val groupHiddenAhead = ahead.size
            val groupHiddenUnknown = unknown.size
            hiddenAheadCount += groupHiddenAhead
            if (group.hasMoreAhead) hasMoreHiddenAhead = true
            hiddenUnknownCount += groupHiddenUnknown
            if (groupHasMoreUnknown) hasMoreHiddenUnknown = true
            if (visible.isEmpty()) {
                if (groupHiddenAhead > 0 || groupHiddenUnknown > 0) hiddenBookCount++
                continue
            }
            visibleMatchCount += visible.size
            presented += LibrarySearchGroupPresentation(
                group = group,
                visibleMatches = visible,
                hasMore = group.hasMoreBefore || before.size > visible.size,
                hiddenAheadCount = groupHiddenAhead,
                hasMoreHiddenAhead = group.hasMoreAhead,
                hiddenUnknownCount = groupHiddenUnknown,
                hasMoreHiddenUnknown = groupHasMoreUnknown,
            )
        } else {
            val visible = selectSurroundingMatches(before, ahead, unknown, perBook)
            if (visible.isEmpty()) continue
            val totalRetained = before.size + ahead.size + unknown.size
            visibleMatchCount += visible.size
            presented += LibrarySearchGroupPresentation(
                group = group,
                visibleMatches = visible,
                hasMore = group.hasMoreBefore || group.hasMoreAhead || groupHasMoreUnknown || totalRetained > visible.size,
            )
        }
    }
    return LibrarySearchPresentation(
        groups = presented,
        visibleMatchCount = visibleMatchCount,
        hiddenBookCount = hiddenBookCount,
        hiddenAheadCount = hiddenAheadCount,
        hasMoreHiddenAhead = hasMoreHiddenAhead,
        hiddenUnknownCount = hiddenUnknownCount,
        hasMoreHiddenUnknown = hasMoreHiddenUnknown,
    )
}

fun hiddenLibraryMatchesSummary(presentation: LibrarySearchPresentation): String? {
    if (presentation.hiddenMatchCount <= 0) return null
    val aheadCount = presentation.hiddenAheadCount
    val unknownCount = presentation.hiddenUnknownCount
    val aheadLabel = if (presentation.hasMoreHiddenAhead) "$aheadCount+" else "$aheadCount"
    val unknownLabel = if (presentation.hasMoreHiddenUnknown) "$unknownCount+" else "$unknownCount"
    return when {
        aheadCount > 0 && unknownCount > 0 ->
            "$aheadLabel unread and $unknownLabel unknown-position matches hidden."
        aheadCount > 0 -> {
            val noun = if (aheadCount == 1 && !presentation.hasMoreHiddenAhead) "match" else "matches"
            "$aheadLabel unread $noun hidden."
        }
        else -> {
            val noun = if (unknownCount == 1 && !presentation.hasMoreHiddenUnknown) "match" else "matches"
            "$unknownLabel unknown-position $noun hidden."
        }
    }
}

internal fun buildLibrarySearchGroup(
    book: Book,
    found: EbookAroundPlaceResult,
    savedPlace: EbookSavedPlace?,
    perBook: Int,
): LibrarySearchGroup {
    val before = found.beforeMatches.map { LibrarySearchMatch(it.locator, it.relation, it.key.ifEmpty { locatorMatchKey(it.locator) }) }
    val ahead = found.aheadMatches.map { LibrarySearchMatch(it.locator, it.relation, it.key.ifEmpty { locatorMatchKey(it.locator) }) }
    val unknown = found.unknownMatches.map { LibrarySearchMatch(it.locator, it.relation, it.key.ifEmpty { locatorMatchKey(it.locator) }) }
    val surrounding = selectSurroundingMatches(before, ahead, unknown, perBook)
    val effectivePlace = savedPlace?.copy(
        sectionTitle = savedPlace.sectionTitle?.takeIf { it.isNotBlank() } ?: found.resolvedSectionTitle,
        totalProgression = savedPlace.totalProgression ?: found.resolvedTotalProgression,
    )
    val totalRetained = before.size + ahead.size + unknown.size
    return LibrarySearchGroup(
        book = book,
        matches = surrounding.map { it.locator },
        hasMore = found.hasMoreBefore || found.hasMoreAhead || found.hasMoreUnknown || totalRetained > surrounding.size,
        savedPlace = effectivePlace,
        beforeMatches = before,
        aheadMatches = ahead,
        unknownMatches = unknown,
        hasMoreBefore = found.hasMoreBefore,
        hasMoreAhead = found.hasMoreAhead,
        hasMoreUnknown = found.hasMoreUnknown,
        totalBeforeCount = found.totalBeforeCount,
        totalAheadCount = found.totalAheadCount,
        totalUnknownCount = found.totalUnknownCount,
    )
}

private fun personalMatcher(query: String, wholeWords: Boolean): ((String?) -> Boolean)? {
    val folded = SearchText.fold(SearchText.collapse(query))
    if (folded.isBlank()) return null
    return { text ->
        !text.isNullOrBlank() && SearchText.matches(SearchText.fold(text), folded, wholeWords, minMatchEnd = 0, limit = 1).isNotEmpty()
    }
}

private fun VocabEntry.matchedBy(matches: (String?) -> Boolean): Boolean =
    matches(word) || matches(userNote) || matches(definitionSnapshot) || matches(sentence)

internal fun personalSearchGroups(
    query: String,
    wholeWords: Boolean,
    titleBooks: List<Book>,
    annotations: List<Pair<Book, ReaderAnnotation>>,
    words: List<Pair<Book, VocabEntry>>,
    currentBookKey: String?,
): List<PersonalSearchGroup> {
    val matches = personalMatcher(query, wholeWords) ?: return emptyList()
    val books = LinkedHashMap<String, Book>()
    val found = LinkedHashMap<String, MutableList<PersonalMatch>>()
    fun add(book: Book, match: PersonalMatch) {
        books.putIfAbsent(book.uniqueKey, book)
        found.getOrPut(book.uniqueKey) { mutableListOf() } += match
    }
    titleBooks.filter { matches(it.title) || matches(it.author) }.forEach { book ->
        add(book, PersonalMatch(PersonalMatchKind.TITLE, book.title, book.author?.takeIf(String::isNotBlank), book.epubLocator))
    }
    annotations.forEach { (book, annotation) ->
        val text = SearchText.collapse(annotation.selectedText).takeIf(String::isNotEmpty)
        val note = SearchText.collapse(annotation.note).takeIf(String::isNotEmpty)
        when {
            note != null && matches(note) -> add(book, PersonalMatch(PersonalMatchKind.NOTE, note, text, annotation.locatorJson))
            text != null && annotation.kind != AnnotationKind.BOOKMARK.name && matches(text) ->
                add(book, PersonalMatch(PersonalMatchKind.HIGHLIGHT, text, note, annotation.locatorJson))
        }
    }
    words.forEach { (book, entry) ->
        if (entry.matchedBy(matches)) {
            add(book, PersonalMatch(PersonalMatchKind.SAVED_WORD, entry.word.trim(), SearchText.collapse(entry.sentence).takeIf(String::isNotEmpty), entry.locator))
        }
    }
    return found.entries
        .sortedWith(
            compareByDescending<Map.Entry<String, MutableList<PersonalMatch>>> { books.getValue(it.key).offlineDownloadKey == currentBookKey }
                .thenByDescending { entry -> entry.value.any { it.kind == PersonalMatchKind.TITLE } }
                .thenByDescending { it.value.size },
        )
        .map { (key, hits) ->
            val ordered = hits.sortedBy { it.kind.ordinal }
            PersonalSearchGroup(books.getValue(key), ordered.take(PERSONAL_MATCHES_PER_BOOK), (ordered.size - PERSONAL_MATCHES_PER_BOOK).coerceAtLeast(0))
        }
}

@Singleton
class LibrarySearchService @Inject constructor(
    private val storage: ComicOfflineStorage,
    private val readium: ReadiumManager,
    private val ebookSearch: EbookSearchService,
    private val annotations: AnnotationRepository,
    private val vocab: VocabRepository,
    private val bookCache: BookCacheDao,
) {
    suspend fun searchPersonal(query: String, wholeWords: Boolean, currentBookKey: String?): List<PersonalSearchGroup> =
        withContext(Dispatchers.IO) {
            val trimmed = SearchText.collapse(query)
            val matches = personalMatcher(trimmed, wholeWords) ?: return@withContext emptyList()
            val downloaded = storage.listManifests().filter { it.mediaType == AppMediaType.EBOOK }
            val cached = bookCache.searchPositionBooksByMetadata(trimmed, listOf(AppMediaType.EBOOK.name)).map { it.toBook() }
            val titleBooks = (downloaded + cached).distinctBy { it.uniqueKey }
            val byConnection = HashMap<Pair<String, String?>, Book?>()
            downloaded.forEach { byConnection[it.id to it.connectionId] = it }
            val byId = HashMap<String, Book?>()
            downloaded.forEach { byId.putIfAbsent(it.id, it) }
            val noted = annotations.all().first()
                .filter {
                    !it.connectionUnresolved && it.locatorJson != null &&
                        AnnotationMedia.parse(it.media) == AnnotationMedia.EPUB &&
                        (matches(it.note) || matches(it.selectedText))
                }
                .mapNotNull { annotation ->
                    val key = annotation.bookId to annotation.connectionId
                    val book = if (key in byConnection) byConnection[key] else bookCache.getByIdAndConnection(annotation.bookId, annotation.connectionId)
                        ?.toBook()?.takeIf { it.mediaType == AppMediaType.EBOOK }
                        .also { byConnection[key] = it }
                    book?.let { it to annotation }
                }
            val saved = vocab.getAll()
                .filter { it.matchedBy(matches) }
                .mapNotNull { entry ->
                    val id = entry.bookStableId
                    val book = if (id in byId) byId[id] else bookCache.getById(id)
                        ?.toBook()?.takeIf { it.mediaType == AppMediaType.EBOOK }
                        .also { byId[id] = it }
                    book?.let { it to entry }
                }
            personalSearchGroups(trimmed, wholeWords, titleBooks, noted, saved, currentBookKey)
        }

    suspend fun fullTextCoverage(): Int = withContext(Dispatchers.IO) { downloadedBooks().size }

    fun search(
        query: String,
        wholeWords: Boolean,
        perBook: Int,
        currentBookKey: String?,
        currentBookPlace: EbookSavedPlace? = null,
    ): Flow<LibrarySearchUpdate> = flow {
        val books = downloadedBooks().sortedWith(
            compareByDescending<Pair<Book, File>> { it.first.offlineDownloadKey == currentBookKey }
                .thenByDescending { it.first.lastReadTime }
                .thenBy { it.first.title.lowercase() },
        )
        val groups = mutableListOf<LibrarySearchGroup>()
        var unreadable = 0
        emit(LibrarySearchUpdate(emptyList(), 0, books.size, 0, done = books.isEmpty()))
        books.forEachIndexed { index, (book, file) ->
            currentCoroutineContext().ensureActive()
            val group = try {
                val savedPlace = savedPlaceFor(book, currentBookKey, currentBookPlace)
                searchBook(book, file, query, wholeWords, perBook, savedPlace)
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                unreadable++
                null
            }
            if (group != null && group.hasAnyMatches) groups += group
            emit(LibrarySearchUpdate(groups.toList(), index + 1, books.size, unreadable, done = index == books.lastIndex))
        }
    }.flowOn(Dispatchers.IO)

    private fun downloadedBooks(): List<Pair<Book, File>> = storage.listManifests().mapNotNull { book ->
        storage.getDownloadedFile(book.offlineDownloadKey)
            ?.takeIf { it.extension.lowercase() in SEARCHABLE_EXTENSIONS }
            ?.let { book to it }
    }

    private suspend fun savedPlaceFor(
        book: Book,
        currentBookKey: String?,
        currentBookPlace: EbookSavedPlace?,
    ): EbookSavedPlace? {
        if (book.offlineDownloadKey == currentBookKey && currentBookPlace != null) {
            return currentBookPlace
        }
        val cached = bookCache.getByIdAndConnection(book.id, book.connectionId)
        val locatorJson = cached?.epubLocator?.takeIf { it.isNotBlank() }
            ?: book.epubLocator?.takeIf { it.isNotBlank() }
        val percentage = cached?.readerPercentage?.toDouble()
        return parseSavedReadingPlace(locatorJson, percentage)
    }

    private suspend fun searchBook(
        book: Book,
        file: File,
        query: String,
        wholeWords: Boolean,
        perBook: Int,
        savedPlace: EbookSavedPlace?,
    ): LibrarySearchGroup {
        val asset = readium.assetRetriever.retrieve(file).getOrElse { throw EbookSearchException("This book's file could not be read.") }
        val publication = readium.publicationOpener.open(asset, allowUserInteraction = false).getOrElse {
            asset.close()
            throw EbookSearchException("This book could not be opened.")
        }
        return try {
            val found = ebookSearch.searchAroundPlace(publication, file, query, wholeWords, perBook, savedPlace)
            buildLibrarySearchGroup(book, found, savedPlace, perBook)
        } finally {
            publication.close()
        }
    }
}

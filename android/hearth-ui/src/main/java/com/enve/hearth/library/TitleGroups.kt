package com.enve.hearth.library

import com.enve.core.data.model.AppMediaType
import com.enve.core.data.model.Book
import com.enve.engine.library.LibraryEditionLink

enum class BookFilterKind(val label: String) {
    AUTHOR("Author"),
    NARRATOR("Narrator"),
    SERIES("Series"),
    GENRE("Genre"),
}

data class BookFilter(val kind: BookFilterKind, val value: String)

internal enum class EditionFormat(val label: String) {
    LISTEN("Audio"),
    READ("Ebook"),
    READ_ALONG("Read along"),
}

internal data class TitleGroup(val editions: List<Book>) {
    val primary: Book get() = editions.first()
    val key: String get() = primary.uniqueKey
    val formats: List<EditionFormat>
        get() = editions.flatMapTo(LinkedHashSet(), ::editionFormats).sortedBy { it.ordinal }
    val seriesPosition: Double? get() = editions.firstNotNullOfOrNull(::seriesPosition)
}

internal fun editionFormats(book: Book): Set<EditionFormat> = buildSet {
    if (book.mediaType == AppMediaType.AUDIOBOOK || book.hasAudio) add(EditionFormat.LISTEN)
    if (book.mediaType == AppMediaType.EBOOK || book.hasEbook) add(EditionFormat.READ)
    if (book.readAlongAvailable) add(EditionFormat.READ_ALONG)
}

internal fun BookFilter.matches(book: Book): Boolean {
    val target = value.trim()
    return when (kind) {
        BookFilterKind.AUTHOR -> contributorNames(book.author).any { it.equals(target, ignoreCase = true) }
        BookFilterKind.NARRATOR -> contributorNames(book.narrator).any { it.equals(target, ignoreCase = true) }
        BookFilterKind.SERIES -> book.seriesName?.trim()?.equals(target, ignoreCase = true) == true
        BookFilterKind.GENRE -> book.categories.any { it.trim().equals(target, ignoreCase = true) }
    }
}

internal fun groupEditions(
    ordered: List<Book>,
    links: List<LibraryEditionLink>,
    pool: Map<String, Book> = emptyMap(),
): List<TitleGroup> {
    val partners = HashMap<String, MutableSet<String>>()
    links.forEach { link ->
        if (link.ebookKey == link.audiobookKey) return@forEach
        partners.getOrPut(link.ebookKey) { LinkedHashSet() }.add(link.audiobookKey)
        partners.getOrPut(link.audiobookKey) { LinkedHashSet() }.add(link.ebookKey)
    }
    val books = ordered.distinctBy { it.uniqueKey }
    val known = pool + books.associateBy { it.uniqueKey }
    val consumed = HashSet<String>()
    return books.mapNotNull { book ->
        if (!consumed.add(book.uniqueKey)) return@mapNotNull null
        val partner = partners[book.uniqueKey]?.singleOrNull()
            ?.takeIf { partners[it]?.singleOrNull() == book.uniqueKey && it !in consumed }
            ?.let(known::get)
            ?.takeIf { it.mediaType != book.mediaType }
        if (partner != null) consumed += partner.uniqueKey
        TitleGroup(listOfNotNull(book, partner))
    }
}

internal fun filterTitleGroups(
    filter: BookFilter,
    books: List<Book>,
    links: List<LibraryEditionLink>,
    preserveOrder: Boolean = false,
): List<TitleGroup> {
    val matched = books.filter { filter.matches(it) }
    val ordered = if (preserveOrder) matched else if (filter.kind == BookFilterKind.SERIES) {
        seriesPlaybackOrder(matched)
    } else {
        matched.sortedWith(compareBy<Book> { it.title.lowercase() }.thenBy { it.uniqueKey })
    }
    return groupEditions(ordered, links, books.associateBy { it.uniqueKey })
}

private val SeriesPositionPattern = Regex("""(?:(\d+)\s+)?(\d+)\s*[/⁄]\s*(\d+)|(\d+(?:[.,]\d+)?)""")
private val FractionGlyph = Regex("[¼½¾⅐⅑⅒⅓⅔⅕⅖⅗⅘⅙⅚⅛⅜⅝⅞]")

internal fun seriesOrdinal(raw: String?): Double? {
    if (raw.isNullOrBlank()) return null
    raw.toDoubleOrNull()?.takeIf { it.isFinite() && it >= 0 }?.let { return it }
    val normalized = FractionGlyph.replace(raw) {
        " " + java.text.Normalizer.normalize(it.value, java.text.Normalizer.Form.NFKD)
    }
    val parts = SeriesPositionPattern.find(normalized)?.groupValues ?: return null
    val value = if (parts[4].isNotEmpty()) parts[4].replace(',', '.').toDoubleOrNull()
    else (parts[1].toDoubleOrNull() ?: 0.0) + parts[2].toDouble() / parts[3].toDouble()
    return value?.takeIf { it.isFinite() }
}

internal fun seriesPosition(book: Book): Double? = seriesOrdinal(book.seriesNumber)

internal fun nextSeriesTitles(current: Book, groups: List<TitleGroup>): List<TitleGroup> {
    val index = groups.indexOfFirst { group -> group.editions.any { it.uniqueKey == current.uniqueKey } }
    if (index < 0) return emptyList()
    val position = groups[index].seriesPosition ?: seriesPosition(current)
    if (position == null) return emptyList()
    val next = groups.mapNotNull { it.seriesPosition }.filter { it > position }.minOrNull() ?: return emptyList()
    return groups.filter { it.seriesPosition == next }
}

internal data class NextSeriesAudio(val book: Book, val position: Double?)

internal fun nextSeriesAudio(
    current: Book,
    groups: List<TitleGroup>,
    canDownload: (Book) -> Boolean,
): NextSeriesAudio? {
    val candidates = nextSeriesTitles(current, groups)
        .flatMap { group -> group.editions.map { it to group.seriesPosition } }
        .filter { (book, _) -> EditionFormat.LISTEN in editionFormats(book) && !book.isDownloaded && canDownload(book) }
    val sameLibrary = candidates.filter { (book, _) ->
        book.source == current.source && book.connectionId == current.connectionId && book.libraryId == current.libraryId
    }
    val (book, position) = sameLibrary.ifEmpty { candidates }.singleOrNull() ?: return null
    return NextSeriesAudio(book, position)
}

internal fun seriesPositionLabel(position: Double): String =
    if (position % 1.0 == 0.0) position.toLong().toString() else position.toString()

internal fun seriesLabel(name: String, position: Double?): String =
    listOfNotNull(name, position?.let { "#" + seriesPositionLabel(it) }).joinToString(" · ")

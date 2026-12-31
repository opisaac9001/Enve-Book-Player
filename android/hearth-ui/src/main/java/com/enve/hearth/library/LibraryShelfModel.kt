package com.enve.hearth.library

import com.enve.core.data.model.AppMediaType
import com.enve.core.data.model.Book
import com.enve.core.data.model.ReadStatus
import com.enve.hearth.design.coverAspectRatio
import com.enve.hearth.hasPlayableAudio
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlin.math.roundToInt

enum class LibraryLayout { GRID, BOOKSHELF }

enum class ShelfStyle { MIXED, SPINES }

@Serializable
data class LibraryShelfPrefs(
    val layout: LibraryLayout = LibraryLayout.GRID,
    val style: ShelfStyle = ShelfStyle.MIXED,
    val featured: List<String> = emptyList(),
    val groupSeries: Boolean = false,
)

private const val MAX_FEATURED = 500
private const val FACE_OUT_HEIGHT = 0.94f
private const val MAX_SPINE_STRETCH = 1.18f
private const val SURNAME_MAX_CHARS = 10

private val LibraryShelfJson = Json {
    ignoreUnknownKeys = true
    coerceInputValues = true
}

internal fun encodeLibraryShelfPrefs(prefs: LibraryShelfPrefs): String = LibraryShelfJson.encodeToString(prefs)

internal fun decodeLibraryShelfPrefs(encoded: String): LibraryShelfPrefs =
    runCatching { LibraryShelfJson.decodeFromString<LibraryShelfPrefs>(encoded) }.getOrNull() ?: LibraryShelfPrefs()

internal fun LibraryShelfPrefs.togglingFeatured(key: String): LibraryShelfPrefs =
    copy(featured = if (key in featured) featured - key else (featured + key).takeLast(MAX_FEATURED))

internal enum class ShelfProgressKind { NONE, READING, LISTENING, BOTH, FINISHED }

internal data class ShelfProgress(
    val kind: ShelfProgressKind,
    val readFraction: Float? = null,
    val listenFraction: Float? = null,
) {
    val readPercent: Int? get() = readFraction?.let(::shelfPercent)
    val listenPercent: Int? get() = listenFraction?.let(::shelfPercent)

    val label: String?
        get() = when (kind) {
            ShelfProgressKind.NONE -> null
            ShelfProgressKind.FINISHED -> "Finished"
            ShelfProgressKind.READING -> listOfNotNull("Reading", readPercent?.let { "$it percent read" }).joinToString(", ")
            ShelfProgressKind.LISTENING ->
                listOfNotNull("Listening", listenPercent?.let { "$it percent heard" }).joinToString(", ")
            ShelfProgressKind.BOTH -> "Reading and listening, $readPercent percent read, $listenPercent percent heard"
        }
}

private fun shelfPercent(fraction: Float): Int = (fraction * 100f).roundToInt().coerceIn(1, 100)

private fun Float?.started(): Float? = this?.takeIf { it > 0f }?.coerceAtMost(1f)

internal fun shelfProgress(book: Book): ShelfProgress {
    val reads = book.mediaType == AppMediaType.EBOOK
    val timed = if (book.duration > 0L && book.currentTime > 0L) book.currentTime.toFloat() / book.duration else null
    val read = when {
        reads -> book.epubProgress ?: book.readProgress
        book.hasEbook -> book.epubProgress
        else -> null
    }.started()
    val listen = when {
        !reads -> timed ?: book.readProgress
        book.hasPlayableAudio -> timed
        else -> null
    }.started()
    if (isReadInLibrary(book)) {
        if (!reads && read != null && read < 1f) return ShelfProgress(ShelfProgressKind.READING, readFraction = read)
        if (reads && listen != null && listen < 1f) return ShelfProgress(ShelfProgressKind.LISTENING, listenFraction = listen)
        return ShelfProgress(ShelfProgressKind.FINISHED)
    }
    val kind = when {
        read != null && listen != null -> ShelfProgressKind.BOTH
        read != null -> ShelfProgressKind.READING
        listen != null -> ShelfProgressKind.LISTENING
        book.readStatus != ReadStatus.IN_PROGRESS -> ShelfProgressKind.NONE
        reads -> ShelfProgressKind.READING
        else -> ShelfProgressKind.LISTENING
    }
    return ShelfProgress(kind, read, listen)
}

internal fun shelfBookLabel(book: Book, progress: ShelfProgress, featured: Boolean): String = listOfNotNull(
    book.title,
    book.author?.takeIf(String::isNotBlank)?.let { "by $it" },
    progress.label,
    "Featured on shelf".takeIf { featured },
).joinToString(", ")

private val SurnameParticles = setOf("de", "del", "della", "der", "den", "di", "da", "du", "la", "le", "van", "von", "st", "st.")
private val NameSuffixes = setOf("jr", "jr.", "sr", "sr.", "ii", "iii", "iv", "phd", "md")
private val AuthorSeparators = Regex("\\s*(?:;|&|\\band\\b)\\s*", RegexOption.IGNORE_CASE)

internal fun spineAuthorLabel(author: String?, maxChars: Int = SURNAME_MAX_CHARS): String? {
    val first = author?.split(AuthorSeparators)?.firstOrNull()?.trim().orEmpty()
    val head = first.substringBefore(',').trim()
    val inverted = head.takeIf { ',' in first && it.isNotEmpty() && ' ' !in it }
    val primary = if (inverted != null || ',' !in first) first else head
    val parts = primary.replace(",", " ").split(' ').filter(String::isNotBlank)
    if (parts.isEmpty()) return null
    val named = parts.dropLastWhile { it.lowercase() in NameSuffixes }.ifEmpty { parts }
    val surname = inverted ?: run {
        var start = named.lastIndex
        while (start > 1 && named[start - 1].lowercase() in SurnameParticles) start -= 1
        named.subList(start, named.size).joinToString(" ")
    }
    if (surname.length <= maxChars) return surname
    val ordered = if (inverted == null) named else named.drop(1) + inverted
    return ordered.mapNotNull { it.firstOrNull { ch -> ch.isLetter() }?.uppercaseChar() }
        .joinToString("")
        .take(maxChars.coerceAtLeast(1))
        .ifEmpty { null }
}

internal data class SpineCloth(val hue: Float, val saturation: Float, val lightness: Float, val gilt: Boolean) {
    val pale: Boolean get() = lightness > 0.5f
}

private val ClothHues = floatArrayOf(4f, 18f, 36f, 78f, 140f, 176f, 212f, 236f, 284f, 338f)

internal fun spineCloth(book: Book): SpineCloth {
    val seed = "${book.title.trim().lowercase()}|${book.author?.trim()?.lowercase().orEmpty()}".hashCode()
    if (Math.floorMod(seed shr 5, 9) == 0) {
        return SpineCloth(hue = 34f + Math.floorMod(seed shr 11, 10), saturation = 0.26f, lightness = 0.74f, gilt = false)
    }
    val hue = ClothHues[Math.floorMod(seed, ClothHues.size)] + Math.floorMod(seed shr 11, 9) - 4f
    return SpineCloth(
        hue = (hue + 360f) % 360f,
        saturation = 0.3f + Math.floorMod(seed shr 9, 18) / 100f,
        lightness = 0.22f + Math.floorMod(seed shr 17, 13) / 100f,
        gilt = Math.floorMod(seed shr 3, 3) == 0,
    )
}

internal data class ShelfMetrics(
    val rowWidth: Float,
    val bookHeight: Float,
    val gap: Float,
    val thicknessScale: Float,
)

internal fun shelfMetrics(contentWidth: Float, fontScale: Float): ShelfMetrics {
    val type = fontScale.coerceIn(1f, 1.3f)
    val (height, scale) = when {
        contentWidth >= 800f -> 212f to 1.25f
        contentWidth >= 540f -> 184f to 1.15f
        else -> 152f to 1f
    }
    return ShelfMetrics(
        rowWidth = contentWidth,
        bookHeight = height * (1f + (type - 1f) / 2f),
        gap = 2f,
        thicknessScale = scale * type,
    )
}

private fun shelfSeed(book: Book): Int = book.uniqueKey.hashCode()

internal fun spineThickness(book: Book, metrics: ShelfMetrics): Float {
    val pages = book.pageCount
    val heft = when {
        book.mediaType != AppMediaType.EBOOK && book.duration > 0L -> book.duration / 72_000f
        pages != null -> pages / 800f
        else -> 0.4f
    }.coerceIn(0f, 1f)
    return (24f + Math.floorMod(shelfSeed(book), 7) + heft * 12f) * metrics.thicknessScale
}

internal fun spineHeight(book: Book, metrics: ShelfMetrics): Float =
    metrics.bookHeight * (0.82f + Math.floorMod(shelfSeed(book) shr 7, 17) / 100f)

internal fun faceOutWidth(book: Book, metrics: ShelfMetrics): Float =
    metrics.bookHeight * FACE_OUT_HEIGHT * coverAspectRatio(book.mediaType)

internal data class ShelfRow(val books: List<Book>, val faceOutKey: String?, val spineScale: Float) {
    val key: String get() = bookGridKey(books.first())
}

private class FaceOutCandidate(val book: Book, val tier: Int, val score: Long) {
    fun beats(other: FaceOutCandidate?): Boolean =
        other == null || tier > other.tier || (tier == other.tier && score > other.score)
}

private fun faceOutCandidate(book: Book, featuredRank: Map<String, Int>): FaceOutCandidate? {
    featuredRank[book.uniqueKey]?.let { return FaceOutCandidate(book, 3, it.toLong()) }
    val kind = shelfProgress(book).kind
    val active = kind == ShelfProgressKind.READING || kind == ShelfProgressKind.LISTENING || kind == ShelfProgressKind.BOTH
    if (active && book.lastReadTime > 0L) return FaceOutCandidate(book, 2, book.lastReadTime)
    if (book.coverUrl.isNullOrBlank()) return FaceOutCandidate(book, 0, shelfSeed(book).toLong())
    return FaceOutCandidate(book, 1, Math.floorMod(shelfSeed(book) * 31 + 17, 9973).toLong())
}

internal fun shelfRows(
    books: List<Book>,
    metrics: ShelfMetrics,
    style: ShelfStyle,
    featured: List<String>,
): List<ShelfRow> {
    val rank = featured.withIndex().associate { it.value to it.index }
    val rows = ArrayList<ShelfRow>()
    var row = ArrayList<Book>()
    var thickness = 0f
    var faceOut: FaceOutCandidate? = null

    fun width(count: Int, spines: Float, cover: FaceOutCandidate?): Float =
        spines + (count - 1) * metrics.gap +
            (cover?.let { faceOutWidth(it.book, metrics) - spineThickness(it.book, metrics) } ?: 0f)

    fun close() {
        val cover = faceOut
        val spines = thickness - (cover?.let { spineThickness(it.book, metrics) } ?: 0f)
        val available = metrics.rowWidth - (row.size - 1) * metrics.gap - (cover?.let { faceOutWidth(it.book, metrics) } ?: 0f)
        val scale = if (spines <= 0f) 1f else (available / spines).coerceIn(1f, MAX_SPINE_STRETCH)
        rows += ShelfRow(row, cover?.book?.uniqueKey, scale)
    }

    for (book in books) {
        val spine = spineThickness(book, metrics)
        val candidate = if (style == ShelfStyle.MIXED) faceOutCandidate(book, rank) else null
        val nextFaceOut = candidate?.takeIf { it.beats(faceOut) } ?: faceOut
        if (row.isNotEmpty() && width(row.size + 1, thickness + spine, nextFaceOut) > metrics.rowWidth) {
            close()
            row = ArrayList()
            thickness = 0f
            faceOut = candidate
        } else {
            faceOut = nextFaceOut
        }
        row.add(book)
        thickness += spine
    }
    if (row.isNotEmpty()) close()
    return rows
}

internal fun shelfAnchorRowKey(rows: List<ShelfRow>, anchorBookKey: String?): String? {
    if (anchorBookKey == null) return null
    return rows.firstOrNull { row -> row.books.any { bookGridKey(it) == anchorBookKey } }?.key
}

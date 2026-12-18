package com.enve.app.data.hardcover

import com.enve.core.data.model.Book
import kotlinx.serialization.Serializable
import java.time.LocalDate
import java.time.format.DateTimeParseException
import kotlin.math.floor

@Serializable
data class HardcoverInsightsSettings(
    val importHistory: Boolean = true,
    val importRatings: Boolean = true,
    val importLists: Boolean = true,
    val importWant: Boolean = true,
    val importReviews: Boolean = false,
    val importGoals: Boolean = false,
    val friendPicks: Boolean = false,
    val notifyAvailable: Boolean = false,
    val availableOnly: Boolean = false,
    val hideFinished: Boolean = false,
)

@Serializable
data class HardcoverHistoryRead(val started: String? = null, val finished: String? = null)

@Serializable
data class HardcoverHistoryEntry(
    val id: Int,
    val title: String,
    val author: String? = null,
    val series: String? = null,
    val seriesNumber: Double? = null,
    val status: Int? = null,
    val rating: Double? = null,
    val progress: Double? = null,
    val reads: List<HardcoverHistoryRead> = emptyList(),
    val lists: List<String> = emptyList(),
    val cover: String? = null,
    val updatedAt: String? = null,
)

@Serializable
data class HardcoverPrivateNote(
    val text: String,
    val importedReview: String? = null,
    val editedAt: Long = 0L,
)

@Serializable
data class HardcoverInsightsSnapshot(
    val scannedAt: Long = 0L,
    val history: List<HardcoverHistoryEntry> = emptyList(),
    val newlyAvailable: Set<Int> = emptySet(),
    val available: Set<Int> = emptySet(),
    val notes: Map<Int, HardcoverPrivateNote> = emptyMap(),
    val goals: List<HardcoverGoalRecord>? = null,
    val friendRatings: List<HardcoverFriendRating>? = null,
)

data class HardcoverInsightsItem(
    val remoteId: Int?,
    val title: String,
    val author: String?,
    val cover: String?,
    val status: Int?,
    val rating: Double?,
    val progress: Double?,
    val finishedDates: List<LocalDate>,
    val local: List<Book>,
) {
    val available: Boolean get() = local.isNotEmpty()
    val finished: Boolean get() = status == STATUS_READ || finishedDates.isNotEmpty()
    val rereads: Int get() = (finishedDates.size - 1).coerceAtLeast(0)
}

data class HardcoverYearSummary(val year: Int, val finished: Int, val months: List<Int>)

data class HardcoverSeriesProgress(
    val name: String,
    val read: Int,
    val known: Int,
    val missing: List<Int>,
    val next: HardcoverInsightsItem?,
    val complete: Boolean,
)

data class HardcoverCollection(val name: String, val items: List<HardcoverInsightsItem>, val availableCount: Int)

data class HardcoverFriendPick(val item: HardcoverInsightsItem, val friends: List<String>, val averageRating: Double)

data class HardcoverInsightsTotals(
    val finished: Int = 0,
    val rereads: Int = 0,
    val rated: Int = 0,
    val averageRating: Double? = null,
    val readElsewhere: Int = 0,
    val statusCounts: Map<Int, Int> = emptyMap(),
)

data class HardcoverInsightsReport(
    val totals: HardcoverInsightsTotals = HardcoverInsightsTotals(),
    val years: List<HardcoverYearSummary> = emptyList(),
    val reading: List<HardcoverInsightsItem> = emptyList(),
    val recent: List<HardcoverInsightsItem> = emptyList(),
    val abandoned: List<HardcoverInsightsItem> = emptyList(),
    val series: List<HardcoverSeriesProgress> = emptyList(),
    val wantAvailable: List<HardcoverInsightsItem> = emptyList(),
    val wishList: List<HardcoverInsightsItem> = emptyList(),
    val collections: List<HardcoverCollection> = emptyList(),
    val recommendations: List<HardcoverInsightsItem> = emptyList(),
    val goals: List<HardcoverGoalRecord> = emptyList(),
    val friendPicks: List<HardcoverFriendPick> = emptyList(),
    val newlyAvailable: List<HardcoverInsightsItem> = emptyList(),
    val availableIds: Set<Int> = emptySet(),
)

private const val STATUS_WANT = 1
private const val STATUS_READING = 2
private const val STATUS_READ = 3
private const val STATUS_PAUSED = 4
private const val STATUS_DNF = 5
private const val MISSING_LIMIT = 20
private const val HIGH_RATING = 4.0

object HardcoverInsights {
    fun history(remote: List<HardcoverTransferBook>, settings: HardcoverInsightsSettings): List<HardcoverHistoryEntry> =
        remote.asSequence()
            .filter { settings.importWant || it.status != STATUS_WANT || (settings.importLists && it.lists.isNotEmpty()) }
            .map { book ->
                HardcoverHistoryEntry(
                    id = book.id,
                    title = book.title,
                    author = book.author,
                    series = book.series,
                    seriesNumber = book.seriesNumber,
                    status = book.status.takeIf { settings.importHistory || it == STATUS_WANT },
                    rating = book.rating.takeIf { settings.importRatings },
                    progress = book.progress.takeIf { settings.importHistory },
                    reads = if (settings.importHistory) book.reads.map { HardcoverHistoryRead(it.started, it.finished) } else emptyList(),
                    lists = if (settings.importLists) book.lists else emptyList(),
                    cover = book.cover,
                    updatedAt = book.updatedAt,
                )
            }
            .toList()

    fun notes(
        remote: List<HardcoverTransferBook>,
        existing: Map<Int, HardcoverPrivateNote>,
        now: Long,
    ): Map<Int, HardcoverPrivateNote> {
        val merged = existing.toMutableMap()
        remote.forEach { book ->
            val review = book.review?.trim()?.takeIf { it.isNotEmpty() } ?: return@forEach
            val note = merged[book.id]
            when {
                note == null -> merged[book.id] = HardcoverPrivateNote(review, review, now)
                note.text == note.importedReview && note.importedReview != review -> merged[book.id] = HardcoverPrivateNote(review, review, now)
            }
        }
        return merged
    }

    fun reviewChanged(note: HardcoverPrivateNote, remoteReview: String?): Boolean =
        note.importedReview != null && note.importedReview != remoteReview?.trim()?.takeIf { it.isNotEmpty() }

    fun report(
        history: List<HardcoverHistoryEntry>,
        books: List<Book>,
        matches: List<HardcoverCandidate>,
        settings: HardcoverInsightsSettings,
        previousAvailable: Set<Int>?,
        localKey: (Book) -> String,
        goals: List<HardcoverGoalRecord> = emptyList(),
        friendRatings: List<HardcoverFriendRating> = emptyList(),
    ): HardcoverInsightsReport {
        val booksByKey = books.associateBy(localKey)
        val localByRemote = HashMap<Int, MutableList<Book>>()
        matches.forEach { candidate ->
            val remoteId = candidate.remoteId ?: return@forEach
            val book = booksByKey[candidate.key] ?: return@forEach
            localByRemote.getOrPut(remoteId) { mutableListOf() }.add(book)
        }
        val items = history.map { entry -> item(entry, localByRemote[entry.id].orEmpty()) }
        val availableIds = items.asSequence().filter { it.available }.mapNotNull { it.remoteId }.toSet()

        val filtered: (HardcoverInsightsItem) -> Boolean = { item ->
            (!settings.availableOnly || item.available) && (!settings.hideFinished || !item.finished)
        }
        val listed = history.asSequence().zip(items.asSequence())
        val wanted = items.filter { it.status == STATUS_WANT && settings.importWant }
        val watched = (wanted + listed.filter { it.first.lists.isNotEmpty() }.map { it.second }).distinctBy { it.remoteId }
        val newly = if (previousAvailable == null) emptyList() else watched.filter { item -> item.available && item.remoteId?.let { it !in previousAvailable } == true }

        return HardcoverInsightsReport(
            totals = totals(items),
            years = years(items),
            reading = items.filter { it.status == STATUS_READING }.sortedByDescending { it.progress ?: 0.0 },
            recent = items.filter { it.finishedDates.isNotEmpty() }
                .sortedByDescending { it.finishedDates.max() }
                .filter { !settings.availableOnly || it.available },
            abandoned = items.filter { it.status == STATUS_DNF || it.status == STATUS_PAUSED }.filter(filtered),
            series = series(history, items, books),
            wantAvailable = wanted.filter { it.available && filtered(it) },
            wishList = if (settings.availableOnly) emptyList() else wanted.filter { !it.available && filtered(it) },
            collections = collections(listed, filtered),
            recommendations = recommendations(items, books, localByRemote.values.flatten().map(localKey).toSet(), localKey),
            goals = if (settings.importGoals) goals else emptyList(),
            friendPicks = if (settings.friendPicks) friendPicks(history, items, localByRemote, friendRatings) else emptyList(),
            newlyAvailable = newly,
            availableIds = availableIds,
        )
    }

    fun friendCandidates(history: List<HardcoverHistoryEntry>, matches: List<HardcoverCandidate>): Set<Int> {
        val settled = settledIds(history)
        return matches.mapNotNullTo(HashSet()) { candidate -> candidate.remoteId?.takeIf { it !in settled } }
    }

    internal fun date(value: String?): LocalDate? {
        val text = value?.trim()?.take(10)?.takeIf { it.length == 10 } ?: return null
        return try {
            LocalDate.parse(text)
        } catch (_: DateTimeParseException) {
            null
        }
    }

    private fun item(entry: HardcoverHistoryEntry, local: List<Book>) = HardcoverInsightsItem(
        remoteId = entry.id,
        title = entry.title,
        author = entry.author,
        cover = entry.cover,
        status = entry.status,
        rating = entry.rating,
        progress = entry.progress,
        finishedDates = entry.reads.mapNotNull { date(it.finished) }.sorted(),
        local = local,
    )

    private fun localItem(book: Book) = HardcoverInsightsItem(
        remoteId = null,
        title = book.title,
        author = book.author,
        cover = book.coverUrl,
        status = null,
        rating = null,
        progress = book.progress.toDouble(),
        finishedDates = emptyList(),
        local = listOf(book),
    )

    private fun totals(items: List<HardcoverInsightsItem>): HardcoverInsightsTotals {
        val ratings = items.mapNotNull { it.rating }
        val finished = items.filter { it.finished }
        return HardcoverInsightsTotals(
            finished = finished.size,
            rereads = items.sumOf { it.rereads },
            rated = ratings.size,
            averageRating = ratings.takeIf { it.isNotEmpty() }?.average(),
            readElsewhere = finished.count { !it.available },
            statusCounts = items.mapNotNull { it.status }.groupingBy { it }.eachCount(),
        )
    }

    private fun years(items: List<HardcoverInsightsItem>): List<HardcoverYearSummary> =
        items.flatMap { it.finishedDates }
            .groupBy { it.year }
            .map { (year, dates) ->
                val months = IntArray(12)
                dates.forEach { months[it.monthValue - 1]++ }
                HardcoverYearSummary(year, dates.size, months.toList())
            }
            .sortedByDescending { it.year }

    private fun series(
        history: List<HardcoverHistoryEntry>,
        items: List<HardcoverInsightsItem>,
        books: List<Book>,
    ): List<HardcoverSeriesProgress> {
        val remoteBySeries = history.indices
            .filter { history[it].series != null && history[it].seriesNumber != null }
            .groupBy { seriesKey(history[it].series!!) }
        val localBySeries = books
            .filter { it.seriesName != null && it.seriesNumber?.toDoubleOrNull() != null }
            .groupBy { seriesKey(it.seriesName!!) }
        return remoteBySeries.mapNotNull { (key, indices) ->
            val volumes = indices.map { history[it].seriesNumber!! to items[it] }
            val readNumbers = volumes.filter { it.second.finished }.map { it.first }.toSet()
            if (readNumbers.isEmpty()) return@mapNotNull null
            val localBooks = localBySeries[key].orEmpty()
            val owned = volumes.filter { it.second.available }.map { it.first }.toSet() +
                localBooks.mapNotNull { it.seriesNumber?.toDoubleOrNull() }
            val known = volumes.map { it.first }.toSet() + owned
            val wholeMax = floor(known.max()).toInt()
            val missing = (1..wholeMax).asSequence().filter { it.toDouble() !in owned && it.toDouble() !in readNumbers }.take(MISSING_LIMIT).toList()
            val nextNumber = known.filter { it !in readNumbers }.minOrNull()
            val next = nextNumber?.let { number ->
                volumes.firstOrNull { it.first == number }?.second
                    ?: localBooks.firstOrNull { it.seriesNumber?.toDoubleOrNull() == number }?.let(::localItem)
            }
            val wholeRead = (1..wholeMax).all { it.toDouble() in readNumbers }
            HardcoverSeriesProgress(
                name = history[indices.first()].series!!,
                read = readNumbers.size,
                known = known.size,
                missing = missing,
                next = next,
                complete = nextNumber == null && wholeRead,
            )
        }
            .sortedWith(compareBy<HardcoverSeriesProgress> { it.complete }.thenBy { it.next?.available != true }.thenBy { it.name.lowercase() })
    }

    private fun collections(
        listed: Sequence<Pair<HardcoverHistoryEntry, HardcoverInsightsItem>>,
        filtered: (HardcoverInsightsItem) -> Boolean,
    ): List<HardcoverCollection> {
        val grouped = LinkedHashMap<String, MutableList<HardcoverInsightsItem>>()
        listed.forEach { (entry, item) -> entry.lists.forEach { grouped.getOrPut(it) { mutableListOf() }.add(item) } }
        return grouped.map { (name, items) ->
            HardcoverCollection(name, items.filter(filtered), items.count { it.available })
        }.sortedBy { it.name.lowercase() }
    }

    private fun recommendations(
        items: List<HardcoverInsightsItem>,
        books: List<Book>,
        matchedKeys: Set<String>,
        localKey: (Book) -> String,
    ): List<HardcoverInsightsItem> {
        val favouriteAuthors = items.asSequence()
            .filter { (it.rating ?: 0.0) >= HIGH_RATING }
            .mapNotNull { it.author?.let(::authorKey) }
            .toSet()
        if (favouriteAuthors.isEmpty()) return emptyList()
        val unreadRemote = items.filter { it.available && !it.finished && it.status != STATUS_DNF && it.author?.let { author -> authorKey(author) in favouriteAuthors } == true }
        val unmatchedLocal = books.asSequence()
            .filter { localKey(it) !in matchedKeys && !it.isFinished && it.author?.let { author -> authorKey(author) in favouriteAuthors } == true }
            .map(::localItem)
            .toList()
        return (unreadRemote + unmatchedLocal).distinctBy { it.remoteId ?: it.local.first().uniqueKey }
    }

    private fun friendPicks(
        history: List<HardcoverHistoryEntry>,
        items: List<HardcoverInsightsItem>,
        localByRemote: Map<Int, List<Book>>,
        ratings: List<HardcoverFriendRating>,
    ): List<HardcoverFriendPick> {
        if (ratings.isEmpty()) return emptyList()
        val settled = settledIds(history)
        val itemsById = items.associateBy { it.remoteId }
        return ratings.groupBy { it.bookId }
            .mapNotNull { (bookId, rated) ->
                if (bookId in settled) return@mapNotNull null
                val local = localByRemote[bookId] ?: return@mapNotNull null
                val item = itemsById[bookId] ?: localItem(local.first()).copy(remoteId = bookId, local = local)
                HardcoverFriendPick(item, rated.sortedByDescending { it.rating }.map { it.username }, rated.map { it.rating }.average())
            }
            .sortedWith(
                compareByDescending<HardcoverFriendPick> { it.friends.size }
                    .thenByDescending { it.averageRating }
                    .thenBy { it.item.title.lowercase() },
            )
    }

    private fun settledIds(history: List<HardcoverHistoryEntry>): Set<Int> =
        history.asSequence()
            .filter { entry -> entry.status == STATUS_READ || entry.status == STATUS_DNF || entry.reads.any { it.finished != null } }
            .map { it.id }
            .toSet()

    private fun seriesKey(name: String): String = name.trim().lowercase()

    private fun authorKey(name: String): String = name.substringBefore(',').trim().lowercase()
}

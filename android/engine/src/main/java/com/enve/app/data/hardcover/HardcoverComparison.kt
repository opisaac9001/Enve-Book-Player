package com.enve.app.data.hardcover

import com.enve.core.data.model.Book
import java.text.Normalizer
import java.time.Instant
import java.time.format.DateTimeParseException
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max

data class HardcoverCandidate(
    val key: String,
    val remoteId: Int?,
    val alternatives: List<Int>,
    val reason: String,
    val confident: Boolean,
)

data class HardcoverChange(
    val field: String,
    val local: Double?,
    val remote: Double?,
    val canImport: Boolean,
    val canExport: Boolean,
    val suggested: String?,
    val warning: String?,
)

object HardcoverComparison {
    private val accents = Regex("\\p{M}+")
    private val separators = Regex("[^\\p{L}\\p{N}]+")
    private val writable = setOf(2, 3, 4, 5)
    private val stopped = setOf(4, 5, 6)

    private fun normalized(text: String?): String =
        Normalizer.normalize(text.orEmpty(), Normalizer.Form.NFD)
            .lowercase(Locale.ROOT).replace(accents, "").replace(separators, " ").trim()

    private fun isbnKey(text: String?): String? =
        hardcoverIsbn13(text)?.dropLast(1) ?: hardcoverIsbn10(text)?.let { "978" + it.dropLast(1) }

    fun matches(
        books: List<Book>,
        snapshots: List<HardcoverLibrarySnapshot>,
        remote: List<HardcoverTransferBook>,
        saved: Map<String, Int>,
        rejected: Set<String>,
    ): List<HardcoverCandidate> {
        require(books.size == snapshots.size)
        val catalog = remote.filter { it.id > 0 }.associateBy { it.id }
        val slugs = mutableMapOf<String, MutableSet<Int>>()
        val identifiers = mutableMapOf<String, MutableSet<Int>>()
        val titles = mutableMapOf<String, MutableSet<Int>>()
        for (item in catalog.values) {
            item.slug?.takeIf(String::isNotBlank)?.lowercase(Locale.ROOT)?.let {
                slugs.getOrPut(it) { mutableSetOf() }.add(item.id)
            }
            for (code in listOfNotNull(isbnKey(item.isbn), hardcoverAsin(item.asin))) {
                identifiers.getOrPut(code) { mutableSetOf() }.add(item.id)
            }
            val title = normalized(item.title)
            if (title.isNotEmpty()) titles.getOrPut(title) { mutableSetOf() }.add(item.id)
        }
        return books.mapIndexed { index, book ->
            val local = snapshots[index]
            val key = book.hardcoverLocalKey()
            fun result(reason: String, ids: Collection<Int> = emptyList(), selected: Int? = null) =
                HardcoverCandidate(key, selected, ids.sorted(), reason, selected != null)
            if ("$key:*" in rejected) return@mapIndexed result("Unlinked")
            saved[key]?.let { id ->
                return@mapIndexed when {
                    "$key:$id" in rejected -> result("Rejected match")
                    id !in catalog -> result("Linked book missing from Hardcover")
                    else -> result("Saved link", listOf(id), id)
                }
            }
            val strong = mutableSetOf<Int>()
            local.hardcoverBookId?.takeIf { it > 0 }?.let(strong::add)
            local.hardcoverSlug?.let { strong.addAll(slugs[it.lowercase(Locale.ROOT)].orEmpty()) }
            val direct = strong.isNotEmpty()
            for (code in listOfNotNull(isbnKey(book.isbn13), hardcoverAsin(book.isbn13))) {
                strong.addAll(identifiers[code].orEmpty())
            }
            val exact = strong.isNotEmpty()
            val hits = if (exact) strong else titles[normalized(book.title)].orEmpty()
            val available = hits.filter { it in catalog && "$key:$it" !in rejected }
            if (strong.size > 1) return@mapIndexed result("Conflicting identifiers", available)
            if (available.isEmpty()) return@mapIndexed result(if (hits.isEmpty()) "No match" else "No available match")
            val author = normalized(book.author)
            val series = normalized(book.seriesName)
            val volume = book.seriesNumber?.toDoubleOrNull()
            val viable = available.filter { id ->
                val other = catalog.getValue(id)
                val name = normalized(other.series)
                val number = other.seriesNumber
                (series.isEmpty() || name.isEmpty() || series == name) &&
                    (volume == null || number == null || abs(volume - number) <= 0.001) &&
                    (exact || (author.isNotEmpty() && author == normalized(other.author)))
            }
            val id = viable.singleOrNull()
                ?: return@mapIndexed result(if (viable.isEmpty()) "Verify author or series" else "Multiple editions", available)
            val other = catalog.getValue(id)
            val seconds = other.seconds ?: 0
            if (seconds > 0 && book.duration > 0 && abs(book.duration - seconds) > max(90.0, book.duration * 0.03)) {
                return@mapIndexed result("Different audio length", available)
            }
            val narrator = normalized(book.narrator)
            if (narrator.isNotEmpty() && normalized(other.narrator).isNotEmpty() && narrator != normalized(other.narrator)) {
                return@mapIndexed result("Different narrator", available)
            }
            val reason = when {
                direct -> "Hardcover ID"
                exact -> "Edition identifier"
                else -> "Title and author"
            }
            result(reason, available, id)
        }
    }

    fun changes(
        local: HardcoverLibrarySnapshot,
        remote: HardcoverTransferBook,
        policy: String,
    ): List<HardcoverChange> = buildList {
        fun compare(field: String, a: Double?, b: Double?, inbound: Boolean, outbound: Boolean, warning: String? = null) {
            if (a == b) return
            val canImport = inbound && b != null
            val canExport = outbound && a != null
            if (!canImport && !canExport && warning == null) return
            val direction = when {
                warning != null || policy == "ask" -> null
                a == null -> "import"
                b == null -> "export"
                policy == "hardcover" -> "import"
                policy == "library" -> "export"
                policy == "newest" && field == "progress" -> {
                    val left = instant(local.updatedAt)
                    val right = instant(remote.updatedAt)
                    when {
                        left == null || right == null || left == right -> null
                        left < right -> "import"
                        else -> "export"
                    }
                }
                else -> null
            }?.takeIf { if (it == "import") canImport else canExport }
            add(HardcoverChange(field, a, b, canImport, canExport, direction, warning))
        }
        val position = local.progress ?: 0.0
        val active = position > 0 && position < 1
        val finished = local.status == 3 || remote.status == 3
        val preserve = local.protectedStatus || (finished && (active || local.status == 2 || remote.status == 2))
        val statusWarning = when {
            preserve -> "Keep the existing reading state and position."
            finished -> "Marking finished can record today as the finish date."
            remote.status == 6 || local.status == 6 -> "Ignored and won’t read have different meanings."
            remote.status == 1 && local.status != null -> "This book is on Want to Read."
            else -> null
        }
        if (remote.status != 1 || local.status != null) {
            compare(
                "status", local.status?.toDouble(), remote.status?.toDouble(),
                local.canStatus && !preserve && local.status != 3 && remote.status in writable,
                !preserve && remote.status != 3 && local.status in writable, statusWarning,
            )
        }
        val rating = local.rating?.takeIf { it > 0 && it <= 5 }
        val theirs = remote.rating?.takeIf { it > 0 && it <= 5 }
        if ((remote.rating == null || theirs != null) && (local.rating == null || rating != null)) {
            compare("rating", rating, theirs, local.canRate, remote.userBookId != null)
        }
        val here = local.progress?.takeIf { it > 0 && it < 1 }
        val there = remote.progress?.takeIf { it > 0 && it < 1 }
        if (!preserve && !finished && position < 1 && (remote.progress ?: 0.0) < 1 &&
            abs((here ?: 0.0) - (there ?: 0.0)) > 0.0001
        ) {
            val canPush = remote.editionId != null && ((remote.seconds ?: 0) > 0 || (remote.pages ?: 0) > 0)
            compare(
                "progress", here, there,
                local.canProgress && (there ?: 0.0) > (here ?: 0.0),
                canPush && (here ?: 0.0) > (there ?: 0.0) && remote.status == 2,
                if (remote.status in stopped || local.status in stopped) "Check the reading status before moving the position." else null,
            )
        }
    }

    private fun instant(text: String?): Instant? = try {
        text?.let { Instant.parse(it) }
    } catch (_: DateTimeParseException) {
        null
    }
}

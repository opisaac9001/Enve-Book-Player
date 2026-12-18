package com.enve.app.insights

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.enve.app.data.insights.InsightBook
import com.enve.core.data.model.ReadStatus
import com.enve.hearth.design.HearthText
import java.text.NumberFormat
import java.util.Calendar
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.roundToLong

internal enum class LibraryInsightMetric(val label: String, val short: String, val detail: String) {
    Difficulty("Reading difficulty", "Difficulty", "0 is easiest, 100 is hardest"),
    SentenceLength("Mean sentence length", "Sentences", "Average words per sentence"),
    Diversity("Vocabulary diversity", "Diversity", "Share of distinct words"),
    Rarity("Rare words", "Rarity", "Share of uncommon words"),
    Dialogue("Dialogue density", "Dialogue", "Share of text spoken in dialogue"),
    ChapterLength("Chapter length", "Chapters", "Average words per chapter"),
    WordCount("Word count", "Words", "Words per book"),
}

internal enum class LibraryInsightGroup(val label: String) {
    Books("Books"),
    Authors("Authors"),
    Series("Series"),
    Decades("Decades"),
}

internal data class LibraryInsightRow(
    val key: String,
    val label: String,
    val value: Double,
    val books: List<InsightBook>,
)

internal data class LibraryInsightPoint(val book: InsightBook, val number: Double, val value: Double)

internal data class LibraryInsightTrend(val series: String, val points: List<LibraryInsightPoint>)

internal data class LibraryInsightTrait(val metric: LibraryInsightMetric, val value: Double, val relative: Double)

internal data class LibraryInsightFingerprint(val author: String, val books: Int, val traits: List<LibraryInsightTrait>)

internal data class LibraryInsightSummary(
    val books: Int,
    val words: Long,
    val authors: Int,
    val series: Int,
    val finished: Int,
    val difficulty: Double?,
    val histogram: List<Long>,
)

private const val RankingPreview = 10
private const val TrendPreview = 4
private const val FingerprintPreview = 5
private const val RecommendationCount = 5
private val HistogramLabels = listOf("1–5", "6–10", "11–15", "16–20", "21–30", "31–50", "51+")
private val YearPattern = Regex("""(?<!\d)(\d{4})(?!\d)""")
private val VolumePattern = Regex("""\d+(?:\.\d+)?""")
private val FingerprintMetrics = LibraryInsightMetric.entries - LibraryInsightMetric.WordCount

private fun InsightBook.finished() = book.isFinished || book.readStatus == ReadStatus.COMPLETED

private fun String?.trimmedOrNull(): String? = this?.trim()?.takeIf { it.isNotEmpty() }

private fun currentYear() = Calendar.getInstance().get(Calendar.YEAR)

internal fun libraryInsightValue(book: InsightBook, metric: LibraryInsightMetric): Double? {
    val analysis = book.analysis
    if (analysis.words <= 0) return null
    val value = when (metric) {
        LibraryInsightMetric.Difficulty -> analysis.difficulty
        LibraryInsightMetric.SentenceLength -> analysis.mean.takeIf { analysis.sentences > 0 }
        LibraryInsightMetric.Diversity -> analysis.diversity
        LibraryInsightMetric.Rarity -> analysis.rarity
        LibraryInsightMetric.Dialogue -> analysis.dialogue
        LibraryInsightMetric.ChapterLength -> analysis.sections
            .filter { it.words > 0 }
            .takeIf { it.isNotEmpty() }
            ?.let { sections -> sections.sumOf { it.words }.toDouble() / sections.size }
        LibraryInsightMetric.WordCount -> analysis.words.toDouble()
    }
    return value?.takeIf { it.isFinite() }
}

internal fun libraryInsightDecade(publishedDate: String?, currentYear: Int): Int? {
    val year = publishedDate?.let { YearPattern.find(it) }?.groupValues?.get(1)?.toInt() ?: return null
    return if (year in 1000..currentYear + 1) year / 10 * 10 else null
}

private fun groupLabel(book: InsightBook, group: LibraryInsightGroup, year: Int): String? = when (group) {
    LibraryInsightGroup.Books -> book.book.title
    LibraryInsightGroup.Authors -> book.book.author.trimmedOrNull()
    LibraryInsightGroup.Series -> book.book.seriesName.trimmedOrNull()
    LibraryInsightGroup.Decades -> libraryInsightDecade(book.book.publishedDate, year)?.let { "${it}s" }
}

private fun groupBooks(books: List<InsightBook>, label: (InsightBook) -> String?): List<Pair<String, List<InsightBook>>> {
    val groups = LinkedHashMap<String, Pair<String, MutableList<InsightBook>>>()
    for (book in books) {
        val name = label(book) ?: continue
        groups.getOrPut(name.lowercase()) { name to mutableListOf() }.second += book
    }
    return groups.values.toList()
}

private fun weightedValue(books: List<InsightBook>, metric: LibraryInsightMetric): Double? {
    var total = 0.0
    var weight = 0.0
    for (book in books) {
        val value = libraryInsightValue(book, metric) ?: continue
        val share = if (metric == LibraryInsightMetric.WordCount) 1.0 else book.analysis.words.toDouble()
        total += value * share
        weight += share
    }
    return if (weight > 0) total / weight else null
}

internal fun libraryInsightRanking(
    books: List<InsightBook>,
    metric: LibraryInsightMetric,
    group: LibraryInsightGroup,
    ascending: Boolean,
    year: Int = currentYear(),
): List<LibraryInsightRow> {
    val byValue = compareBy<Pair<InsightBook, Double>> { it.second }.let { if (ascending) it else it.reversed() }
    val rows = if (group == LibraryInsightGroup.Books) {
        books.mapNotNull { book ->
            libraryInsightValue(book, metric)?.let { LibraryInsightRow(book.id, book.book.title, it, listOf(book)) }
        }
    } else {
        groupBooks(books) { groupLabel(it, group, year) }.mapNotNull { (label, members) ->
            val value = weightedValue(members, metric) ?: return@mapNotNull null
            val ranked = members
                .mapNotNull { book -> libraryInsightValue(book, metric)?.let { book to it } }
                .sortedWith(byValue)
                .map { it.first }
            LibraryInsightRow(label.lowercase(), label, value, ranked)
        }
    }
    val order = compareBy<LibraryInsightRow> { it.value }.let { if (ascending) it else it.reversed() }
    return rows.sortedWith(order.thenBy { it.label.lowercase() })
}

internal fun libraryInsightSummary(books: List<InsightBook>): LibraryInsightSummary {
    val histogram = LongArray(HistogramLabels.size)
    for (book in books) {
        val counts = book.analysis.histogram
        if (counts.size != histogram.size) continue
        counts.forEachIndexed { index, count -> histogram[index] += count.coerceAtLeast(0).toLong() }
    }
    return LibraryInsightSummary(
        books = books.size,
        words = books.sumOf { it.analysis.words.coerceAtLeast(0).toLong() },
        authors = books.mapNotNullTo(HashSet()) { it.book.author.trimmedOrNull()?.lowercase() }.size,
        series = books.mapNotNullTo(HashSet()) { it.book.seriesName.trimmedOrNull()?.lowercase() }.size,
        finished = books.count { it.finished() },
        difficulty = weightedValue(books, LibraryInsightMetric.Difficulty),
        histogram = histogram.toList(),
    )
}

internal fun libraryInsightMatchedDifficulty(books: List<InsightBook>): Double? =
    books.filter { it.finished() }
        .mapNotNull { libraryInsightValue(it, LibraryInsightMetric.Difficulty) }
        .takeIf { it.isNotEmpty() }
        ?.average()

internal fun libraryInsightMedianDifficulty(books: List<InsightBook>): Double? {
    val values = books.mapNotNull { libraryInsightValue(it, LibraryInsightMetric.Difficulty) }.sorted()
    if (values.isEmpty()) return null
    val middle = values.size / 2
    return if (values.size % 2 == 1) values[middle] else (values[middle - 1] + values[middle]) / 2
}

internal fun libraryInsightCandidates(books: List<InsightBook>): List<Pair<InsightBook, Double>> =
    books.filterNot { it.finished() }
        .mapNotNull { book -> libraryInsightValue(book, LibraryInsightMetric.Difficulty)?.let { book to it } }
        .sortedBy { it.second }

internal fun libraryInsightNearest(
    candidates: List<Pair<InsightBook, Double>>,
    target: Double,
    limit: Int,
): List<Pair<InsightBook, Double>> {
    var high = candidates.binarySearch { it.second.compareTo(target) }.let { if (it < 0) -it - 1 else it }
    var low = high - 1
    val picks = ArrayList<Pair<InsightBook, Double>>(limit)
    while (picks.size < limit && (low >= 0 || high < candidates.size)) {
        val takeLow = high >= candidates.size ||
            (low >= 0 && target - candidates[low].second <= candidates[high].second - target)
        picks += if (takeLow) candidates[low--] else candidates[high++]
    }
    return picks
}

internal fun libraryInsightTrends(books: List<InsightBook>, metric: LibraryInsightMetric): List<LibraryInsightTrend> =
    groupBooks(books) { it.book.seriesName.trimmedOrNull() }
        .mapNotNull { (series, members) ->
            val points = members.mapNotNull { book ->
                val number = book.book.seriesNumber?.let { VolumePattern.find(it) }?.value?.toDoubleOrNull()
                    ?: return@mapNotNull null
                libraryInsightValue(book, metric)?.let { LibraryInsightPoint(book, number, it) }
            }.sortedBy { it.number }.distinctBy { it.number }
            if (points.size < 2) null else LibraryInsightTrend(series, points)
        }
        .sortedWith(compareByDescending<LibraryInsightTrend> { it.points.size }.thenBy { it.series.lowercase() })

internal fun libraryInsightFingerprints(books: List<InsightBook>): List<LibraryInsightFingerprint> {
    val authors = groupBooks(books) { it.book.author.trimmedOrNull() }
    if (authors.size < 2) return emptyList()
    val baselines = FingerprintMetrics.mapNotNull { metric ->
        weightedValue(books, metric)?.takeIf { it != 0.0 }?.let { metric to it }
    }
    return authors.mapNotNull { (author, members) ->
        val traits = baselines.mapNotNull { (metric, baseline) ->
            weightedValue(members, metric)?.let { LibraryInsightTrait(metric, it, (it - baseline) / baseline) }
        }
        if (traits.isEmpty()) null else LibraryInsightFingerprint(author, members.size, traits)
    }.sortedWith(compareByDescending<LibraryInsightFingerprint> { it.books }.thenBy { it.author.lowercase() })
}

private fun integer(value: Double): String = NumberFormat.getIntegerInstance().format(value.roundToLong())

private fun decimal(value: Double): String = NumberFormat.getNumberInstance().apply {
    minimumFractionDigits = 1
    maximumFractionDigits = 1
}.format(value)

private fun percent(value: Double): String =
    NumberFormat.getPercentInstance().apply { maximumFractionDigits = 1 }.format(value)

private fun signedPercent(value: Double): String {
    val text = NumberFormat.getPercentInstance().format(abs(value))
    return when {
        value > 0 -> "+$text"
        value < 0 -> "−$text"
        else -> text
    }
}

private fun plural(count: Int, noun: String) = "${integer(count.toDouble())} ${if (count == 1) noun else "${noun}s"}"

private fun LibraryInsightGroup.count(count: Int): String = when (this) {
    LibraryInsightGroup.Books -> plural(count, "book")
    LibraryInsightGroup.Authors -> plural(count, "author")
    LibraryInsightGroup.Series -> "${integer(count.toDouble())} series"
    LibraryInsightGroup.Decades -> plural(count, "decade")
}

private fun volume(number: Double) = if (number % 1.0 == 0.0) number.toLong().toString() else number.toString()

private fun readingTime(words: Long, pace: Int): String {
    val minutes = (words + pace - 1) / pace
    return if (minutes < 60) "$minutes min" else "${integer(minutes / 60.0)} h"
}

private fun LibraryInsightMetric.format(value: Double): String = when (this) {
    LibraryInsightMetric.Difficulty -> integer(value)
    LibraryInsightMetric.SentenceLength -> "${decimal(value)} words"
    LibraryInsightMetric.Diversity, LibraryInsightMetric.Rarity, LibraryInsightMetric.Dialogue -> percent(value)
    LibraryInsightMetric.ChapterLength, LibraryInsightMetric.WordCount -> "${integer(value)} words"
}

@Composable
internal fun LibraryInsights(
    books: List<InsightBook>,
    pace: Int,
    preferred: Double?,
    onPreferred: (Double?) -> Unit,
    onOpen: (InsightBook) -> Unit,
) {
    val summary = remember(books) { libraryInsightSummary(books) }
    val metrics = remember(books) {
        LibraryInsightMetric.entries.filter { metric -> books.any { libraryInsightValue(it, metric) != null } }
    }
    var chosen by rememberSaveable { mutableStateOf(LibraryInsightMetric.Difficulty) }
    val metric = chosen.takeIf { it in metrics } ?: metrics.firstOrNull()
    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        SummaryCard(summary, pace)
        if (metric != null) {
            MetricCard(metrics, metric) { chosen = it }
            RankingCard(books, metric, onOpen)
            if (LibraryInsightMetric.Difficulty in metrics) {
                RecommendationCard(books, preferred, onPreferred, onOpen)
            }
            SeriesTrendCard(books, metric, onOpen)
            FingerprintCard(books)
        }
    }
}

@Composable
private fun SummaryCard(summary: LibraryInsightSummary, pace: Int) {
    InsightCard("Library") {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (summary.books == 0) {
                Text(
                    "No analyzed books yet.",
                    style = HearthText.Body,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                val tiles = buildList {
                    add("Books" to integer(summary.books.toDouble()))
                    add("Words" to integer(summary.words.toDouble()))
                    add("Reading time" to readingTime(summary.words, pace))
                    add("Finished" to integer(summary.finished.toDouble()))
                    if (summary.authors > 0) add("Authors" to integer(summary.authors.toDouble()))
                    if (summary.series > 0) add("Series" to integer(summary.series.toDouble()))
                    summary.difficulty?.let { add("Avg difficulty" to LibraryInsightMetric.Difficulty.format(it)) }
                }
                tiles.chunked(2).forEach { pair ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        pair.forEach { (label, value) -> StatTile(label, value, Modifier.weight(1f)) }
                        if (pair.size == 1) Spacer(Modifier.weight(1f))
                    }
                }
                Text(
                    "Reading time assumes $pace words per minute.",
                    style = HearthText.Caption,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (summary.histogram.any { it > 0 }) SentenceHistogram(summary.histogram)
            }
        }
    }
}

@Composable
private fun StatTile(label: String, value: String, modifier: Modifier) {
    Column(
        modifier
            .clip(RoundedCornerShape(12.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .padding(12.dp)
            .clearAndSetSemantics { contentDescription = "$label: $value" },
    ) {
        Text(
            value,
            style = HearthText.BookTitle,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(label.uppercase(), style = HearthText.Overline, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun SentenceHistogram(histogram: List<Long>) {
    val total = histogram.sum().toDouble()
    val peak = histogram.max().toFloat()
    val description = histogram.indices.joinToString { "${HistogramLabels[it]} words, ${percent(histogram[it] / total)}" }
    val fill = MaterialTheme.colorScheme.primary
    Column(
        Modifier.clearAndSetSemantics { contentDescription = "Sentence length distribution: $description" },
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text("Sentence length", style = HearthText.Label)
        Row(
            Modifier.fillMaxWidth().height(96.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.Bottom,
        ) {
            histogram.forEach { count ->
                Box(
                    Modifier
                        .weight(1f)
                        .fillMaxHeight((count / peak).coerceAtLeast(0.02f))
                        .clip(RoundedCornerShape(topStart = 4.dp, topEnd = 4.dp))
                        .background(fill),
                )
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            HistogramLabels.forEach {
                Text(
                    it,
                    Modifier.weight(1f),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                    maxLines = 1,
                )
            }
        }
        Text("Words per sentence", style = HearthText.Caption, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun <T> ChipRow(options: List<T>, selected: T, label: (T) -> String, onSelect: (T) -> Unit) {
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        options.forEach { option ->
            FilterChip(selected = option == selected, onClick = { onSelect(option) }, label = { Text(label(option)) })
        }
    }
}

@Composable
private fun MetricCard(
    metrics: List<LibraryInsightMetric>,
    metric: LibraryInsightMetric,
    onMetric: (LibraryInsightMetric) -> Unit,
) {
    InsightCard("Measure") {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            ChipRow(metrics, metric, { it.label }, onMetric)
            Text(metric.detail, style = HearthText.Caption, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun RankingCard(books: List<InsightBook>, metric: LibraryInsightMetric, onOpen: (InsightBook) -> Unit) {
    val year = remember { currentYear() }
    val groups = remember(books) {
        LibraryInsightGroup.entries.filter { group -> books.any { groupLabel(it, group, year) != null } }
    }
    var chosen by rememberSaveable { mutableStateOf(LibraryInsightGroup.Books) }
    var ascending by rememberSaveable { mutableStateOf(false) }
    val group = chosen.takeIf { it in groups } ?: LibraryInsightGroup.Books
    val rows = remember(books, metric, group, ascending) { libraryInsightRanking(books, metric, group, ascending, year) }
    val scale = remember(rows) { rows.maxOfOrNull { abs(it.value) } ?: 0.0 }
    var showAll by rememberSaveable(group, metric) { mutableStateOf(false) }
    var expanded by rememberSaveable(group, metric) { mutableStateOf<String?>(null) }
    InsightCard("Rankings") {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            ChipRow(groups, group, { it.label }) { chosen = it }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "${metric.label} · ${group.count(rows.size)}",
                    Modifier.weight(1f),
                    style = HearthText.Caption,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                TextButton(onClick = { ascending = !ascending }) {
                    Icon(if (ascending) Icons.Filled.ArrowUpward else Icons.Filled.ArrowDownward, contentDescription = null)
                    Spacer(Modifier.width(4.dp))
                    Text(if (ascending) "Lowest first" else "Highest first")
                }
            }
            if (rows.isEmpty()) {
                Text(
                    "No books have this measure yet.",
                    style = HearthText.Body,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            val visible = if (showAll) rows else rows.take(RankingPreview)
            visible.forEachIndexed { index, row ->
                key(row.key) {
                    RankingRow(
                        rank = index + 1,
                        row = row,
                        metric = metric,
                        scale = scale,
                        isBook = group == LibraryInsightGroup.Books,
                        expanded = expanded == row.key,
                        onToggle = { expanded = if (expanded == row.key) null else row.key },
                        onOpen = onOpen,
                    )
                }
            }
            if (rows.size > RankingPreview) {
                TextButton(onClick = { showAll = !showAll }) {
                    Text(if (showAll) "Show top $RankingPreview" else "Show all ${integer(rows.size.toDouble())}")
                }
            }
        }
    }
}

@Composable
private fun RankingRow(
    rank: Int,
    row: LibraryInsightRow,
    metric: LibraryInsightMetric,
    scale: Double,
    isBook: Boolean,
    expanded: Boolean,
    onToggle: () -> Unit,
    onOpen: (InsightBook) -> Unit,
) {
    val value = metric.format(row.value)
    val detail = if (isBook) row.books.first().book.author.trimmedOrNull() else plural(row.books.size, "book")
    val action = when {
        isBook -> "Open book"
        expanded -> "Hide books"
        else -> "Show books"
    }
    Column {
        Column(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(8.dp))
                .clickable(onClickLabel = action, role = Role.Button) {
                    if (isBook) onOpen(row.books.first()) else onToggle()
                }
                .padding(horizontal = 4.dp, vertical = 8.dp)
                .clearAndSetSemantics {
                    contentDescription = listOfNotNull("Rank $rank", row.label, detail, "${metric.label} $value")
                        .joinToString(", ")
                    if (!isBook) stateDescription = if (expanded) "Expanded" else "Collapsed"
                },
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "$rank",
                    Modifier.widthIn(min = 32.dp).padding(end = 8.dp),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Column(Modifier.weight(1f)) {
                    Text(row.label, style = HearthText.Label, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    detail?.let {
                        Text(
                            it,
                            style = HearthText.Caption,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                Text(value, Modifier.padding(start = 8.dp), style = MaterialTheme.typography.labelLarge)
            }
            InsightBar(
                fraction = if (scale > 0) (abs(row.value) / scale).toFloat() else 0f,
                modifier = Modifier.padding(start = 32.dp),
            )
        }
        if (expanded) {
            row.books.forEach { book -> key(book.id) { MemberRow(book, metric, onOpen) } }
        }
    }
}

@Composable
private fun InsightBar(fraction: Float, modifier: Modifier = Modifier) {
    Box(
        modifier
            .fillMaxWidth()
            .height(6.dp)
            .clip(CircleShape)
            .background(MaterialTheme.colorScheme.surfaceVariant),
    ) {
        Box(
            Modifier
                .fillMaxWidth(fraction.coerceIn(0f, 1f))
                .fillMaxHeight()
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.primary),
        )
    }
}

@Composable
private fun MemberRow(book: InsightBook, metric: LibraryInsightMetric, onOpen: (InsightBook) -> Unit) {
    val value = libraryInsightValue(book, metric)?.let { metric.format(it) }
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clickable(onClickLabel = "Open book", role = Role.Button) { onOpen(book) }
            .padding(start = 40.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            book.book.title,
            Modifier.weight(1f),
            style = MaterialTheme.typography.bodyMedium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        value?.let {
            Text(
                it,
                Modifier.padding(start = 8.dp),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun RecommendationCard(
    books: List<InsightBook>,
    preferred: Double?,
    onPreferred: (Double?) -> Unit,
    onOpen: (InsightBook) -> Unit,
) {
    val matched = remember(books) { libraryInsightMatchedDifficulty(books) }
    val finished = remember(books) {
        books.count { it.finished() && libraryInsightValue(it, LibraryInsightMetric.Difficulty) != null }
    }
    val median = remember(books) { libraryInsightMedianDifficulty(books) }
    val candidates = remember(books) { libraryInsightCandidates(books) }
    val baseline = matched ?: median ?: return
    var dragging by remember { mutableStateOf<Float?>(null) }
    val target = dragging ?: (preferred ?: baseline).toFloat().coerceIn(0f, 100f)
    val step = target.roundToInt()
    val picks = remember(candidates, step) { libraryInsightNearest(candidates, step.toDouble(), RecommendationCount) }
    val targetText = LibraryInsightMetric.Difficulty.format(target.toDouble())
    InsightCard("Recommended next") {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Target difficulty", Modifier.weight(1f), style = HearthText.Label)
                Text(targetText, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
            }
            Slider(
                value = target,
                onValueChange = { dragging = it },
                onValueChangeFinished = {
                    dragging?.let { onPreferred(it.toDouble()) }
                    dragging = null
                },
                valueRange = 0f..100f,
                modifier = Modifier.semantics {
                    contentDescription = "Target difficulty"
                    stateDescription = targetText
                },
            )
            Row {
                Text(
                    "Easier",
                    Modifier.weight(1f),
                    style = HearthText.Caption,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text("Harder", style = HearthText.Caption, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    when {
                        preferred != null -> "Custom target"
                        matched != null -> "Matched to ${plural(finished, "finished book")}"
                        else -> "No finished books yet, centered on your library median"
                    },
                    Modifier.weight(1f),
                    style = HearthText.Caption,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (preferred != null) {
                    TextButton(onClick = {
                        dragging = null
                        onPreferred(null)
                    }) { Text("Reset") }
                }
            }
            if (picks.isEmpty()) {
                Text(
                    "Every analyzed book here is finished.",
                    style = HearthText.Body,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            picks.forEach { (book, value) -> key(book.id) { RecommendationRow(book, value, onOpen) } }
        }
    }
}

@Composable
private fun RecommendationRow(book: InsightBook, difficulty: Double, onOpen: (InsightBook) -> Unit) {
    val author = book.book.author.trimmedOrNull()
    val started = book.book.readStatus == ReadStatus.IN_PROGRESS || book.book.progress > 0f
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clip(RoundedCornerShape(8.dp))
            .clickable(onClickLabel = "Open book", role = Role.Button) { onOpen(book) }
            .padding(horizontal = 4.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(book.book.title, style = HearthText.Label, maxLines = 1, overflow = TextOverflow.Ellipsis)
            listOfNotNull(author, "In progress".takeIf { started }).takeIf { it.isNotEmpty() }?.let {
                Text(
                    it.joinToString(" · "),
                    style = HearthText.Caption,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Text(
            LibraryInsightMetric.Difficulty.format(difficulty),
            Modifier
                .padding(start = 8.dp)
                .semantics { contentDescription = "Difficulty ${LibraryInsightMetric.Difficulty.format(difficulty)}" },
            style = MaterialTheme.typography.labelLarge,
        )
    }
}

@Composable
private fun SeriesTrendCard(books: List<InsightBook>, metric: LibraryInsightMetric, onOpen: (InsightBook) -> Unit) {
    val trends = remember(books, metric) { libraryInsightTrends(books, metric) }
    if (trends.isEmpty()) return
    var showAll by rememberSaveable(metric) { mutableStateOf(false) }
    InsightCard("Series trends") {
        Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Text(
                "${metric.label} by volume",
                style = HearthText.Caption,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            (if (showAll) trends else trends.take(TrendPreview)).forEach { trend ->
                key(trend.series) { TrendChart(trend, metric, onOpen) }
            }
            if (trends.size > TrendPreview) {
                TextButton(onClick = { showAll = !showAll }) {
                    Text(if (showAll) "Show fewer" else "Show all ${integer(trends.size.toDouble())}")
                }
            }
        }
    }
}

@Composable
private fun TrendChart(trend: LibraryInsightTrend, metric: LibraryInsightMetric, onOpen: (InsightBook) -> Unit) {
    val points = trend.points
    val line = MaterialTheme.colorScheme.primary
    val baseline = MaterialTheme.colorScheme.outlineVariant
    val low = remember(points) { points.minOf { it.value } }
    val high = remember(points) { points.maxOf { it.value } }
    val description = remember(trend, metric) {
        "${trend.series}, ${metric.label} by volume: " +
            points.joinToString { "volume ${volume(it.number)} ${metric.format(it.value)}" }
    }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(trend.series, Modifier.weight(1f), style = HearthText.Label, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                "${metric.format(points.first().value)} → ${metric.format(points.last().value)}",
                Modifier.padding(start = 8.dp),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Canvas(
            Modifier
                .fillMaxWidth()
                .height(72.dp)
                .clearAndSetSemantics { contentDescription = description },
        ) {
            val inset = 6.dp.toPx()
            val span = high - low
            fun x(index: Int) = inset + (size.width - inset * 2) * index / (points.size - 1)
            fun y(value: Double) = if (span <= 0) {
                size.height / 2
            } else {
                inset + (size.height - inset * 2) * (1f - ((value - low) / span).toFloat())
            }
            drawLine(
                baseline,
                Offset(0f, size.height - 0.5.dp.toPx()),
                Offset(size.width, size.height - 0.5.dp.toPx()),
                strokeWidth = 1.dp.toPx(),
            )
            val path = Path()
            points.forEachIndexed { index, point ->
                if (index == 0) path.moveTo(x(index), y(point.value)) else path.lineTo(x(index), y(point.value))
            }
            drawPath(path, line, style = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
            points.forEachIndexed { index, point ->
                drawCircle(line, radius = 3.dp.toPx(), center = Offset(x(index), y(point.value)))
            }
        }
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())) {
            points.forEach { point ->
                TextButton(
                    onClick = { onOpen(point.book) },
                    modifier = Modifier.semantics {
                        contentDescription = "Open ${point.book.book.title}, volume ${volume(point.number)}"
                    },
                ) { Text("#${volume(point.number)}") }
            }
        }
    }
}

@Composable
private fun FingerprintCard(books: List<InsightBook>) {
    val prints = remember(books) { libraryInsightFingerprints(books) }
    if (prints.isEmpty()) return
    val scales = remember(prints) {
        prints.flatMap { it.traits }
            .groupBy { it.metric }
            .mapValues { (_, traits) -> traits.maxOf { abs(it.relative) }.coerceAtLeast(0.01) }
    }
    var showAll by rememberSaveable { mutableStateOf(false) }
    InsightCard("Author fingerprints") {
        Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Text(
                "Compared with this library's average",
                style = HearthText.Caption,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            (if (showAll) prints else prints.take(FingerprintPreview)).forEach { print ->
                key(print.author) { Fingerprint(print, scales) }
            }
            if (prints.size > FingerprintPreview) {
                TextButton(onClick = { showAll = !showAll }) {
                    Text(if (showAll) "Show fewer" else "Show all ${integer(prints.size.toDouble())}")
                }
            }
        }
    }
}

@Composable
private fun Fingerprint(print: LibraryInsightFingerprint, scales: Map<LibraryInsightMetric, Double>) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(print.author, Modifier.weight(1f), style = HearthText.Label, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                plural(print.books, "book"),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        print.traits.forEach { trait -> TraitBar(trait, scales.getValue(trait.metric)) }
    }
}

@Composable
private fun TraitBar(trait: LibraryInsightTrait, scale: Double) {
    val fraction = (abs(trait.relative) / scale).toFloat().coerceIn(0f, 1f)
    val direction = when {
        trait.relative > 0 -> "above"
        trait.relative < 0 -> "below"
        else -> "at"
    }
    val shift = signedPercent(trait.relative)
    val description = "${trait.metric.label} ${trait.metric.format(trait.value)}, " +
        if (direction == "at") "at library average" else "${percent(abs(trait.relative))} $direction library average"
    Row(
        Modifier.fillMaxWidth().clearAndSetSemantics { contentDescription = description },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            trait.metric.short,
            Modifier.weight(0.35f),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Row(
            Modifier
                .weight(0.5f)
                .height(8.dp)
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.surfaceVariant),
        ) {
            Box(Modifier.weight(1f).fillMaxHeight(), contentAlignment = Alignment.CenterEnd) {
                if (trait.relative < 0) {
                    Box(
                        Modifier
                            .fillMaxWidth(fraction)
                            .fillMaxHeight()
                            .background(MaterialTheme.colorScheme.tertiary),
                    )
                }
            }
            Box(Modifier.width(1.dp).fillMaxHeight().background(MaterialTheme.colorScheme.outline))
            Box(Modifier.weight(1f).fillMaxHeight(), contentAlignment = Alignment.CenterStart) {
                if (trait.relative > 0) {
                    Box(
                        Modifier
                            .fillMaxWidth(fraction)
                            .fillMaxHeight()
                            .background(MaterialTheme.colorScheme.primary),
                    )
                }
            }
        }
        Text(
            shift,
            Modifier.weight(0.15f).padding(start = 8.dp),
            style = MaterialTheme.typography.labelMedium,
            textAlign = TextAlign.End,
            maxLines = 1,
        )
    }
}

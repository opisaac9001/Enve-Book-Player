package com.enve.app.insights

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.BarChart
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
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
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.enve.app.data.insights.BookAnalysis
import com.enve.app.data.insights.InsightBook
import com.enve.app.data.insights.InsightSection
import com.enve.hearth.design.HearthText
import com.enve.hearth.design.hearthDisplay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.text.NumberFormat
import java.util.Calendar
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.roundToInt

private const val BOOK_MIN_PACE = 50
private const val BOOK_MAX_PACE = 900
private const val BOOK_PACE_STEP = 10
private const val BOOK_SECTION_PREVIEW = 6
private const val BOOK_COMPARE_PREVIEW = 8
private const val BOOK_TRAJECTORY_POINTS = 200
private const val BOOK_ZIPF_POINTS = 160
private const val BOOK_ZIPF_TOP = 10
private val BookSentenceBins = listOf("1–5", "6–10", "11–15", "16–20", "21–30", "31–50", "51+")
private val BookCompareGroups = listOf(LibraryInsightGroup.Books, LibraryInsightGroup.Authors, LibraryInsightGroup.Decades)

internal data class BookZipfPoint(val rank: Int, val count: Int)

internal data class BookZipfCurve(val points: List<BookZipfPoint>, val distinct: Int, val uses: Long, val topShare: Double)

internal fun bookZipfCurve(counts: IntArray, limit: Int): BookZipfCurve {
    val sorted = counts.filter { it > 0 }.toIntArray().apply { sort() }
    val size = sorted.size
    if (size == 0) return BookZipfCurve(emptyList(), 0, 0, 0.0)
    val ranks = if (size <= limit) {
        (1..size).toList()
    } else {
        (0 until limit).map { exp(ln(size.toDouble()) * it / (limit - 1)).roundToInt().coerceIn(1, size) }.distinct()
    }
    val uses = sorted.sumOf { it.toLong() }
    val top = (0 until minOf(BOOK_ZIPF_TOP, size)).sumOf { sorted[size - 1 - it].toLong() }
    return BookZipfCurve(ranks.map { BookZipfPoint(it, sorted[size - it]) }, size, uses, top.toDouble() / uses)
}

internal fun bookTrajectory(samples: List<Double>, limit: Int): List<Double> {
    val finite = samples.filter { it.isFinite() }
    if (finite.size <= limit) return finite
    return List(limit) { bucket ->
        val from = finite.size * bucket / limit
        val to = (finite.size * (bucket + 1) / limit).coerceAtLeast(from + 1)
        finite.subList(from, to).average()
    }
}

internal fun bookHistogramMedianBin(histogram: List<Int>): Int? {
    val total = histogram.sumOf { it.coerceAtLeast(0).toLong() }
    if (total == 0L) return null
    var seen = 0L
    histogram.forEachIndexed { index, count ->
        seen += count.coerceAtLeast(0)
        if (seen * 2 >= total) return index
    }
    return histogram.lastIndex
}

internal fun bookEstimatedMinutes(analysis: BookAnalysis, pace: Int): Double =
    if (analysis.sections.isEmpty()) {
        InsightSection("", analysis.words, analysis.difficulty, emptyList()).minutes(pace)
    } else {
        analysis.sections.sumOf { it.minutes(pace) }
    }

private fun bookInteger(value: Number): String = NumberFormat.getIntegerInstance().format(value)

private fun bookPercent(value: Double): String =
    NumberFormat.getPercentInstance().apply {
        minimumFractionDigits = 1
        maximumFractionDigits = 1
    }.format(value)

private fun bookDecimal(value: Double): String =
    NumberFormat.getNumberInstance().apply {
        minimumFractionDigits = 1
        maximumFractionDigits = 1
    }.format(value)

private fun bookMetricText(metric: LibraryInsightMetric, value: Double): String = when (metric) {
    LibraryInsightMetric.Difficulty -> "${value.roundToInt()} / 100"
    LibraryInsightMetric.SentenceLength -> "${bookDecimal(value)} words"
    LibraryInsightMetric.Diversity, LibraryInsightMetric.Rarity, LibraryInsightMetric.Dialogue -> bookPercent(value)
    LibraryInsightMetric.ChapterLength, LibraryInsightMetric.WordCount -> "${bookInteger(value.roundToInt())} words"
}

private fun bookSectionTitle(section: InsightSection, index: Int) =
    section.title.trim().ifEmpty { "Section ${index + 1}" }

@Composable
internal fun BookInsights(
    current: InsightBook,
    books: List<InsightBook>,
    pace: Int,
    onPace: (Int) -> Unit,
    onWords: (String?) -> Unit,
    onPlan: () -> Unit,
    onLibrary: () -> Unit,
) {
    val analysis = current.analysis
    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(20.dp),
        verticalArrangement = Arrangement.spacedBy(20.dp),
    ) {
        item(key = "header") { BookInsightHeader(current) }
        item(key = "time") { BookTimeCard(current, pace, onPace) }
        item(key = "actions") { BookInsightActions(onWords, onPlan, onLibrary) }
        if (analysis.sections.isNotEmpty()) {
            item(key = "sections") { BookSectionsCard(current.id, analysis.sections, pace) }
        }
        if (analysis.samples.count { it.isFinite() } > 1) {
            item(key = "trajectory") { BookTrajectoryCard(analysis.samples, insightProgress(current.book)) }
        }
        if (analysis.histogram.size == BookSentenceBins.size && analysis.histogram.any { it > 0 }) {
            item(key = "sentences") { BookSentenceCard(analysis) }
        }
        if (analysis.counts.isNotEmpty()) {
            item(key = "frequency") { BookFrequencyCard(current, books) }
        }
        item(key = "compare") { BookCompareCard(current, books) }
    }
}

@Composable
private fun BookInsightHeader(current: InsightBook) {
    val book = current.book
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
            book.title,
            Modifier.semantics { heading() },
            style = hearthDisplay(30.sp, FontWeight.SemiBold),
            color = MaterialTheme.colorScheme.onSurface,
        )
        book.author?.trim()?.takeIf { it.isNotEmpty() }?.let {
            Text(it, style = HearthText.Body, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Text(
            "${insightLanguageName(current.analysis.language)} · analyzed on this device",
            style = HearthText.Caption,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun BookTimeCard(current: InsightBook, pace: Int, onPace: (Int) -> Unit) {
    val analysis = current.analysis
    var dragging by remember { mutableStateOf<Float?>(null) }
    val shownPace = dragging?.let { (it / BOOK_PACE_STEP).roundToInt() * BOOK_PACE_STEP } ?: pace
    val total = remember(analysis, shownPace) { bookEstimatedMinutes(analysis, shownPace) }
    val progress = remember(current.book) { insightProgress(current.book) }
    val left = remember(analysis, shownPace, progress) {
        if (analysis.sections.isEmpty()) {
            total * (1 - progress)
        } else {
            insightReadingPlan(analysis.sections, shownPace, progress, 0).remainingMinutes
        }
    }
    InsightCard("Reading time") {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                insightDuration(total),
                Modifier.semantics { contentDescription = "Estimated reading time ${insightDuration(total)}" },
                style = hearthDisplay(34.sp, FontWeight.SemiBold),
                color = MaterialTheme.colorScheme.primary,
            )
            if (progress > 0 && progress < 1) {
                Text(
                    "About ${insightDuration(left)} left at ${(progress * 100).roundToInt()}% read",
                    style = HearthText.Body,
                )
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Estimated at $shownPace words/min", Modifier.weight(1f), style = HearthText.Label)
                FilledTonalIconButton(
                    onClick = { onPace((pace - BOOK_PACE_STEP).coerceAtLeast(BOOK_MIN_PACE)) },
                    enabled = pace > BOOK_MIN_PACE,
                ) { Icon(Icons.Filled.Remove, contentDescription = "Slower pace") }
                FilledTonalIconButton(
                    onClick = { onPace((pace + BOOK_PACE_STEP).coerceAtMost(BOOK_MAX_PACE)) },
                    enabled = pace < BOOK_MAX_PACE,
                    modifier = Modifier.padding(start = 8.dp),
                ) { Icon(Icons.Filled.Add, contentDescription = "Faster pace") }
            }
            Slider(
                value = dragging ?: pace.toFloat(),
                onValueChange = { dragging = it },
                onValueChangeFinished = {
                    onPace(shownPace.coerceIn(BOOK_MIN_PACE, BOOK_MAX_PACE))
                    dragging = null
                },
                valueRange = BOOK_MIN_PACE.toFloat()..BOOK_MAX_PACE.toFloat(),
                steps = (BOOK_MAX_PACE - BOOK_MIN_PACE) / BOOK_PACE_STEP - 1,
                modifier = Modifier.semantics {
                    contentDescription = "Reading pace"
                    stateDescription = "$shownPace words per minute"
                },
            )
            Text(
                "Adjusted for each section's difficulty.",
                style = HearthText.Caption,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            BookMetricRow("Words", bookInteger(analysis.words))
            BookMetricRow("Unique words", bookInteger(analysis.counts.size))
            BookMetricRow("Sections", bookInteger(analysis.sections.size))
            BookMetricRow("Sentences", bookInteger(analysis.sentences))
            BookMetricRow("Average sentence", "${bookDecimal(analysis.mean)} words")
            BookMetricRow("Estimated difficulty", "${analysis.difficulty.roundToInt()} / 100")
            BookMetricRow("Quoted dialogue", bookPercent(analysis.dialogue))
            analysis.rarity?.let {
                BookMetricRow(
                    "Rare words",
                    bookPercent(it),
                    "Words that are uncommon or missing from the reference list. Names and unusual spellings raise this.",
                )
            }
            BookMetricRow(
                "Vocabulary diversity",
                bookPercent(analysis.diversity),
                "Average share of different words across overlapping passages.",
            )
        }
    }
}

@Composable
private fun BookMetricRow(label: String, value: String, note: String? = null) {
    Column(Modifier.clearAndSetSemantics { contentDescription = listOfNotNull("$label: $value", note).joinToString(". ") }) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(label, Modifier.weight(1f), style = HearthText.Body)
            Text(value, style = MaterialTheme.typography.labelLarge)
        }
        note?.let { Text(it, style = HearthText.Caption, color = MaterialTheme.colorScheme.onSurfaceVariant) }
    }
}

@Composable
private fun BookInsightActions(onWords: (String?) -> Unit, onPlan: () -> Unit, onLibrary: () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Button(onClick = { onWords(null) }, modifier = Modifier.fillMaxWidth()) {
            Icon(Icons.Filled.Search, contentDescription = null)
            Spacer(Modifier.width(8.dp))
            Text("Explore vocabulary")
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = onPlan, modifier = Modifier.weight(1f)) {
                Icon(Icons.Filled.Schedule, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text("Reading plan", maxLines = 1)
            }
            OutlinedButton(onClick = onLibrary, modifier = Modifier.weight(1f)) {
                Icon(Icons.Filled.BarChart, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text("Library insights", maxLines = 1)
            }
        }
    }
}

@Composable
private fun <T> BookChoiceRow(options: List<T>, selected: T, label: (T) -> String, onSelect: (T) -> Unit) {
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
private fun BookInsightMeter(fraction: Float, highlight: Boolean = false) {
    Box(
        Modifier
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
                .background(if (highlight) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.primary),
        )
    }
}

@Composable
private fun BookSectionsCard(id: String, sections: List<InsightSection>, pace: Int) {
    var byLength by rememberSaveable(id) { mutableStateOf(false) }
    var expanded by rememberSaveable(id) { mutableStateOf(false) }
    val minutes = remember(sections, pace) { sections.map { it.minutes(pace) } }
    val values = if (byLength) sections.map { it.words.toDouble() } else minutes
    val peak = values.maxOrNull()?.takeIf { it > 0 } ?: 1.0
    val visible = if (expanded) sections.indices else sections.indices.take(BOOK_SECTION_PREVIEW)
    InsightCard("Reading time by section") {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            BookChoiceRow(listOf(false, true), byLength, { if (it) "Length" else "Time" }) { byLength = it }
            visible.forEach { index ->
                key(index) {
                    val section = sections[index]
                    val title = bookSectionTitle(section, index)
                    val time = insightDuration(minutes[index])
                    val words = "${bookInteger(section.words)} words"
                    Column(
                        Modifier.clearAndSetSemantics { contentDescription = "$title, $time, $words" },
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                title,
                                Modifier.weight(1f),
                                style = HearthText.Body,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                if (byLength) words else time,
                                Modifier.padding(start = 8.dp),
                                style = MaterialTheme.typography.labelLarge,
                            )
                        }
                        BookInsightMeter((values[index] / peak).toFloat())
                    }
                }
            }
            if (sections.size > BOOK_SECTION_PREVIEW) {
                TextButton(onClick = { expanded = !expanded }) {
                    Text(if (expanded) "Show fewer" else "All ${bookInteger(sections.size)} sections")
                }
            }
        }
    }
}

@Composable
private fun BookTrajectoryCard(samples: List<Double>, progress: Double) {
    val points = remember(samples) { bookTrajectory(samples, BOOK_TRAJECTORY_POINTS) }
    val low = remember(points) { points.min() }
    val high = remember(points) { points.max() }
    val peakAt = remember(points) { points.indexOf(high).toDouble() / (points.size - 1) }
    val summary = "Diversity starts at ${bookPercent(points.first())} and ends at ${bookPercent(points.last())}, " +
        "ranging from ${bookPercent(low)} to ${bookPercent(high)}. It peaks ${(peakAt * 100).roundToInt()}% of the way through."
    val line = MaterialTheme.colorScheme.primary
    val axis = MaterialTheme.colorScheme.outlineVariant
    val marker = MaterialTheme.colorScheme.tertiary
    val showMarker = progress > 0 && progress < 1
    InsightCard("Vocabulary through the book") {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(Modifier.fillMaxWidth()) {
                Text(
                    bookPercent(high),
                    Modifier.weight(1f),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (showMarker) {
                    Text("Your position", style = MaterialTheme.typography.labelSmall, color = marker)
                }
            }
            Canvas(
                Modifier
                    .fillMaxWidth()
                    .height(150.dp)
                    .clearAndSetSemantics { contentDescription = summary },
            ) {
                val inset = 4.dp.toPx()
                val span = high - low
                fun x(index: Int) = size.width * index / (points.size - 1)
                fun y(value: Double) = if (span <= 0) {
                    size.height / 2
                } else {
                    inset + (size.height - inset * 2) * (1f - ((value - low) / span).toFloat())
                }
                drawLine(axis, Offset(0f, size.height), Offset(size.width, size.height), strokeWidth = 1.dp.toPx())
                if (showMarker) {
                    val at = (size.width * progress).toFloat()
                    drawLine(marker, Offset(at, 0f), Offset(at, size.height), strokeWidth = 2.dp.toPx())
                }
                val path = Path()
                points.forEachIndexed { index, value ->
                    if (index == 0) path.moveTo(x(index), y(value)) else path.lineTo(x(index), y(value))
                }
                drawPath(path, line, style = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
            }
            Row(Modifier.fillMaxWidth()) {
                Text(
                    "${bookPercent(low)} · Start",
                    Modifier.weight(1f),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text("End", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Text(
                "Rolling share of different words from start to finish.",
                style = HearthText.Caption,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun BookSentenceCard(analysis: BookAnalysis) {
    val histogram = analysis.histogram
    val total = histogram.sumOf { it.coerceAtLeast(0).toLong() }.toDouble()
    val peak = histogram.max().coerceAtLeast(1).toFloat()
    val common = histogram.indices.maxBy { histogram[it] }
    val median = bookHistogramMedianBin(histogram)
    val description = "Sentence length distribution: " +
        histogram.indices.joinToString { "${BookSentenceBins[it]} words, ${bookPercent(histogram[it] / total)}" }
    val fill = MaterialTheme.colorScheme.primary
    InsightCard("Sentence length") {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                listOfNotNull(
                    "Average ${bookDecimal(analysis.mean)} words",
                    median?.let { "Median ${BookSentenceBins[it]}" },
                    "Most common ${BookSentenceBins[common]}",
                ).joinToString(" · "),
                style = HearthText.Body,
            )
            Row(
                Modifier
                    .fillMaxWidth()
                    .height(120.dp)
                    .clearAndSetSemantics { contentDescription = description },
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
                BookSentenceBins.forEach {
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
}

@Composable
private fun BookFrequencyCard(current: InsightBook, books: List<InsightBook>) {
    val canCompare = books.any { it.id != current.id && it.analysis.counts.isNotEmpty() }
    var library by rememberSaveable(current.id) { mutableStateOf(false) }
    val scope = library && canCompare
    val curve by produceState<BookZipfCurve?>(null, current, books, scope) {
        value = null
        value = withContext(Dispatchers.Default) {
            val counts = if (scope) {
                val merged = HashMap<String, Int>()
                for (book in books) {
                    ensureActive()
                    book.analysis.counts.forEach { (word, count) -> merged[word] = (merged[word] ?: 0) + count }
                }
                merged.values.toIntArray()
            } else {
                current.analysis.counts.values.toIntArray()
            }
            ensureActive()
            bookZipfCurve(counts, BOOK_ZIPF_POINTS)
        }
    }
    InsightCard("Word frequency") {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (canCompare) {
                BookChoiceRow(listOf(false, true), scope, { if (it) "Analyzed library" else "This book" }) { library = it }
            }
            val loaded = curve
            if (loaded == null) {
                Box(Modifier.fillMaxWidth().height(155.dp), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
                }
            } else if (loaded.points.size > 1) {
                BookZipfChart(loaded, if (scope) "analyzed library" else "this book")
            }
            loaded?.let {
                Text(
                    "${bookInteger(it.distinct)} different words · top $BOOK_ZIPF_TOP make up ${bookPercent(it.topShare)} of all uses",
                    style = HearthText.Body,
                )
            }
            Text(
                "Each word's rank and number of uses, on logarithmic scales.",
                style = HearthText.Caption,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun BookZipfChart(curve: BookZipfCurve, scope: String) {
    val points = curve.points
    val line = MaterialTheme.colorScheme.primary
    val axis = MaterialTheme.colorScheme.outlineVariant
    val maxRank = points.last().rank
    val maxCount = points.first().count
    val minCount = points.minOf { it.count }
    val description = "Word frequency for $scope on log scales: the most used word appears ${bookInteger(maxCount)} times, " +
        "falling to ${bookInteger(minCount)} at rank ${bookInteger(maxRank)}."
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
            "${bookInteger(maxCount)} uses",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Canvas(
            Modifier
                .fillMaxWidth()
                .height(155.dp)
                .clearAndSetSemantics { contentDescription = description },
        ) {
            val inset = 4.dp.toPx()
            val rankSpan = ln(maxRank.toDouble()).takeIf { it > 0 } ?: 1.0
            val low = ln(minCount.toDouble())
            val countSpan = (ln(maxCount.toDouble()) - low).takeIf { it > 0 } ?: 1.0
            fun x(rank: Int) = inset + (size.width - inset * 2) * (ln(rank.toDouble()) / rankSpan).toFloat()
            fun y(count: Int) = inset + (size.height - inset * 2) * (1f - ((ln(count.toDouble()) - low) / countSpan).toFloat())
            drawLine(axis, Offset(0f, size.height), Offset(size.width, size.height), strokeWidth = 1.dp.toPx())
            drawLine(axis, Offset(0f, 0f), Offset(0f, size.height), strokeWidth = 1.dp.toPx())
            val path = Path()
            points.forEachIndexed { index, point ->
                if (index == 0) path.moveTo(x(point.rank), y(point.count)) else path.lineTo(x(point.rank), y(point.count))
            }
            drawPath(path, line, style = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
        Row(Modifier.fillMaxWidth()) {
            Text(
                "Rank 1",
                Modifier.weight(1f),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                "Rank ${bookInteger(maxRank)}",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun BookCompareCard(current: InsightBook, books: List<InsightBook>) {
    val year = remember { Calendar.getInstance().get(Calendar.YEAR) }
    val groups = remember(books) {
        BookCompareGroups.filter { group ->
            when (group) {
                LibraryInsightGroup.Authors -> books.any { !it.book.author.isNullOrBlank() }
                LibraryInsightGroup.Decades -> books.any { libraryInsightDecade(it.book.publishedDate, year) != null }
                else -> true
            }
        }
    }
    val metrics = remember(books) {
        LibraryInsightMetric.entries.filter { metric -> books.any { libraryInsightValue(it, metric) != null } }
    }
    var chosenGroup by rememberSaveable { mutableStateOf(LibraryInsightGroup.Books) }
    var chosenMetric by rememberSaveable { mutableStateOf(LibraryInsightMetric.Diversity) }
    val group = chosenGroup.takeIf { it in groups } ?: LibraryInsightGroup.Books
    val metric = chosenMetric.takeIf { it in metrics } ?: metrics.firstOrNull()
    var showAll by rememberSaveable(group, metric) { mutableStateOf(false) }
    val rows = remember(books, metric, group) {
        metric?.let { libraryInsightRanking(books, it, group, ascending = false, year = year) }.orEmpty()
    }
    val language = insightLanguageName(current.analysis.language)
    InsightCard("Compare writing") {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (books.size < 2 || metric == null) {
                Text(
                    "Analyze another book in $language to compare writing.",
                    style = HearthText.Body,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                BookChoiceRow(groups, group, { it.label }) { chosenGroup = it }
                BookChoiceRow(metrics, metric, { it.short }) { chosenMetric = it }
                Text(
                    "${metric.label}: ${metric.detail.replaceFirstChar { it.lowercase() }}. Analyzed books in $language. " +
                        "Group averages are weighted by word count. Decades use publication years.",
                    style = HearthText.Caption,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                BookCompareRows(current, rows, metric, group, showAll)
                if (rows.size > BOOK_COMPARE_PREVIEW) {
                    TextButton(onClick = { showAll = !showAll }) {
                        Text(if (showAll) "Show fewer" else "Show all ${bookInteger(rows.size)}")
                    }
                }
            }
        }
    }
}

@Composable
private fun BookCompareRows(
    current: InsightBook,
    rows: List<LibraryInsightRow>,
    metric: LibraryInsightMetric,
    group: LibraryInsightGroup,
    showAll: Boolean,
) {
    val peak = rows.maxOfOrNull { abs(it.value) }?.takeIf { it > 0 } ?: 1.0
    val currentRank = rows.indexOfFirst { row -> row.books.any { it.id == current.id } }
    val top = rows.indices.take(if (showAll) rows.size else BOOK_COMPARE_PREVIEW)
    val visible = if (currentRank >= top.size) top + currentRank else top
    visible.forEach { index ->
        val row = rows[index]
        key(row.key) {
            BookCompareRow(
                rank = index + 1,
                row = row,
                metric = metric,
                fraction = (abs(row.value) / peak).toFloat(),
                isBook = group == LibraryInsightGroup.Books,
                isCurrent = index == currentRank,
            )
        }
    }
}

@Composable
private fun BookCompareRow(
    rank: Int,
    row: LibraryInsightRow,
    metric: LibraryInsightMetric,
    fraction: Float,
    isBook: Boolean,
    isCurrent: Boolean,
) {
    val value = bookMetricText(metric, row.value)
    val detail = if (isBook) {
        row.books.first().book.author?.trim()?.takeIf { it.isNotEmpty() }
    } else {
        if (row.books.size == 1) "1 book" else "${bookInteger(row.books.size)} books"
    }
    val tag = when {
        !isCurrent -> null
        isBook -> "This book"
        else -> "Includes this book"
    }
    Column(
        Modifier.clearAndSetSemantics {
            contentDescription = listOfNotNull("Rank $rank", row.label, detail, tag, "${metric.label} $value").joinToString(", ")
        },
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                "$rank",
                Modifier.width(32.dp),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Column(Modifier.weight(1f)) {
                Text(
                    row.label,
                    style = HearthText.Label,
                    color = if (isCurrent) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                listOfNotNull(detail, tag).takeIf { it.isNotEmpty() }?.let {
                    Text(
                        it.joinToString(" · "),
                        style = HearthText.Caption,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Text(value, Modifier.padding(start = 8.dp), style = MaterialTheme.typography.labelLarge)
        }
        Box(Modifier.padding(start = 32.dp)) { BookInsightMeter(fraction, highlight = isCurrent) }
    }
}

package com.enve.app.insights

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.enve.app.data.insights.InsightBook
import com.enve.app.data.insights.InsightLexicon
import com.enve.app.profiles.ProfileRuntimeComponent
import com.enve.core.data.model.VocabEntry
import com.enve.hearth.design.HearthText
import com.enve.hearth.design.Overline
import com.enve.hearth.design.hearthDisplay
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.util.Date
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.roundToInt

private const val STUDY_BOXES = 5

private data class DefinitionResult(val loading: Boolean, val text: String?)

private class CurveScale(val logRanks: Double, val minRate: Double, val maxRate: Double) {
    fun rankFraction(rank: Int): Float = (log10(rank.toDouble()) / logRanks).toFloat()
    fun rateFraction(perTenK: Double): Float =
        ((log10(perTenK) - minRate) / (maxRate - minRate)).toFloat().coerceIn(0f, 1f)
    fun rankAt(fraction: Float, size: Int): Int =
        10.0.pow(fraction * logRanks).roundToInt().coerceIn(1, size)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun InsightWordProfile(
    word: String,
    catalog: InsightWordCatalog,
    current: InsightBook,
    lexicon: InsightLexicon,
    saved: List<VocabEntry>,
    component: ProfileRuntimeComponent,
    onOpenWord: (String) -> Unit,
    onStudy: (Set<String>) -> Unit,
    onBack: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val language = current.analysis.language
    val bookStat = catalog.bookStat(word)
    val libraryStat = catalog.libraryStat(word)
    val zipf = remember(word, lexicon) { bookStat?.zipf ?: libraryStat?.zipf ?: lexicon.zipf(word) }
    val forms = catalog.forms[word].orEmpty()
    val chapters = remember(current, word) {
        current.analysis.sections.filter { section -> section.terms.any { it.lowercase() == word } }.map { it.title }
    }

    val lookup = remember(component) { component.definitionLookupService() }
    var online by remember(word) { mutableStateOf(false) }
    val definition by produceState(DefinitionResult(true, null), word, language, online) {
        value = DefinitionResult(true, null)
        val text = try {
            if (online) withContext(Dispatchers.IO) { lookup.definition(word, language) } else lookup.offlineDefinition(word)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
        value = DefinitionResult(false, text)
    }

    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        TextButton(onClick = onBack) {
            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = null)
            Spacer(Modifier.width(6.dp))
            Text("Words", style = HearthText.Label)
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(word, style = hearthDisplay(34.sp), color = colors.onSurface, modifier = Modifier.weight(1f))
            when {
                saved.isNotEmpty() && saved.all { it.isMastered } ->
                    Icon(Icons.Filled.CheckCircle, contentDescription = "Learned", tint = colors.primary)
                saved.isNotEmpty() -> Icon(Icons.Filled.Bookmark, contentDescription = "Saved", tint = colors.primary)
            }
        }
        com.enve.app.ui.screens.reader.WordListeningControls(
            word, saved.firstOrNull { it.bookStableId == current.book.id }?.sentence.orEmpty(), language,
        )
        if (bookStat == null) {
            Text(
                "Not used in ${current.book.title}.",
                style = HearthText.Caption,
                color = colors.onSurfaceVariant,
            )
        }

        FrequencyCurve(catalog, word, onOpenWord)

        InsightCard(title = "Usage") {
            StatLine("Rank in this book", catalog.bookRank(word)?.let { "#$it of ${catalog.bookWords.size}" })
            StatLine("Uses", bookStat?.count?.toString())
            StatLine("Per 10k words", bookStat?.let { formatInsightNumber(it.perTenK, 2) })
            if (lexicon.supported) StatLine("Zipf", zipf?.let { formatInsightNumber(it, 2) })
            StatLine("Lift vs. other books", bookStat?.lift?.let { "${formatInsightNumber(it, 2)}×" })
            StatLine("Rank in library", catalog.libraryRank(word)?.let { "#$it of ${catalog.libraryWords.size}" })
            StatLine("Library uses", libraryStat?.count?.toString())
            StatLine("Library per 10k", libraryStat?.let { formatInsightNumber(it.perTenK, 2) })
            StatLine("Books using it", libraryStat?.books?.toString())
        }

        if (forms.isNotEmpty() || chapters.isNotEmpty()) {
            InsightCard(title = "Forms") {
                if (forms.isNotEmpty()) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        forms.forEach { Text(it, style = HearthText.Body, color = colors.onSurface) }
                    }
                }
                if (chapters.isNotEmpty()) {
                    Overline("Key term in", color = colors.onSurfaceVariant, modifier = Modifier.padding(top = 8.dp))
                    chapters.forEach { Text(it, style = HearthText.Caption, color = colors.onSurface) }
                }
            }
        }

        UsageAcrossBooks(catalog, word, current.id)

        InsightCard(title = "Definition") {
            when {
                definition.loading -> CircularProgressIndicator(color = colors.primary, modifier = Modifier.size(24.dp))
                definition.text.isNullOrBlank() && !online -> TextButton(onClick = { online = true }) {
                    Text("Look up online")
                }
                definition.text.isNullOrBlank() -> Text(
                    "No definition found.",
                    style = HearthText.Body,
                    color = colors.onSurfaceVariant,
                )
                else -> Text(definition.text.orEmpty(), style = HearthText.Body, color = colors.onSurface)
            }
        }

        StudyCard(
            word = word,
            current = current,
            chapter = chapters.firstOrNull(),
            definition = definition.text,
            saved = saved,
            component = component,
            onStudy = onStudy,
        )
        Spacer(Modifier.navigationBarsPadding())
    }
}

@Composable
private fun FrequencyCurve(catalog: InsightWordCatalog, word: String, onOpenWord: (String) -> Unit) {
    val colors = MaterialTheme.colorScheme
    var library by rememberSaveable { mutableStateOf(false) }
    var probe by remember(library) { mutableStateOf<Float?>(null) }
    val ranked = if (library) catalog.libraryWords else catalog.bookWords
    val scale = remember(catalog) {
        val rates = (catalog.bookCurve + catalog.libraryCurve).map { it.perTenK }
        val minRate = log10(rates.minOrNull() ?: 1.0)
        val maxRate = log10(rates.maxOrNull() ?: 10.0)
        CurveScale(
            logRanks = max(log10(max(catalog.libraryWords.size, catalog.bookWords.size).toDouble()), 0.1),
            minRate = minRate,
            maxRate = if (maxRate - minRate > 0.01) maxRate else minRate + 1,
        )
    }
    val primary = colors.primary
    val secondary = colors.tertiary
    val grid = colors.outlineVariant
    val probeColor = colors.onSurfaceVariant
    val focus = if (library) catalog.libraryRank(word) else catalog.bookRank(word)

    InsightCard(title = "Frequency curve") {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(selected = !library, onClick = { library = false }, label = { Text("This book", style = HearthText.Caption) })
            FilterChip(selected = library, onClick = { library = true }, label = { Text("Library", style = HearthText.Caption) })
        }
        Canvas(
            Modifier
                .fillMaxWidth()
                .height(180.dp)
                .padding(vertical = 8.dp)
                .pointerInput(ranked) {
                    detectTapGestures { probe = (it.x / size.width).coerceIn(0f, 1f) }
                }
                .pointerInput(ranked) {
                    detectHorizontalDragGestures(
                        onDragStart = { probe = (it.x / size.width).coerceIn(0f, 1f) },
                    ) { change, _ ->
                        change.consume()
                        probe = (change.position.x / size.width).coerceIn(0f, 1f)
                    }
                },
        ) {
            var decade = 1
            while (decade <= ranked.size.coerceAtLeast(1)) {
                val x = scale.rankFraction(decade) * size.width
                drawLine(grid, Offset(x, 0f), Offset(x, size.height), strokeWidth = 1f)
                decade *= 10
            }
            val background = if (library) catalog.bookCurve else catalog.libraryCurve
            val foreground = if (library) catalog.libraryCurve else catalog.bookCurve
            drawCurve(background, scale, secondary.copy(alpha = 0.45f), 2.dp.toPx())
            drawCurve(foreground, scale, primary, 3.dp.toPx())
            focus?.let { rank ->
                val point = Offset(
                    scale.rankFraction(rank) * size.width,
                    size.height * (1 - scale.rateFraction(ranked[rank - 1].perTenK)),
                )
                drawCircle(primary, radius = 6.dp.toPx(), center = point)
            }
            probe?.takeIf { ranked.isNotEmpty() }?.let { fraction ->
                val rank = scale.rankAt(fraction, ranked.size)
                val x = scale.rankFraction(rank) * size.width
                drawLine(probeColor, Offset(x, 0f), Offset(x, size.height), strokeWidth = 1.5f)
                drawCircle(
                    probeColor,
                    radius = 4.dp.toPx(),
                    center = Offset(x, size.height * (1 - scale.rateFraction(ranked[rank - 1].perTenK))),
                )
            }
        }
        val fraction = probe
        if (fraction == null || ranked.isEmpty()) {
            Text(
                focus?.let { "“$word” is #$it. Drag across the curve to compare ranks." }
                    ?: "Drag across the curve to compare ranks.",
                style = HearthText.Caption,
                color = colors.onSurfaceVariant,
            )
        } else {
            val rank = scale.rankAt(fraction, ranked.size)
            val stat = ranked[rank - 1]
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "#$rank  ${stat.word} · ${stat.count} uses · ${formatInsightNumber(stat.perTenK, 2)} per 10k",
                    style = HearthText.Caption,
                    color = colors.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                if (stat.word != word) {
                    TextButton(onClick = { onOpenWord(stat.word) }) { Text("Open", style = HearthText.Label) }
                }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("log rank →", style = HearthText.Caption, color = colors.onSurfaceVariant)
            Text("log uses per 10k ↑", style = HearthText.Caption, color = colors.onSurfaceVariant)
        }
    }
}

private fun DrawScope.drawCurve(points: List<InsightCurvePoint>, scale: CurveScale, color: Color, width: Float) {
    if (points.isEmpty()) return
    val path = Path()
    points.forEachIndexed { index, point ->
        val x = scale.rankFraction(point.rank) * size.width
        val y = size.height * (1 - scale.rateFraction(point.perTenK))
        if (index == 0) path.moveTo(x, y) else path.lineTo(x, y)
    }
    drawPath(path, color, style = Stroke(width = width))
}

@Composable
private fun StatLine(label: String, value: String?) {
    Row(Modifier.fillMaxWidth().padding(vertical = 3.dp)) {
        Text(label, style = HearthText.Caption, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
        Text(value ?: "—", style = HearthText.Label, color = MaterialTheme.colorScheme.onSurface)
    }
}

@Composable
private fun UsageAcrossBooks(catalog: InsightWordCatalog, word: String, currentId: String) {
    val colors = MaterialTheme.colorScheme
    var sort by rememberSaveable { mutableStateOf(InsightUsageSort.USES) }
    val rows = remember(catalog, word, sort) { catalog.usage(word, sort) }
    if (rows.isEmpty()) return
    InsightCard(title = "Across your library") {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            UsageHeader("Book", sort == InsightUsageSort.TITLE, Modifier.weight(1f)) { sort = InsightUsageSort.TITLE }
            UsageHeader("Uses", sort == InsightUsageSort.USES, Modifier.width(56.dp)) { sort = InsightUsageSort.USES }
            UsageHeader("Per 10k", sort == InsightUsageSort.RATE, Modifier.width(72.dp)) { sort = InsightUsageSort.RATE }
        }
        HorizontalDivider(color = colors.outlineVariant)
        rows.forEach { row ->
            val highlight = row.bookId == currentId
            Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    row.title,
                    style = HearthText.Caption.copy(fontWeight = if (highlight) FontWeight.SemiBold else FontWeight.Normal),
                    color = if (highlight) colors.primary else colors.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Text(row.count.toString(), style = HearthText.Caption, color = colors.onSurface, modifier = Modifier.width(56.dp))
                Text(
                    formatInsightNumber(row.perTenK, 2),
                    style = HearthText.Caption,
                    color = colors.onSurface,
                    modifier = Modifier.width(72.dp),
                )
            }
        }
    }
}

@Composable
private fun UsageHeader(label: String, active: Boolean, modifier: Modifier, onClick: () -> Unit) {
    Text(
        if (active) "$label ↓" else label,
        style = HearthText.Overline,
        color = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = modifier.clickable(onClick = onClick).padding(vertical = 6.dp),
    )
}

@Composable
private fun StudyCard(
    word: String,
    current: InsightBook,
    chapter: String?,
    definition: String?,
    saved: List<VocabEntry>,
    component: ProfileRuntimeComponent,
    onStudy: (Set<String>) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val repository = remember(component) { component.vocabRepository() }
    val scope = rememberCoroutineScope()
    var saving by remember(word) { mutableStateOf(false) }
    val entry = saved.firstOrNull { it.bookStableId == current.book.id } ?: saved.firstOrNull()

    InsightCard(title = "Study") {
        if (entry == null) {
            Text("Save this word to add it to your flashcards.", style = HearthText.Body, color = colors.onSurfaceVariant)
            Button(
                onClick = {
                    saving = true
                    scope.launch {
                        try {
                            repository.create(
                                bookStableId = current.book.id,
                                word = word,
                                sentence = "",
                                sentenceBefore = "",
                                sentenceAfter = "",
                                locator = null,
                                position = 0.0,
                                chapterTitle = chapter,
                                sourceLanguage = current.analysis.language,
                                definitionSnapshot = definition,
                            )
                        } finally {
                            saving = false
                        }
                    }
                },
                enabled = !saving,
                modifier = Modifier.padding(top = 8.dp),
            ) { Text("Save to vocabulary", style = HearthText.Label) }
        } else {
            EntryProgress(entry, saved, onStudy)
        }
    }
}

@Composable
private fun EntryProgress(entry: VocabEntry, saved: List<VocabEntry>, onStudy: (Set<String>) -> Unit) {
    val colors = MaterialTheme.colorScheme
    Column {
        val box = entry.studyBox.coerceIn(0, STUDY_BOXES)
        Text(
            when {
                entry.isMastered -> "Learned"
                entry.isNew -> "Saved · not studied yet"
                else -> "Box $box of $STUDY_BOXES · streak ${entry.reviewStreak}"
            },
            style = HearthText.Label,
            color = if (entry.isMastered) colors.primary else colors.onSurface,
        )
        LinearProgressIndicator(
            progress = { box.toFloat() / STUDY_BOXES },
            modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
            color = colors.primary,
            trackColor = colors.surfaceVariant,
        )
        val next = entry.nextReviewAt
        if (!entry.isMastered && next != null) {
            Text(
                "Next review ${DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(next))}",
                style = HearthText.Caption,
                color = colors.onSurfaceVariant,
            )
        }
        if (saved.size > 1) {
            Text("Saved ${saved.size} times across your books", style = HearthText.Caption, color = colors.onSurfaceVariant)
        }
        OutlinedButton(
            onClick = { onStudy(saved.mapTo(LinkedHashSet()) { it.id }) },
            modifier = Modifier.padding(top = 8.dp),
        ) { Text("Practice this word", style = HearthText.Label) }
    }
}

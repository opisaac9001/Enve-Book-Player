package com.enve.app.insights

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.enve.app.data.insights.InsightBook
import com.enve.app.data.insights.InsightSection
import com.enve.core.data.model.Book
import com.enve.core.data.model.HistorySession
import com.enve.core.data.model.ReadStatus
import com.enve.hearth.design.HearthText
import com.enve.hearth.design.hearthDisplay
import com.enve.hearth.home.observedReadingPace
import java.text.NumberFormat
import kotlin.math.ceil
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.roundToLong

private const val PLANNER_MIN_BUDGET = 5
private const val PLANNER_MAX_BUDGET = 180
private const val PLANNER_BUDGET_STEP = 5
private const val PLANNER_DEFAULT_BUDGET = 20
private const val PLANNER_TERM_LIMIT = 12
private val OBSERVED_PACE_RANGE = 60..1200

internal data class InsightReadingPlan(
    val start: Int,
    val end: Int?,
    val minutes: Int,
    val nextBreak: Int,
    val remainingMinutes: Double,
    val remainingWords: Long,
)

internal fun insightProgress(book: Book): Double =
    if (book.isFinished || book.readStatus == ReadStatus.COMPLETED) {
        1.0
    } else {
        maxOf(book.readProgress, book.epubProgress ?: 0f).toDouble().coerceIn(0.0, 1.0)
    }

internal fun insightDuration(minutes: Double): String {
    val total = ceil(minutes).toInt().coerceAtLeast(1)
    return if (total < 60) "$total min" else "${total / 60} hr ${total % 60} min"
}

internal fun insightReadingPlan(
    sections: List<InsightSection>,
    pace: Int,
    progress: Double,
    budget: Int,
): InsightReadingPlan {
    val estimates = sections.map { it.minutes(pace) }
    val totalWords = sections.sumOf { it.words.coerceAtLeast(0).toLong() }
    val readWords = totalWords * progress.coerceIn(0.0, 1.0)
    var offset = readWords
    var elapsed = 0.0
    for (index in sections.indices) {
        if (offset <= 0) break
        val length = sections[index].words
        if (length <= 0) continue
        elapsed += min(1.0, offset / length) * estimates[index]
        offset -= length
    }
    var before = 0.0
    var used = 0.0
    var first: Int? = null
    var last: Int? = null
    var nextBreak = 0
    for ((index, estimate) in estimates.withIndex()) {
        before += estimate
        if (before <= elapsed) continue
        if (first == null) {
            first = index
            nextBreak = ceil(before - elapsed).toInt()
        }
        if (before - elapsed > budget) break
        last = index
        used = before - elapsed
    }
    return InsightReadingPlan(
        start = first ?: sections.size,
        end = last,
        minutes = ceil(used).toInt(),
        nextBreak = nextBreak,
        remainingMinutes = (estimates.sum() - elapsed).coerceAtLeast(0.0),
        remainingWords = (totalWords - readWords.roundToLong()).coerceAtLeast(0),
    )
}

internal data class PlannerPace(val wordsPerMinute: Int, val sessions: Int)

internal fun observedPlannerPace(book: Book, sections: List<InsightSection>, history: List<HistorySession>): PlannerPace? {
    val observed = observedReadingPace(book.uniqueKey, history) ?: return null
    val words = sections.sumOf { it.words.coerceAtLeast(0).toLong() }
    val perMinute = (observed.progressPerMinute * words).roundToInt()
    return PlannerPace(perMinute, observed.sessions).takeIf { perMinute in OBSERVED_PACE_RANGE }
}

private fun plannerSectionName(sections: List<InsightSection>, index: Int, reveal: Boolean): String =
    sections[index].title.trim().takeIf { reveal && it.isNotEmpty() } ?: "Section ${index + 1}"

@Composable
internal fun ChapterPlanner(
    current: InsightBook,
    pace: Int,
    saved: Map<String, String>,
    history: List<HistorySession> = emptyList(),
    onWord: (String) -> Unit,
) {
    var practice by remember(current.id) { mutableStateOf<Set<String>?>(null) }
    val ids = practice
    if (ids != null) {
        androidx.activity.compose.BackHandler { practice = null }
        com.enve.app.ui.screens.VocabularyTheme {
            com.enve.app.ui.screens.VocabStudyScreen(
                onBack = { practice = null },
                selection = com.enve.app.viewmodel.VocabSelection(entryIds = ids),
            )
        }
        return
    }
    val sections = current.analysis.sections
    val progress = remember(current.book) { insightProgress(current.book) }
    val observed = remember(current.book, sections, history) { observedPlannerPace(current.book, sections, history) }
    val effectivePace = observed?.wordsPerMinute ?: pace
    var budget by rememberSaveable(current.id) { mutableStateOf(PLANNER_DEFAULT_BUDGET) }
    var reveal by rememberSaveable(current.id) { mutableStateOf(false) }
    var expanded by rememberSaveable(current.id) { mutableStateOf(setOf<Int>()) }
    var shown by rememberSaveable(current.id) { mutableStateOf(setOf<Int>()) }
    val plan = remember(sections, effectivePace, progress, budget) { insightReadingPlan(sections, effectivePace, progress, budget) }
    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item(key = "session") {
            PlannerSession(sections, plan, effectivePace, observed, progress, budget, reveal) { budget = it }
        }
        item(key = "titles") {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .toggleable(value = reveal, role = Role.Switch, onValueChange = { reveal = it }),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("Show section titles", Modifier.weight(1f), style = HearthText.Label)
                    Switch(checked = reveal, onCheckedChange = null)
                }
                Text(
                    "Titles stay hidden to avoid spoilers. Open a section to preview its study words. " +
                        "Names are filtered when possible, but words may still hint at the story.",
                    style = HearthText.Caption,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        if (sections.isEmpty()) {
            item(key = "empty") {
                Text(
                    "No sections were found in this book.",
                    style = HearthText.Body,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        itemsIndexed(sections, key = { index, _ -> index }) { index, section ->
            PlannerSectionRow(
                name = plannerSectionName(sections, index, reveal),
                section = section,
                pace = effectivePace,
                current = index == plan.start,
                expanded = index in expanded,
                revealed = index in shown,
                saved = saved,
                onToggle = { expanded = if (index in expanded) expanded - index else expanded + index },
                onReveal = { shown = shown + index },
                onWord = onWord,
                onPractice = { practice = it },
            )
        }
        item(key = "method") {
            Column(Modifier.padding(top = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("How estimates work", Modifier.semantics { heading() }, style = HearthText.Label)
                Text(
                    "Section times scale your reading pace by each section's difficulty, which combines sentence " +
                        "length, rare words and vocabulary diversity. It is a reading aid, not a grade level.",
                    style = HearthText.Caption,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun PlannerSession(
    sections: List<InsightSection>,
    plan: InsightReadingPlan,
    pace: Int,
    observed: PlannerPace?,
    progress: Double,
    budget: Int,
    reveal: Boolean,
    onBudget: (Int) -> Unit,
) {
    val headline = when {
        sections.isEmpty() -> "Nothing to plan yet."
        plan.start >= sections.size -> "You've reached the end."
        plan.end != null -> "Stop after ${plannerSectionName(sections, plan.end, reveal)} · about ${plan.minutes} min"
        else -> "The next section break is about ${plan.nextBreak} min away."
    }
    val words = NumberFormat.getIntegerInstance()
    InsightCard("Reading session") {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "I have $budget min",
                    Modifier
                        .weight(1f)
                        .semantics { stateDescription = "$budget minutes available" },
                    style = HearthText.Label,
                )
                FilledTonalIconButton(
                    onClick = { onBudget((budget - PLANNER_BUDGET_STEP).coerceAtLeast(PLANNER_MIN_BUDGET)) },
                    enabled = budget > PLANNER_MIN_BUDGET,
                ) { Icon(Icons.Filled.Remove, contentDescription = "Less time") }
                FilledTonalIconButton(
                    onClick = { onBudget((budget + PLANNER_BUDGET_STEP).coerceAtMost(PLANNER_MAX_BUDGET)) },
                    enabled = budget < PLANNER_MAX_BUDGET,
                    modifier = Modifier.padding(start = 8.dp),
                ) { Icon(Icons.Filled.Add, contentDescription = "More time") }
            }
            Text(headline, style = hearthDisplay(24.sp, FontWeight.SemiBold), color = MaterialTheme.colorScheme.primary)
            if (sections.isNotEmpty() && plan.start < sections.size) {
                Text(
                    "${words.format(plan.remainingWords)} words left · about ${insightDuration(plan.remainingMinutes)} " +
                        "· ${(progress * 100).roundToInt()}% read",
                    style = HearthText.Body,
                )
            }
            Text(
                if (observed != null) {
                    "Estimated from your book progress and the $pace words per minute you averaged across " +
                        "${observed.sessions} reading sessions of this book. Sentence length and unusual words can " +
                        "shift section times by up to 20%."
                } else {
                    "Estimated from your book progress and $pace words per minute. Your own pace replaces this " +
                        "after a few longer reading sessions. Sentence length and unusual words can shift section " +
                        "times by up to 20%."
                },
                style = HearthText.Caption,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun PlannerSectionRow(
    name: String,
    section: InsightSection,
    pace: Int,
    current: Boolean,
    expanded: Boolean,
    revealed: Boolean,
    saved: Map<String, String>,
    onToggle: () -> Unit,
    onReveal: () -> Unit,
    onWord: (String) -> Unit,
    onPractice: (Set<String>) -> Unit,
) {
    val minutes = insightDuration(section.minutes(pace))
    val words = NumberFormat.getIntegerInstance().format(section.words)
    val difficulty = section.difficulty.roundToInt()
    val terms = remember(section.terms, saved) {
        section.terms.filter { it.lowercase() !in saved }.distinctBy { it.lowercase() }.take(PLANNER_TERM_LIMIT)
    }
    Column {
        Row(
            Modifier
                .fillMaxWidth()
                .clickable(onClickLabel = if (expanded) "Collapse" else "Expand", role = Role.Button, onClick = onToggle)
                .padding(vertical = 10.dp)
                .clearAndSetSemantics {
                    contentDescription = listOfNotNull(
                        name,
                        "$minutes, $words words, difficulty $difficulty of 100",
                        "Estimated current section".takeIf { current },
                    ).joinToString(", ")
                    stateDescription = if (expanded) "Expanded" else "Collapsed"
                },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(name, style = HearthText.Label, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(
                    "$minutes · $words words · difficulty $difficulty",
                    style = HearthText.Caption,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (current) {
                    Text("Estimated current section", style = HearthText.Caption, color = MaterialTheme.colorScheme.primary)
                }
            }
            Icon(
                if (expanded) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (expanded) {
            Column(Modifier.padding(start = 12.dp, bottom = 8.dp)) {
                val savedIds = section.terms.mapNotNull { saved[it.lowercase()] }.toSet()
                if (savedIds.isNotEmpty()) {
                    TextButton(onClick = { onPractice(savedIds) }) {
                        Text("Practice saved words (" + savedIds.size + ")")
                    }
                }
                when {
                    terms.isEmpty() -> Text(
                        "No new study words in this section.",
                        style = HearthText.Caption,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    !revealed -> TextButton(onClick = onReveal) {
                        Text(if (terms.size == 1) "Show 1 study word" else "Show ${terms.size} study words")
                    }
                    else -> terms.forEach { term ->
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .clickable(onClickLabel = "Look up word", role = Role.Button) { onWord(term) },
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(term, Modifier.weight(1f), style = HearthText.Body)
                            Icon(
                                Icons.AutoMirrored.Filled.MenuBook,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
    }
}

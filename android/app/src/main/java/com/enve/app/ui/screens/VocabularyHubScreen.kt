package com.enve.app.ui.screens

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.enve.app.ui.components.ChromeActionButton
import com.enve.app.ui.components.ScreenBackButton
import com.enve.app.ui.components.SettingsCard
import com.enve.app.ui.components.SettingsScreenLayout
import com.enve.app.ui.theme.DS
import com.enve.app.ui.theme.EnveTheme
import com.enve.app.ui.theme.eink
import com.enve.app.ui.theme.rememberAdaptiveMetrics
import com.enve.app.ui.theme.scaled
import com.enve.app.viewmodel.VocabSelection
import com.enve.app.viewmodel.VocabStageFilter
import com.enve.app.viewmodel.VocabViewModel
import com.enve.core.data.model.VocabEntry
import com.enve.core.data.vocab.VocabStudyPlan
import com.enve.hearth.design.hearthDisplay
import com.enve.hearth.shell.profileViewModel

@Composable
fun VocabularyHubScreen(
    onBack: () -> Unit,
    onStudy: () -> Unit,
    onSettings: () -> Unit,
    onPractice: (VocabSelection) -> Unit,
    viewModel: VocabViewModel = profileViewModel(),
) {
    val hub by viewModel.hub.collectAsStateWithLifecycle()
    val colors = EnveTheme.colors
    val metrics = rememberAdaptiveMetrics()

    var query by rememberSaveable { mutableStateOf("") }
    var stageFilter by rememberSaveable { mutableStateOf(VocabStageFilter.ALL) }
    var languageFilter by rememberSaveable { mutableStateOf<String?>(null) }
    var pendingDelete by remember { mutableStateOf<VocabEntry?>(null) }

    val now = System.currentTimeMillis()
    val languages = remember(hub.entries) {
        hub.entries.mapNotNull { it.sourceLanguage?.takeIf(String::isNotBlank)?.lowercase() }.distinct().sorted()
    }
    val activeLanguage = languageFilter?.takeIf { it in languages }
    val selection = VocabSelection(query.trim(), stageFilter, activeLanguage)
    val filtered = remember(hub.entries, selection) { hub.entries.filter(selection::matches) }
    val sections = remember(filtered) { filtered.groupBy { it.bookStableId }.toList() }

    val itemModifier = Modifier
        .widthIn(max = 640.dp)
        .fillMaxWidth()
        .padding(horizontal = DS.Spacing.LG.scaled(metrics))

    SettingsScreenLayout(animatedBackground = EnveTheme.dynamicBackgroundEnabled) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(horizontal = DS.Spacing.LG.scaled(metrics), vertical = DS.Spacing.SM.scaled(metrics)),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ScreenBackButton(onClick = onBack)
            Text(
                text = "Vocabulary",
                style = hearthDisplay(24.sp),
                color = colors.primaryText,
                modifier = Modifier
                    .weight(1f)
                    .padding(start = DS.Spacing.MD.scaled(metrics)),
            )
            ChromeActionButton(
                onClick = onSettings,
                icon = Icons.Default.Settings,
                contentDescription = "Vocabulary settings",
            )
        }

        LazyColumn(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
            contentPadding = PaddingValues(top = DS.Spacing.SM.scaled(metrics), bottom = 120.dp),
        ) {
            if (hub.total == 0) {
                item(key = "empty") {
                    SettingsCard(itemModifier) {
                        Column(Modifier.padding(DS.Spacing.XL), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            VocabOverline("From your books")
                            Text("Keep your first word", style = hearthDisplay(24.sp), color = colors.primaryText)
                            Text(
                                "Select a word while reading and tap Define. Save it with the sentence you found it in.",
                                color = colors.secondaryText,
                                lineHeight = 21.sp,
                            )
                            Text(
                                "Come back here for a daily review or practice by book.",
                                color = colors.secondaryText,
                                lineHeight = 21.sp,
                            )
                        }
                    }
                }
            } else {
                item(key = "today") {
                    TodayCard(
                        plan = hub.plan,
                        practicedToday = hub.practicedToday,
                        entries = hub.entries,
                        now = now,
                        onStudy = onStudy,
                        modifier = itemModifier,
                    )
                }
                item(key = "search") {
                    Column(itemModifier.padding(top = DS.Spacing.MD.scaled(metrics))) {
                        VocabSearchField(
                            query = query,
                            onQueryChange = { query = it },
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Spacer(Modifier.height(DS.Spacing.MD.scaled(metrics)))
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState())
                                .selectableGroup(),
                            horizontalArrangement = Arrangement.spacedBy(DS.Spacing.SM),
                        ) {
                            VocabStageFilter.entries.forEach { filter ->
                                VocabFilterChip(
                                    label = filter.label,
                                    selected = filter == stageFilter,
                                    onClick = { stageFilter = filter },
                                )
                            }
                        }
                        if (languages.size >= 2) {
                            Spacer(Modifier.height(DS.Spacing.SM.scaled(metrics)))
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .horizontalScroll(rememberScrollState())
                                    .selectableGroup(),
                                horizontalArrangement = Arrangement.spacedBy(DS.Spacing.SM),
                            ) {
                                VocabFilterChip(
                                    label = "All languages",
                                    selected = activeLanguage == null,
                                    onClick = { languageFilter = null },
                                )
                                languages.forEach { language ->
                                    VocabFilterChip(
                                        label = vocabLanguageLabel(language),
                                        selected = language == activeLanguage,
                                        onClick = { languageFilter = language },
                                    )
                                }
                            }
                        }
                    }
                }
                if (filtered.isEmpty()) {
                    item(key = "no-matches") {
                        Column(
                            modifier = itemModifier.padding(vertical = DS.Spacing.XXXL),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(DS.Spacing.MD),
                        ) {
                            Text("No words match your search or filters.", color = colors.secondaryText)
                            VocabQuietButton("Show all words", onClick = {
                                query = ""
                                stageFilter = VocabStageFilter.ALL
                                languageFilter = null
                            })
                        }
                    }
                } else {
                    item(key = "list-header") {
                        Column(itemModifier.padding(top = DS.Spacing.LG.scaled(metrics))) {
                            if (selection != VocabSelection()) {
                                VocabQuietButton("Practice these results", { onPractice(selection) })
                                Spacer(Modifier.height(DS.Spacing.MD))
                            }
                            VocabOverline("Saved words · ${filtered.size}")
                            Text(
                                text = "Tap a word to practice without changing its review date.",
                                fontSize = 12.sp,
                                lineHeight = 16.sp,
                                color = colors.tertiaryText,
                                modifier = Modifier.padding(top = DS.Spacing.XXS),
                            )
                        }
                    }
                    sections.forEach { (bookId, entries) ->
                        item(key = "book-$bookId") {
                            VocabBookHeader(
                                title = hub.bookTitles[bookId] ?: "Unknown book",
                                count = entries.size,
                                onPracticeAll = { onPractice(selection.copy(bookId = bookId)) },
                                modifier = itemModifier.padding(top = DS.Spacing.LG.scaled(metrics)),
                            )
                        }
                        itemsIndexed(entries, key = { _, entry -> entry.id }) { index, entry ->
                            VocabEntryRow(
                                entry = entry,
                                now = now,
                                showDivider = index < entries.lastIndex,
                                onPractice = { onPractice(VocabSelection(entryIds = setOf(entry.id))) },
                                onDelete = { pendingDelete = entry },
                                modifier = itemModifier,
                            )
                        }
                    }
                }
            }
        }
    }

    pendingDelete?.let { entry ->
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            containerColor = colors.cardBackground,
            titleContentColor = colors.primaryText,
            textContentColor = colors.secondaryText,
            title = { Text("Delete “${entry.word}”?", style = hearthDisplay(20.sp)) },
            text = { Text("Its saved sentence, definition, note, and review history will be removed.") },
            confirmButton = {
                TextButton(onClick = {
                    viewModel.delete(entry)
                    pendingDelete = null
                }) {
                    Text("Delete", color = VocabWine, fontWeight = FontWeight.SemiBold)
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingDelete = null }) {
                    Text("Cancel", color = colors.secondaryText)
                }
            },
        )
    }
}

@Composable
private fun TodayCard(
    plan: VocabStudyPlan,
    practicedToday: Int,
    entries: List<VocabEntry>,
    now: Long,
    onStudy: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = EnveTheme.colors
    SettingsCard(modifier) {
        Column(Modifier.padding(DS.Spacing.XL)) {
            VocabOverline("Today")
            Spacer(Modifier.height(DS.Spacing.SM))
            if (plan.sessionSize > 0) {
                val dueCount = minOf(plan.due.size, plan.sessionSize)
                val freshCount = (plan.sessionSize - dueCount).coerceAtLeast(0)
                val minutes = ((plan.sessionSize * 12 + 59) / 60).coerceAtLeast(1)
                Row {
                    Text(
                        text = "${plan.sessionSize}",
                        style = hearthDisplay(40.sp),
                        color = colors.primaryText,
                        modifier = Modifier.alignByBaseline(),
                    )
                    Text(
                        text = if (plan.sessionSize == 1) " card to review" else " cards to review",
                        fontSize = 16.sp,
                        color = colors.secondaryText,
                        modifier = Modifier.alignByBaseline(),
                    )
                }
                Spacer(Modifier.height(DS.Spacing.XXS))
                val parts = buildList {
                    if (dueCount > 0) add("$dueCount due")
                    if (freshCount > 0) add("$freshCount new")
                    add("about $minutes min")
                }
                Text(
                    text = parts.joinToString("  ·  "),
                    fontSize = 13.sp,
                    color = colors.secondaryText,
                )
                if (plan.reviewedToday > 0) {
                    Spacer(Modifier.height(DS.Spacing.MD))
                    LinearProgressIndicator(
                        progress = {
                            plan.reviewedToday.toFloat() / (plan.reviewedToday + plan.sessionSize)
                        },
                        color = colors.accent,
                        trackColor = colors.secondaryBackground,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(DS.Spacing.XXS))
                    Text(
                        text = "${plan.reviewedToday} reviewed today",
                        fontSize = 12.sp,
                        color = colors.tertiaryText,
                    )
                }
                Spacer(Modifier.height(DS.Spacing.LG))
                VocabPrimaryButton(
                    text = "Begin review",
                    onClick = onStudy,
                    modifier = Modifier.fillMaxWidth(),
                )
            } else {
                Text(
                    text = "All caught up.",
                    style = hearthDisplay(26.sp),
                    color = colors.primaryText,
                )
                Spacer(Modifier.height(DS.Spacing.XXS))
                Text(
                    text = if (practicedToday > 0) {
                        "Nothing more is due today."
                    } else if (plan.reviewedToday > 0) {
                        val cards = if (plan.reviewedToday == 1) "card" else "cards"
                        "You reviewed ${plan.reviewedToday} $cards today. Nothing more is due."
                    } else {
                        "Nothing is due right now. Words you look up while reading join the queue here."
                    },
                    fontSize = 13.sp,
                    lineHeight = 18.sp,
                    color = colors.secondaryText,
                )
                val nextDue = entries.asSequence()
                    .filter { !it.isMastered }
                    .mapNotNull { it.nextReviewAt }
                    .filter { it > now }
                    .minOrNull()
                if (nextDue != null) {
                    val days = vocabDaysUntil(now, nextDue)
                    Spacer(Modifier.height(DS.Spacing.XXS))
                    Text(
                        text = if (days <= 1) "Next review tomorrow" else "Next review in $days days",
                        fontSize = 12.sp,
                        color = colors.tertiaryText,
                    )
                }
            }
            if (practicedToday > 0) {
                Spacer(Modifier.height(DS.Spacing.SM))
                val attempts = if (practicedToday == 1) "practice attempt" else "practice attempts"
                val reviews = if (plan.sessionSize == 0 || plan.reviewedToday == 0) plan.reviewedToday.toString() + " reviewed · " else ""
                Text(
                    text = reviews + "$practicedToday $attempts",
                    fontSize = 13.sp,
                    color = colors.secondaryText,
                )
            }
        }
    }
}

@Composable
private fun VocabSearchField(
    query: String,
    onQueryChange: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = EnveTheme.colors
    val eink = EnveTheme.eink
    OutlinedTextField(
        value = query,
        onValueChange = onQueryChange,
        placeholder = { Text("Search words, meanings, notes", color = colors.placeholderText) },
        leadingIcon = { Icon(Icons.Default.Search, contentDescription = null, tint = colors.tertiaryText) },
        trailingIcon = if (query.isNotEmpty()) {
            {
                IconButton(onClick = { onQueryChange("") }) {
                    Icon(Icons.Default.Close, contentDescription = "Clear search", tint = colors.tertiaryText)
                }
            }
        } else {
            null
        },
        singleLine = true,
        shape = if (eink.sharpCorners) RoundedCornerShape(4.dp) else RoundedCornerShape(14.dp),
        colors = OutlinedTextFieldDefaults.colors(
            focusedTextColor = colors.primaryText,
            unfocusedTextColor = colors.primaryText,
            cursorColor = colors.accent,
            focusedBorderColor = colors.accent,
            unfocusedBorderColor = colors.separator,
        ),
        modifier = modifier,
    )
}

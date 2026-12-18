package com.enve.app.ui.screens

import android.Manifest
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.LibraryBooks
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.FilterAlt
import androidx.compose.material.icons.filled.Flag
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.People
import androidx.compose.material.icons.filled.RateReview
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.enve.app.data.hardcover.HardcoverCandidate
import com.enve.app.data.hardcover.HardcoverCollection
import com.enve.app.data.hardcover.HardcoverFriendPick
import com.enve.app.data.hardcover.HardcoverGoalRecord
import com.enve.app.data.hardcover.HardcoverInsights
import com.enve.app.data.hardcover.HardcoverInsightsItem
import com.enve.app.data.hardcover.HardcoverInsightsReport
import com.enve.app.data.hardcover.HardcoverInsightsSettings
import com.enve.app.data.hardcover.HardcoverPrivateNote
import com.enve.app.data.hardcover.HardcoverSeriesProgress
import com.enve.app.data.hardcover.HardcoverTransferBook
import com.enve.app.data.hardcover.HardcoverYearSummary
import com.enve.app.data.hardcover.hardcoverStatusLabel
import com.enve.app.ui.components.SettingsCard
import com.enve.app.ui.components.SettingsMessageCard
import com.enve.app.ui.components.SettingsSectionHeader
import com.enve.app.ui.components.SettingsToggleRow
import com.enve.app.ui.theme.DS
import com.enve.app.ui.theme.EnveTheme
import com.enve.app.ui.theme.eink
import com.enve.app.ui.theme.rememberAdaptiveMetrics
import com.enve.app.ui.theme.scaled
import com.enve.app.viewmodel.HardcoverInsightsViewModel
import com.enve.app.viewmodel.HardcoverReviewPublish
import com.enve.core.data.model.AppMediaType
import com.enve.core.data.model.Book
import com.enve.hearth.shell.profileViewModel
import java.text.DateFormat
import java.util.Date
import java.util.Locale

private enum class InsightsTab(val label: String) {
    HISTORY("History"),
    DISCOVER("Discover"),
    COLLECTIONS("Collections"),
    NOTES("Notes"),
    SETTINGS("Import"),
}

private const val COLLAPSED_ROWS = 5

@Composable
fun HardcoverInsightsView(
    remote: List<HardcoverTransferBook>,
    books: List<Book>,
    matches: List<HardcoverCandidate>,
) {
    val viewModel: HardcoverInsightsViewModel = profileViewModel()
    val state by viewModel.state.collectAsState()
    val metrics = rememberAdaptiveMetrics()
    var tab by rememberSaveable { mutableStateOf(InsightsTab.HISTORY) }
    var editing by remember { mutableStateOf<Int?>(null) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        viewModel.refreshNotificationPermission()
        viewModel.updateSettings { it.copy(notifyAvailable = granted) }
    }

    LaunchedEffect(remote, books, matches) { viewModel.scan(remote, books, matches) }

    Column(verticalArrangement = Arrangement.spacedBy(DS.Spacing.LG.scaled(metrics))) {
        InsightsTabs(tab) { tab = it }
        when {
            !state.connected && !state.loading -> InsightsCard("Insights") {
                InsightsEmpty("Connect Hardcover to see your reading history, series progress and collections.")
            }
            state.loading -> InsightsCard("Insights") { LinearProgressIndicator(Modifier.fillMaxWidth().padding(DS.Spacing.LG.scaled(metrics))) }
            else -> {
                if (state.offline && state.scannedAt > 0L) {
                    InsightsCard("Offline") { InsightsEmpty("Showing history saved ${formatScan(state.scannedAt)}.") }
                }
                when (tab) {
                    InsightsTab.HISTORY -> HistoryTab(state.report, state.settings.importGoals, viewModel::open)
                    InsightsTab.DISCOVER -> DiscoverTab(state.report, state.settings.friendPicks, viewModel::open)
                    InsightsTab.COLLECTIONS -> CollectionsTab(state.report, state.settings, viewModel::updateSettings, viewModel::open)
                    InsightsTab.NOTES -> NotesTab(state.titles, state.notes, state.reviews, { editing = it }, viewModel::requestPublish)
                    InsightsTab.SETTINGS -> SettingsTab(state.settings) { settings ->
                        if (settings.notifyAvailable && !state.settings.notifyAvailable && !state.canNotify && Build.VERSION.SDK_INT >= 33) {
                            permission.launch(Manifest.permission.POST_NOTIFICATIONS)
                        } else {
                            viewModel.updateSettings { settings }
                        }
                    }
                }
            }
        }
        state.message?.let {
            SettingsMessageCard(text = it, tint = EnveTheme.colors.accent, onDismiss = viewModel::clearMessage)
        }
    }

    editing?.let { remoteId ->
        NoteEditor(
            title = state.titles[remoteId].orEmpty(),
            initial = state.notes[remoteId]?.text.orEmpty(),
            onDismiss = { editing = null },
            onSave = { text ->
                viewModel.saveNote(remoteId, text)
                editing = null
            },
        )
    }
    state.publish?.let { draft ->
        PublishDialog(draft, viewModel::confirmPublish, { viewModel.keepRemoteReview(draft.remoteId) }, viewModel::cancelPublish)
    }
}

@Composable
private fun InsightsTabs(selected: InsightsTab, onSelect: (InsightsTab) -> Unit) {
    val colors = EnveTheme.colors
    val metrics = rememberAdaptiveMetrics()
    val eink = EnveTheme.eink
    val shape = if (eink.sharpCorners) RoundedCornerShape(4.dp) else RoundedCornerShape(50)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = DS.Spacing.LG.scaled(metrics)),
        horizontalArrangement = Arrangement.spacedBy(DS.Spacing.SM.scaled(metrics)),
    ) {
        InsightsTab.entries.forEach { tab ->
            val active = tab == selected
            Text(
                text = tab.label,
                color = if (active && !eink.monochrome) colors.onAccent else colors.primaryText,
                fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                fontSize = DS.FontSize.Subheadline.scaled(metrics),
                modifier = Modifier
                    .clip(shape)
                    .then(
                        if (active && !eink.monochrome) Modifier.background(colors.accent)
                        else Modifier.border(1.dp, if (active) colors.primaryText else colors.separator, shape),
                    )
                    .clickable { onSelect(tab) }
                    .padding(horizontal = DS.Spacing.MD.scaled(metrics), vertical = DS.Spacing.XS.scaled(metrics)),
            )
        }
    }
}

@Composable
private fun HistoryTab(report: HardcoverInsightsReport, showGoals: Boolean, onOpen: (Book) -> Unit) {
    val totals = report.totals
    InsightsCard("Reading summary") {
        Row(Modifier.fillMaxWidth().padding(vertical = DS.Spacing.SM.scaled(rememberAdaptiveMetrics()))) {
            InsightsStat("Finished", totals.finished.toString(), Modifier.weight(1f))
            InsightsStat("Rereads", totals.rereads.toString(), Modifier.weight(1f))
            InsightsStat("Avg rating", totals.averageRating?.let { String.format(Locale.getDefault(), "%.1f", it) } ?: "—", Modifier.weight(1f))
            InsightsStat("Read elsewhere", totals.readElsewhere.toString(), Modifier.weight(1f))
        }
        if (totals.statusCounts.isNotEmpty()) {
            InsightsCaption(totals.statusCounts.entries.sortedBy { it.key }.joinToString(" · ") { "${hardcoverStatusLabel(it.key)} ${it.value}" })
        }
    }
    if (showGoals) {
        InsightsCard("Reading goals") {
            if (report.goals.isEmpty()) InsightsEmpty("Yearly book goals from Hardcover, including archived ones, appear here.") else Expandable(report.goals) { GoalRow(it) }
        }
    }
    InsightsCard("Years") {
        if (report.years.isEmpty()) InsightsEmpty("No finished reads with dates yet.") else YearCalendar(report.years)
    }
    InsightsItems("Reading now", report.reading, "Nothing in progress on Hardcover.", onOpen)
    InsightsItems("Recently finished", report.recent, "Finished books with dates appear here.", onOpen)
    InsightsItems("Paused & abandoned", report.abandoned, "No paused or abandoned books.", onOpen)
}

@Composable
private fun DiscoverTab(report: HardcoverInsightsReport, showFriends: Boolean, onOpen: (Book) -> Unit) {
    if (report.newlyAvailable.isNotEmpty()) InsightsItems("New since last scan", report.newlyAvailable, "", onOpen)
    InsightsItems("Want to read · available now", report.wantAvailable, "No wanted books are in your libraries yet.", onOpen)
    InsightsItems("Wish list", report.wishList, "Your wish list is empty.", onOpen)
    if (showFriends) {
        InsightsCard("Loved by people you follow") {
            if (report.friendPicks.isEmpty()) {
                InsightsEmpty("Unread books in your libraries that people you follow publicly rated 4★ or higher appear here.")
            } else {
                Expandable(report.friendPicks) { pick -> InsightsRow(pick.item, onOpen, friendBadges(pick)) }
            }
        }
    }
    InsightsItems("From authors you rate highly", report.recommendations, "Rate books 4★ or higher on Hardcover for recommendations.", onOpen)
    InsightsCard("Series") {
        if (report.series.isEmpty()) {
            InsightsEmpty("Series you've started appear here.")
        } else {
            Expandable(report.series) { SeriesRow(it, onOpen) }
        }
    }
}

@Composable
private fun CollectionsTab(
    report: HardcoverInsightsReport,
    settings: HardcoverInsightsSettings,
    onSettings: ((HardcoverInsightsSettings) -> HardcoverInsightsSettings) -> Unit,
    onOpen: (Book) -> Unit,
) {
    InsightsCard("Filters") {
        SettingsToggleRow(
            icon = Icons.Default.FilterAlt,
            title = "Available only",
            subtitle = "Show books you can open in Enve.",
            checked = settings.availableOnly,
            onCheckedChange = { value -> onSettings { it.copy(availableOnly = value) } },
        )
        SettingsToggleRow(
            icon = Icons.Default.VisibilityOff,
            title = "Hide finished",
            checked = settings.hideFinished,
            onCheckedChange = { value -> onSettings { it.copy(hideFinished = value) } },
        )
    }
    if (report.collections.isEmpty()) {
        InsightsCard("Collections") { InsightsEmpty("Your Hardcover lists become collections that refresh with every scan.") }
    } else {
        report.collections.forEach { CollectionCard(it, onOpen) }
    }
}

@Composable
private fun CollectionCard(collection: HardcoverCollection, onOpen: (Book) -> Unit) {
    InsightsCard(collection.name) {
        InsightsCaption("${collection.availableCount} available in your libraries")
        if (collection.items.isEmpty()) InsightsEmpty("Nothing matches the current filters.") else Expandable(collection.items) { InsightsRow(it, onOpen) }
    }
}

@Composable
private fun NotesTab(
    titles: Map<Int, String>,
    notes: Map<Int, HardcoverPrivateNote>,
    reviews: Map<Int, String>,
    onEdit: (Int) -> Unit,
    onPublish: (Int) -> Unit,
) {
    val colors = EnveTheme.colors
    val metrics = rememberAdaptiveMetrics()
    InsightsCard("Private notes") {
        InsightsCaption("Notes stay on this device for this profile and Hardcover account. Nothing is uploaded unless you publish it.")
        val ids = remember(notes, titles) {
            (notes.keys + titles.keys).sortedWith(compareBy<Int> { it !in notes }.thenBy { titles[it].orEmpty().lowercase() })
        }
        if (ids.isEmpty()) InsightsEmpty("Scan your Hardcover library to add notes.")
        Expandable(ids) { id ->
            val note = notes[id]
            Column(
                Modifier
                    .fillMaxWidth()
                    .clickable { onEdit(id) }
                    .padding(horizontal = DS.Spacing.LG.scaled(metrics), vertical = DS.Spacing.SM.scaled(metrics)),
            ) {
                Text(titles[id] ?: "Book $id", color = colors.primaryText, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    note?.text ?: "Add a private note",
                    color = colors.secondaryText,
                    fontSize = DS.FontSize.Footnote.scaled(metrics),
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
                if (note != null) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (HardcoverInsights.reviewChanged(note, reviews[id])) InsightsBadge("Hardcover review changed")
                        if (reviews[id]?.trim() == note.text) InsightsBadge("Published")
                        Spacer(Modifier.weight(1f))
                        if (reviews[id]?.trim() != note.text) TextButton(onClick = { onPublish(id) }) { Text("Publish…") }
                    }
                }
            }
        }
    }
}

@Composable
private fun SettingsTab(settings: HardcoverInsightsSettings, onChange: (HardcoverInsightsSettings) -> Unit) {
    InsightsCard("Import from Hardcover") {
        InsightsCaption("Imports are stored separately for this profile and account and never change your listening statistics.")
        SettingsToggleRow(Icons.Default.History, title = "Reading history", subtitle = "Statuses, progress, dates and rereads.", checked = settings.importHistory, onCheckedChange = { onChange(settings.copy(importHistory = it)) })
        SettingsToggleRow(Icons.Default.Star, title = "Ratings", checked = settings.importRatings, onCheckedChange = { onChange(settings.copy(importRatings = it)) })
        SettingsToggleRow(Icons.AutoMirrored.Filled.LibraryBooks, title = "Want to read", subtitle = "Builds the available-now and wish list collections.", checked = settings.importWant, onCheckedChange = { onChange(settings.copy(importWant = it)) })
        SettingsToggleRow(Icons.AutoMirrored.Filled.List, title = "Custom lists", subtitle = "Turns your lists into collections.", checked = settings.importLists, onCheckedChange = { onChange(settings.copy(importLists = it)) })
        SettingsToggleRow(Icons.Default.RateReview, title = "Reviews as private notes", subtitle = "Copies your reviews into local notes. Edited notes are never overwritten.", checked = settings.importReviews, onCheckedChange = { onChange(settings.copy(importReviews = it)) })
        SettingsToggleRow(Icons.Default.Flag, title = "Reading goals", subtitle = "Every yearly book goal, including archived years.", checked = settings.importGoals, onCheckedChange = { onChange(settings.copy(importGoals = it)) })
        SettingsToggleRow(
            Icons.Default.People,
            title = "Friends' picks",
            subtitle = "Unread books in your libraries that people you follow rated 4★ or higher. Only public ratings from public profiles are read.",
            checked = settings.friendPicks,
            onCheckedChange = { onChange(settings.copy(friendPicks = it)) },
        )
    }
    InsightsCard("Notifications") {
        SettingsToggleRow(
            Icons.Default.Notifications,
            title = "Newly available books",
            subtitle = "Notify when a wanted or listed book appears in your libraries since the previous scan.",
            checked = settings.notifyAvailable,
            onCheckedChange = { onChange(settings.copy(notifyAvailable = it)) },
        )
    }
}

@Composable
private fun YearCalendar(years: List<HardcoverYearSummary>) {
    val colors = EnveTheme.colors
    val metrics = rememberAdaptiveMetrics()
    var index by rememberSaveable { mutableIntStateOf(0) }
    val year = years[index.coerceIn(0, years.lastIndex)]
    val peak = year.months.max().coerceAtLeast(1)
    Column(Modifier.padding(horizontal = DS.Spacing.LG.scaled(metrics), vertical = DS.Spacing.SM.scaled(metrics))) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = { index++ }, enabled = index < years.lastIndex) { Text("‹") }
            Text("${year.year} · ${year.finished} finished", color = colors.primaryText, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
            TextButton(onClick = { index-- }, enabled = index > 0) { Text("›") }
        }
        Row(Modifier.fillMaxWidth().height(72.dp), verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            year.months.forEach { count ->
                Box(
                    Modifier
                        .weight(1f)
                        .height((8 + 64 * count / peak).dp)
                        .clip(RoundedCornerShape(if (EnveTheme.eink.sharpCorners) 0.dp else 3.dp))
                        .background(if (count == 0) colors.separator.copy(alpha = 0.3f) else colors.accent),
                )
            }
        }
        Row(Modifier.fillMaxWidth()) {
            "JFMAMJJASOND".forEach {
                Text(it.toString(), color = colors.secondaryText, fontSize = DS.FontSize.Caption2.scaled(metrics), modifier = Modifier.weight(1f))
            }
        }
        if (years.size > 1) {
            InsightsCaption(years.joinToString(" · ") { "${it.year}: ${it.finished}" }, padded = false)
        }
    }
}

@Composable
private fun GoalRow(goal: HardcoverGoalRecord) {
    val colors = EnveTheme.colors
    val metrics = rememberAdaptiveMetrics()
    Column(Modifier.fillMaxWidth().padding(horizontal = DS.Spacing.LG.scaled(metrics), vertical = DS.Spacing.SM.scaled(metrics))) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(goal.year.toString(), color = colors.primaryText, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
            if (goal.reached) InsightsBadge("Reached")
            if (goal.archived) InsightsBadge("Archived")
            Text("${goal.progress}/${goal.target}", color = colors.secondaryText, fontSize = DS.FontSize.Footnote.scaled(metrics))
        }
        LinearProgressIndicator(
            progress = { goal.progress.toFloat() / goal.target.coerceAtLeast(1) },
            modifier = Modifier.fillMaxWidth().padding(vertical = DS.Spacing.XXS.scaled(metrics)),
            color = colors.accent,
            trackColor = colors.separator.copy(alpha = 0.3f),
        )
    }
}

private fun friendBadges(pick: HardcoverFriendPick): List<String> {
    val names = pick.friends.take(2).joinToString(", ") + if (pick.friends.size > 2) " +${pick.friends.size - 2}" else ""
    return listOf("Loved by $names", "★ ${String.format(Locale.getDefault(), "%.1f", pick.averageRating)} avg")
}

@Composable
private fun SeriesRow(series: HardcoverSeriesProgress, onOpen: (Book) -> Unit) {
    val colors = EnveTheme.colors
    val metrics = rememberAdaptiveMetrics()
    Column(Modifier.fillMaxWidth().padding(horizontal = DS.Spacing.LG.scaled(metrics), vertical = DS.Spacing.SM.scaled(metrics))) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(series.name, color = colors.primaryText, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (series.complete) InsightsBadge("Complete") else Text("${series.read}/${series.known}", color = colors.secondaryText, fontSize = DS.FontSize.Footnote.scaled(metrics))
        }
        LinearProgressIndicator(
            progress = { series.read.toFloat() / series.known.coerceAtLeast(1) },
            modifier = Modifier.fillMaxWidth().padding(vertical = DS.Spacing.XXS.scaled(metrics)),
            color = colors.accent,
            trackColor = colors.separator.copy(alpha = 0.3f),
        )
        series.next?.let { next ->
            val local = next.local.firstOrNull()
            Text(
                text = "Next: ${next.title}" + if (local != null) " · available" else "",
                color = if (local != null) colors.accent else colors.secondaryText,
                fontSize = DS.FontSize.Footnote.scaled(metrics),
                modifier = if (local != null) Modifier.clickable { onOpen(local) } else Modifier,
            )
        }
        if (series.missing.isNotEmpty()) {
            Text("Missing: ${series.missing.joinToString(", ") { "#$it" }}", color = colors.secondaryText, fontSize = DS.FontSize.Caption.scaled(metrics))
        }
    }
}

@Composable
private fun InsightsItems(title: String, items: List<HardcoverInsightsItem>, empty: String, onOpen: (Book) -> Unit) {
    InsightsCard(title) {
        if (items.isEmpty()) InsightsEmpty(empty) else Expandable(items) { InsightsRow(it, onOpen) }
    }
}

@Composable
private fun InsightsRow(item: HardcoverInsightsItem, onOpen: (Book) -> Unit, badges: List<String> = emptyList()) {
    val colors = EnveTheme.colors
    val metrics = rememberAdaptiveMetrics()
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = DS.Spacing.LG.scaled(metrics), vertical = DS.Spacing.SM.scaled(metrics)),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(DS.Spacing.MD.scaled(metrics)),
    ) {
        AsyncImage(
            model = item.cover ?: item.local.firstOrNull()?.coverUrl,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier
                .size(width = 40.dp, height = 60.dp)
                .clip(RoundedCornerShape(if (EnveTheme.eink.sharpCorners) 0.dp else 6.dp))
                .background(colors.separator.copy(alpha = 0.2f)),
        )
        Column(Modifier.weight(1f)) {
            Text(item.title, color = colors.primaryText, fontWeight = FontWeight.Medium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            item.author?.let { Text(it, color = colors.secondaryText, fontSize = DS.FontSize.Footnote.scaled(metrics), maxLines = 1, overflow = TextOverflow.Ellipsis) }
            Row(horizontalArrangement = Arrangement.spacedBy(DS.Spacing.XXS.scaled(metrics)), verticalAlignment = Alignment.CenterVertically) {
                item.status?.let { InsightsBadge(hardcoverStatusLabel(it)) }
                item.rating?.let { InsightsBadge("★ ${String.format(Locale.getDefault(), "%.1f", it)}") }
                if (item.rereads > 0) InsightsBadge("Read ${item.finishedDates.size}×")
                if (!item.available && item.finished) InsightsBadge("Not owned")
            }
            if (badges.isNotEmpty()) {
                Row(verticalAlignment = Alignment.CenterVertically) { badges.forEach { InsightsBadge(it) } }
            }
            item.finishedDates.lastOrNull()?.let {
                Text("Finished $it", color = colors.secondaryText, fontSize = DS.FontSize.Caption.scaled(metrics))
            }
            item.progress?.takeIf { item.status == 2 && it > 0.0 }?.let {
                LinearProgressIndicator(
                    progress = { it.toFloat().coerceIn(0f, 1f) },
                    modifier = Modifier.fillMaxWidth().padding(top = DS.Spacing.XXS.scaled(metrics)),
                    color = colors.accent,
                    trackColor = colors.separator.copy(alpha = 0.3f),
                )
            }
        }
        if (item.available) {
            Column(horizontalAlignment = Alignment.End) {
                item.local.distinctBy { it.mediaType }.forEach { book ->
                    TextButton(onClick = { onOpen(book) }) {
                        Text(if (book.mediaType == AppMediaType.AUDIOBOOK) "Listen" else "Read")
                    }
                }
            }
        }
    }
}

@Composable
private fun <T> ColumnScope.Expandable(items: List<T>, row: @Composable (T) -> Unit) {
    val colors = EnveTheme.colors
    var limit by rememberSaveable { mutableIntStateOf(COLLAPSED_ROWS) }
    val visible = items.take(limit)
    visible.forEachIndexed { index, item ->
        row(item)
        if (index < visible.lastIndex) HorizontalDivider(color = colors.separator.copy(alpha = 0.3f))
    }
    if (items.size > COLLAPSED_ROWS) {
        TextButton(onClick = { limit = if (limit >= items.size) COLLAPSED_ROWS else limit + 25 },
            modifier = Modifier.align(Alignment.CenterHorizontally)) {
            Text(if (limit >= items.size) "Show less" else "Show more · $limit of ${items.size}")
        }
    }
}

@Composable
private fun InsightsCard(title: String, content: @Composable ColumnScope.() -> Unit) {
    val metrics = rememberAdaptiveMetrics()
    SettingsCard(modifier = Modifier.padding(horizontal = DS.Spacing.LG.scaled(metrics))) {
        SettingsSectionHeader(title = title)
        content()
    }
}

@Composable
private fun InsightsStat(label: String, value: String, modifier: Modifier) {
    val colors = EnveTheme.colors
    val metrics = rememberAdaptiveMetrics()
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Text(value, color = colors.primaryText, fontWeight = FontWeight.SemiBold, fontSize = DS.FontSize.Title3.scaled(metrics))
        Text(label, color = colors.secondaryText, fontSize = DS.FontSize.Caption2.scaled(metrics), maxLines = 1)
    }
}

@Composable
private fun InsightsBadge(text: String) {
    val colors = EnveTheme.colors
    val metrics = rememberAdaptiveMetrics()
    val shape = if (EnveTheme.eink.sharpCorners) RoundedCornerShape(2.dp) else RoundedCornerShape(50)
    Text(
        text = text,
        color = colors.secondaryText,
        fontSize = DS.FontSize.Caption2.scaled(metrics),
        maxLines = 1,
        modifier = Modifier
            .padding(top = DS.Spacing.XXXS.scaled(metrics), end = DS.Spacing.XXS.scaled(metrics))
            .border(1.dp, colors.separator, shape)
            .padding(horizontal = DS.Spacing.XS.scaled(metrics), vertical = 1.dp),
    )
}

@Composable
private fun InsightsCaption(text: String, padded: Boolean = true) {
    val metrics = rememberAdaptiveMetrics()
    Text(
        text = text,
        color = EnveTheme.colors.secondaryText,
        fontSize = DS.FontSize.Caption.scaled(metrics),
        modifier = if (padded) Modifier.padding(horizontal = DS.Spacing.LG.scaled(metrics), vertical = DS.Spacing.XXS.scaled(metrics)) else Modifier,
    )
}

@Composable
private fun InsightsEmpty(text: String) {
    val metrics = rememberAdaptiveMetrics()
    Text(
        text = text,
        color = EnveTheme.colors.secondaryText,
        fontSize = DS.FontSize.Caption.scaled(metrics),
        modifier = Modifier.padding(horizontal = DS.Spacing.LG.scaled(metrics), vertical = DS.Spacing.MD.scaled(metrics)),
    )
}

@Composable
private fun NoteEditor(title: String, initial: String, onDismiss: () -> Unit, onSave: (String) -> Unit) {
    var text by rememberSaveable(title) { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title, maxLines = 2, overflow = TextOverflow.Ellipsis) },
        text = {
            OutlinedTextField(
                value = text,
                onValueChange = { text = it },
                label = { Text("Private note") },
                modifier = Modifier.fillMaxWidth().heightIn(min = 140.dp),
            )
        },
        confirmButton = { TextButton(onClick = { onSave(text) }) { Text("Save") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
private fun PublishDialog(draft: HardcoverReviewPublish, onConfirm: () -> Unit, onKeepRemote: () -> Unit, onCancel: () -> Unit) {
    val colors = EnveTheme.colors
    AlertDialog(
        onDismissRequest = { if (!draft.working) onCancel() },
        title = { Text(if (draft.conflict) "Review changed on Hardcover" else "Upload note to Hardcover?") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (draft.conflict) {
                    Text("Your Hardcover review changed since the last scan:", color = colors.secondaryText)
                    Text(draft.remoteReview ?: "(removed)", color = colors.primaryText, maxLines = 6, overflow = TextOverflow.Ellipsis)
                    Text("Replace it with your note?", color = colors.secondaryText)
                } else {
                    Text("Your note stays only on this device until you confirm. Uploading sends it to Hardcover as your review of ${draft.title}.", color = colors.secondaryText)
                    Text(draft.text, color = colors.primaryText, maxLines = 8, overflow = TextOverflow.Ellipsis)
                }
                Text(
                    "Hardcover has one privacy setting per book, so Enve makes the whole entry private: the review, shelf status, rating, and reading dates for this book will no longer be visible to followers or the public.",
                    color = colors.primaryText,
                    fontWeight = FontWeight.Medium,
                )
                if (draft.working) LinearProgressIndicator(Modifier.fillMaxWidth())
            }
        },
        confirmButton = {
            TextButton(onClick = onConfirm, enabled = !draft.working) { Text(if (draft.conflict) "Replace and make private" else "Upload and make private") }
        },
        dismissButton = {
            Row {
                if (draft.conflict && draft.remoteReview != null) {
                    TextButton(onClick = onKeepRemote, enabled = !draft.working) { Text("Keep Hardcover's") }
                }
                TextButton(onClick = onCancel, enabled = !draft.working) { Text("Cancel") }
            }
        },
    )
}

private fun formatScan(epochMs: Long): String =
    DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(epochMs))

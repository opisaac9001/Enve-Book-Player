package com.enve.app.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.CompareArrows
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Insights
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.enve.app.data.hardcover.HardcoverReconciliationField
import com.enve.app.data.hardcover.HardcoverReconciliationPhase
import com.enve.app.data.hardcover.HardcoverReconciliationScan
import com.enve.app.data.hardcover.HardcoverTransferBook
import com.enve.app.data.hardcover.HardcoverTransferDirection
import com.enve.app.ui.components.ScreenBackButton
import com.enve.app.ui.components.SettingsCard
import com.enve.app.ui.components.SettingsHeroHeader
import com.enve.app.ui.components.SettingsMessageCard
import com.enve.app.ui.components.SettingsScreenLayout
import com.enve.app.ui.components.SettingsSectionHeader
import com.enve.app.ui.theme.DS
import com.enve.app.ui.theme.EnveTheme
import com.enve.app.ui.theme.eink
import com.enve.app.ui.theme.rememberAdaptiveMetrics
import com.enve.app.ui.theme.scaled
import com.enve.app.viewmodel.HardcoverCompareConfirmation
import com.enve.app.viewmodel.HardcoverCompareFilter
import com.enve.app.viewmodel.HardcoverReconciliationViewModel
import com.enve.hearth.design.hearthDisplay
import com.enve.hearth.shell.profileViewModel

private const val HISTORY_VISIBLE = 50

@Composable
fun HardcoverReconciliationScreen(onBack: () -> Unit) {
    val viewModel: HardcoverReconciliationViewModel = profileViewModel()
    val state by viewModel.state.collectAsState()
    val ui by viewModel.ui.collectAsState()
    val rows by viewModel.rows.collectAsState()
    val counts by viewModel.counts.collectAsState()
    val matchResults by viewModel.matchResults.collectAsState()
    val colors = EnveTheme.colors
    val metrics = rememberAdaptiveMetrics()
    val horizontal = Modifier.padding(horizontal = DS.Spacing.LG.scaled(metrics))
    var showInsights by rememberSaveable { mutableStateOf(false) }
    var showRules by rememberSaveable { mutableStateOf(false) }
    var showHistory by rememberSaveable { mutableStateOf(false) }
    val scan = state.scan
    val connected = state.accountKey != null
    val busy = state.phase != HardcoverReconciliationPhase.IDLE

    LaunchedEffect(Unit) { viewModel.refreshAccount() }
    BackHandler(enabled = showInsights) { showInsights = false }

    if (showInsights && connected) {
        SettingsScreenLayout(animatedBackground = EnveTheme.dynamicBackgroundEnabled) {
            Column(Modifier.fillMaxSize().statusBarsPadding()) {
                HardcoverCompareTopBar("Reading history & discovery", onBack = { showInsights = false })
                Box(Modifier.weight(1f)) {
                    HardcoverInsightsView(remote = scan?.remote.orEmpty(), books = scan?.books.orEmpty(), matches = scan?.candidates.orEmpty())
                }
            }
        }
        return
    }

    SettingsScreenLayout(animatedBackground = EnveTheme.dynamicBackgroundEnabled) {
        LazyColumn(
            modifier = Modifier.fillMaxSize().statusBarsPadding(),
            verticalArrangement = Arrangement.spacedBy(DS.Spacing.MD.scaled(metrics)),
        ) {
            item(key = "top") {
                HardcoverCompareTopBar("Compare Libraries", onBack = onBack) {
                    if (connected) {
                        TextButton(onClick = viewModel::scan, enabled = !busy) {
                            Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(if (scan == null) "Scan" else "Rescan")
                        }
                    }
                }
            }
            item(key = "hero") {
                SettingsHeroHeader(
                    title = "Enve ⇄ Hardcover",
                    subtitle = "See where your library and Hardcover disagree. Nothing changes until you confirm.",
                    icon = Icons.AutoMirrored.Filled.CompareArrows,
                    modifier = horizontal,
                )
            }
            when {
                !connected -> item(key = "disconnected") {
                    HardcoverCompareEmptyCard(
                        title = "Connect Hardcover to compare",
                        body = "Once connected, Enve reads both libraries, matches books by identifiers and titles, " +
                            "and previews differences in reading status, ratings, and progress. You choose what moves " +
                            "in which direction. Rules and history are saved separately for each Hardcover account.",
                    )
                }
                scan == null && !busy -> item(key = "empty") {
                    HardcoverCompareEmptyCard(
                        title = "No comparison yet",
                        body = "A scan reads your Enve library and your whole Hardcover library, including every shelf, list, and past read. It doesn't change either one.",
                        action = "Scan libraries",
                        onAction = viewModel::scan,
                    )
                }
            }
            if (busy) item(key = "progress") {
                SettingsCard(modifier = horizontal) {
                    Column(Modifier.fillMaxWidth().padding(DS.Spacing.LG.scaled(metrics)), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(state.progress ?: "Working…", color = colors.secondaryText, fontSize = DS.FontSize.Caption.scaled(metrics))
                        if (!EnveTheme.eink.suppressAnimations) LinearProgressIndicator(Modifier.fillMaxWidth(), color = colors.accent, trackColor = colors.separator)
                    }
                }
            }
            state.error?.let { error ->
                item(key = "error") {
                    val eink = EnveTheme.eink
                    SettingsMessageCard(
                        text = eink.errorMessage(error),
                        tint = if (eink.monochrome) colors.primaryText else Color(0xFFB3453E),
                        onDismiss = viewModel::clearMessages,
                    )
                }
            }
            state.message?.let { message ->
                item(key = "message") { SettingsMessageCard(text = message, tint = colors.accent, onDismiss = viewModel::clearMessages) }
            }
            if (scan != null) {
                item(key = "summary") { HardcoverCompareSummaryCard(scan.summary, scan.scannedAt) }
                item(key = "actions") {
                    HardcoverCompareActions(
                        scan = scan,
                        busy = busy,
                        onBulk = viewModel::requestBulk,
                        onApproveConfident = viewModel::requestApproveConfident,
                        onInsights = { showInsights = true },
                    )
                }
            }
            if (connected && scan == null) item(key = "saved-history") {
                HardcoverCompareDisclosure(Icons.Default.Insights, "Reading history & discovery") { showInsights = true }
            }
            if (connected) item(key = "rules-toggle") {
                HardcoverCompareDisclosure(Icons.Default.Tune, if (showRules) "Hide comparison rules" else "Comparison rules") { showRules = !showRules }
            }
            if (connected && showRules) item(key = "rules") {
                HardcoverCompareSettingsCard(
                    settings = state.settings,
                    onAutomaticScan = viewModel::setAutomaticScan,
                    onAutomaticApply = viewModel::setAutomaticApply,
                    onFieldEnabled = viewModel::setFieldEnabled,
                    onPolicy = viewModel::setPolicy,
                )
            }
            if (state.history.isNotEmpty()) {
                item(key = "history-toggle") {
                    HardcoverCompareDisclosure(
                        Icons.Default.History,
                        if (showHistory) "Hide sync history" else "Sync history (${state.history.size})",
                    ) { showHistory = !showHistory }
                }
                if (showHistory) item(key = "history") {
                    SettingsCard(modifier = horizontal) {
                        SettingsSectionHeader(title = "Sync history", subtitle = "This profile and Hardcover account only.")
                        state.history.take(HISTORY_VISIBLE).forEachIndexed { index, record ->
                            if (index > 0) HorizontalDivider(color = colors.separator.copy(alpha = 0.3f))
                            HardcoverHistoryRow(
                                record = record,
                                busy = busy,
                                onUndo = { viewModel.requestUndo(record) },
                                onRetry = { viewModel.retry(record) },
                            )
                        }
                    }
                }
            }
            if (scan != null) {
                item(key = "filters") {
                    LazyRow(
                        contentPadding = PaddingValues(horizontal = DS.Spacing.LG.scaled(metrics)),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        items(HardcoverCompareFilter.entries) { filter ->
                            FilterChip(
                                selected = ui.filter == filter,
                                onClick = { viewModel.setFilter(filter) },
                                label = { Text("${filter.label} ${counts[filter] ?: 0}") },
                            )
                        }
                    }
                }
                item(key = "search") {
                    OutlinedTextField(
                        value = ui.query,
                        onValueChange = viewModel::setQuery,
                        leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                        label = { Text("Filter by title or author") },
                        singleLine = true,
                        modifier = horizontal.fillMaxWidth(),
                    )
                }
                if (ui.filter == HardcoverCompareFilter.REJECTED) {
                    items(state.rejected.filterNot { it.endsWith(":*") }.sorted(), key = { "rejected:$it" }) { token ->
                        HardcoverRejectedPairRow(token, scan, busy) { viewModel.restore(token) }
                    }
                }
                items(rows, key = { it.key }) { row ->
                    HardcoverCompareRowCard(
                        row = row,
                        directions = ui.directions[row.key].orEmpty(),
                        remoteById = scan.remoteById,
                        busy = busy,
                        onDirection = { field, direction -> viewModel.setDirection(row, field, direction) },
                        onApply = { viewModel.requestApply(row) },
                        onApprove = { viewModel.approve(row, it) },
                        onReject = { viewModel.requestReject(row, it) },
                        onFind = { viewModel.beginMatching(row) },
                        onRestore = { viewModel.restore("${row.key}:*") },
                    )
                }
                if (rows.isEmpty()) item(key = "no-rows") {
                    Text(
                        if (ui.filter == HardcoverCompareFilter.CHANGES) "Everything that's linked already matches." else "Nothing here.",
                        color = colors.secondaryText,
                        fontSize = DS.FontSize.Caption.scaled(metrics),
                        modifier = horizontal,
                    )
                }
            }
            item(key = "bottom") { Spacer(Modifier.height(96.dp.scaled(metrics))) }
        }
    }

    ui.confirmation?.let { confirmation ->
        HardcoverConfirmationDialog(confirmation, onConfirm = viewModel::confirm, onDismiss = viewModel::dismissConfirmation)
    }
    ui.matching?.let { row ->
        AlertDialog(
            onDismissRequest = viewModel::cancelMatching,
            title = { Text("Match ${row.book.title}") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = ui.matchQuery,
                        onValueChange = viewModel::setMatchQuery,
                        leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                        label = { Text("Search your Hardcover library") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Column(Modifier.heightIn(max = 320.dp).verticalScroll(rememberScrollState())) {
                        if (matchResults.isEmpty()) {
                            Text("No matching books in your Hardcover library.", color = colors.secondaryText, fontSize = DS.FontSize.Caption.scaled(metrics))
                        }
                        matchResults.forEach { remote ->
                            HardcoverMatchOption(remote) { viewModel.approve(row, remote.id) }
                        }
                    }
                }
            },
            confirmButton = {},
            dismissButton = { TextButton(onClick = viewModel::cancelMatching) { Text("Cancel") } },
        )
    }
}

@Composable
private fun HardcoverCompareTopBar(title: String, onBack: () -> Unit, trailing: @Composable () -> Unit = {}) {
    val metrics = rememberAdaptiveMetrics()
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = DS.Spacing.LG.scaled(metrics), vertical = DS.Spacing.SM.scaled(metrics)),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ScreenBackButton(onClick = onBack)
        Text(
            title,
            color = EnveTheme.colors.primaryText,
            style = hearthDisplay(22.sp),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(start = DS.Spacing.MD.scaled(metrics)).weight(1f),
        )
        trailing()
    }
}

@Composable
private fun HardcoverCompareEmptyCard(title: String, body: String, action: String? = null, onAction: () -> Unit = {}) {
    val metrics = rememberAdaptiveMetrics()
    val colors = EnveTheme.colors
    SettingsCard(modifier = Modifier.padding(horizontal = DS.Spacing.LG.scaled(metrics))) {
        Column(Modifier.fillMaxWidth().padding(DS.Spacing.XL.scaled(metrics)), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(title, color = colors.primaryText, fontSize = DS.FontSize.Headline.scaled(metrics), fontWeight = FontWeight.Bold)
            Text(body, color = colors.secondaryText, fontSize = DS.FontSize.Caption.scaled(metrics))
            if (action != null) {
                Button(
                    onClick = onAction,
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(999.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = colors.accent, contentColor = Color.White),
                ) { Text(action) }
            }
        }
    }
}

@Composable
private fun HardcoverCompareActions(
    scan: HardcoverReconciliationScan,
    busy: Boolean,
    onBulk: () -> Unit,
    onApproveConfident: () -> Unit,
    onInsights: () -> Unit,
) {
    val metrics = rememberAdaptiveMetrics()
    val colors = EnveTheme.colors
    val suggested = scan.summary.imports + scan.summary.exports
    SettingsCard(modifier = Modifier.padding(horizontal = DS.Spacing.LG.scaled(metrics))) {
        Column(Modifier.fillMaxWidth().padding(DS.Spacing.LG.scaled(metrics)), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                onClick = onBulk,
                enabled = suggested > 0 && !busy,
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(999.dp),
                colors = ButtonDefaults.buttonColors(containerColor = colors.accent, contentColor = Color.White),
            ) {
                if (busy && !EnveTheme.eink.suppressAnimations) {
                    CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp, color = Color.White)
                    Spacer(Modifier.width(8.dp))
                }
                Text(if (suggested > 0) "Review $suggested suggested changes…" else "No suggested changes")
            }
            OutlinedButton(
                onClick = onApproveConfident,
                enabled = scan.summary.confident > 0 && !busy,
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(999.dp),
            ) { Text(if (scan.summary.confident > 0) "Approve ${scan.summary.confident} likely matches…" else "No likely matches to approve") }
            OutlinedButton(onClick = onInsights, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(999.dp)) {
                Icon(Icons.Default.Insights, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("Reading history & discovery")
            }
        }
    }
}

@Composable
private fun HardcoverCompareDisclosure(icon: ImageVector,label: String, onClick: () -> Unit) {
    val metrics = rememberAdaptiveMetrics()
    TextButton(onClick = onClick, modifier = Modifier.padding(horizontal = DS.Spacing.SM.scaled(metrics))) {
        Icon(icon, contentDescription = null, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(6.dp))
        Text(label)
    }
}

@Composable
private fun HardcoverRejectedPairRow(token: String, scan: HardcoverReconciliationScan, busy: Boolean, onRestore: () -> Unit) {
    val metrics = rememberAdaptiveMetrics()
    val colors = EnveTheme.colors
    val split = token.lastIndexOf(':')
    val key = token.substring(0, split)
    val remote = token.substring(split + 1).toIntOrNull()?.let(scan.remoteById::get)
    SettingsCard(modifier = Modifier.padding(horizontal = DS.Spacing.LG.scaled(metrics))) {
        Row(Modifier.fillMaxWidth().padding(DS.Spacing.LG.scaled(metrics)), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(scan.rowsByKey[key]?.book?.title ?: "Removed book", color = colors.primaryText, fontSize = DS.FontSize.Body.scaled(metrics), fontWeight = FontWeight.SemiBold)
                Text("Never match with ${remote?.title ?: "this Hardcover book"}", color = colors.secondaryText, fontSize = DS.FontSize.Caption.scaled(metrics))
            }
            TextButton(onClick = onRestore, enabled = !busy) { Text("Undo") }
        }
    }
}

@Composable
private fun HardcoverMatchOption(remote: HardcoverTransferBook, onSelect: () -> Unit) {
    val colors = EnveTheme.colors
    val metrics = rememberAdaptiveMetrics()
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(remote.title, color = colors.primaryText, fontSize = DS.FontSize.Caption.scaled(metrics), fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(
                listOfNotNull(remote.author, remote.series?.let { s -> remote.seriesNumber?.let { "$s #${it.toString().removeSuffix(".0")}" } ?: s })
                    .joinToString(" • "),
                color = colors.secondaryText,
                fontSize = DS.FontSize.Caption.scaled(metrics),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        TextButton(onClick = onSelect) { Text("Link") }
    }
}

@Composable
private fun HardcoverConfirmationDialog(
    confirmation: HardcoverCompareConfirmation,
    onConfirm: (Set<HardcoverReconciliationField>) -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = EnveTheme.colors
    var fields by remember(confirmation) {
        mutableStateOf((confirmation as? HardcoverCompareConfirmation.Bulk)?.counts?.keys.orEmpty())
    }
    val (title, action) = when (confirmation) {
        is HardcoverCompareConfirmation.Apply -> "Apply changes to ${confirmation.title}?" to "Apply"
        is HardcoverCompareConfirmation.Bulk -> "Apply suggested changes?" to "Apply"
        is HardcoverCompareConfirmation.ApproveConfident -> "Approve ${confirmation.count} likely matches?" to "Approve"
        is HardcoverCompareConfirmation.Undo -> "Undo this change?" to "Undo"
        is HardcoverCompareConfirmation.Reject -> "Never match this book?" to "Never match"
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                when (confirmation) {
                    is HardcoverCompareConfirmation.Apply -> confirmation.selections.forEach { selection ->
                        Text(
                            "${selection.field.label} ${hardcoverDirectionLabel(selection.direction).lowercase()}: " +
                                if (selection.direction == HardcoverTransferDirection.IMPORT) {
                                    "${hardcoverValueText(selection.field, selection.local)} → ${hardcoverValueText(selection.field, selection.remote)}"
                                } else {
                                    "${hardcoverValueText(selection.field, selection.remote)} → ${hardcoverValueText(selection.field, selection.local)}"
                                },
                            color = colors.primaryText,
                        )
                    }
                    is HardcoverCompareConfirmation.Bulk -> {
                        Text("Only suggested changes without warnings are included. Each book is re-checked right before writing.", color = colors.secondaryText)
                        confirmation.counts.forEach { (field, count) ->
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Checkbox(checked = field in fields, onCheckedChange = { fields = if (it) fields + field else fields - field })
                                Text("${field.label}: $count", color = colors.primaryText)
                            }
                        }
                    }
                    is HardcoverCompareConfirmation.ApproveConfident ->
                        Text("These links are saved and used by progress sync too. You can unlink any of them later.", color = colors.secondaryText)
                    is HardcoverCompareConfirmation.Undo -> {
                        val field = HardcoverReconciliationField.of(confirmation.record.field)
                        Text(
                            "${confirmation.record.title}: ${field?.label.orEmpty()} returns to " +
                                (field?.let { hardcoverValueText(it, confirmation.record.before) } ?: "its earlier value") +
                                ". It's skipped if the value changed since.",
                            color = colors.secondaryText,
                        )
                    }
                    is HardcoverCompareConfirmation.Reject -> Text(
                        if (confirmation.remoteId == null) "${confirmation.row.book.title} won't be matched to any Hardcover book, and progress sync stops for it until you link it again."
                        else "${confirmation.row.book.title} won't be matched to ${confirmation.row.remote?.title ?: "this Hardcover book"} again. If it's linked, it's unlinked.",
                        color = colors.secondaryText,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onConfirm(fields) },
                enabled = confirmation !is HardcoverCompareConfirmation.Bulk || fields.isNotEmpty(),
            ) { Text(action) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

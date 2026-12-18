package com.enve.app.ui.screens

import android.text.format.DateUtils
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoMode
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.Percent
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.enve.app.data.hardcover.HardcoverMatchState
import com.enve.app.data.hardcover.HardcoverRecordOutcome
import com.enve.app.data.hardcover.HardcoverReconciliationField
import com.enve.app.data.hardcover.HardcoverReconciliationItem
import com.enve.app.data.hardcover.HardcoverReconciliationPolicy
import com.enve.app.data.hardcover.HardcoverReconciliationRecord
import com.enve.app.data.hardcover.HardcoverReconciliationRow
import com.enve.app.data.hardcover.HardcoverReconciliationSettings
import com.enve.app.data.hardcover.HardcoverReconciliationSummary
import com.enve.app.data.hardcover.HardcoverTransferBook
import com.enve.app.data.hardcover.HardcoverTransferDirection
import com.enve.app.ui.components.SettingsCard
import com.enve.app.ui.components.SettingsSectionHeader
import com.enve.app.ui.components.SettingsToggleRow
import com.enve.app.ui.theme.DS
import com.enve.app.ui.theme.EnveTheme
import com.enve.app.ui.theme.eink
import com.enve.app.ui.theme.rememberAdaptiveMetrics
import com.enve.app.ui.theme.scaled
import com.enve.core.data.model.AppMediaType
import java.util.Locale
import kotlin.math.roundToInt

private val WarningRed = Color(0xFFB3453E)

internal fun hardcoverValueText(field: HardcoverReconciliationField, value: Double?): String = when {
    value == null -> "—"
    field == HardcoverReconciliationField.STATUS -> when (value.roundToInt()) {
        1 -> "Want to read"
        2 -> "Currently reading"
        3 -> "Read"
        4 -> "Paused"
        5 -> "Did not finish"
        6 -> "Ignored"
        else -> "Status ${value.roundToInt()}"
    }
    field == HardcoverReconciliationField.RATING ->
        if (value % 1.0 == 0.0) "★ ${value.toInt()}" else "★ " + String.format(Locale.getDefault(), "%.1f", value)
    else -> "${(value * 100).roundToInt()}%"
}

internal fun hardcoverDirectionLabel(direction: HardcoverTransferDirection?): String = when (direction) {
    HardcoverTransferDirection.IMPORT -> "To Enve"
    HardcoverTransferDirection.EXPORT -> "To Hardcover"
    null -> "Skip"
}

@Composable
private fun warningColor(): Color = if (EnveTheme.eink.monochrome) EnveTheme.colors.primaryText else WarningRed

@Composable
internal fun HardcoverCompareSummaryCard(summary: HardcoverReconciliationSummary, scannedAt: Long) {
    val metrics = rememberAdaptiveMetrics()
    val colors = EnveTheme.colors
    val stats = listOf(
        "In Enve" to summary.local,
        "On Hardcover" to summary.remote,
        "Linked" to summary.linked,
        "Ready to link" to summary.confident,
        "Need review" to summary.review,
        "Unmatched" to summary.unmatched,
        "Hardcover only" to summary.hardcoverOnly,
        "Multi-format" to summary.duplicates,
        "Never match" to summary.rejected,
        "To Enve" to summary.imports,
        "To Hardcover" to summary.exports,
        "Your call" to summary.decisions,
    )
    SettingsCard(modifier = Modifier.padding(horizontal = DS.Spacing.LG.scaled(metrics))) {
        SettingsSectionHeader(
            title = "Preview",
            subtitle = "Scanned ${DateUtils.getRelativeTimeSpanString(scannedAt)}. Nothing has changed yet.",
        )
        Column(
            modifier = Modifier.padding(horizontal = DS.Spacing.LG.scaled(metrics), vertical = DS.Spacing.SM.scaled(metrics)),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            stats.chunked(3).forEach { line ->
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    line.forEach { (label, value) ->
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(if (EnveTheme.eink.sharpCorners) 2.dp else 12.dp))
                                .then(
                                    if (EnveTheme.eink.suppressGradients) Modifier.border(1.dp, colors.separator, RoundedCornerShape(2.dp))
                                    else Modifier.background(colors.accent.copy(alpha = 0.08f)),
                                )
                                .padding(horizontal = 10.dp, vertical = 8.dp),
                        ) {
                            Text("$value", color = colors.primaryText, fontSize = DS.FontSize.Headline.scaled(metrics), fontWeight = FontWeight.Bold)
                            Text(label, color = colors.secondaryText, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun HardcoverCompareSettingsCard(
    settings: HardcoverReconciliationSettings,
    onAutomaticScan: (Boolean) -> Unit,
    onAutomaticApply: (Boolean) -> Unit,
    onFieldEnabled: (HardcoverReconciliationField, Boolean) -> Unit,
    onPolicy: (HardcoverReconciliationField, HardcoverReconciliationPolicy) -> Unit,
) {
    val metrics = rememberAdaptiveMetrics()
    SettingsCard(modifier = Modifier.padding(horizontal = DS.Spacing.LG.scaled(metrics))) {
        SettingsSectionHeader(title = "Comparison rules", subtitle = "Saved for this profile and Hardcover account. Reading-progress sync keeps running on its own.")
        SettingsToggleRow(
            icon = Icons.Default.Sync,
            title = "Scan when Hub opens",
            subtitle = "At most every 15 minutes, and when you refresh Hub. Scanning never changes anything.",
            checked = settings.automaticScan,
            onCheckedChange = onAutomaticScan,
        )
        if (settings.automaticScan) {
            SettingsToggleRow(
                icon = Icons.Default.AutoMode,
                title = "Fill missing values automatically",
                subtitle = "Only on linked books, only where one side is empty, and never when a change has a warning.",
                checked = settings.automaticApply,
                onCheckedChange = onAutomaticApply,
            )
        }
        HardcoverReconciliationField.entries.forEach { field ->
            HorizontalDivider(color = EnveTheme.colors.separator.copy(alpha = 0.3f))
            SettingsToggleRow(
                icon = when (field) {
                    HardcoverReconciliationField.STATUS -> Icons.Default.Bookmark
                    HardcoverReconciliationField.RATING -> Icons.Default.Star
                    HardcoverReconciliationField.PROGRESS -> Icons.Default.Percent
                },
                title = field.label,
                subtitle = if (settings.enabled(field)) settings.policy(field).label else "Not compared",
                checked = settings.enabled(field),
                onCheckedChange = { onFieldEnabled(field, it) },
            )
            if (settings.enabled(field)) {
                FlowRow(
                    modifier = Modifier.padding(horizontal = DS.Spacing.LG.scaled(metrics)).padding(bottom = DS.Spacing.SM.scaled(metrics)),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    HardcoverReconciliationPolicy.entries.forEach { policy ->
                        FilterChip(
                            selected = settings.policy(field) == policy,
                            onClick = { onPolicy(field, policy) },
                            label = { Text(policy.label) },
                        )
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun HardcoverCompareRowCard(
    row: HardcoverReconciliationRow,
    directions: Map<HardcoverReconciliationField, HardcoverTransferDirection?>,
    remoteById: Map<Int, HardcoverTransferBook>,
    busy: Boolean,
    onDirection: (HardcoverReconciliationField, HardcoverTransferDirection?) -> Unit,
    onApply: () -> Unit,
    onApprove: (Int) -> Unit,
    onReject: (Int?) -> Unit,
    onFind: () -> Unit,
    onRestore: () -> Unit,
) {
    val metrics = rememberAdaptiveMetrics()
    val colors = EnveTheme.colors
    val caption = DS.FontSize.Caption.scaled(metrics)
    SettingsCard(modifier = Modifier.padding(horizontal = DS.Spacing.LG.scaled(metrics))) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(DS.Spacing.LG.scaled(metrics)),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    row.book.title,
                    color = colors.primaryText,
                    fontSize = DS.FontSize.Body.scaled(metrics),
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Text(stateLabel(row.state), color = colors.accent, fontSize = caption, fontWeight = FontWeight.SemiBold)
            }
            Text(
                listOfNotNull(
                    row.book.author,
                    if (row.book.mediaType == AppMediaType.AUDIOBOOK) "Audiobook" else "Ebook",
                    row.book.libraryName,
                ).joinToString(" • "),
                color = colors.secondaryText,
                fontSize = caption,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            row.remote?.let { remote ->
                Text(
                    "Hardcover: ${remote.title}" + remote.author?.let { " — $it" }.orEmpty(),
                    color = colors.secondaryText,
                    fontSize = caption,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (row.candidate.reason.isNotBlank()) {
                Text(row.candidate.reason, color = colors.tertiaryText, fontSize = caption)
            }
            if (row.formats > 1) {
                Text("${row.formats} of your formats share this Hardcover book.", color = colors.tertiaryText, fontSize = caption)
            }
            row.items.forEach { item ->
                HorizontalDivider(color = colors.separator.copy(alpha = 0.3f), modifier = Modifier.padding(vertical = 4.dp))
                val direction = if (item.field in directions) directions[item.field] else item.suggested
                HardcoverChangeItem(item, direction, enabled = row.state == HardcoverMatchState.LINKED && !busy) {
                    onDirection(item.field, it)
                }
            }
            if (row.state == HardcoverMatchState.CONFIDENT && row.items.isNotEmpty()) {
                Text("Approve the match to apply these changes.", color = colors.tertiaryText, fontSize = caption)
            }
            if (row.state == HardcoverMatchState.REVIEW) {
                row.candidate.alternatives.mapNotNull(remoteById::get).forEach { alternative ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            alternative.title + alternative.author?.let { " — $it" }.orEmpty(),
                            color = colors.primaryText,
                            fontSize = caption,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(onClick = { onApprove(alternative.id) }, enabled = !busy) { Text("Link") }
                    }
                }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                val remoteId = row.candidate.remoteId
                when (row.state) {
                    HardcoverMatchState.LINKED -> {
                        val ready = row.items.any { item ->
                            val direction = if (item.field in directions) directions[item.field] else item.suggested
                            direction != null && item.allows(direction)
                        }
                        Button(
                            onClick = onApply,
                            enabled = ready && !busy,
                            shape = RoundedCornerShape(999.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = colors.accent, contentColor = Color.White),
                        ) { Text("Apply…") }
                        TextButton(onClick = { onReject(remoteId) }, enabled = !busy) { Text("Wrong book") }
                    }
                    HardcoverMatchState.CONFIDENT -> {
                        if (remoteId != null) {
                            Button(
                                onClick = { onApprove(remoteId) },
                                enabled = !busy,
                                shape = RoundedCornerShape(999.dp),
                                colors = ButtonDefaults.buttonColors(containerColor = colors.accent, contentColor = Color.White),
                            ) { Text("Approve match") }
                        }
                        TextButton(onClick = { onReject(remoteId) }, enabled = !busy) { Text("Wrong book") }
                        TextButton(onClick = onFind, enabled = !busy) { Text("Find another") }
                    }
                    HardcoverMatchState.REVIEW, HardcoverMatchState.UNMATCHED -> {
                        TextButton(onClick = onFind, enabled = !busy) { Text("Find on Hardcover") }
                        TextButton(onClick = { onReject(null) }, enabled = !busy) { Text("Never match") }
                    }
                    HardcoverMatchState.REJECTED -> TextButton(onClick = onRestore, enabled = !busy) { Text("Allow matching again") }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun HardcoverChangeItem(
    item: HardcoverReconciliationItem,
    direction: HardcoverTransferDirection?,
    enabled: Boolean,
    onDirection: (HardcoverTransferDirection?) -> Unit,
) {
    val metrics = rememberAdaptiveMetrics()
    val colors = EnveTheme.colors
    val caption = DS.FontSize.Caption.scaled(metrics)
    Text(item.field.label, color = colors.primaryText, fontSize = caption, fontWeight = FontWeight.SemiBold)
    Text(
        "Enve ${hardcoverValueText(item.field, item.local)}  ·  Hardcover ${hardcoverValueText(item.field, item.remote)}",
        color = colors.secondaryText,
        fontSize = caption,
    )
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        listOf(HardcoverTransferDirection.IMPORT, HardcoverTransferDirection.EXPORT, null).forEach { option ->
            FilterChip(
                selected = direction == option,
                onClick = { onDirection(option) },
                enabled = enabled && (option == null || item.allows(option)),
                label = { Text(hardcoverDirectionLabel(option) + if (option != null && option == item.suggested) " ✓" else "") },
            )
        }
    }
    val note = direction?.let(item::note)
    val warning = direction?.let(item::warning)
    when {
        note != null -> Text(note, color = colors.tertiaryText, fontSize = caption)
        warning != null -> Text(warning, color = warningColor(), fontSize = caption)
        direction == null && item.suggested == null -> Text(
            listOfNotNull(item.importNote?.let { "To Enve: $it" }, item.exportNote?.let { "To Hardcover: $it" })
                .ifEmpty { listOf("Choose a direction to resolve this difference.") }
                .joinToString("\n"),
            color = colors.tertiaryText,
            fontSize = caption,
        )
    }
}

@Composable
internal fun HardcoverHistoryRow(
    record: HardcoverReconciliationRecord,
    busy: Boolean,
    onUndo: () -> Unit,
    onRetry: () -> Unit,
) {
    val metrics = rememberAdaptiveMetrics()
    val colors = EnveTheme.colors
    val caption = DS.FontSize.Caption.scaled(metrics)
    val field = HardcoverReconciliationField.of(record.field)
    val direction = HardcoverTransferDirection.of(record.direction)
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = DS.Spacing.LG.scaled(metrics), vertical = DS.Spacing.SM.scaled(metrics)),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(record.title, color = colors.primaryText, fontSize = caption, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                listOfNotNull(
                    field?.label,
                    hardcoverDirectionLabel(direction).takeIf { direction != null },
                    field?.takeIf { record.after != null }?.let {
                        "${hardcoverValueText(it, record.before)} → ${hardcoverValueText(it, record.after)}"
                    },
                ).joinToString(" • "),
                color = colors.secondaryText,
                fontSize = caption,
            )
            Text(
                listOfNotNull(
                    outcomeLabel(record),
                    DateUtils.getRelativeTimeSpanString(record.at).toString(),
                    record.message,
                ).joinToString(" • "),
                color = if (record.outcome == HardcoverRecordOutcome.FAILED && !record.resolved) warningColor() else colors.tertiaryText,
                fontSize = caption,
            )
        }
        if (record.undoable) TextButton(onClick = onUndo, enabled = !busy) { Text("Undo") }
        if (record.retryable) TextButton(onClick = onRetry, enabled = !busy) { Text("Retry") }
    }
}

private fun outcomeLabel(record: HardcoverReconciliationRecord): String = when (record.outcome) {
    HardcoverRecordOutcome.APPLIED -> if (record.resolved) "Undone" else if (record.automatic) "Filled automatically" else "Applied"
    HardcoverRecordOutcome.FAILED -> if (record.resolved) "Retried" else "Failed"
    HardcoverRecordOutcome.SKIPPED -> "Skipped"
    HardcoverRecordOutcome.UNDONE -> "Undo"
}

private fun stateLabel(state: HardcoverMatchState): String = when (state) {
    HardcoverMatchState.LINKED -> "Linked"
    HardcoverMatchState.CONFIDENT -> "Likely match"
    HardcoverMatchState.REVIEW -> "Needs review"
    HardcoverMatchState.UNMATCHED -> "No match"
    HardcoverMatchState.REJECTED -> "Never match"
}

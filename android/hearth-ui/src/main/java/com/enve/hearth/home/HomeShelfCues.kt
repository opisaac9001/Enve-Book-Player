package com.enve.hearth.home

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.outlined.Timer
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.enve.core.data.model.AppMediaType
import com.enve.core.data.model.Book
import com.enve.hearth.design.Hearth
import com.enve.hearth.design.HearthText
import com.enve.hearth.design.Overline
import com.enve.hearth.design.hearthUI
import kotlin.math.roundToInt

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun TimeBudgetCard(
    books: List<Book>,
    speed: Float,
    liveSpeeds: Map<String, Float>,
    onListen: (Book) -> Unit,
    paces: Map<String, ObservedReadingPace> = emptyMap(),
) {
    val palette = Hearth.palette
    val eink = Hearth.eink
    val shape = RoundedCornerShape(if (eink.sharpCorners) 0.dp else Hearth.Radius.Card)
    var budget by rememberSaveable { mutableStateOf<Int?>(null) }
    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = Hearth.Spacing.XL)
            .clip(shape)
            .background(palette.bgElevated)
            .border(if (eink.active) 1.5.dp else 1.dp, if (eink.active) palette.text else palette.hairline, shape)
            .padding(15.dp),
        verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.S),
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(Hearth.Spacing.S), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Outlined.Timer, contentDescription = null, tint = if (eink.monochrome) palette.text else palette.ember, modifier = Modifier.size(14.dp))
            Overline("Have a break?", color = palette.textTertiary)
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(Hearth.Spacing.S)) {
            TimeBudgetsMinutes.forEach { minutes ->
                BudgetChip("$minutes min", selected = budget == minutes) {
                    budget = if (budget == minutes) null else minutes
                }
            }
        }
        budget?.let { minutes ->
            val choices = remember(books, minutes, speed, liveSpeeds, paces) { timedChoices(books, minutes, speed, liveSpeeds, paces) }
            if (choices.isEmpty()) {
                Text("Nothing in progress fits in $minutes minutes.", style = HearthText.Caption, color = palette.textSecondary)
            } else {
                choices.forEach { choice -> TimedChoiceRow(choice) { onListen(choice.book) } }
            }
        }
    }
}

@Composable
private fun BudgetChip(label: String, selected: Boolean, onClick: () -> Unit) {
    val palette = Hearth.palette
    val eink = Hearth.eink
    val shape = RoundedCornerShape(if (eink.sharpCorners) 0.dp else 50.dp)
    val background = when {
        !selected || eink.active -> palette.bg
        else -> palette.ember
    }
    val border = when {
        eink.active -> palette.text
        selected -> palette.ember
        else -> palette.hairline
    }
    Box(
        Modifier
            .heightIn(min = 48.dp)
            .clip(shape)
            .selectable(selected = selected, role = Role.RadioButton, onClick = onClick)
            .padding(vertical = Hearth.Spacing.XS),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label,
            style = hearthUI(13.sp, FontWeight.SemiBold),
            color = if (selected && !eink.active) palette.onEmber else palette.text,
            modifier = Modifier
                .clip(shape)
                .background(background)
                .border(if (eink.active && selected) 2.dp else 1.dp, border, shape)
                .padding(horizontal = Hearth.Spacing.M, vertical = Hearth.Spacing.S),
        )
    }
}

@Composable
private fun TimedChoiceRow(choice: TimedChoice, onListen: () -> Unit) {
    val palette = Hearth.palette
    val reach = choice.reachProgress
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clickable(role = Role.Button, onClickLabel = if (reach != null) "Read" else "Listen", onClick = onListen),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Hearth.Spacing.M),
    ) {
        Column(Modifier.weight(1f)) {
            Text(choice.book.title, style = hearthUI(14.sp, FontWeight.SemiBold), color = palette.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(timedChoiceDetail(choice), style = HearthText.Caption, color = palette.textSecondary)
        }
        Icon(
            if (reach != null) Icons.AutoMirrored.Filled.MenuBook else Icons.Filled.PlayArrow,
            contentDescription = null,
            tint = if (Hearth.eink.monochrome) palette.text else palette.ember,
        )
    }
}

internal fun timedChoiceDetail(choice: TimedChoice): String {
    val reach = choice.reachProgress ?: run {
        val chapters = if (choice.chapters == 1) "1 chapter" else "${choice.chapters} chapters"
        val pace = if (choice.speed != 1f) " at ${formatSpeed(choice.speed)}" else ""
        return "$chapters · about ${choice.minutes} min$pace"
    }
    val pages = choice.pages?.let { if (it == 1) " · about 1 page" else " · about $it pages" }.orEmpty()
    val target = if (reach >= 1f) "Finish the book" else "Read to about ${(reach * 100).roundToInt()}%"
    return "$target$pages · about ${choice.minutes} min at your pace"
}

private fun formatSpeed(speed: Float): String = "%.2f".format(java.util.Locale.ROOT, speed).trimEnd('0').trimEnd('.') + "×"

@Composable
internal fun HomeQuickActions(
    book: Book,
    readingEnabled: Boolean,
    dismissable: Boolean,
    serverActions: ServerActions,
    onPlay: () -> Unit,
    onHide: () -> Unit,
    onToggleFinished: () -> Unit,
    onResetProgress: () -> Unit,
    onMarkUnread: () -> Unit,
    onDismiss: () -> Unit,
    download: DownloadAction = DownloadAction.NONE,
    onDownload: () -> Unit = {},
) {
    val palette = Hearth.palette
    val sourceName = book.source.displayName
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(book.title) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                TextButton(onClick = onPlay) {
                    Text(if (readingEnabled && book.mediaType == AppMediaType.EBOOK) "Read" else "Listen")
                }
                if (dismissable) TextButton(onClick = onHide) { Text("Hide from Hearth") }
                QuickActionsHeader("Progress")
                if (serverActions is ServerActions.Unavailable) {
                    QuickActionsNote("${serverActions.reason} Progress changes are kept on this device until then.")
                }
                TextButton(onClick = onToggleFinished) { Text(if (book.isFinished) "Mark unfinished" else "Mark finished") }
                if (book.progress > 0f) TextButton(onClick = onResetProgress) { Text("Reset progress") }
                TextButton(onClick = onMarkUnread) { Text("Mark as unread") }
                if (download != DownloadAction.NONE) {
                    QuickActionsHeader("On $sourceName")
                    when (download) {
                        DownloadAction.AVAILABLE -> TextButton(onClick = onDownload) { Text("Download for offline") }
                        else -> QuickActionsNote("Downloading needs $sourceName. Try again once it's reachable.")
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Done") } },
    )
}

@Composable
private fun QuickActionsHeader(label: String) {
    Overline(
        label,
        color = Hearth.palette.textTertiary,
        modifier = Modifier.padding(top = Hearth.Spacing.S, start = Hearth.Spacing.M).semantics { heading() },
    )
}

@Composable
private fun QuickActionsNote(text: String) {
    Text(
        text,
        style = HearthText.Caption,
        color = Hearth.palette.textSecondary,
        modifier = Modifier.padding(horizontal = Hearth.Spacing.M, vertical = Hearth.Spacing.S),
    )
}

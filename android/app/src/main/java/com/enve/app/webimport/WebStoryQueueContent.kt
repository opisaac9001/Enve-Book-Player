package com.enve.app.webimport

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.enve.hearth.design.EmberButton
import com.enve.hearth.design.Hearth
import com.enve.hearth.design.HearthText
import com.enve.hearth.design.Overline
import com.enve.hearth.design.QuietButton
import com.enve.hearth.design.hearthUI

@Composable
internal fun WebStoryQueueContent(
    state: WebStoryQueueState,
    onAdd: (String) -> Unit,
    onStart: () -> Unit,
    onPause: () -> Unit,
    onRetry: () -> Unit,
    onRemove: (String) -> Unit,
    onClearFinished: () -> Unit,
) {
    val palette = Hearth.palette
    var links by rememberSaveable { mutableStateOf("") }
    ImportTextField(
        label = "Links",
        value = links,
        onValueChange = { links = it },
        placeholder = "Paste one or more web addresses",
        singleLine = false,
        minHeight = 120.dp,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, autoCorrectEnabled = false),
    )
    QuietButton(
        "Add to queue",
        onClick = {
            if (links.isNotBlank()) {
                onAdd(links)
                links = ""
            }
        },
        modifier = Modifier.fillMaxWidth(),
    )
    state.message?.let { Text(it, style = HearthText.Caption, color = palette.textSecondary) }

    if (state.running) {
        WorkingContent(
            title = state.current?.let { url -> state.items.firstOrNull { it.url == url }?.title ?: url } ?: "Importing",
            progress = state.progress,
            onCancel = null,
        )
        QuietButton("Pause", onClick = onPause, modifier = Modifier.fillMaxWidth())
    } else if (state.pending > 0) {
        EmberButton(
            if (state.done + state.failed > 0) "Resume · ${state.pending} left" else "Import ${state.pending} in order",
            onClick = onStart,
            modifier = Modifier.fillMaxWidth(),
        )
    }
    if (!state.running && state.failed > 0) {
        QuietButton("Retry ${state.failed} failed", onClick = onRetry, modifier = Modifier.fillMaxWidth())
    }

    if (state.items.isNotEmpty()) {
        ImportCard {
            Overline("${state.done} of ${state.items.size} imported")
            state.items.forEach { item ->
                QueueRow(item, active = item.url == state.current, canRemove = !state.running && item.status != WebStoryQueueItem.Status.DONE) {
                    onRemove(item.url)
                }
            }
        }
        if (!state.running && state.done > 0) {
            QuietButton("Clear finished", onClick = onClearFinished, modifier = Modifier.fillMaxWidth())
        }
    }
    Text(
        "Links are imported one at a time as whole stories and kept for this profile. Already imported or followed links are skipped. " +
            "Pausing keeps your place, and the queue resumes from the first unfinished link.",
        style = HearthText.Caption,
        color = palette.textSecondary,
    )
}

@Composable
private fun QueueRow(item: WebStoryQueueItem, active: Boolean, canRemove: Boolean, onRemove: () -> Unit) {
    val palette = Hearth.palette
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Hearth.Spacing.S)) {
        Column(Modifier.weight(1f)) {
            Text(
                item.title ?: item.url,
                style = hearthUI(14.sp, FontWeight.Medium),
                color = palette.text,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                when {
                    active -> "Importing"
                    item.status == WebStoryQueueItem.Status.DONE -> "Imported"
                    item.status == WebStoryQueueItem.Status.FAILED -> "Failed"
                    else -> "Waiting"
                },
                style = HearthText.Caption,
                color = if (item.status == WebStoryQueueItem.Status.DONE || active) palette.ember else palette.textSecondary,
            )
            item.error?.let { ImportErrorText(it) }
        }
        if (canRemove) QuietButton("Remove", onClick = onRemove)
    }
}

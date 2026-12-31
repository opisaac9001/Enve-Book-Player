package com.enve.hearth.detail

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.enve.core.data.model.Book
import com.enve.engine.delivery.RoomDeliveryFile
import com.enve.engine.delivery.RoomDeliveryOptions
import com.enve.engine.delivery.RoomDestination
import com.enve.engine.delivery.RoomRequest
import com.enve.engine.delivery.RoomRequestState
import com.enve.engine.delivery.RoomSendResult
import com.enve.engine.delivery.RoomSendStatus
import com.enve.hearth.design.Hearth
import com.enve.hearth.design.HearthText
import com.enve.hearth.design.Overline

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun RoomDeliverySheet(
    books: List<Book>,
    delivery: RoomDelivery,
    inboxOnly: Boolean = false,
    onDismiss: () -> Unit,
) {
    val palette = Hearth.palette
    val state by delivery.state.collectAsStateWithLifecycle()
    val keys = books.map(Book::uniqueKey)
    LaunchedEffect(keys) { delivery.open(books, inboxOnly) }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = palette.bgElevated,
        contentColor = palette.text,
    ) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).navigationBarsPadding()
                .padding(horizontal = Hearth.Spacing.XL).padding(bottom = Hearth.Spacing.XXL),
            verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.M),
        ) {
            Text(if (inboxOnly) "Reader deliveries" else "Send to reader", style = HearthText.BookTitle)
            val shown = state.takeIf { it.sourceKeys == keys } ?: RoomDeliveryUiState(sourceKeys = keys, loading = true)
            val options = shown.options
            when {
                shown.loadFailure != null -> {
                    Text(roomFailureMessage(shown.loadFailure), color = palette.statusError, style = HearthText.Body)
                    TextButton(onClick = delivery::refresh) { Text("Try again", color = palette.ember) }
                }
                inboxOnly -> RoomRequests(shown, delivery)
                options == null -> Text("Checking this library’s readers…", style = HearthText.Body, color = palette.textSecondary)
                else -> {
                    RoomSender(shown, options, books.size > 1, delivery)
                    HorizontalDivider(color = palette.hairline)
                    RoomRequests(shown, delivery)
                }
            }
            TextButton(onClick = onDismiss) { Text("Done", color = palette.ember) }
        }
    }
}

@Composable
private fun RoomSender(
    state: RoomDeliveryUiState,
    options: RoomDeliveryOptions,
    showTitles: Boolean,
    delivery: RoomDelivery,
) {
    val palette = Hearth.palette
    Overline("KOReader inbox")
    when {
        !options.canSend -> {
            Text("Your account can’t send to readers on this server.", style = HearthText.Body, color = palette.statusWarn)
            return
        }
        options.destinations.isEmpty() -> {
            Text(
                "No KOReader is paired with this Enve Library account. Pair one in Enve Library, then refresh.",
                style = HearthText.Body,
                color = palette.textSecondary,
            )
            return
        }
    }
    for (destination in options.destinations) {
        RoomDestinationRow(destination, destination.id == state.destinationId, !state.sending) {
            delivery.chooseDestination(destination.id)
        }
    }
    Text(
        "Enve Library lists these readers as paired KOReader inboxes. A file counts as delivered only after the reader confirms its download.",
        style = HearthText.Caption,
        color = palette.textSecondary,
    )
    Overline(if (showTitles) "Volumes" else "Files")
    if (options.files.isEmpty()) {
        Text("Nothing here is in a format this reader inbox accepts.", style = HearthText.Body, color = palette.textSecondary)
        return
    }
    for (file in options.files) {
        RoomFileRow(file, showTitles, file.id in state.selected, !state.sending) { delivery.toggle(file) }
    }
    if (state.overLimit) {
        Text("Choose ${options.itemLimit} or fewer at a time.", style = HearthText.Caption, color = palette.statusWarn)
    }
    val count = state.selectedFiles.size
    Button(
        onClick = delivery::send,
        enabled = state.canSend,
        colors = ButtonDefaults.buttonColors(
            containerColor = palette.ember,
            contentColor = palette.readableOnEmber,
            disabledContainerColor = palette.hairline,
            disabledContentColor = palette.textTertiary,
        ),
    ) {
        Text(
            when {
                state.sending -> "Sending…"
                count > 1 -> "Send $count files"
                else -> "Send"
            },
        )
    }
    Column(
        Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.XS),
    ) {
        state.sendFailure?.let { Text(roomSendFailureMessage(it), style = HearthText.Caption, color = palette.statusError) }
        for (result in state.results) RoomSendResultRow(result, showTitles || state.results.size > 1)
    }
}

@Composable
private fun RoomDestinationRow(destination: RoomDestination, selected: Boolean, enabled: Boolean, onSelect: () -> Unit) {
    val palette = Hearth.palette
    Row(
        Modifier.fillMaxWidth().selectable(selected = selected, enabled = enabled, role = Role.RadioButton, onClick = onSelect),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Hearth.Spacing.S),
    ) {
        RadioButton(
            selected = selected,
            onClick = null,
            colors = RadioButtonDefaults.colors(selectedColor = palette.ember, unselectedColor = palette.textSecondary),
        )
        Column(Modifier.weight(1f).padding(vertical = Hearth.Spacing.S)) {
            Text(destination.label, style = HearthText.Label, color = palette.text)
            if (destination.activeRequests > 0) {
                Text(
                    if (destination.activeRequests == 1) "1 request in progress" else "${destination.activeRequests} requests in progress",
                    style = HearthText.Caption,
                    color = palette.textSecondary,
                )
            }
        }
    }
}

@Composable
private fun RoomFileRow(file: RoomDeliveryFile, showTitle: Boolean, selected: Boolean, enabled: Boolean, onToggle: () -> Unit) {
    val palette = Hearth.palette
    Row(
        Modifier.fillMaxWidth().toggleable(value = selected, enabled = enabled, role = Role.Checkbox, onValueChange = { onToggle() }),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Hearth.Spacing.S),
    ) {
        Checkbox(
            checked = selected,
            onCheckedChange = null,
            colors = CheckboxDefaults.colors(
                checkedColor = palette.ember,
                uncheckedColor = palette.textSecondary,
                checkmarkColor = palette.readableOnEmber,
            ),
        )
        Column(Modifier.weight(1f).padding(vertical = Hearth.Spacing.S)) {
            Text(if (showTitle) file.title else file.filename ?: file.title, style = HearthText.Label, color = palette.text)
            Text(
                listOfNotNull(file.format.uppercase(), file.filename.takeIf { showTitle }).joinToString(" · "),
                style = HearthText.Caption,
                color = palette.textSecondary,
            )
        }
    }
}

@Composable
private fun RoomSendResultRow(result: RoomSendResult, showTitle: Boolean) {
    val palette = Hearth.palette
    val color = when (result.status) {
        RoomSendStatus.QUEUED, RoomSendStatus.DUPLICATE -> palette.textSecondary
        RoomSendStatus.REJECTED -> palette.statusError
        RoomSendStatus.UNCONFIRMED -> palette.statusWarn
    }
    val status = roomSendStatus(result)
    Text(if (showTitle) "${result.file.title}: $status" else status, style = HearthText.Caption, color = color)
}

@Composable
private fun RoomRequests(state: RoomDeliveryUiState, delivery: RoomDelivery) {
    val palette = Hearth.palette
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Overline("Requests", Modifier.weight(1f))
        TextButton(onClick = delivery::refresh, enabled = !state.loading && !state.sending) {
            Text(if (state.loading) "Refreshing…" else "Refresh", color = if (state.loading) palette.textTertiary else palette.ember)
        }
    }
    state.inboxFailure?.let { Text(roomFailureMessage(it), style = HearthText.Caption, color = palette.statusError) }
    state.actionFailure?.let { Text(roomFailureMessage(it), style = HearthText.Caption, color = palette.statusError) }
    val inbox = state.inbox ?: return
    if (inbox.requests.isEmpty()) {
        Text("Nothing has been sent from here yet.", style = HearthText.Body, color = palette.textSecondary)
        return
    }
    for (request in inbox.requests) {
        RoomRequestRow(
            request = request,
            busy = request.id in state.acting,
            onCancel = { delivery.cancel(request) },
            onRetry = { delivery.retry(request) },
        )
    }
    if (inbox.truncated) {
        Text("Showing the most recent requests.", style = HearthText.Caption, color = palette.textSecondary)
    }
}

@Composable
private fun RoomRequestRow(request: RoomRequest, busy: Boolean, onCancel: () -> Unit, onRetry: () -> Unit) {
    val palette = Hearth.palette
    val statusColor = when (request.state) {
        RoomRequestState.ACKNOWLEDGED -> palette.statusOK
        RoomRequestState.FAILED -> palette.statusError
        RoomRequestState.EXPIRED, RoomRequestState.CANCELLED -> palette.statusWarn
        RoomRequestState.PENDING, RoomRequestState.TRANSFERRING -> palette.textSecondary
    }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.XXS)) {
            Text(request.title ?: request.filename ?: "Request ${request.id}", style = HearthText.Label, color = palette.text)
            Text(
                listOfNotNull(request.destination, request.format.uppercase().takeIf(String::isNotEmpty)).joinToString(" · "),
                style = HearthText.Caption,
                color = palette.textSecondary,
            )
            Text(
                listOfNotNull(roomRequestStatus(request), roomReason(request.reason)).joinToString(" "),
                style = HearthText.Caption,
                color = statusColor,
            )
            if (!request.available && request.state != RoomRequestState.ACKNOWLEDGED) {
                Text("This file is no longer available on the server.", style = HearthText.Caption, color = palette.textSecondary)
            }
        }
        when {
            request.canCancel -> TextButton(onClick = onCancel, enabled = !busy) {
                Text(if (busy) "Cancelling…" else "Cancel", color = if (busy) palette.textTertiary else palette.statusError)
            }
            request.canRetry -> TextButton(onClick = onRetry, enabled = !busy) {
                Text(if (busy) "Retrying…" else "Retry", color = if (busy) palette.textTertiary else palette.ember)
            }
        }
    }
}

package com.enve.hearth.library

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.enve.engine.library.NarrationSearchFailure
import com.enve.engine.library.NarrationSearchHit
import com.enve.hearth.design.EmberButton
import com.enve.hearth.design.Hearth
import com.enve.hearth.design.HearthChip
import com.enve.hearth.design.HearthText
import com.enve.hearth.design.LocalMantelInset
import com.enve.hearth.design.Overline
import com.enve.hearth.design.QuietButton
import com.enve.hearth.shell.profileViewModel
import java.util.Locale

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun NarrationSearchScreen(onClose: () -> Unit, onPlaybackStarted: () -> Unit) {
    val vm: NarrationSearchViewModel = profileViewModel()
    val state by vm.state.collectAsStateWithLifecycle()
    val query by vm.query.collectAsStateWithLifecycle()
    val notice by vm.notice.collectAsStateWithLifecycle()
    val palette = Hearth.palette
    val keyboard = LocalSoftwareKeyboardController.current
    val selectedServers = state.servers.filter { it.connectionId in state.selected }
    val canSearch = query.trim().length >= NARRATION_QUERY_MIN && selectedServers.isNotEmpty()
    val submit = {
        if (canSearch) {
            keyboard?.hide()
            vm.submit()
        }
    }
    BackHandler(onBack = onClose)
    LazyColumn(
        Modifier.fillMaxSize().background(palette.bg).statusBarsPadding().navigationBarsPadding().imePadding()
            .testTag("narration-search-screen"),
        contentPadding = PaddingValues(Hearth.Spacing.XL),
        verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.L),
    ) {
        item {
            Column(verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.S)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Overline("Narration search", Modifier.weight(1f))
                    TextButton(onClose) { Text("Close", color = palette.textSecondary) }
                }
                Text("Find a spoken passage", style = HearthText.ScreenTitle, color = palette.text)
            }
        }
        item {
            Text(
                "Search what narrators say across your Enve Library accounts. Nothing is sent until you search.",
                style = HearthText.Body,
                color = palette.textSecondary,
            )
        }
        if (state.servers.isEmpty()) {
            item {
                Text("Connect an Enve Library server to search narration.", style = HearthText.Body, color = palette.text)
            }
            return@LazyColumn
        }
        item {
            Column(verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.S)) {
                if (state.servers.size > 1) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(Hearth.Spacing.S), verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.S)) {
                        state.servers.forEach { server ->
                            HearthChip(server.label, server.connectionId in state.selected, { vm.toggleServer(server.connectionId) })
                        }
                    }
                }
                Text(
                    if (selectedServers.isEmpty()) "Choose at least one server."
                    else "Your phrase is sent to ${selectedServers.joinToString(", ") { it.label }}.",
                    style = HearthText.Caption,
                    color = palette.textSecondary,
                    modifier = Modifier.testTag("narration-search-destinations"),
                )
            }
        }
        item {
            Column(verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.M)) {
                OutlinedTextField(
                    value = query,
                    onValueChange = vm::setQuery,
                    modifier = Modifier.fillMaxWidth().testTag("narration-search-field"),
                    label = { Text("Spoken words or phrase") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { submit() }),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedTextColor = palette.text, unfocusedTextColor = palette.text,
                        focusedBorderColor = palette.ember, unfocusedBorderColor = palette.hairline,
                        focusedLabelColor = palette.textSecondary, unfocusedLabelColor = palette.textSecondary,
                        cursorColor = palette.ember, focusedContainerColor = palette.bgSunken, unfocusedContainerColor = palette.bgSunken,
                    ),
                )
                if (canSearch) EmberButton("Search narration", submit, Modifier.testTag("narration-search-submit"))
            }
        }
        notice?.let { message ->
            item {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(message, style = HearthText.Body, color = palette.text, modifier = Modifier.weight(1f))
                    TextButton(vm::dismissNotice) { Text("Dismiss", color = palette.textSecondary) }
                }
            }
        }
        state.submitted?.let { phrase ->
            item { Overline("Results for “$phrase”") }
        }
        state.results.forEach { group ->
            item(key = "server:${group.server.connectionId}") {
                Text(
                    listOfNotNull(group.server.label, group.hits.size.takeIf { it > 0 }?.let { "$it found" }).joinToString(" · "),
                    style = HearthText.Label,
                    color = palette.text,
                )
            }
            items(group.hits, key = { "hit:${it.connectionId}:${it.id}" }) { hit ->
                NarrationHitRow(hit, opening = state.opening == hit, enabled = state.opening == null) {
                    vm.open(hit, onPlaybackStarted)
                }
            }
            item(key = "status:${group.server.connectionId}") {
                Column(verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.S)) {
                    when {
                        group.loading -> CircularProgressIndicator(color = palette.ember, modifier = Modifier.size(24.dp))
                        group.failure != null -> Text(narrationFailureMessage(group.failure, group.server.label), style = HearthText.Body, color = palette.textSecondary)
                        group.hits.isEmpty() && group.next == null -> Text("No spoken matches on ${group.server.label}.", style = HearthText.Body, color = palette.textSecondary)
                    }
                    if (!group.loading && group.next != null) {
                        QuietButton("More from ${group.server.label}", { vm.loadMore(group.server.connectionId) })
                    }
                }
            }
        }
        item { Spacer(Modifier.height(LocalMantelInset.current)) }
    }
}

@Composable
private fun NarrationHitRow(hit: NarrationSearchHit, opening: Boolean, enabled: Boolean, onOpen: () -> Unit) {
    val palette = Hearth.palette
    val shape = RoundedCornerShape(if (Hearth.eink.sharpCorners) 0.dp else Hearth.Radius.Inner)
    Column(
        Modifier.fillMaxWidth().clip(shape).background(palette.bgElevated)
            .clickable(enabled = enabled, role = Role.Button, onClickLabel = "Play from this passage", onClick = onOpen)
            .padding(Hearth.Spacing.L),
        verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.XS),
    ) {
        Text(hit.title, style = HearthText.BookTitle, color = palette.text, maxLines = 2, overflow = TextOverflow.Ellipsis)
        Text(
            "${narrationClock(hit.startMs)}–${narrationClock(hit.endMs)}",
            style = HearthText.Caption,
            color = palette.ember,
        )
        Text(hit.text, style = HearthText.Body, color = palette.textSecondary, maxLines = 4, overflow = TextOverflow.Ellipsis)
        if (opening) CircularProgressIndicator(color = palette.ember, modifier = Modifier.size(20.dp))
    }
}

internal fun narrationFailureMessage(failure: NarrationSearchFailure, server: String): String = when (failure) {
    NarrationSearchFailure.DENIED -> "Your account on $server isn't allowed to search narration."
    NarrationSearchFailure.UNSUPPORTED -> "$server doesn't support narration search yet."
    NarrationSearchFailure.INVALID -> "Enter 2 to 200 characters to search."
    NarrationSearchFailure.UNAVAILABLE -> "Couldn't reach $server. Check the connection and try again."
}

internal fun narrationClock(ms: Long): String {
    val total = ms.coerceAtLeast(0L) / 1000L
    val hours = total / 3600L
    val minutes = total % 3600L / 60L
    val seconds = total % 60L
    return if (hours > 0L) String.format(Locale.ROOT, "%d:%02d:%02d", hours, minutes, seconds)
    else String.format(Locale.ROOT, "%d:%02d", minutes, seconds)
}

package com.enve.hearth.player.history

import android.text.format.DateUtils
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.enve.engine.sessionhistory.ServerHistoryStatus
import com.enve.engine.sessionhistory.SessionHistoryEntry
import com.enve.engine.sessionhistory.SessionHistoryKind
import com.enve.hearth.design.Hearth
import com.enve.hearth.design.HearthText
import com.enve.hearth.design.Overline
import com.enve.hearth.player.fmtSec
import com.enve.hearth.shell.profileViewModel
import kotlin.math.abs

@Composable
fun PlayerSessionHistorySheet(
    onDismiss: () -> Unit,
    vm: SessionHistoryViewModel = profileViewModel(),
) {
    val history by vm.history.collectAsStateWithLifecycle()
    val palette = Hearth.palette
    LaunchedEffect(vm, history.bookKey) {
        if (history.bookKey != null) vm.refresh()
    }
    Row(
        Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Overline("Session history")
        if (history.server != ServerHistoryStatus.UNAVAILABLE) {
            val loading = history.server == ServerHistoryStatus.LOADING
            Box(
                Modifier.heightIn(min = 48.dp).clip(RoundedCornerShape(50))
                    .clickable(enabled = !loading, role = Role.Button, onClickLabel = "Refresh Audiobookshelf sessions", onClick = vm::refresh)
                    .padding(horizontal = Hearth.Spacing.M),
                contentAlignment = Alignment.Center,
            ) {
                Text("Refresh", style = HearthText.Caption, color = if (loading) palette.textTertiary else palette.ember)
            }
        }
    }
    serverStatusText(history.server)?.let { status ->
        Text(
            status,
            style = HearthText.Caption,
            color = palette.textSecondary,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        )
    }
    Spacer(Modifier.size(Hearth.Spacing.S))
    when {
        history.bookKey == null -> Text(
            "Start playing a book to see its session history.",
            style = HearthText.Body,
            color = palette.textSecondary,
        )
        history.entries.isEmpty() -> Text(
            "Jumps, skips, and pauses for this book will appear here.",
            style = HearthText.Body,
            color = palette.textSecondary,
        )
        else -> LazyColumn(Modifier.fillMaxWidth().heightIn(max = 460.dp)) {
            items(history.entries, key = { it.id }) { entry ->
                val start = entry.sessionStartMs?.takeIf {
                    entry.kind == SessionHistoryKind.SERVER_SESSION && abs(it - entry.positionMs) >= 2_000L
                }
                if (start != null) {
                    val beginning = entry.copy(positionMs = start)
                    SessionHistoryRow(beginning, "Session start") {
                        if (vm.jumpTo(beginning)) onDismiss()
                    }
                }
                SessionHistoryRow(entry, if (start != null) "Session end" else kindLabel(entry.kind)) {
                    if (vm.jumpTo(entry)) onDismiss()
                }
            }
        }
    }
}

@Composable
private fun SessionHistoryRow(entry: SessionHistoryEntry, label: String, onJump: () -> Unit) {
    val palette = Hearth.palette
    val context = LocalContext.current
    val position = fmtSec(entry.positionMs / 1000)
    val recordedAt = DateUtils.formatDateTime(
        context,
        entry.recordedAtMs,
        DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_ABBREV_MONTH,
    )
    val detail = when (entry.kind) {
        SessionHistoryKind.SERVER_SESSION -> listOfNotNull(
            entry.device,
            recordedAt,
        ).joinToString(" · ")
        else -> recordedAt
    }
    Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp)
            .clickable(role = Role.Button, onClickLabel = "Jump to $position", onClick = onJump)
            .padding(vertical = Hearth.Spacing.S),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Hearth.Spacing.M),
    ) {
        Text(position, style = HearthText.Label, color = palette.text)
        Column(Modifier.weight(1f)) {
            Text(label, style = HearthText.Label, color = palette.text)
            Text(detail, style = HearthText.Caption, color = palette.textSecondary)
        }
    }
}

private fun kindLabel(kind: SessionHistoryKind): String = when (kind) {
    SessionHistoryKind.SEEK -> "Before a jump"
    SessionHistoryKind.SKIP -> "Before a skip"
    SessionHistoryKind.PAUSE -> "Paused"
    SessionHistoryKind.SERVER_SESSION -> "Audiobookshelf session"
}

private fun serverStatusText(status: ServerHistoryStatus): String? = when (status) {
    ServerHistoryStatus.UNAVAILABLE -> null
    ServerHistoryStatus.LOADING -> "Checking Audiobookshelf for your other devices…"
    ServerHistoryStatus.LOADED -> "Includes Audiobookshelf sessions from your other devices."
    ServerHistoryStatus.OFFLINE -> "Audiobookshelf couldn't be reached. Showing history saved on this device."
}

package com.enve.hearth.player

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.enve.engine.clubs.ClubsFacade
import com.enve.engine.playback.ReadAloudLyricLine
import com.enve.hearth.clubs.clubLinksFor
import com.enve.hearth.design.Hearth
import com.enve.hearth.design.HearthText
import com.enve.hearth.design.HearthToggleRow
import com.enve.hearth.design.Overline
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

@Composable
internal fun PlayerClubStopsEffect(clubs: ClubsFacade?, vm: HearthPlayerViewModel, practice: PlayerPracticeState) {
    if (clubs == null) return
    val now by vm.nowPlaying.collectAsStateWithLifecycle()
    val account by clubs.account.collectAsStateWithLifecycle()
    val links by clubs.copyLinks.collectAsStateWithLifecycle()
    val playing = now ?: return
    val bookKey = playing.bookKey
    val linked = remember(links, bookKey) { clubLinksFor(bookKey, links) }
    val accountId = account?.id
    LaunchedEffect(clubs, bookKey, accountId, linked) {
        if (accountId == null || linked.isEmpty()) {
            practice.replaceClubStops(bookKey, emptyList())
            return@LaunchedEffect
        }
        val durationMs = vm.transport.first { it.hasMedia && it.durationMs > 0 && it.bookId == playing.bookId }.durationMs
        val stops = mutableListOf<StopPoint>()
        for (link in linked) {
            try {
                val club = clubs.club(link.clubID)
                if (club.current?.id != link.readID) continue
                val read = clubs.read(link.clubID, link.readID)
                val done = read.completions.filter { it.accountID == accountId }.mapTo(HashSet()) { it.checkpointID }
                stops += PlayerPracticePolicy.clubStops(link.clubID, club.name, link.readID, read.checkpoints, done, durationMs)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                return@LaunchedEffect
            }
        }
        practice.replaceClubStops(bookKey, stops)
    }
}

@Composable
internal fun PlayerStopsSheet(vm: HearthPlayerViewModel, practice: PlayerPracticeState, onDismiss: () -> Unit) {
    val now by vm.nowPlaying.collectAsStateWithLifecycle()
    val transport by vm.transport.collectAsStateWithLifecycle()
    val chapters by vm.chapters.collectAsStateWithLifecycle()
    val chapterIndex by vm.currentChapterIndex.collectAsStateWithLifecycle()
    val readAloud by vm.readAloud.collectAsStateWithLifecycle()
    val palette = Hearth.palette
    val bookKey = now?.bookKey ?: return
    val lines = remember(readAloud, bookKey) {
        if (readAloud.available && readAloud.bookKey == bookKey) PlayerPracticePolicy.reliableLines(readAloud.lines) else emptyList()
    }
    val chapter = chapters.getOrNull(chapterIndex)
    val chapterEndMs = chapter?.let { it.endTime * 1000L }?.takeIf { it > transport.positionMs }
    val stops = practice.stops

    Overline("Stop points")
    Spacer(Modifier.size(Hearth.Spacing.XS))
    Text(
        if (lines.isEmpty()) "Playback pauses when it reaches a stop point."
        else "Playback pauses when it reaches a stop point, after the sentence finishes.",
        style = HearthText.Caption,
        color = palette.textSecondary,
    )
    Spacer(Modifier.size(Hearth.Spacing.S))
    HearthToggleRow("Stop automatically", checked = practice.autoStop, onCheck = practice::enableAutoStop)
    Spacer(Modifier.size(Hearth.Spacing.S))
    StopActions(
        canAddHere = transport.hasMedia,
        chapterEndMs = chapterEndMs,
        onAddHere = {
            val at = transport.positionMs
            practice.addStop(at, stopLabel(lines, at, chapter?.title))
        },
        onAddChapterEnd = { end -> practice.addStop(end, "End of ${chapter?.title ?: "chapter"}") },
    )
    Spacer(Modifier.size(Hearth.Spacing.M))
    if (stops.isEmpty()) {
        Text(
            "Add your own stop, or link this copy to a book club to stop at its checkpoints.",
            style = HearthText.Body,
            color = palette.textSecondary,
        )
        return
    }
    LazyColumn(Modifier.fillMaxWidth().heightIn(max = 320.dp)) {
        items(stops, key = { it.id }) { stop ->
            StopRow(
                stop = stop,
                narration = PlayerPracticePolicy.lineAt(lines, stop.positionMs)?.text,
                passed = stop.id == practice.releasedStopId,
                onJump = {
                    practice.jumpTo(vm, stop.positionMs)
                    onDismiss()
                },
                onRemove = if (stop.checkpoint == null) ({ practice.removeStop(stop) }) else null,
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun StopActions(
    canAddHere: Boolean,
    chapterEndMs: Long?,
    onAddHere: () -> Unit,
    onAddChapterEnd: (Long) -> Unit,
) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(Hearth.Spacing.S), verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.XS)) {
        PracticeAction("Stop here", enabled = canAddHere, emphasized = true, onClickLabel = "Add a stop point at the current position", onClick = onAddHere)
        PracticeAction(
            "Stop at chapter end",
            enabled = chapterEndMs != null,
            onClickLabel = "Add a stop point at the end of this chapter",
        ) { chapterEndMs?.let(onAddChapterEnd) }
    }
}

@Composable
private fun StopRow(
    stop: StopPoint,
    narration: String?,
    passed: Boolean,
    onJump: () -> Unit,
    onRemove: (() -> Unit)?,
) {
    val palette = Hearth.palette
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(vertical = Hearth.Spacing.XS),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Hearth.Spacing.S),
    ) {
        Column(
            Modifier.weight(1f)
                .clickable(role = Role.Button, onClickLabel = "Play from this stop point", onClick = onJump)
                .padding(vertical = Hearth.Spacing.XS),
        ) {
            Text(
                listOfNotNull(if (stop.checkpoint != null) "Club checkpoint" else "Your stop", fmtSec(stop.positionMs / 1000), "passed".takeIf { passed })
                    .joinToString(" · "),
                style = HearthText.Caption,
                color = palette.textTertiary,
            )
            Text(stop.label, style = HearthText.Body, color = palette.text, maxLines = 2, overflow = TextOverflow.Ellipsis)
            narration?.takeIf { it != stop.label }?.let {
                Text(it, style = HearthText.Caption, color = palette.textSecondary, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
        onRemove?.let { remove ->
            PracticeAction("Remove", enabled = true, onClickLabel = "Remove stop point ${stop.label}", onClick = remove)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PlayerStopBanner(
    stop: StopPoint,
    narration: String?,
    clubs: ClubsFacade?,
    onContinue: () -> Unit,
    onDismiss: () -> Unit,
    onCompleted: () -> Unit,
) {
    val palette = Hearth.palette
    val scope = rememberCoroutineScope()
    var busy by remember(stop.id) { mutableStateOf(false) }
    var failed by remember(stop.id) { mutableStateOf(false) }
    val checkpoint = stop.checkpoint?.takeIf { clubs != null }
    BannerFrame {
        Overline(if (stop.checkpoint != null) "Club checkpoint reached" else "Stop point reached")
        Text(
            stop.label,
            style = HearthText.Label,
            color = palette.text,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        )
        narration?.takeIf { it != stop.label }?.let {
            Text(it, style = HearthText.Body, color = palette.textSecondary, maxLines = 3, overflow = TextOverflow.Ellipsis)
        }
        if (failed) Text("Couldn't reach the club. Try again.", style = HearthText.Caption, color = palette.textSecondary)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(Hearth.Spacing.S), verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.XS)) {
            PracticeAction("Keep listening", enabled = !busy, emphasized = checkpoint == null, onClickLabel = "Continue past this stop", onClick = onContinue)
            if (checkpoint != null && clubs != null) {
                PracticeAction(
                    if (busy) "Saving…" else "Mark checkpoint done",
                    enabled = !busy,
                    emphasized = true,
                    onClickLabel = "Mark this club checkpoint done",
                ) {
                    busy = true
                    failed = false
                    scope.launch {
                        try {
                            clubs.complete(checkpoint.clubId, checkpoint.readId, checkpoint.checkpointId)
                            onCompleted()
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            failed = true
                        } finally {
                            busy = false
                        }
                    }
                }
            }
            PracticeAction("Dismiss", enabled = !busy, onClickLabel = "Hide this notice and stay paused", onClick = onDismiss)
        }
    }
}

private fun stopLabel(lines: List<ReadAloudLyricLine>, positionMs: Long, chapterTitle: String?): String =
    PlayerPracticePolicy.lineAt(lines, positionMs)?.text?.trim()?.let { if (it.length > MAX_LABEL) it.take(MAX_LABEL).trimEnd() + "…" else it }
        ?: chapterTitle
        ?: "Stop at ${fmtSec(positionMs / 1000)}"

private const val MAX_LABEL = 80

package com.enve.hearth.player

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.enve.engine.playback.ReadAloudLyricLine
import com.enve.hearth.design.Hearth
import com.enve.hearth.design.HearthChip
import com.enve.hearth.design.HearthText
import com.enve.hearth.design.HearthToggleRow
import com.enve.hearth.design.Overline

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PlayerPracticeSheet(vm: HearthPlayerViewModel, practice: PlayerPracticeState) {
    val transport by vm.transport.collectAsStateWithLifecycle()
    val now by vm.nowPlaying.collectAsStateWithLifecycle()
    val readAloud by vm.readAloud.collectAsStateWithLifecycle()
    val palette = Hearth.palette
    val bookKey = now?.bookKey ?: return
    val loop = practice.loop
    val lines = remember(readAloud, bookKey) {
        if (readAloud.available && readAloud.bookKey == bookKey) PlayerPracticePolicy.reliableLines(readAloud.lines) else emptyList()
    }
    val draft = loop ?: PlayerPracticePolicy.begin(bookKey, transport.positionMs, transport.speed)
    val ribbonMs = practice.browse?.takeIf { it.bookKey == bookKey }?.positionMs
    val markAt = ribbonMs ?: transport.positionMs
    val markLabel = ribbonMs?.let { "Mark ${fmtSec(it / 1000)}" } ?: "Mark here"

    Overline("Practice loop")
    Spacer(Modifier.size(Hearth.Spacing.XS))
    Text(
        if (loop?.running == true) "Replaying ${fmtSec(loop.startMs!! / 1000)} – ${fmtSec(loop.endMs!! / 1000)}"
        else "Mark a start and end, then replay that span.",
        style = HearthText.Caption,
        color = palette.textSecondary,
    )
    Spacer(Modifier.size(Hearth.Spacing.M))
    LoopEdgeRow(
        label = "Start",
        timeMs = loop?.startMs,
        narration = loop?.startMs?.let { PlayerPracticePolicy.lineAt(lines, it)?.text },
        markLabel = markLabel,
        markEnabled = true,
        onMark = { practice.loop = PlayerPracticePolicy.mark(draft, LoopEdge.START, markAt, transport.durationMs) },
        onNudge = { delta -> loop?.let { practice.loop = PlayerPracticePolicy.nudge(it, LoopEdge.START, delta, transport.durationMs) } },
    )
    LoopEdgeRow(
        label = "End",
        timeMs = loop?.endMs,
        narration = loop?.endMs?.let { PlayerPracticePolicy.lineAt(lines, it - 1)?.text },
        markLabel = markLabel,
        markEnabled = loop?.startMs?.let { markAt - it >= PlayerPracticePolicy.MIN_LOOP_MS } == true,
        onMark = { loop?.let { practice.loop = PlayerPracticePolicy.mark(it, LoopEdge.END, markAt, transport.durationMs) } },
        onNudge = { delta -> loop?.let { practice.loop = PlayerPracticePolicy.nudge(it, LoopEdge.END, delta, transport.durationMs) } },
    )
    Spacer(Modifier.size(Hearth.Spacing.M))
    Overline("Practice rate")
    Spacer(Modifier.size(Hearth.Spacing.S))
    FlowRow(horizontalArrangement = Arrangement.spacedBy(Hearth.Spacing.S), verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.S)) {
        val speeds = (PlayerPracticePolicy.practiceSpeeds + draft.returnSpeed).distinct().sorted()
        speeds.forEach { speed ->
            HearthChip(
                speedLabel(speed),
                selected = kotlin.math.abs(draft.speed - speed) < 0.01f,
                onClick = {
                    if (loop == null) practice.loop = draft.copy(speed = speed) else practice.setLoopSpeed(vm, speed)
                },
            )
        }
    }
    if (lines.isNotEmpty()) {
        Spacer(Modifier.size(Hearth.Spacing.M))
        Overline("Choose sentences")
        Text("Tap where the loop starts, then where it ends.", style = HearthText.Caption, color = palette.textTertiary)
        Spacer(Modifier.size(Hearth.Spacing.XS))
        PracticeLineList(
            lines = lines,
            positionMs = transport.positionMs,
            loop = loop,
            onSelect = { line -> practice.loop = PlayerPracticePolicy.selectLine(draft, line) },
        )
    }
    Spacer(Modifier.size(Hearth.Spacing.L))
    Row(horizontalArrangement = Arrangement.spacedBy(Hearth.Spacing.S)) {
        PracticeAction(
            label = if (loop?.running == true) "Restart loop" else "Play loop",
            enabled = loop?.ready == true,
            emphasized = true,
            onClick = { practice.startLoop(vm) },
        )
        if (loop != null) {
            PracticeAction(
                label = "Exit to ${fmtSec(loop.returnPositionMs / 1000)}",
                enabled = true,
                onClick = { practice.exitLoop(vm) },
            )
        }
    }
}

@Composable
private fun LoopEdgeRow(
    label: String,
    timeMs: Long?,
    narration: String?,
    markLabel: String,
    markEnabled: Boolean,
    onMark: () -> Unit,
    onNudge: (Long) -> Unit,
) {
    val palette = Hearth.palette
    Row(
        Modifier.fillMaxWidth().padding(vertical = Hearth.Spacing.XS),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Hearth.Spacing.S),
    ) {
        Column(Modifier.weight(1f)) {
            Text(label, style = HearthText.Label, color = palette.text)
            Text(timeMs?.let { fmtSec(it / 1000) } ?: "Not set", style = HearthText.Caption, color = palette.textSecondary)
            narration?.let { Text(it, style = HearthText.Caption, color = palette.textTertiary, maxLines = 1, overflow = TextOverflow.Ellipsis) }
        }
        PracticeAction("−1s", enabled = timeMs != null, onClickLabel = "Move ${label.lowercase()} back one second") { onNudge(-1_000L) }
        PracticeAction("+1s", enabled = timeMs != null, onClickLabel = "Move ${label.lowercase()} forward one second") { onNudge(1_000L) }
        PracticeAction(markLabel, enabled = markEnabled, onClickLabel = "Set ${label.lowercase()} at the marked position", onClick = onMark)
    }
}

@Composable
private fun PracticeLineList(
    lines: List<ReadAloudLyricLine>,
    positionMs: Long,
    loop: PracticeLoop?,
    onSelect: (ReadAloudLyricLine) -> Unit,
) {
    val palette = Hearth.palette
    val currentIndex = remember(lines, positionMs) { lines.indexOfLast { it.startMs <= positionMs }.coerceAtLeast(0) }
    val listState = rememberLazyListState(initialFirstVisibleItemIndex = (currentIndex - 2).coerceAtLeast(0))
    LazyColumn(Modifier.fillMaxWidth().heightIn(max = 240.dp), state = listState) {
        items(lines, key = { it.id }) { line ->
            val start = loop?.startMs
            val end = loop?.endMs
            val inLoop = start != null && line.startMs >= start && (end == null && line.startMs == start || end != null && line.endMs <= end)
            val nextIsEnd = start != null && end == null && line.endMs - start >= PlayerPracticePolicy.MIN_LOOP_MS
            Row(
                Modifier.fillMaxWidth().heightIn(min = 48.dp)
                    .then(
                        when {
                            !inLoop -> Modifier
                            Hearth.eink.active -> Modifier.border(1.dp, palette.ember)
                            else -> Modifier.background(palette.ember.copy(alpha = 0.14f))
                        },
                    )
                    .semantics { stateDescription = if (inLoop) "In practice loop" else "" }
                    .clickable(role = Role.Button, onClickLabel = if (nextIsEnd) "End loop here" else "Start loop here") { onSelect(line) }
                    .padding(horizontal = Hearth.Spacing.S, vertical = Hearth.Spacing.S),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(Hearth.Spacing.S),
            ) {
                Text(
                    line.text,
                    style = HearthText.Body,
                    color = if (inLoop) palette.text else palette.textSecondary,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Text(fmtSec(line.startMs / 1000), style = HearthText.Caption, color = palette.textTertiary)
            }
        }
    }
}

@Composable
internal fun PlayerRecoverySheet(vm: HearthPlayerViewModel, practice: PlayerPracticeState, onDismiss: () -> Unit) {
    val now by vm.nowPlaying.collectAsStateWithLifecycle()
    val bookmarks by vm.bookmarks.collectAsStateWithLifecycle()
    val readAloud by vm.readAloud.collectAsStateWithLifecycle()
    val palette = Hearth.palette
    val recovery = practice.recovery?.takeIf { it.bookKey == now?.bookKey }
    if (recovery == null) {
        Overline("Back on track")
        Spacer(Modifier.size(Hearth.Spacing.S))
        Text("Playback is where you left it.", style = HearthText.Body, color = palette.textSecondary)
        return
    }
    val previewing = practice.previewMs
    val resume: (Long) -> Unit = { target -> practice.resumeAt(vm, target); onDismiss() }
    val lines = remember(readAloud, recovery.bookKey) {
        if (readAloud.available && readAloud.bookKey == recovery.bookKey) PlayerPracticePolicy.reliableLines(readAloud.lines) else emptyList()
    }
    val choices = remember(recovery, lines, bookmarks) { PlayerPracticePolicy.recoveryChoices(recovery, lines, bookmarks) }
    when (recovery) {
        is PlayerRecovery.SleepStop -> {
            Overline("Sleep timer stopped")
            Spacer(Modifier.size(Hearth.Spacing.XS))
            Text("Preview a spot, then resume where it sounds familiar.", style = HearthText.Caption, color = palette.textSecondary)
        }
        is PlayerRecovery.LongBreak -> {
            val recap = remember(lines, recovery) { PlayerPracticePolicy.recap(lines, recovery.stoppedMs) }
            Overline("Pick up the thread")
            Spacer(Modifier.size(Hearth.Spacing.XS))
            Text(
                "Away ${awayLabel(recovery.awayMs)} · stopped at ${fmtSec(recovery.stoppedMs / 1000)}",
                style = HearthText.Caption,
                color = palette.textSecondary,
            )
            if (recap.isNotEmpty()) {
                Spacer(Modifier.size(Hearth.Spacing.M))
                Text(
                    recap.joinToString(" ") { it.text },
                    style = HearthText.Body,
                    color = palette.text,
                    maxLines = 6,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
    Spacer(Modifier.size(Hearth.Spacing.M))
    choices.forEach { choice ->
        RecoveryCandidate(choice.label, choice.detail, choice.positionMs, previewing, { practice.previewMs = it }, resume)
    }
    if (previewing != null) {
        Text(
            "Previewing ${fmtSec(previewing / 1000)}. Your place stays at ${fmtSec(recovery.stoppedMs / 1000)} unless you resume.",
            style = HearthText.Caption,
            color = palette.textSecondary,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        )
    }
    Spacer(Modifier.size(Hearth.Spacing.M))
    PracticeAction("Dismiss", enabled = previewing == null) {
        practice.recovery = null
        onDismiss()
    }
}

@Composable
private fun RecoveryCandidate(
    label: String,
    detail: String?,
    positionMs: Long,
    previewingMs: Long?,
    onPreview: (Long) -> Unit,
    onResume: (Long) -> Unit,
) {
    val palette = Hearth.palette
    val thisPreviewing = previewingMs == positionMs
    Row(
        Modifier.fillMaxWidth().padding(vertical = Hearth.Spacing.XS),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Hearth.Spacing.S),
    ) {
        Column(Modifier.weight(1f)) {
            Text(label, style = HearthText.Label, color = palette.text)
            Text(
                listOfNotNull(detail?.takeIf { it.isNotBlank() }, fmtSec(positionMs / 1000)).joinToString(" · "),
                style = HearthText.Caption,
                color = palette.textSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        PracticeAction(
            if (thisPreviewing) "Previewing" else "Preview",
            enabled = previewingMs == null,
            onClickLabel = "Preview ${label.lowercase()} for ${PlayerPracticePolicy.PREVIEW_MS / 1000} seconds",
        ) { onPreview(positionMs) }
        PracticeAction(
            if (thisPreviewing) "Resume here" else "Resume",
            enabled = previewingMs == null || thisPreviewing,
            emphasized = true,
            onClickLabel = "Resume from ${label.lowercase()}",
        ) {
            onResume(positionMs)
        }
    }
}

@Composable
internal fun PlayerPracticeBanner(
    practice: PlayerPracticeState,
    bookKey: String?,
    onOpenPractice: () -> Unit,
    onOpenRecovery: () -> Unit,
    onStory: ((Long) -> Unit)? = null,
    onExitLoop: () -> Unit,
) {
    val loop = practice.loop?.takeIf { it.bookKey == bookKey }
    val recovery = practice.recovery?.takeIf { it.bookKey == bookKey }
    val palette = Hearth.palette
    val eink = Hearth.eink
    val shape = RoundedCornerShape(if (eink.sharpCorners) 4.dp else Hearth.Radius.Inner)
    val message = when {
        loop?.running == true -> "Looping ${fmtSec(loop.startMs!! / 1000)} – ${fmtSec(loop.endMs!! / 1000)} at ${speedLabel(loop.speed)}"
        loop != null -> "Practice · start ${loop.startMs?.let { fmtSec(it / 1000) } ?: "not set"} · end ${loop.endMs?.let { fmtSec(it / 1000) } ?: "not set"}"
        recovery is PlayerRecovery.SleepStop -> "Sleep timer stopped at ${fmtSec(recovery.stoppedMs / 1000)}"
        recovery is PlayerRecovery.LongBreak -> "Welcome back · stopped at ${fmtSec(recovery.stoppedMs / 1000)}"
        else -> return
    }
    Row(
        Modifier.fillMaxWidth().widthIn(max = 560.dp)
            .clip(shape)
            .background(palette.bgElevated)
            .border(1.dp, if (eink.active) palette.ember else palette.hairline, shape)
            .padding(start = Hearth.Spacing.M, end = Hearth.Spacing.XS),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Hearth.Spacing.XS),
    ) {
        Text(
            message,
            style = HearthText.Caption,
            color = palette.text,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f).padding(vertical = Hearth.Spacing.S),
        )
        if (loop != null) {
            PracticeAction("Edit", enabled = true, onClickLabel = "Edit practice loop", onClick = onOpenPractice)
            PracticeAction("Exit", enabled = true, emphasized = true, onClickLabel = "Exit practice loop", onClick = onExitLoop)
        } else {
            if (onStory != null && recovery is PlayerRecovery.LongBreak && recovery.awayMs >= 72 * 3_600_000L) {
                PracticeAction("Recap", enabled = true, onClickLabel = "Where was I?") { onStory(recovery.stoppedMs) }
            }
            PracticeAction("Review", enabled = true, emphasized = true, onClickLabel = "Review where you stopped", onClick = onOpenRecovery)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PlayerReturnBanner(
    choices: ReturnChoices,
    heldDetail: String?,
    liveDetail: String?,
    onBack: () -> Unit,
    onKeep: () -> Unit,
) {
    val palette = Hearth.palette
    BannerFrame {
        Text(
            if (choices.liveMs > choices.heldMs) "Narration has moved on from where you left" else "You're behind where you left",
            style = HearthText.Label,
            color = palette.text,
        )
        DestinationLine("Where you left", choices.heldMs, heldDetail)
        DestinationLine("Audio now", choices.liveMs, liveDetail)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(Hearth.Spacing.S), verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.XS)) {
            PracticeAction(
                "Back to where I left",
                enabled = true,
                emphasized = true,
                onClickLabel = "Return to ${fmtSec(choices.heldMs / 1000)}",
                onClick = onBack,
            )
            PracticeAction(
                "Keep listening here",
                enabled = true,
                onClickLabel = "Stay at ${fmtSec(choices.liveMs / 1000)} and forget the earlier place",
                onClick = onKeep,
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PlayerBrowseCard(
    browseMs: Long,
    chapterTitle: String?,
    narration: String?,
    liveMs: Long,
    playing: Boolean,
    onJump: () -> Unit,
    onFollow: () -> Unit,
) {
    val palette = Hearth.palette
    BannerFrame {
        Overline(if (playing) "Previewing · audio keeps playing" else "Previewing")
        Text(
            listOfNotNull(fmtSec(browseMs / 1000), chapterTitle).joinToString(" · "),
            style = HearthText.Label,
            color = palette.text,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        narration?.let {
            Text(it, style = HearthText.Body, color = palette.textSecondary, maxLines = 3, overflow = TextOverflow.Ellipsis)
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(Hearth.Spacing.S), verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.XS)) {
            PracticeAction("Jump here", enabled = true, emphasized = true, onClickLabel = "Play from ${fmtSec(browseMs / 1000)}", onClick = onJump)
            PracticeAction(
                "Follow audio · ${fmtSec(liveMs / 1000)}",
                enabled = true,
                onClickLabel = "Return the timeline to the narration",
                onClick = onFollow,
            )
        }
    }
}

@Composable
internal fun PlayerLandmarksSheet(vm: HearthPlayerViewModel, practice: PlayerPracticeState, onDismiss: () -> Unit) {
    val now by vm.nowPlaying.collectAsStateWithLifecycle()
    val bookmarks by vm.bookmarks.collectAsStateWithLifecycle()
    val clips by vm.clips.collectAsStateWithLifecycle()
    val clipBookKey by vm.clipBookKey.collectAsStateWithLifecycle()
    val transport by vm.transport.collectAsStateWithLifecycle()
    val readAloud by vm.readAloud.collectAsStateWithLifecycle()
    val palette = Hearth.palette
    val hidden = practice.hiddenLandmarks
    val stops = practice.stops.takeIf { practice.bookKey == now?.bookKey }.orEmpty()
    val landmarks = remember(now?.bookKey, bookmarks, clips, clipBookKey, practice.sleepStarts, stops) {
        PlayerTimelinePolicy.landmarks(now?.bookKey, bookmarks, clips, clipBookKey, practice.sleepStarts, stops)
    }
    val lines = remember(readAloud, now?.bookKey) {
        if (readAloud.available && readAloud.bookKey == now?.bookKey) PlayerPracticePolicy.reliableLines(readAloud.lines) else emptyList()
    }
    val duration = transport.durationMs.coerceAtLeast(1L)
    val collapsed = remember(landmarks, hidden, duration) {
        PlayerTimelinePolicy.visible(
            landmarks,
            hidden,
            0L,
            duration,
            (duration * PlayerTimelinePolicy.LANDMARK_MIN_GAP_FRACTION).toLong(),
        ).collapsed
    }
    Overline("Timeline landmarks")
    Spacer(Modifier.size(Hearth.Spacing.XS))
    Text("Choose what appears on the chapter ribbon.", style = HearthText.Caption, color = palette.textSecondary)
    Spacer(Modifier.size(Hearth.Spacing.S))
    LandmarkKind.entries.forEach { kind ->
        HearthToggleRow("${kind.label} · ${landmarks.count { it.kind == kind }}", checked = kind !in hidden) { show ->
            practice.hiddenLandmarks = if (show) hidden - kind else hidden + kind
        }
    }
    if (collapsed.isNotEmpty()) {
        Spacer(Modifier.size(Hearth.Spacing.XS))
        Text(
            "Too crowded on the full-book ribbon, so ${collapsed.joinToString { it.label.lowercase() }} stay hidden there. Switch to Chapter to see them.",
            style = HearthText.Caption,
            color = palette.textTertiary,
        )
    }
    Spacer(Modifier.size(Hearth.Spacing.M))
    val shown = landmarks.filter { it.kind !in hidden }
    if (shown.isEmpty()) {
        Text(
            "Stop points, bookmarks, notes, clips and sleep timer starts appear here and on the ribbon.",
            style = HearthText.Body,
            color = palette.textSecondary,
        )
        return
    }
    LazyColumn(Modifier.fillMaxWidth().heightIn(max = 320.dp)) {
        items(shown, key = { "${it.kind.name}-${it.id}" }) { mark ->
            Row(
                Modifier.fillMaxWidth().heightIn(min = 48.dp)
                    .clickable(role = Role.Button, onClickLabel = "Play from ${mark.kind.singular.lowercase()}") {
                        practice.jumpTo(vm, mark.startMs)
                        onDismiss()
                    }
                    .padding(vertical = Hearth.Spacing.S),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(Hearth.Spacing.S),
            ) {
                Column(Modifier.weight(1f)) {
                    Text(mark.kind.singular, style = HearthText.Caption, color = palette.textTertiary)
                    Text(mark.label, style = HearthText.Body, color = palette.text, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    PlayerPracticePolicy.lineAt(lines, mark.startMs)?.text?.takeIf { it != mark.label }?.let {
                        Text(it, style = HearthText.Caption, color = palette.textSecondary, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                }
                Text(
                    if (mark.endMs > mark.startMs) "${fmtSec(mark.startMs / 1000)} – ${fmtSec(mark.endMs / 1000)}" else fmtSec(mark.startMs / 1000),
                    style = HearthText.Caption,
                    color = palette.textSecondary,
                )
            }
        }
    }
}

@Composable
private fun DestinationLine(label: String, positionMs: Long, detail: String?) {
    val palette = Hearth.palette
    Text(
        listOfNotNull(label, fmtSec(positionMs / 1000), detail).joinToString(" · "),
        style = HearthText.Caption,
        color = palette.textSecondary,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
}

@Composable
internal fun BannerFrame(content: @Composable () -> Unit) {
    val palette = Hearth.palette
    val eink = Hearth.eink
    val shape = RoundedCornerShape(if (eink.sharpCorners) 4.dp else Hearth.Radius.Inner)
    Column(
        Modifier.fillMaxWidth().widthIn(max = 560.dp)
            .clip(shape)
            .background(palette.bgElevated)
            .border(1.dp, if (eink.active) palette.ember else palette.hairline, shape)
            .padding(horizontal = Hearth.Spacing.M, vertical = Hearth.Spacing.S),
        verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.XS),
    ) {
        content()
    }
}

@Composable
internal fun PracticeAction(
    label: String,
    enabled: Boolean,
    emphasized: Boolean = false,
    onClickLabel: String? = null,
    onClick: () -> Unit,
) {
    val palette = Hearth.palette
    val eink = Hearth.eink
    val shape = if (eink.sharpCorners) RoundedCornerShape(4.dp) else RoundedCornerShape(50)
    val filled = emphasized && enabled && !eink.active
    Box(
        Modifier
            .heightIn(min = 48.dp)
            .clip(shape)
            .then(if (filled) Modifier.background(palette.ember) else Modifier)
            .then(if (!filled) Modifier.border(1.dp, if (emphasized && enabled) palette.ember else palette.hairline, shape) else Modifier)
            .clickable(enabled = enabled, role = Role.Button, onClickLabel = onClickLabel, onClick = onClick)
            .padding(horizontal = Hearth.Spacing.M),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label,
            style = HearthText.Caption.copy(fontWeight = if (emphasized) FontWeight.SemiBold else FontWeight.Medium),
            color = when {
                !enabled -> palette.textTertiary
                filled -> palette.readableOnEmber
                emphasized -> palette.ember
                else -> palette.text
            },
            maxLines = 1,
        )
    }
}

private fun awayLabel(ms: Long): String {
    val minutes = ms / 60_000
    val hours = minutes / 60
    return when {
        hours >= 24 -> "${hours / 24}d ${hours % 24}h"
        hours > 0 -> "${hours}h ${minutes % 60}m"
        else -> "${minutes}m"
    }
}

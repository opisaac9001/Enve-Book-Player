package com.enve.app.ui.screens.reader

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.enve.app.data.reader.ReaderPlace
import com.enve.hearth.design.Hearth
import com.enve.hearth.design.HearthText
import kotlin.math.abs

@Composable
internal fun HearthLinkedReadAlongPanel(
    status: String,
    playing: Boolean,
    following: Boolean,
    finding: Boolean,
    retryable: Boolean,
    currentChapter: String,
    liveChapter: String,
    heldPlace: ReaderPlace?,
    pendingJump: LinkedJump?,
    handoff: LinkedHandoffPreview?,
    livePositionMs: Long,
    onTogglePlayback: () -> Unit,
    onFollow: () -> Unit,
    onListenHere: () -> Unit,
    onReturnToHeld: () -> Unit,
    onConfirmJump: (LinkedJump) -> Unit,
    onDismissJump: () -> Unit,
    onConfirmHandoff: () -> Unit,
    onDismissHandoff: () -> Unit,
    onRetry: () -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = Hearth.palette
    Column(
        modifier.padding(horizontal = Hearth.Spacing.M).fillMaxWidth()
            .background(palette.bgElevated, RoundedCornerShape(if (Hearth.eink.sharpCorners) 0.dp else Hearth.Radius.Card))
            .padding(Hearth.Spacing.S),
        verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.XS),
    ) {
        Text(status, color = palette.textSecondary, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
        when {
            pendingJump != null -> JumpPreview(
                destination = LinkedPlaceRouting.destination(pendingJump, heldPlace, liveChapter),
                onConfirm = { onConfirmJump(pendingJump) },
                onDismiss = onDismissJump,
            )
            handoff != null -> {
                LiveNarrationMarker(liveChapter, livePositionMs)
                HandoffPreview(handoff, livePositionMs, onConfirm = onConfirmHandoff, onDismiss = onDismissHandoff)
            }
            !following -> {
                LiveNarrationMarker(liveChapter, livePositionMs)
                val live = LinkedPlaceRouting.destination(LinkedJump.LIVE_AUDIO, heldPlace, liveChapter)
                DestinationAction("Catch up to audio", "${live.edition} · ${live.chapter}", enabled = !finding, onClick = onFollow)
                if (heldPlace != null) {
                    val held = LinkedPlaceRouting.destination(LinkedJump.HELD_PLACE, heldPlace, liveChapter)
                    DestinationAction("Back to where I left", "${held.edition} · ${held.chapter}", enabled = !finding, onClick = onReturnToHeld)
                }
                DestinationAction(
                    title = "Play here",
                    detail = listOf("Find this passage in the narration",currentChapter.trim()).filter(String::isNotEmpty).joinToString(" · "),
                    enabled = !finding,
                    onClick = onListenHere,
                )
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onTogglePlayback) {
                Icon(if (playing) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                    contentDescription = if (playing) "Pause audiobook" else "Play audiobook", tint = palette.text)
            }
            Row(
                Modifier.weight(1f).horizontalScroll(rememberScrollState()),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(Hearth.Spacing.XS),
            ) {
                if (following) {
                    Text("Following audiobook", style = HearthText.Label, color = palette.text, modifier = Modifier.padding(horizontal = Hearth.Spacing.S))
                }
                if (retryable) {
                    TextButton(onClick = onRetry) {
                        Text("Try again", color = palette.ember)
                    }
                }
            }
            IconButton(onClick = onClose) {
                Icon(Icons.Outlined.Close, contentDescription = "Stop following audiobook", tint = palette.text)
            }
        }
    }
}

@Composable
private fun LiveNarrationMarker(liveChapter: String, positionMs: Long) {
    val palette = Hearth.palette
    val eink = Hearth.eink
    val still = eink.suppressAnimations || Hearth.reduceMotion
    val at = LinkedAudioHandoff.timestamp(positionMs, seconds = !eink.suppressAnimations)
    val pulse = if (still) 1f else {
        val transition = rememberInfiniteTransition(label = "liveNarration")
        val value by transition.animateFloat(
            initialValue = 1f,
            targetValue = 0.35f,
            animationSpec = infiniteRepeatable(tween(LIVE_PULSE_MS), RepeatMode.Reverse),
            label = "livePulse",
        )
        value
    }
    val label = if (liveChapter.isBlank()) "Narration at $at" else "Narration at $at · last heard in ${liveChapter.trim()}"
    Row(
        Modifier.clearAndSetSemantics { contentDescription = label },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Hearth.Spacing.S),
    ) {
        Box(
            Modifier.size(10.dp).alpha(pulse)
                .then(
                    if (eink.monochrome) Modifier.border(2.dp, palette.text, CircleShape)
                    else Modifier.background(palette.ember, CircleShape),
                ),
        )
        Text(label, style = HearthText.Caption, color = palette.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun DestinationAction(title: String, detail: String, enabled: Boolean, onClick: () -> Unit) {
    val palette = Hearth.palette
    Column(
        Modifier.fillMaxWidth()
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .heightIn(min = 48.dp)
            .alpha(if (enabled) 1f else DISABLED_ALPHA)
            .padding(horizontal = Hearth.Spacing.S, vertical = Hearth.Spacing.XS),
        verticalArrangement = Arrangement.Center,
    ) {
        Text(title, style = HearthText.Label, color = palette.text)
        Text(detail, style = HearthText.Caption, color = palette.textSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun JumpPreview(destination: LinkedDestination, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    val palette = Hearth.palette
    val confirmFocus = remember { FocusRequester() }
    LaunchedEffect(destination) { confirmFocus.requestFocus() }
    Column(
        Modifier.fillMaxWidth()
            .border(1.dp, palette.hairline, RoundedCornerShape(if (Hearth.eink.sharpCorners) 0.dp else Hearth.Radius.Bar))
            .padding(Hearth.Spacing.S)
            .semantics { liveRegion = LiveRegionMode.Assertive },
    ) {
        Text("Jump to ${destination.chapter}?", style = HearthText.Label, color = palette.text)
        Text(destination.edition, style = HearthText.Caption, color = palette.textSecondary)
        Text("Press A to jump or B to stay.", style = HearthText.Caption, color = palette.textSecondary)
        Row(horizontalArrangement = Arrangement.spacedBy(Hearth.Spacing.XS)) {
            TextButton(onClick = onConfirm, modifier = Modifier.focusRequester(confirmFocus)) {
                Text("Jump", color = if (Hearth.eink.monochrome) palette.text else palette.ember)
            }
            TextButton(onClick = onDismiss) {
                Text("Stay here", color = palette.text)
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun HandoffPreview(preview: LinkedHandoffPreview, livePositionMs: Long, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    val palette = Hearth.palette
    val eink = Hearth.eink
    val confirmFocus = remember { FocusRequester() }
    LaunchedEffect(preview) { confirmFocus.requestFocus() }
    val from = remember(preview) { livePositionMs }
    val target = LinkedAudioHandoff.timestamp(preview.positionMs)
    val distance = LinkedAudioHandoff.timestamp(abs(preview.positionMs - from))
    val direction = if (preview.positionMs < from) "$distance back from the narration" else "$distance ahead of the narration"
    Column(
        Modifier.fillMaxWidth()
            .border(1.dp, palette.hairline, RoundedCornerShape(if (eink.sharpCorners) 0.dp else Hearth.Radius.Bar))
            .padding(Hearth.Spacing.S)
            .semantics { liveRegion = LiveRegionMode.Polite },
        verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.XS),
    ) {
        Text(
            if (preview.chapterStart) "Start ${preview.chapter} at $target?" else "Play from $target?",
            style = HearthText.Label,
            color = palette.text,
        )
        if (preview.chapterStart) {
            Text("No exact narration match for this passage. Starts the matching audiobook chapter.",
                style = HearthText.Caption, color = palette.textSecondary)
        } else {
            Text("“${preview.passage}”", style = HearthText.Caption, color = palette.text, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(listOf(preview.chapter, direction).filter(String::isNotEmpty).joinToString(" · "),
                style = HearthText.Caption, color = palette.textSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(Hearth.Spacing.XS)) {
            TextButton(onClick = onConfirm, modifier = Modifier.focusRequester(confirmFocus)) {
                Text(if (preview.chapterStart) "Start chapter" else "Play here", color = if (eink.monochrome) palette.text else palette.ember)
            }
            TextButton(onClick = onDismiss) {
                Text("Keep reading", color = palette.text)
            }
        }
    }
}

private const val LIVE_PULSE_MS = 900
private const val DISABLED_ALPHA = 0.4f

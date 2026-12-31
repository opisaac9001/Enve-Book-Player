package com.enve.hearth.player

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ClosedCaption
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.enve.engine.playback.ClipTranscriptionModel
import com.enve.engine.playback.LiveCaptionCue
import com.enve.engine.playback.LiveCaptionPause
import com.enve.engine.playback.LiveCaptionsState
import com.enve.hearth.design.EmberButton
import com.enve.hearth.design.Hearth
import com.enve.hearth.design.hearthDisplay
import com.enve.hearth.design.hearthUI
import kotlin.math.roundToInt

@Composable
fun PlayerLiveCaptions(
    state: LiveCaptionsState,
    model: ClipTranscriptionModel,
    message: String?,
    positionMs: Long,
    onSeek: (Long) -> Unit,
    onInstallModel: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = Hearth.palette
    val eink = Hearth.eink
    val shape = RoundedCornerShape(if (eink.sharpCorners) 0.dp else Hearth.Radius.Cover)
    Box(
        modifier
            .clip(shape)
            .background(if (eink.active) palette.bgElevated else palette.bgElevated.copy(alpha = 0.72f))
            .border(if (eink.borderInsteadOfShadow) 1.5.dp else 1.dp, if (eink.borderInsteadOfShadow) palette.text else palette.hairline, shape)
            .testTag("Player.LiveCaptions"),
        contentAlignment = Alignment.Center,
    ) {
        val active = state as? LiveCaptionsState.Active
        when {
            state is LiveCaptionsState.NeedsModel -> CaptionModelPrompt(model, message, onInstallModel)
            state is LiveCaptionsState.Unavailable -> CaptionNotice(state.message)
            active == null -> CaptionNotice("Live captions are off.")
            active.cues.isEmpty() -> CaptionNotice(
                active.pause?.let(::captionPauseLabel) ?: if (active.transcribing) "Listening on this device…" else "No speech recognized here yet.",
            )
            else -> CaptionCues(active, positionMs, onSeek)
        }
    }
}

@Composable
private fun CaptionCues(state: LiveCaptionsState.Active, positionMs: Long, onSeek: (Long) -> Unit) {
    val palette = Hearth.palette
    val animate = !Hearth.eink.suppressAnimations && !Hearth.reduceMotion
    val listState = rememberLazyListState()
    val activeIndex = remember(state.cues, positionMs) { activeCaptionIndex(state.cues, positionMs) }
    LaunchedEffect(activeIndex) {
        if (activeIndex < 0) return@LaunchedEffect
        val target = (activeIndex - 1).coerceAtLeast(0)
        if (animate) listState.animateScrollToItem(target) else listState.scrollToItem(target)
    }
    Column(Modifier.fillMaxSize()) {
        LazyColumn(
            state = listState,
            contentPadding = PaddingValues(horizontal = Hearth.Spacing.XL, vertical = Hearth.Spacing.L),
            verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.XXS),
            modifier = Modifier.weight(1f).fillMaxWidth(),
        ) {
            itemsIndexed(state.cues) { index, cue ->
                CaptionLine(cue, index == activeIndex, onSeek)
            }
        }
        val status = state.pause?.let(::captionPauseLabel) ?: "Captioning ahead…".takeIf { state.transcribing }
        Text(
            status ?: "Generated on this device · tap a line to jump",
            style = hearthUI(11.sp),
            color = if (state.pause != null) palette.ember else palette.textSecondary,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth().padding(Hearth.Spacing.S),
        )
    }
}

@Composable
private fun CaptionLine(cue: LiveCaptionCue, active: Boolean, onSeek: (Long) -> Unit) {
    val palette = Hearth.palette
    Text(
        cue.text,
        style = if (active) hearthDisplay(18.sp, FontWeight.SemiBold) else hearthDisplay(16.sp, FontWeight.Normal),
        color = when {
            active -> palette.text
            Hearth.eink.active -> palette.textSecondary
            else -> palette.text.copy(alpha = 0.45f)
        },
        modifier = Modifier
            .fillMaxWidth()
            .testTag("Player.LiveCaptions.Line")
            .then(if (active) Modifier.semantics { liveRegion = LiveRegionMode.Polite } else Modifier)
            .selectable(selected = active, role = Role.Button) { onSeek(cue.startMs) }
            .padding(vertical = 6.dp),
    )
}

@Composable
private fun CaptionModelPrompt(model: ClipTranscriptionModel, message: String?, onInstallModel: () -> Unit) {
    Column(
        Modifier.padding(Hearth.Spacing.XL),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.M),
    ) {
        CaptionNotice("Live captions use an on-device speech model. Your audio never leaves this device.")
        when (model) {
            is ClipTranscriptionModel.Installing -> CaptionNotice("Downloading speech model · ${(model.progress * 100).roundToInt()}%")
            is ClipTranscriptionModel.Missing -> EmberButton(
                text = "Download model · ${(model.sizeBytes / 1_000_000).coerceAtLeast(1)} MB",
                onClick = onInstallModel,
                leadingIcon = Icons.Outlined.ClosedCaption,
            )
            else -> Unit
        }
        message?.let { CaptionNotice(it, error = true) }
    }
}

@Composable
private fun CaptionNotice(text: String, error: Boolean = false) {
    val palette = Hearth.palette
    Text(
        text,
        style = hearthUI(12.sp),
        color = if (error) palette.statusError else palette.textSecondary,
        textAlign = TextAlign.Center,
        modifier = Modifier.padding(horizontal = Hearth.Spacing.XL),
    )
}

internal fun activeCaptionIndex(cues: List<LiveCaptionCue>, positionMs: Long): Int =
    cues.indexOfLast { it.startMs <= positionMs }

internal fun captionPauseLabel(pause: LiveCaptionPause): String = when (pause) {
    LiveCaptionPause.BATTERY_SAVER -> "Paused while Battery Saver is on"
    LiveCaptionPause.LOW_BATTERY -> "Paused while the battery is low"
    LiveCaptionPause.HEAT -> "Paused while the device cools down"
}

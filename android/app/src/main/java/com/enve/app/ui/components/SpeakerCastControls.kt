package com.enve.app.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.VolumeDown
import androidx.compose.material.icons.automirrored.outlined.VolumeUp
import androidx.compose.material.icons.outlined.Speaker
import androidx.compose.material.icons.outlined.SpeakerGroup
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.enve.app.R
import com.enve.app.playback.SpeakerChoice
import com.enve.hearth.design.Hearth
import com.enve.hearth.design.HearthText
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

private const val VOLUME_STEP = 5
private const val VOLUME_COMMIT_HOLD_MS = 1_500L

@Composable
internal fun ConnectingSpeakerCard(
    speaker: SpeakerChoice,
    onCancel: () -> Unit,
) {
    val palette = Hearth.palette
    val eink = Hearth.eink
    val suppressMotion = eink.suppressAnimations || Hearth.reduceMotion
    val shape = RoundedCornerShape(if (eink.sharpCorners) 4.dp else Hearth.Radius.Inner)

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(if (eink.monochrome) palette.bg else palette.emberSoft)
            .border(BorderStroke(if (eink.monochrome) 2.dp else 1.dp, palette.ember), shape)
            .padding(horizontal = Hearth.Spacing.M, vertical = Hearth.Spacing.M)
            .semantics { liveRegion = LiveRegionMode.Polite },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Hearth.Spacing.M),
    ) {
        if (suppressMotion) {
            Icon(
                imageVector = if (speaker.sonos) Icons.Outlined.SpeakerGroup else Icons.Outlined.Speaker,
                contentDescription = null,
                tint = palette.ember,
                modifier = Modifier.size(22.dp),
            )
        } else {
            CircularProgressIndicator(
                modifier = Modifier.size(20.dp),
                strokeWidth = 2.dp,
                color = palette.ember,
            )
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = stringResource(R.string.speaker_cast_connecting_to, speaker.name),
                style = HearthText.Label,
                color = palette.text,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = stringResource(
                    if (speaker.sonos) R.string.speaker_cast_type_sonos else R.string.speaker_cast_type_dlna,
                ),
                style = HearthText.Caption,
                color = palette.textSecondary,
                maxLines = 1,
            )
        }
        SpeakerSheetActionButton(
            label = stringResource(R.string.speaker_cast_cancel),
            onClick = onCancel,
        )
    }
}

@Composable
internal fun ActiveSpeakerCard(
    speaker: SpeakerChoice,
    volume: Int?,
    onCommitVolume: (Int) -> Unit,
    onDisconnect: () -> Unit,
) {
    val palette = Hearth.palette
    val eink = Hearth.eink
    val shape = RoundedCornerShape(if (eink.sharpCorners) 4.dp else Hearth.Radius.Inner)

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(if (eink.monochrome) palette.bg else palette.emberSoft)
            .border(BorderStroke(if (eink.monochrome) 2.dp else 1.dp, palette.ember), shape)
            .padding(Hearth.Spacing.M),
        verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.M),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Hearth.Spacing.M),
        ) {
            Icon(
                imageVector = if (speaker.sonos) Icons.Outlined.SpeakerGroup else Icons.Outlined.Speaker,
                contentDescription = null,
                tint = palette.ember,
                modifier = Modifier.size(22.dp),
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = speaker.name,
                    style = HearthText.Label,
                    color = palette.text,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = stringResource(
                        if (speaker.sonos) {
                            R.string.speaker_cast_connected_sonos
                        } else {
                            R.string.speaker_cast_connected_dlna
                        },
                    ),
                    style = HearthText.Caption,
                    color = palette.ember,
                    maxLines = 1,
                )
            }
            SpeakerSheetActionButton(
                label = stringResource(R.string.speaker_cast_disconnect),
                onClick = onDisconnect,
            )
        }

        if (volume != null) {
            HorizontalDivider(color = palette.hairline)
            SpeakerVolumeControl(
                speaker = speaker,
                volume = volume,
                onCommitVolume = onCommitVolume,
            )
        }
    }
}

@Composable
private fun SpeakerVolumeControl(
    speaker: SpeakerChoice,
    volume: Int,
    onCommitVolume: (Int) -> Unit,
) {
    val palette = Hearth.palette
    val clampedVolume = volume.coerceIn(0, 100)
    val latestVolume by rememberUpdatedState(clampedVolume)
    var dragging by remember(speaker.id) { mutableStateOf(false) }
    var pendingCommit by remember(speaker.id) { mutableStateOf<Int?>(null) }
    var sliderValue by remember(speaker.id) { mutableFloatStateOf(clampedVolume.toFloat()) }

    LaunchedEffect(clampedVolume) {
        if (!dragging && (pendingCommit == null || clampedVolume == pendingCommit)) {
            pendingCommit = null
            sliderValue = clampedVolume.toFloat()
        }
    }

    LaunchedEffect(pendingCommit) {
        if (pendingCommit != null) {
            delay(VOLUME_COMMIT_HOLD_MS)
            pendingCommit = null
            if (!dragging) {
                sliderValue = latestVolume.toFloat()
            }
        }
    }

    val displayedVolume = sliderValue.roundToInt().coerceIn(0, 100)
    val percentLabel = stringResource(R.string.speaker_cast_volume_percent, displayedVolume)
    val sliderCd = stringResource(R.string.speaker_cast_volume_slider_cd, speaker.name)
    val decreaseCd = stringResource(R.string.speaker_cast_volume_decrease_cd)
    val increaseCd = stringResource(R.string.speaker_cast_volume_increase_cd)

    val commitStep: (Int) -> Unit = { delta ->
        val target = (displayedVolume + delta).coerceIn(0, 100)
        dragging = false
        sliderValue = target.toFloat()
        pendingCommit = target
        onCommitVolume(target)
    }

    Column(verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.XS)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(R.string.speaker_cast_volume_label),
                style = HearthText.Caption,
                color = palette.textSecondary,
            )
            Text(
                text = percentLabel,
                style = HearthText.Caption,
                color = palette.text,
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Hearth.Spacing.XS),
        ) {
            VolumeStepButton(
                icon = Icons.AutoMirrored.Outlined.VolumeDown,
                contentDescription = decreaseCd,
                enabled = displayedVolume > 0,
                onClick = { commitStep(-VOLUME_STEP) },
            )
            Slider(
                value = sliderValue,
                onValueChange = { next ->
                    dragging = true
                    pendingCommit = null
                    sliderValue = next.coerceIn(0f, 100f)
                },
                onValueChangeFinished = {
                    val target = sliderValue.roundToInt().coerceIn(0, 100)
                    dragging = false
                    sliderValue = target.toFloat()
                    pendingCommit = target
                    onCommitVolume(target)
                },
                valueRange = 0f..100f,
                colors = SliderDefaults.colors(
                    thumbColor = palette.ember,
                    activeTrackColor = palette.ember,
                    inactiveTrackColor = palette.hairline,
                ),
                modifier = Modifier
                    .weight(1f)
                    .semantics {
                        contentDescription = sliderCd
                        stateDescription = percentLabel
                    },
            )
            VolumeStepButton(
                icon = Icons.AutoMirrored.Outlined.VolumeUp,
                contentDescription = increaseCd,
                enabled = displayedVolume < 100,
                onClick = { commitStep(VOLUME_STEP) },
            )
        }
    }
}

@Composable
private fun VolumeStepButton(
    icon: ImageVector,
    contentDescription: String,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val palette = Hearth.palette
    Box(
        modifier = Modifier
            .size(48.dp)
            .clip(CircleShape)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .semantics { this.contentDescription = contentDescription },
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = if (enabled) palette.text else palette.textTertiary.copy(alpha = 0.4f),
            modifier = Modifier.size(20.dp),
        )
    }
}

@Composable
internal fun SpeakerSheetActionButton(
    label: String,
    onClick: () -> Unit,
) {
    val palette = Hearth.palette
    val eink = Hearth.eink
    val shape = RoundedCornerShape(if (eink.sharpCorners) 4.dp else 50.dp)
    Box(
        modifier = Modifier
            .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
            .clip(shape)
            .background(if (eink.monochrome) Color.Transparent else palette.bgElevated)
            .border(BorderStroke(1.dp, if (eink.monochrome) palette.text else palette.hairline), shape)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = Hearth.Spacing.M),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            style = HearthText.Caption,
            color = palette.text,
            maxLines = 1,
        )
    }
}

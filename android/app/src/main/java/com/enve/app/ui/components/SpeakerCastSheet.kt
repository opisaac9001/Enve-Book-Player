package com.enve.app.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.filled.CastConnected
import androidx.compose.material.icons.outlined.Cast
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Smartphone
import androidx.compose.material.icons.outlined.Speaker
import androidx.compose.material.icons.outlined.SpeakerGroup
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.enve.app.R
import com.enve.app.playback.SpeakerCastState
import com.enve.app.playback.SpeakerCasting
import com.enve.app.playback.SpeakerChoice
import com.enve.hearth.design.Hearth
import com.enve.hearth.design.HearthText
import com.enve.hearth.design.Overline
import com.enve.hearth.design.hearthDisplay

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SpeakerCastSheet(
    state: SpeakerCastState,
    googleCastAvailable: Boolean,
    onOpenGoogleCast: () -> Unit,
    onDismiss: () -> Unit,
) {
    LaunchedEffect(Unit) {
        SpeakerCasting.discover()
    }

    val palette = Hearth.palette
    val eink = Hearth.eink
    val sheetShape = RoundedCornerShape(
        topStart = if (eink.sharpCorners) 4.dp else Hearth.Radius.Card,
        topEnd = if (eink.sharpCorners) 4.dp else Hearth.Radius.Card,
    )

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = palette.bgElevated,
        contentColor = palette.text,
        shape = sheetShape,
        dragHandle = {
            BottomSheetDefaults.DragHandle(
                color = if (eink.monochrome) palette.text else palette.textTertiary.copy(alpha = 0.45f),
            )
        },
    ) {
        SpeakerCastSheetBody(
            state = state,
            googleCastAvailable = googleCastAvailable,
            onRefresh = SpeakerCasting::discover,
            onConnectSpeaker = SpeakerCasting::connect,
            onDisconnectSpeaker = SpeakerCasting::disconnect,
            onCommitVolume = SpeakerCasting::setVolume,
            onDismissError = SpeakerCasting::clearError,
            onOpenGoogleCast = onOpenGoogleCast,
        )
    }
}

@Composable
private fun SpeakerCastSheetBody(
    state: SpeakerCastState,
    googleCastAvailable: Boolean,
    onRefresh: () -> Unit,
    onConnectSpeaker: (String) -> Unit,
    onDisconnectSpeaker: () -> Unit,
    onCommitVolume: (Int) -> Unit,
    onDismissError: () -> Unit,
    onOpenGoogleCast: () -> Unit,
) {
    val palette = Hearth.palette
    val speakerBusy = state.active != null || state.connecting != null
    val onThisDevice = !speakerBusy && !state.googleActive
    val (sonosSpeakers, dlnaSpeakers) = remember(state.speakers) { state.speakers.partition { it.sonos } }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .navigationBarsPadding()
            .padding(horizontal = Hearth.Spacing.XL)
            .padding(bottom = Hearth.Spacing.XXL),
        verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.M),
    ) {
        SheetHeader(
            scanning = state.scanning,
            onRefresh = onRefresh,
        )

        state.error?.takeIf { it.isNotBlank() }?.let { message ->
            ErrorBanner(
                message = message,
                onDismiss = onDismissError,
            )
        }

        state.connecting?.let { target ->
            ConnectingSpeakerCard(
                speaker = target,
                onCancel = onDisconnectSpeaker,
            )
        }

        state.active?.let { active ->
            ActiveSpeakerCard(
                speaker = active,
                volume = state.volume,
                onCommitVolume = onCommitVolume,
                onDisconnect = onDisconnectSpeaker,
            )
        }

        Column(verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.S)) {
            DeviceOptionRow(
                icon = Icons.Outlined.Smartphone,
                title = stringResource(R.string.speaker_cast_this_device),
                subtitle = when {
                    onThisDevice -> stringResource(R.string.speaker_cast_playing_here)
                    state.googleActive -> stringResource(R.string.speaker_cast_disconnect_google_first)
                    state.connecting != null -> stringResource(R.string.speaker_cast_cancel_and_play_here)
                    else -> stringResource(R.string.speaker_cast_disconnect_and_play_here)
                },
                selected = onThisDevice,
                enabled = speakerBusy,
                trailing = {
                    if (onThisDevice) {
                        Icon(
                            imageVector = Icons.Outlined.Check,
                            contentDescription = null,
                            tint = palette.ember,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                },
                onClick = onDisconnectSpeaker,
            )

            if (googleCastAvailable || state.googleActive) {
                val googleRowEnabled = googleCastAvailable && (state.googleActive || !speakerBusy)
                DeviceOptionRow(
                    icon = if (state.googleActive) Icons.Filled.CastConnected else Icons.Outlined.Cast,
                    title = stringResource(R.string.speaker_cast_google_title),
                    subtitle = when {
                        state.googleActive -> stringResource(R.string.speaker_cast_google_connected_subtitle)
                        speakerBusy -> stringResource(R.string.speaker_cast_require_this_device)
                        else -> stringResource(R.string.speaker_cast_google_subtitle)
                    },
                    selected = state.googleActive,
                    enabled = googleRowEnabled,
                    trailing = {
                        Icon(
                            imageVector = if (state.googleActive) {
                                Icons.Outlined.Check
                            } else {
                                Icons.AutoMirrored.Outlined.KeyboardArrowRight
                            },
                            contentDescription = null,
                            tint = if (state.googleActive) palette.ember else palette.textTertiary,
                            modifier = Modifier.size(20.dp),
                        )
                    },
                    onClick = onOpenGoogleCast,
                )
            }
        }

        if (state.googleActive) {
            GuidanceNote(stringResource(R.string.speaker_cast_google_blocks_speakers))
        } else if (speakerBusy) {
            GuidanceNote(stringResource(R.string.speaker_cast_busy_notice))
        }

        if (!onThisDevice) return@Column
        if (sonosSpeakers.isNotEmpty()) {
            SpeakerSection(
                title = stringResource(R.string.speaker_cast_section_sonos),
                icon = Icons.Outlined.SpeakerGroup,
                speakers = sonosSpeakers,
                onConnect = onConnectSpeaker,
            )
        }

        if (dlnaSpeakers.isNotEmpty()) {
            SpeakerSection(
                title = stringResource(R.string.speaker_cast_section_dlna),
                icon = Icons.Outlined.Speaker,
                speakers = dlnaSpeakers,
                onConnect = onConnectSpeaker,
            )
        }

        if (sonosSpeakers.isEmpty() && dlnaSpeakers.isEmpty()) {
            EmptySpeakersSection(
                scanning = state.scanning,
                onScanAgain = onRefresh,
            )
        }
    }
}

@Composable
private fun SheetHeader(
    scanning: Boolean,
    onRefresh: () -> Unit,
) {
    val palette = Hearth.palette
    val suppressMotion = Hearth.eink.suppressAnimations || Hearth.reduceMotion
    val scanningCd = stringResource(R.string.speaker_cast_scanning)
    val refreshCd = stringResource(R.string.speaker_cast_refresh_cd)

    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            text = stringResource(R.string.speaker_cast_sheet_title),
            style = hearthDisplay(20.sp, FontWeight.SemiBold),
            color = palette.text,
            modifier = Modifier
                .weight(1f)
                .semantics { heading() },
        )
        Box(
            modifier = Modifier
                .size(48.dp)
                .clip(CircleShape)
                .clickable(
                    enabled = !scanning,
                    role = Role.Button,
                    onClickLabel = refreshCd,
                    onClick = onRefresh,
                )
                .semantics {
                    contentDescription = if (scanning) scanningCd else refreshCd
                },
            contentAlignment = Alignment.Center,
        ) {
            if (scanning && !suppressMotion) {
                CircularProgressIndicator(
                    modifier = Modifier.size(18.dp),
                    strokeWidth = 2.dp,
                    color = palette.ember,
                )
            } else {
                Icon(
                    imageVector = Icons.Outlined.Refresh,
                    contentDescription = null,
                    tint = if (scanning) palette.ember else palette.textSecondary,
                    modifier = Modifier.size(22.dp),
                )
            }
        }
    }
}

@Composable
private fun ErrorBanner(
    message: String,
    onDismiss: () -> Unit,
) {
    val palette = Hearth.palette
    val eink = Hearth.eink
    val shape = RoundedCornerShape(if (eink.sharpCorners) 4.dp else Hearth.Radius.Inner)
    val dismissCd = stringResource(R.string.speaker_cast_dismiss_error_cd)

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(if (eink.monochrome) palette.bg else palette.statusError.copy(alpha = 0.12f))
            .border(BorderStroke(1.dp, palette.statusError), shape)
            .padding(start = Hearth.Spacing.M, top = Hearth.Spacing.S, bottom = Hearth.Spacing.S, end = Hearth.Spacing.XS)
            .semantics { liveRegion = LiveRegionMode.Polite },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Hearth.Spacing.S),
    ) {
        Icon(
            imageVector = Icons.Outlined.ErrorOutline,
            contentDescription = null,
            tint = palette.statusError,
            modifier = Modifier.size(20.dp),
        )
        Text(
            text = message,
            style = HearthText.Caption,
            color = palette.text,
            modifier = Modifier.weight(1f),
        )
        Box(
            modifier = Modifier
                .size(48.dp)
                .clip(CircleShape)
                .clickable(role = Role.Button, onClickLabel = dismissCd, onClick = onDismiss)
                .semantics { contentDescription = dismissCd },
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.Outlined.Close,
                contentDescription = null,
                tint = palette.textSecondary,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

@Composable
private fun SpeakerSection(
    title: String,
    icon: ImageVector,
    speakers: List<SpeakerChoice>,
    onConnect: (String) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.S)) {
        Box(Modifier.semantics { heading() }) { Overline(title) }
        speakers.forEach { speaker ->
            DeviceOptionRow(
                icon = icon,
                title = speaker.name,
                subtitle = null,
                selected = false,
                enabled = true,
                onClick = { onConnect(speaker.id) },
            )
        }
    }
}

@Composable
private fun EmptySpeakersSection(
    scanning: Boolean,
    onScanAgain: () -> Unit,
) {
    val palette = Hearth.palette
    val eink = Hearth.eink
    val suppressMotion = eink.suppressAnimations || Hearth.reduceMotion
    val shape = RoundedCornerShape(if (eink.sharpCorners) 4.dp else Hearth.Radius.Inner)

    Column(verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.S)) {
        Box(Modifier.semantics { heading() }) {
            Overline(stringResource(R.string.speaker_cast_section_speakers))
        }
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(shape)
                .background(palette.bg)
                .border(BorderStroke(1.dp, palette.hairline), shape)
                .padding(Hearth.Spacing.L),
            verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.S),
        ) {
            if (scanning) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(Hearth.Spacing.M),
                ) {
                    if (!suppressMotion) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.dp,
                            color = palette.ember,
                        )
                    }
                    Text(
                        text = stringResource(R.string.speaker_cast_scanning_network),
                        style = HearthText.Body,
                        color = palette.textSecondary,
                    )
                }
            } else {
                Text(
                    text = stringResource(R.string.speaker_cast_empty_title),
                    style = HearthText.Label,
                    color = palette.text,
                )
                Text(
                    text = stringResource(R.string.speaker_cast_empty_hint),
                    style = HearthText.Caption,
                    color = palette.textSecondary,
                )
                Spacer(Modifier.height(Hearth.Spacing.XS))
                SpeakerSheetActionButton(
                    label = stringResource(R.string.speaker_cast_scan_again),
                    onClick = onScanAgain,
                )
            }
        }
    }
}

@Composable
private fun GuidanceNote(text: String) {
    val palette = Hearth.palette
    Text(
        text = text,
        style = HearthText.Caption,
        color = palette.textSecondary,
        modifier = Modifier.fillMaxWidth(),
    )
}

@Composable
private fun DeviceOptionRow(
    icon: ImageVector,
    title: String,
    subtitle: String?,
    selected: Boolean,
    enabled: Boolean,
    trailing: @Composable () -> Unit = {},
    onClick: () -> Unit,
) {
    val palette = Hearth.palette
    val eink = Hearth.eink
    val shape = RoundedCornerShape(if (eink.sharpCorners) 4.dp else Hearth.Radius.Inner)
    val containerColor = if (selected && !eink.monochrome) palette.emberSoft else palette.bg
    val borderColor = if (selected) palette.ember else palette.hairline
    val borderWidth = if (selected && eink.monochrome) 2.dp else 1.dp
    val contentAlpha = if (enabled || selected) 1f else 0.5f
    val rowModifier = Modifier
        .fillMaxWidth()
        .heightIn(min = 56.dp)
        .clip(shape)
        .background(containerColor)
        .border(BorderStroke(borderWidth, borderColor), shape)
        .semantics(mergeDescendants = true) {
            this.selected = selected
        }
        .then(
            if (enabled || !selected) {
                Modifier.clickable(
                    enabled = enabled,
                    role = Role.Button,
                    onClick = onClick,
                )
            } else {
                Modifier
            },
        )
        .padding(horizontal = Hearth.Spacing.M, vertical = Hearth.Spacing.M)
        .alpha(contentAlpha)

    Row(
        modifier = rowModifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Hearth.Spacing.M),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = if (selected) palette.ember else palette.textSecondary,
            modifier = Modifier.size(22.dp),
        )
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = HearthText.Label,
                color = palette.text,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (!subtitle.isNullOrBlank()) {
                Text(
                    text = subtitle,
                    style = HearthText.Caption,
                    color = if (selected) palette.ember else palette.textSecondary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        trailing()
    }
}

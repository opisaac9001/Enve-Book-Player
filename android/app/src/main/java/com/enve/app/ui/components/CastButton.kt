package com.enve.app.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CastConnected
import androidx.compose.material.icons.outlined.Cast
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.enve.app.R
import com.enve.app.playback.SpeakerCastState
import com.enve.app.playback.SpeakerCasting
import com.enve.hearth.design.Hearth

@Composable
fun CastButton(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val activity = remember(context) { unwrapActivity(context) }
    val playServicesOk = remember(activity) {
        activity != null && isGooglePlayServicesAvailable(activity)
    }
    val googleBridge = remember { GoogleCastBridgeHandle() }
    val state by SpeakerCasting.state.collectAsStateWithLifecycle()
    var sheetOpen by rememberSaveable { mutableStateOf(false) }
    var pendingGoogleCast by remember { mutableStateOf(false) }

    LaunchedEffect(sheetOpen, pendingGoogleCast) {
        if (!sheetOpen && pendingGoogleCast) {
            pendingGoogleCast = false
            googleBridge.openNativeChooser()
        }
    }

    Box(modifier = modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp), contentAlignment = Alignment.Center) {
        if (activity != null && playServicesOk) {
            GoogleCastBridgeHost(
                activity = activity,
                handle = googleBridge,
            )
        }
        CastTriggerButton(
            state = state,
            onClick = { sheetOpen = true },
            modifier = Modifier.fillMaxSize(),
        )
    }

    if (sheetOpen) {
        SpeakerCastSheet(
            state = state,
            googleCastAvailable = activity != null && playServicesOk,
            onOpenGoogleCast = {
                pendingGoogleCast = true
                sheetOpen = false
            },
            onDismiss = { sheetOpen = false },
        )
    }
}

@Composable
private fun CastTriggerButton(
    state: SpeakerCastState,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = Hearth.palette
    val eink = Hearth.eink
    val suppressMotion = eink.suppressAnimations || Hearth.reduceMotion
    val connected = state.active != null || state.googleActive
    val connecting = state.connecting != null
    val highlighted = connected || connecting
    val buttonCd = stringResource(R.string.speaker_cast_button_cd)
    val openActionLabel = stringResource(R.string.speaker_cast_open_chooser_action)
    val connectingSpeaker = state.connecting
    val activeSpeaker = state.active
    val routeStateDescription = when {
        connectingSpeaker != null -> stringResource(R.string.speaker_cast_state_connecting, connectingSpeaker.name)
        activeSpeaker != null -> stringResource(R.string.speaker_cast_state_connected, activeSpeaker.name)
        state.googleActive -> stringResource(R.string.speaker_cast_state_google_connected)
        else -> stringResource(R.string.speaker_cast_state_this_device)
    }

    val containerModifier = modifier
        .clip(CircleShape)
        .background(if (highlighted && !eink.monochrome) palette.emberSoft else Color.Transparent)
        .then(
            if (highlighted && eink.monochrome) {
                Modifier.border(BorderStroke(1.5.dp, palette.ember), CircleShape)
            } else {
                Modifier
            },
        )
        .clickable(
            role = Role.Button,
            onClickLabel = openActionLabel,
            onClick = onClick,
        )
        .semantics {
            contentDescription = buttonCd
            stateDescription = routeStateDescription
        }

    Box(modifier = containerModifier, contentAlignment = Alignment.Center) {
        if (connecting && !suppressMotion) {
            CircularProgressIndicator(
                modifier = Modifier.size(34.dp),
                strokeWidth = 2.dp,
                color = palette.ember,
            )
        }
        Icon(
            imageVector = if (connected) Icons.Filled.CastConnected else Icons.Outlined.Cast,
            contentDescription = null,
            tint = if (highlighted) palette.ember else palette.textSecondary,
            modifier = Modifier.size(if (connecting && !suppressMotion) 20.dp else 24.dp),
        )
    }
}

package com.enve.app.playback

import android.content.Context
import androidx.media3.common.Player
import com.enve.app.playback.upnp.Speaker
import com.enve.app.playback.upnp.SpeakerClient
import com.enve.engine.impl.R
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

data class SpeakerChoice(val id: String, val name: String, val sonos: Boolean)

data class SpeakerCastState(
    val speakers: List<SpeakerChoice> = emptyList(),
    val scanning: Boolean = false,
    val active: SpeakerChoice? = null,
    val connecting: SpeakerChoice? = null,
    val volume: Int? = null,
    val error: String? = null,
    val googleActive: Boolean = false,
)

object SpeakerCasting {
    private val current = MutableStateFlow(SpeakerCastState())
    val state = current.asStateFlow()
    internal var controller: SpeakerController? = null
        set(value) {
            field = value
            current.value = SpeakerCastState()
        }

    internal fun publish(value: SpeakerCastState) {
        current.value = value
    }

    fun discover() { controller?.discover() }
    fun connect(id: String) { controller?.connect(id) }
    fun disconnect() { controller?.disconnect() }
    fun setVolume(volume: Int) { controller?.setVolume(volume) }
    fun clearError() { current.value = current.value.copy(error = null) }
}

internal class SpeakerController(
    private val context: Context,
    private val scope: CoroutineScope,
    private val start: (SpeakerClient, Speaker, () -> Unit) -> LanSpeakerPlayer?,
    private val restore: (LanSpeakerPlayer, Boolean) -> Unit,
) {
    private val client = SpeakerClient(context)
    private var devices = emptyList<Speaker>()
    private var speaker: Speaker? = null
    private var player: LanSpeakerPlayer? = null
    private var scan: Job? = null
    private var volumeChange: Job? = null
    private var state: SpeakerCastState
        get() = SpeakerCasting.state.value
        set(value) {
            if (SpeakerCasting.controller === this) SpeakerCasting.publish(value)
        }

    private fun Speaker.choice() = SpeakerChoice(id, name, sonos)

    fun googleSession(active: Boolean) {
        if (active) disconnect()
        state = state.copy(googleActive = active)
    }

    fun discover() {
        if (scan?.isActive == true) return
        state = state.copy(scanning = true, speakers = emptyList())
        scan = scope.launch {
            try {
                devices = client.discover()
                state = state.copy(speakers = devices.map { it.choice() }, scanning = false)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                devices = emptyList()
                state = state.copy(
                    speakers = emptyList(),
                    scanning = false,
                    error = context.getString(R.string.speaker_scan_failed),
                )
            }
        }
    }

    fun connect(id: String) {
        if (player != null || state.googleActive || state.scanning) return
        val target = devices.firstOrNull { it.id == id } ?: return
        val remote = start(client, target) { disconnect(failed = true) }
        if (remote == null) {
            state = state.copy(error = context.getString(R.string.speaker_unavailable))
            return
        }
        player = remote
        speaker = target
        state = state.copy(connecting = target.choice(), error = null)
        remote.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                if (player !== remote || playbackState != Player.STATE_READY || state.active != null) return
                state = state.copy(active = target.choice(), connecting = null)
                updateVolume(target, null)
            }
        })
        remote.begin()
    }

    fun setVolume(volume: Int) {
        speaker?.let { updateVolume(it, volume.coerceIn(0, 100)) }
    }

    private fun updateVolume(target: Speaker, level: Int?) {
        volumeChange?.cancel()
        volumeChange = scope.launch {
            try {
                if (level != null) client.setVolume(target, level)
                val actual = client.volume(target)
                if (speaker === target) state = state.copy(volume = actual.coerceIn(0, 100))
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                if (level != null && speaker === target) {
                    state = state.copy(error = context.getString(R.string.speaker_volume_failed))
                }
            }
        }
    }

    fun disconnect(failed: Boolean = false, resume: Boolean = !failed) {
        val remote = player ?: return
        player = null
        speaker = null
        volumeChange?.cancel()
        state = state.copy(
            active = null,
            connecting = null,
            volume = null,
            error = if (failed) context.getString(R.string.speaker_interrupted) else null,
        )
        restore(remote, resume)
    }

    fun release() {
        if (SpeakerCasting.controller === this) SpeakerCasting.controller = null
        scan?.cancel()
        volumeChange?.cancel()
        player?.release()
        player = null
    }
}

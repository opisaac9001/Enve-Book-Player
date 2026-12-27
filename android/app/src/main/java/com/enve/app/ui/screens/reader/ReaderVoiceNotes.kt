package com.enve.app.ui.screens.reader

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.MediaPlayer
import android.media.MediaRecorder
import android.os.Build
import android.os.SystemClock
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.enve.app.viewmodel.ReaderViewModel
import com.enve.engine.playback.PlaybackFacade
import com.enve.engine.playback.PlaybackTransport
import com.enve.hearth.design.EmberButton
import com.enve.hearth.design.Hearth
import com.enve.hearth.design.HearthText
import com.enve.hearth.design.Overline
import com.enve.hearth.design.QuietButton
import com.enve.hearth.design.hearthDisplay
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.readium.r2.shared.publication.Locator
import java.io.File
import java.io.IOException
import java.util.Locale
import java.util.UUID

private const val MAX_RECORDING_MS = 10 * 60 * 1000
private const val MIN_RECORDING_MS = 600L
private const val WAVEFORM_BARS = 48
private const val METER_INTERVAL_MS = 80L
private const val CALM_METER_INTERVAL_MS = 1_000L

internal data class VoiceAnchor(
    val locatorJson: String?,
    val quote: String,
    val position: Double?,
    val chapter: String?,
) {
    companion object {
        fun from(locator: Locator?, quote: String, chapter: String?): VoiceAnchor = VoiceAnchor(
            locatorJson = locator?.toJSON()?.toString(),
            quote = quote.trim(),
            position = locator?.locations?.totalProgression,
            chapter = chapter?.takeIf { it.isNotBlank() },
        )
    }
}

internal data class ListeningHold(
    val audiobookId: String?,
    val audiobookPlaying: Boolean,
    val audiobookPositionMs: Long?,
    val readAlongPlaying: Boolean,
) {
    fun resumeAudiobook(now: PlaybackTransport): Boolean =
        audiobookPlaying && now.bookId == audiobookId && !now.isPlaying

    fun resumeReadAlong(stillPlaying: Boolean): Boolean = readAlongPlaying && !stillPlaying

    companion object {
        fun capture(transport: PlaybackTransport, readAlongPlaying: Boolean) = ListeningHold(
            audiobookId = transport.bookId.takeIf { transport.hasMedia },
            audiobookPlaying = transport.hasMedia && transport.isPlaying,
            audiobookPositionMs = transport.positionMs.takeIf { transport.hasMedia },
            readAlongPlaying = readAlongPlaying,
        )
    }
}

internal object VoiceNoteFormat {
    fun level(amplitude: Int): Float = kotlin.math.sqrt(amplitude.coerceIn(0, 32_767) / 32_767f)

    fun clock(ms: Long): String {
        val total = (ms / 1000).coerceAtLeast(0)
        val hours = total / 3600
        val minutes = total % 3600 / 60
        val seconds = total % 60
        return if (hours > 0) String.format(Locale.ROOT, "%d:%02d:%02d", hours, minutes, seconds)
        else String.format(Locale.ROOT, "%d:%02d", minutes, seconds)
    }
}

private class ReaderVoiceRecorder(private val context: Context) {
    private var recorder: MediaRecorder? = null

    fun start(file: File, onLimit: () -> Unit) {
        val created = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) MediaRecorder(context) else @Suppress("DEPRECATION") MediaRecorder()
        try {
            created.setAudioSource(MediaRecorder.AudioSource.MIC)
            created.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            created.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            created.setAudioChannels(1)
            created.setAudioSamplingRate(44_100)
            created.setAudioEncodingBitRate(96_000)
            created.setMaxDuration(MAX_RECORDING_MS)
            created.setOutputFile(file.absolutePath)
            created.setOnInfoListener { _, what, _ ->
                if (what == MediaRecorder.MEDIA_RECORDER_INFO_MAX_DURATION_REACHED) onLimit()
            }
            created.prepare()
            created.start()
            recorder = created
        } catch (e: IOException) {
            created.release()
            throw e
        } catch (e: RuntimeException) {
            created.release()
            throw e
        }
    }

    fun amplitude(): Int = recorder?.maxAmplitude ?: 0

    fun stop(): Boolean {
        val active = recorder ?: return false
        recorder = null
        return try {
            active.stop()
            true
        } catch (_: RuntimeException) {
            false
        } finally {
            active.release()
        }
    }
}

internal class ReaderVoicePlayer {
    private var player: MediaPlayer? = null
    var playingPath by mutableStateOf<String?>(null)
        private set

    fun toggle(file: File) {
        if (playingPath == file.absolutePath) {
            stop()
            return
        }
        stop()
        val created = MediaPlayer()
        try {
            created.setDataSource(file.absolutePath)
            created.setOnCompletionListener { stop() }
            created.prepare()
            created.start()
            player = created
            playingPath = file.absolutePath
        } catch (_: IOException) {
            created.release()
        } catch (_: IllegalStateException) {
            created.release()
        }
    }

    fun stop() {
        player?.release()
        player = null
        playingPath = null
    }
}

@Composable
internal fun rememberReaderVoicePlayer(): ReaderVoicePlayer {
    val player = remember { ReaderVoicePlayer() }
    DisposableEffect(player) { onDispose { player.stop() } }
    return player
}

private enum class RecordingPhase { READY, RECORDING, REVIEW }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ReaderVoiceNoteSheet(
    anchor: VoiceAnchor,
    bookKey: String,
    store: ReaderNotebookStore,
    vm: ReaderViewModel,
    playback: PlaybackFacade,
    onDismiss: () -> Unit,
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        shape = if (Hearth.eink.sharpCorners) RectangleShape else BottomSheetDefaults.ExpandedShape,
        containerColor = Hearth.palette.bgElevated,
    ) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
                .padding(horizontal = Hearth.Spacing.XL).padding(bottom = Hearth.Spacing.XXL),
            verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.M),
        ) {
            ReaderVoiceNotePanel(anchor, bookKey, store, vm, playback, onSaved = { onDismiss() }, onCancel = onDismiss)
        }
    }
}

@Composable
internal fun ReaderVoiceNotePanel(
    anchor: VoiceAnchor,
    bookKey: String,
    store: ReaderNotebookStore,
    vm: ReaderViewModel,
    playback: PlaybackFacade,
    onSaved: (VoiceNote) -> Unit,
    onCancel: () -> Unit,
) {
    val context = LocalContext.current
    val palette = Hearth.palette
    val calm = Hearth.eink.suppressAnimations || Hearth.reduceMotion
    val scope = rememberCoroutineScope()
    val transport by playback.transport.collectAsStateWithLifecycle()
    val recorder = remember { ReaderVoiceRecorder(context.applicationContext) }
    val preview = rememberReaderVoicePlayer()
    var phase by remember { mutableStateOf(RecordingPhase.READY) }
    var pending by remember { mutableStateOf<File?>(null) }
    var hold by remember { mutableStateOf<ListeningHold?>(null) }
    var startedAt by remember { mutableLongStateOf(0L) }
    var elapsedMs by remember { mutableLongStateOf(0L) }
    val levels = remember { mutableStateListOf<Float>() }
    var error by remember { mutableStateOf<String?>(null) }
    var saving by remember { mutableStateOf(false) }

    fun release() {
        val held = hold ?: return
        hold = null
        if (held.resumeAudiobook(playback.transport.value)) playback.togglePlayPause()
        if (held.resumeReadAlong(vm.state.value.readAlongPlaying)) vm.toggleReadAlongPlayback()
    }

    fun finishRecording() {
        if (phase != RecordingPhase.RECORDING) return
        val ok = recorder.stop()
        elapsedMs = SystemClock.elapsedRealtime() - startedAt
        if (ok && elapsedMs >= MIN_RECORDING_MS) {
            phase = RecordingPhase.REVIEW
        } else {
            pending?.delete()
            pending = null
            phase = RecordingPhase.READY
            error = "That recording was too short to keep."
            release()
        }
    }

    fun begin() {
        error = null
        val captured = ListeningHold.capture(playback.transport.value, vm.state.value.readAlongPlaying)
        if (captured.audiobookPlaying) playback.togglePlayPause()
        if (captured.readAlongPlaying) vm.toggleReadAlongPlayback()
        hold = captured
        val file = store.newRecordingFile()
        val started = try {
            recorder.start(file) { finishRecording() }
            true
        } catch (_: IOException) {
            false
        } catch (_: RuntimeException) {
            false
        }
        if (!started) {
            file.delete()
            error = "The microphone isn’t available right now."
            release()
            return
        }
        pending = file
        levels.clear()
        startedAt = SystemClock.elapsedRealtime()
        elapsedMs = 0L
        phase = RecordingPhase.RECORDING
    }

    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) begin() else error = "Allow microphone access in system settings to record voice notes."
    }

    fun requestRecording() {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) begin()
        else permission.launch(Manifest.permission.RECORD_AUDIO)
    }

    fun discard() {
        preview.stop()
        pending?.let { file -> scope.launch { store.discardRecording(file) } }
        pending = null
        levels.clear()
        elapsedMs = 0L
        phase = RecordingPhase.READY
        release()
    }

    fun save() {
        val file = pending ?: return
        if (saving) return
        saving = true
        preview.stop()
        val held = hold
        scope.launch {
            try {
                val note = store.commitRecording(
                    file,
                    VoiceNote(
                        id = UUID.randomUUID().toString(),
                        bookKey = bookKey,
                        fileName = file.name,
                        durationMs = elapsedMs,
                        createdAt = System.currentTimeMillis(),
                        position = anchor.position,
                        chapter = anchor.chapter,
                        locatorJson = vm.voiceNoteLocator(anchor.locatorJson),
                        quote = anchor.quote,
                        audioBookId = held?.audiobookId,
                        audioPositionMs = held?.audiobookPositionMs,
                    ),
                )
                pending = null
                phase = RecordingPhase.READY
                release()
                onSaved(note)
            } catch (e: CancellationException) {
                throw e
            } catch (_: IOException) {
                error = "Couldn’t save the recording. Try again."
            } finally {
                saving = false
            }
        }
    }

    LaunchedEffect(phase, calm) {
        if (phase != RecordingPhase.RECORDING) return@LaunchedEffect
        val interval = if (calm) CALM_METER_INTERVAL_MS else METER_INTERVAL_MS
        while (true) {
            elapsedMs = SystemClock.elapsedRealtime() - startedAt
            levels.add(VoiceNoteFormat.level(recorder.amplitude()))
            if (levels.size > WAVEFORM_BARS) levels.removeAt(0)
            delay(interval)
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            recorder.stop()
            pending?.delete()
            release()
        }
    }

    Overline("Voice note", color = palette.ember)
    if (anchor.quote.isNotBlank()) {
        Text("“${anchor.quote}”", style = hearthDisplay(16.sp), color = palette.textSecondary, maxLines = 4, overflow = TextOverflow.Ellipsis)
    } else {
        Text(anchor.chapter?.let { "At your place in $it" } ?: "At your place in the book", style = HearthText.Body, color = palette.textSecondary)
    }
    val linked = hold?.audiobookPositionMs ?: transport.positionMs.takeIf { transport.hasMedia }
    if (linked != null) {
        Text(
            "Your recording is kept apart from the narrator and linked to ${VoiceNoteFormat.clock(linked)} in the audiobook.",
            style = HearthText.Caption,
            color = palette.textSecondary,
        )
    }
    val status = when (phase) {
        RecordingPhase.READY -> "Ready to record"
        RecordingPhase.RECORDING -> "Recording"
        RecordingPhase.REVIEW -> "Review your recording"
    }
    Row(
        Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite },
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(status, style = HearthText.Label, color = palette.text)
        Text(VoiceNoteFormat.clock(elapsedMs), style = HearthText.Label, color = if (phase == RecordingPhase.RECORDING) palette.ember else palette.textSecondary)
    }
    VoiceLevels(levels, active = phase == RecordingPhase.RECORDING)
    when (phase) {
        RecordingPhase.READY -> {
            EmberButton("Record", onClick = { requestRecording() }, leadingIcon = Icons.Outlined.Mic, modifier = Modifier.fillMaxWidth())
            QuietButton("Close", onCancel, modifier = Modifier.fillMaxWidth())
        }
        RecordingPhase.RECORDING -> EmberButton("Stop", onClick = { finishRecording() }, leadingIcon = Icons.Filled.Stop, modifier = Modifier.fillMaxWidth())
        RecordingPhase.REVIEW -> {
            val file = pending
            if (file != null) {
                QuietButton(
                    if (preview.playingPath == file.absolutePath) "Stop playback" else "Play back",
                    onClick = { preview.toggle(file) },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(Hearth.Spacing.M)) {
                QuietButton("Discard", { discard() }, modifier = Modifier.weight(1f))
                EmberButton(if (saving) "Saving…" else "Save", onClick = { save() }, modifier = Modifier.weight(1f))
            }
        }
    }
    Text("Recordings stay on this device in this profile.", style = HearthText.Caption, color = palette.textTertiary)
    error?.let {
        Text(it, style = HearthText.Caption, color = palette.statusError, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
    }
}

@Composable
private fun VoiceLevels(levels: List<Float>, active: Boolean) {
    val palette = Hearth.palette
    val eink = Hearth.eink
    val bar = if (eink.monochrome) palette.text else if (active) palette.ember else palette.textSecondary
    val track = palette.hairline
    val radius = if (eink.sharpCorners) 0f else 2f
    Canvas(
        Modifier.fillMaxWidth().height(40.dp).semantics {
            contentDescription = if (active) "Microphone level" else "Recording waveform"
        },
    ) {
        val slot = size.width / WAVEFORM_BARS
        val width = (slot * 0.6f).coerceAtLeast(1f)
        val offset = WAVEFORM_BARS - levels.size
        for (index in 0 until WAVEFORM_BARS) {
            val level = levels.getOrNull(index - offset)
            val height = ((level ?: 0f) * size.height).coerceAtLeast(2f)
            drawRoundRect(
                color = if (level == null) track else bar,
                topLeft = Offset(index * slot + (slot - width) / 2f, (size.height - height) / 2f),
                size = Size(width, height),
                cornerRadius = CornerRadius(radius * density, radius * density),
            )
        }
    }
}

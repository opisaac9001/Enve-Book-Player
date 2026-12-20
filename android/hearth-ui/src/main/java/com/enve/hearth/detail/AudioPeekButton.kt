package com.enve.hearth.detail

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.enve.core.data.model.Book
import com.enve.engine.playback.AudioPeek
import com.enve.engine.playback.PlaybackFacade
import com.enve.hearth.design.Hearth
import com.enve.hearth.design.HearthText
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay

@Composable
internal fun AudioPeekButton(book: Book, playback: PlaybackFacade, onTrack: (Book, Long) -> Unit) {
    val palette = Hearth.palette
    var open by remember(book.uniqueKey) { mutableStateOf(false) }
    TextButton(onClick = { open = true }, modifier = Modifier.padding(horizontal = Hearth.Spacing.L)) {
        Text("Peek at audio", style = HearthText.Label, color = palette.text)
    }
    if (!open) return
    var sample by remember { mutableStateOf<AudioPeek?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var position by remember { mutableLongStateOf(0) }
    var playing by remember { mutableStateOf(false) }
    LaunchedEffect(book.uniqueKey, playback) {
        val audio = playback.audioPeek(book)
        if (audio == null) {
            error = "The first audio track is unavailable on this device."
            return@LaunchedEffect
        }
        sample = audio
        try {
            awaitCancellation()
        } finally {
            sample = null
            audio.close()
        }
    }
    LifecycleResumeEffect(Unit) {
        onPauseOrDispose {
            sample?.pause()
            playing = false
        }
    }
    LaunchedEffect(playing) {
        val audio = sample ?: return@LaunchedEffect
        if (!playing) return@LaunchedEffect
        while (audio.isPlaying) {
            position = audio.positionMs
            delay(250)
        }
        playing = false
    }
    AlertDialog(
        onDismissRequest = { open = false },
        title = { Text("Peek at the first track", style = HearthText.Label, color = palette.text) },
        containerColor = palette.bgElevated,
        text = {
            Column {
                Text(
                    "Your place and listening history stay unchanged until you track from here.",
                    style = HearthText.Body, color = palette.textSecondary,
                )
                sample?.let { audio ->
                    Slider(
                        value = position.toFloat(),
                        onValueChange = {
                            audio.pause()
                            playing = false
                            position = it.toLong()
                        },
                        onValueChangeFinished = { audio.seek(position) },
                        valueRange = 0f..audio.durationMs.toFloat(),
                    )
                    Text("${clock(position)} / ${clock(audio.durationMs)}", color = palette.text)
                    TextButton(onClick = {
                        error = null
                        if (playing) {
                            audio.pause()
                            playing = false
                        } else {
                            playing = audio.play()
                            if (!playing) error = "Pause any active playback before trying again."
                        }
                    }) {
                        Text(if (playing) "Pause" else "Play sample", color = palette.text)
                    }
                }
                error?.let { Text(it, color = palette.textSecondary) }
            }
        },
        confirmButton = {
            TextButton(enabled = sample != null, onClick = {
                sample?.pause()
                open = false
                onTrack(book, position)
            }) {
                Text("Track from here", color = palette.ember)
            }
        },
        dismissButton = {
            TextButton(onClick = { open = false }) { Text("Discard", color = palette.text) }
        },
    )
}

private fun clock(milliseconds: Long): String =
    android.text.format.DateUtils.formatElapsedTime(milliseconds / 1_000L)

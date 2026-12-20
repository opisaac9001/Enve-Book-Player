package com.enve.app.hearth

import android.media.MediaPlayer
import android.net.Uri
import com.enve.engine.playback.AudioPeek
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException

internal class LocalAudioPeek private constructor(
    private val player: MediaPlayer,
    private val busy: () -> Boolean,
) : AudioPeek {
    override val durationMs: Long = player.duration.toLong()
    override val positionMs: Long get() = player.currentPosition.toLong()
    override val isPlaying: Boolean get() = player.isPlaying

    override fun play(): Boolean {
        if (busy()) return false
        player.start()
        return true
    }

    override fun pause() {
        if (isPlaying) player.pause()
    }

    override fun seek(positionMs: Long) {
        player.seekTo(positionMs, MediaPlayer.SEEK_CLOSEST)
    }

    override fun close() = player.release()

    companion object {
        suspend fun open(uri: String, busy: () -> Boolean): LocalAudioPeek? {
            val file = Uri.parse(uri).takeIf { it.scheme == "file" }?.path ?: return null
            val player = MediaPlayer()
            var prepared = false
            try {
                withContext(Dispatchers.IO) {
                    player.setDataSource(file)
                    player.prepare()
                }
                if (player.duration <= 0) return null
                prepared = true
                return LocalAudioPeek(player, busy)
            } catch (_: IOException) {
                return null
            } catch (_: IllegalArgumentException) {
                return null
            } finally {
                if (!prepared) player.release()
            }
        }
    }
}

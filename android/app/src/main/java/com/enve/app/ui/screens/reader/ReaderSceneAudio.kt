package com.enve.app.ui.screens.reader

import android.content.Context
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.SystemClock
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import com.enve.app.data.reader.ReaderStudioProfile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.time.LocalDateTime
import java.util.UUID
import kotlin.math.abs

private const val CROSSFADE_MS = 1_800L
private const val STOP_FADE_MS = 1_200L
private const val DUCK_MS = 600L
private const val LEVEL_MS = 250L
private const val RAMP_STEP_MS = 40L
private const val PREVIEW_MS = 10_000L
private const val CALL_POLL_MS = 1_000L
private const val SLEEP_TICK_MS = 250L
private const val PAGE_SAMPLE_RATE = 22_050
private const val SAVED_SCENE_WAIT_MS = 5_000L
private const val OFFLINE = "Offline. This link needs a connection."

data class ReaderWeatherGlimpse(val weather: ReaderWeather, val id: Long)

data class ReaderSceneOffer(val sceneKey: String, val title: String)

@Stable
class ReaderSceneAudio internal constructor(
    private val context: Context,
    private val store: ReaderSceneSoundStore,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val audioManager = checkNotNull(context.getSystemService(AudioManager::class.java))
    private val connectivity = checkNotNull(context.getSystemService(ConnectivityManager::class.java))

    var settings by mutableStateOf(ReaderSceneSoundSettings())
        private set
    var selected by mutableStateOf<ReaderSoundSource?>(null)
        private set
    var level by mutableFloatStateOf(DEFAULT_SCENE_LEVEL)
        private set
    var activeSceneKey by mutableStateOf<String?>(null)
        private set
    var isPlaying by mutableStateOf(false)
        private set
    var isConnecting by mutableStateOf(false)
        private set
    var isPreviewing by mutableStateOf(false)
        private set
    var isImporting by mutableStateOf(false)
        private set
    var sleepMinutes by mutableStateOf<Int?>(null)
        private set
    var sleepRemainingMs by mutableStateOf<Long?>(null)
        private set
    var online by mutableStateOf(true)
        private set
    var errors by mutableStateOf<Map<String, String>>(emptyMap())
        private set
    var message by mutableStateOf<String?>(null)
        private set
    var glimpse by mutableStateOf<ReaderWeatherGlimpse?>(null)
        private set
    var offer by mutableStateOf<ReaderSceneOffer?>(null)
        private set

    private class Deck(val source: ReaderSoundSource, val player: ExoPlayer) {
        var gain = 0f
    }

    private class Restore(val source: ReaderSoundSource?, val level: Float, val playing: Boolean)

    private var deck: Deck? = null
    private var levelJob: Job? = null
    private var sleepJob: Job? = null
    private var previewJob: Job? = null
    private var pageJob: Job? = null
    private var pageTrack: AudioTrack? = null
    private var beforePreview: Restore? = null
    private var speaking = false
    private var foreground = true
    private var inCall = false
    private var lastTurnMs = 0L
    private var glimpseCounter = 0L

    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            scope.launch { online = true }
        }

        override fun onLost(network: Network) {
            scope.launch { online = isOnline() }
        }
    }

    internal fun start() {
        online = isOnline()
        connectivity.registerDefaultNetworkCallback(networkCallback)
        scope.launch {
            store.settings.collect { next ->
                settings = next
                val current = selected
                if (current != null && next.source(current.id) == null) {
                    halt(STOP_FADE_MS)
                    selected = null
                }
                retune()
            }
        }
        scope.launch {
            while (true) {
                delay(CALL_POLL_MS)
                val call = audioManager.mode == AudioManager.MODE_IN_CALL || audioManager.mode == AudioManager.MODE_IN_COMMUNICATION
                if (call != inCall) {
                    inCall = call
                    applyRunning()
                }
            }
        }
    }

    internal fun release() {
        connectivity.unregisterNetworkCallback(networkCallback)
        deck?.player?.release()
        deck = null
        pageTrack?.release()
        pageTrack = null
        scope.cancel()
    }

    internal fun onForeground(value: Boolean) {
        foreground = value
        applyRunning()
    }

    internal fun onSpeaking(value: Boolean) {
        if (speaking == value) return
        speaking = value
        retune(DUCK_MS)
    }

    fun select(source: ReaderSoundSource?) {
        cancelPreview()
        activeSceneKey = null
        message = null
        when {
            source == null -> {
                halt(STOP_FADE_MS)
                selected = null
            }
            isPlaying && !source.remote -> switchTo(source, level)
            else -> {
                if (deck?.source?.id != source.id) halt(STOP_FADE_MS)
                selected = source
            }
        }
        source?.weather?.let(::showGlimpse)
    }

    fun play() {
        val source = selected ?: return
        cancelPreview()
        switchTo(source, level)
    }

    fun stop() {
        cancelPreview()
        cancelSleep()
        halt(STOP_FADE_MS)
    }

    fun preview(source: ReaderSoundSource) {
        previewJob?.cancel()
        if (beforePreview == null) beforePreview = Restore(selected, level, deck != null)
        isPreviewing = true
        switchTo(source, level)
        previewJob = scope.launch {
            delay(PREVIEW_MS)
            previewJob = null
            finishPreview()
        }
    }

    fun setSleep(minutes: Int?) {
        cancelSleep()
        if (minutes == null) return
        sleepMinutes = minutes
        val endsAt = SystemClock.elapsedRealtime() + minutes * 60_000L
        sleepJob = scope.launch {
            while (true) {
                val remaining = endsAt - SystemClock.elapsedRealtime()
                sleepRemainingMs = remaining.coerceAtLeast(0L)
                if (remaining <= 0L) break
                val fading = remaining < READER_SLEEP_FADE_MS
                if (fading) retune(SLEEP_TICK_MS)
                delay(if (fading) SLEEP_TICK_MS else 1_000L)
            }
            sleepJob = null
            sleepMinutes = null
            cancelPreview()
            halt(STOP_FADE_MS)
            sleepRemainingMs = null
        }
    }

    fun applyScene(sceneKey: String) {
        cancelPreview()
        val binding = settings.binding(sceneKey)
        val source = settings.source(binding.sourceId)
        activeSceneKey = sceneKey
        when {
            source == null -> {
                halt(CROSSFADE_MS)
                selected = null
                level = binding.level
            }
            source.remote -> {
                if (deck?.source?.id != source.id) halt(CROSSFADE_MS)
                selected = source
                level = binding.level
                retune()
            }
            else -> switchTo(source, binding.level)
        }
        source?.weather?.let(::showGlimpse)
    }

    fun bindScene(sceneKey: String, binding: ReaderSceneSoundBinding) {
        save { it.binding(sceneKey, binding) }
        if (activeSceneKey == sceneKey && level != binding.level) {
            level = binding.level
            retune()
        }
    }

    fun previewSceneLevel(sceneKey: String, value: Float) {
        settings = settings.binding(sceneKey, settings.binding(sceneKey).copy(level = value))
        if (activeSceneKey == sceneKey) {
            level = value
            retune(0L)
        }
    }

    fun currentBinding(): ReaderSceneSoundBinding = ReaderSceneSoundBinding(selected?.id, level)

    fun bindSavedScene(name: String, binding: ReaderSceneSoundBinding, profiles: Flow<List<ReaderStudioProfile>>) {
        scope.launch {
            val profile = withTimeoutOrNull(SAVED_SCENE_WAIT_MS) {
                profiles.first { list -> list.any { it.name == name } }
            }?.firstOrNull { it.name == name } ?: return@launch
            val key = ReaderSceneKeys.profile(profile.id)
            save { it.binding(key, binding) }
            activeSceneKey = key
        }
    }

    fun forgetScene(sceneKey: String) {
        if (activeSceneKey == sceneKey) activeSceneKey = null
        save { it.forgettingScene(sceneKey) }
    }

    fun adjust(transform: (ReaderSceneSoundSettings) -> ReaderSceneSoundSettings) {
        settings = transform(settings)
        retune(0L)
    }

    fun save(transform: (ReaderSceneSoundSettings) -> ReaderSceneSoundSettings) {
        settings = transform(settings)
        retune()
        scope.launch {
            try {
                withContext(NonCancellable) { store.edit(transform) }
            } catch (_: IOException) {
                message = "Enve couldn't save sound settings on this device."
            }
        }
    }

    fun addStream(name: String, url: String): String? {
        if (settings.streams.size >= MAX_READER_STREAMS) return "You can save up to $MAX_READER_STREAMS links."
        return when (val link = checkReaderStreamLink(url)) {
            is ReaderStreamLink.Rejected -> link.reason
            is ReaderStreamLink.Accepted -> {
                if (settings.streams.any { it.url == link.url }) return "That link is already saved."
                val stream = ReaderSoundStream(UUID.randomUUID().toString(), name.trim().take(40).ifEmpty { link.host }, link.url)
                save { it.copy(streams = it.streams + stream) }
                null
            }
        }
    }

    fun removeStream(stream: ReaderSoundStream) {
        if (selected?.id == stream.sourceId) {
            stop()
            selected = null
        }
        errors = errors - stream.sourceId
        save { it.removingStream(stream.id) }
    }

    fun importFile(uri: Uri) {
        if (isImporting) return
        message = readerSoundImportProblem(settings.files.size, null)
        if (message != null) return
        isImporting = true
        scope.launch {
            try {
                val file = store.importSound(context.contentResolver, uri)
                select(file.toSource())
                message = "Added ${file.name}. It's saved to this profile and plays offline."
            } catch (error: ReaderSoundImportException) {
                message = error.message
            } catch (_: IOException) {
                message = "Enve couldn't import that file."
            } catch (_: SecurityException) {
                message = "Enve wasn't allowed to read that file."
            } finally {
                isImporting = false
            }
        }
    }

    fun removeFile(file: ReaderSoundFile) {
        if (selected?.id == file.sourceId) {
            stop()
            selected = null
        }
        errors = errors - file.sourceId
        save { it.removingFile(file.id) }
        scope.launch { withContext(NonCancellable) { store.deleteSound(file) } }
    }

    fun testPageSound(kind: ReaderPageTurn) {
        if (audioManager.ringerMode != AudioManager.RINGER_MODE_NORMAL) {
            message = "Page sounds stay quiet while your phone is on silent or vibrate."
            return
        }
        message = null
        val volume = if (kind == ReaderPageTurn.SINGLE) settings.pageVolume else settings.riffleVolume
        playTurn(kind, volume, speed = 0.3f, flips = 8)
    }

    internal fun onPageTurn(delta: Int) {
        val kind = readerPageTurn(delta) ?: return
        val now = SystemClock.elapsedRealtime()
        val speed = readerRustleSpeed(now - lastTurnMs)
        lastTurnMs = now
        val current = settings
        val volume = when (kind) {
            ReaderPageTurn.SINGLE -> current.pageVolume.takeIf { current.pageSounds }
            ReaderPageTurn.RIFFLE -> current.riffleVolume.takeIf { current.riffleSounds }
        } ?: return
        if (speaking || audioManager.ringerMode != AudioManager.RINGER_MODE_NORMAL) return
        playTurn(kind, volume, speed, abs(delta))
    }

    internal fun checkSuggestion(now: LocalDateTime, title: (String) -> String?) {
        val suggestion = settings.suggestion
        val epochDay = now.toLocalDate().toEpochDay()
        if (offer != null || !suggestion.isDue(now.hour * 60 + now.minute, epochDay)) return
        val name = title(suggestion.sceneKey) ?: return
        offer = ReaderSceneOffer(suggestion.sceneKey, name)
        save { it.copy(suggestion = it.suggestion.copy(lastOfferedEpochDay = epochDay)) }
    }

    internal fun takeOffer(): ReaderSceneOffer? = offer.also { offer = null }

    fun dismissOffer() {
        offer = null
    }

    internal fun glimpseFinished(id: Long) {
        if (glimpse?.id == id) glimpse = null
    }

    fun clearMessage() {
        message = null
    }

    private fun showGlimpse(weather: ReaderWeather) {
        if (settings.weatherGlimpses) glimpse = ReaderWeatherGlimpse(weather, ++glimpseCounter)
    }

    private fun switchTo(source: ReaderSoundSource, sceneLevel: Float) {
        selected = source
        level = sceneLevel
        errors = errors - source.id
        val current = deck
        if (current?.source?.id == source.id) {
            retune()
            return
        }
        if (source.remote && !online) {
            halt(STOP_FADE_MS)
            errors = errors + (source.id to OFFLINE)
            return
        }
        current?.let { retire(it, CROSSFADE_MS) }
        deck = Deck(source, buildPlayer(source))
        isPlaying = true
        retune(CROSSFADE_MS)
    }

    private fun buildPlayer(source: ReaderSoundSource): ExoPlayer {
        val player = ExoPlayer.Builder(context)
            .setAudioAttributes(
                AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build(),
                false,
            )
            .setHandleAudioBecomingNoisy(true)
            .build()
        player.volume = 0f
        player.repeatMode = Player.REPEAT_MODE_ONE
        player.addListener(object : Player.Listener {
            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                if (reason == Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_BECOMING_NOISY && deck?.player === player) stop()
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                if (deck?.player === player) isConnecting = source.remote && playbackState == Player.STATE_BUFFERING
            }

            override fun onPlayerError(error: PlaybackException) {
                if (deck?.player !== player) return
                levelJob?.cancel()
                player.release()
                deck = null
                isPlaying = false
                isConnecting = false
                errors = errors + (source.id to describe(error, source))
            }
        })
        player.setMediaItem(MediaItem.fromUri(source.uri))
        player.prepare()
        player.playWhenReady = foreground && !inCall
        return player
    }

    private fun describe(error: PlaybackException, source: ReaderSoundSource): String = when {
        source.imported && error.errorCode == PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND ->
            "This sound file is missing. Remove it and import it again."
        source.imported -> "This file didn't play as audio."
        !source.remote -> "This sound couldn't play."
        !isOnline() -> OFFLINE
        error.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED ||
            error.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT -> "Couldn't reach the server."
        error.errorCode == PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS ||
            error.errorCode == PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND -> "The server refused this stream."
        else -> "This link didn't play as audio."
    }

    private fun halt(fadeMs: Long) {
        val current = deck
        deck = null
        levelJob?.cancel()
        isPlaying = false
        isConnecting = false
        current?.let { retire(it, fadeMs) }
    }

    private fun retire(old: Deck, fadeMs: Long) {
        scope.launch {
            try {
                ramp(old.player, old.gain, 0f, fadeMs) { old.gain = it }
            } finally {
                old.player.release()
            }
        }
    }

    private fun retune(durationMs: Long = LEVEL_MS) {
        val current = deck ?: return
        val target = readerAmbientGain(settings.volume, level, speaking, readerSleepScale(sleepRemainingMs))
        levelJob?.cancel()
        levelJob = scope.launch { ramp(current.player, current.gain, target, durationMs) { current.gain = it } }
    }

    private suspend fun ramp(player: ExoPlayer, from: Float, to: Float, durationMs: Long, onStep: (Float) -> Unit) {
        val steps = (durationMs / RAMP_STEP_MS).coerceAtLeast(1L)
        for (step in 1..steps) {
            if (durationMs > 0L) delay(RAMP_STEP_MS)
            val value = from + (to - from) * step / steps
            player.volume = value
            onStep(value)
        }
    }

    private fun applyRunning() {
        deck?.player?.playWhenReady = foreground && !inCall
    }

    private fun finishPreview() {
        val restore = beforePreview ?: return
        beforePreview = null
        isPreviewing = false
        if (restore.playing && restore.source != null) switchTo(restore.source, restore.level) else halt(STOP_FADE_MS)
    }

    private fun cancelPreview() {
        previewJob?.cancel()
        previewJob = null
        beforePreview = null
        isPreviewing = false
    }

    private fun cancelSleep() {
        sleepJob?.cancel()
        sleepJob = null
        sleepMinutes = null
        if (sleepRemainingMs != null) {
            sleepRemainingMs = null
            retune()
        }
    }

    private fun playTurn(kind: ReaderPageTurn, volume: Float, speed: Float, flips: Int) {
        pageJob?.cancel()
        pageJob = scope.launch {
            val seed = System.nanoTime()
            val samples = withContext(Dispatchers.Default) {
                when (kind) {
                    ReaderPageTurn.SINGLE -> synthesizeRustle(PAGE_SAMPLE_RATE, speed, seed)
                    ReaderPageTurn.RIFFLE -> synthesizeRiffle(PAGE_SAMPLE_RATE, readerRiffleFlips(flips), seed)
                }
            }
            pageTrack?.release()
            pageTrack = null
            val track = try {
                AudioTrack.Builder()
                    .setAudioAttributes(
                        android.media.AudioAttributes.Builder()
                            .setUsage(android.media.AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
                            .setContentType(android.media.AudioAttributes.CONTENT_TYPE_SONIFICATION)
                            .build(),
                    )
                    .setAudioFormat(
                        AudioFormat.Builder()
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setSampleRate(PAGE_SAMPLE_RATE)
                            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                            .build(),
                    )
                    .setTransferMode(AudioTrack.MODE_STATIC)
                    .setBufferSizeInBytes(samples.size * 2)
                    .build()
            } catch (_: UnsupportedOperationException) {
                return@launch
            }
            pageTrack = track
            track.write(samples, 0, samples.size)
            track.setVolume(volume.coerceIn(0f, 1f))
            track.play()
            delay(samples.size * 1_000L / PAGE_SAMPLE_RATE + 100L)
            if (pageTrack === track) {
                track.release()
                pageTrack = null
            }
        }
    }

    private fun isOnline(): Boolean =
        connectivity.getNetworkCapabilities(connectivity.activeNetwork)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
}

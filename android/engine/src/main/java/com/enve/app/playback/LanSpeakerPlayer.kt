package com.enve.app.playback

import android.os.Looper
import android.os.SystemClock
import androidx.media3.common.C
import androidx.media3.common.DeviceInfo
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.SimpleBasePlayer
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

@androidx.annotation.OptIn(UnstableApi::class)
internal class LanSpeakerPlayer(
    private val scope: CoroutineScope,
    initial: PlaybackHandoff,
    initialDurationMs: Long,
    private val output: SpeakerOutput,
    private val onFailure: () -> Unit,
) : SimpleBasePlayer(Looper.getMainLooper()) {

    private val job = Job(scope.coroutineContext[Job])
    private val wakeups = Channel<Unit>(Channel.CONFLATED)
    private val durations = HashMap<Any, Long>()
    private val items = initial.mediaItems.toMutableList()
    private val uids = items.mapTo(mutableListOf<Any>(), ::newUid)

    private var index = initial.currentMediaItemIndex.coerceIn(0, items.lastIndex.coerceAtLeast(0))
    private var playIntent = initial.playWhenReady
    private var playIntentReason = Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST
    private var phase = if (items.isEmpty()) Player.STATE_IDLE else Player.STATE_BUFFERING
    private var repeat = initial.repeatMode
    private val shuffle = initial.shuffleModeEnabled
    private var parameters = initial.playbackParameters
    private var autoTransition = false

    private var pendingSeekMs: Long? = initial.currentPositionMs.coerceAtLeast(0L)
    private var expectation: LanSpeakerExpectation? = null
    private var loadedUid: Any? = null
    private var loadedSpeed = 0f
    private var reloadRequired = false
    private var speakerStopped = false
    private var sentPlay = false
    private var commandAtMs = 0L
    private var revision = 0L
    private var confirmAttempts = 0
    private var regressionStrikes = 0
    private var missingPositionSince: Long? = null
    private var started = false
    private var failed = false

    private var confirmedUid: Any? = uids.getOrNull(index)
    private var confirmedPositionMs = initial.currentPositionMs.coerceAtLeast(0L)
    private var confirmedAtMs = 0L
    private var confirmedPlaying = false
    private var confirmedSpeed = initial.playbackParameters.speed
    private var confirmedUri: String? = null

    init {
        if (initialDurationMs > 0L) durations[uids[index]] = initialDurationMs
    }

    fun begin() {
        verifyApplicationThread()
        if (started) return
        started = true
        scope.launch(job + Dispatchers.Main.immediate) { drive() }
    }

    val checkpointMs: Long?
        get() = confirmedPositionMs.takeIf { currentUid() === confirmedUid }

    fun snapshot(): PlaybackHandoff {
        verifyApplicationThread()
        val confirmedIndex = uids.indexOfFirst { it === confirmedUid }
        return PlaybackHandoff(
            mediaItems = items.toList(),
            currentMediaItemIndex = if (confirmedIndex >= 0) confirmedIndex else index,
            currentPositionMs = if (confirmedIndex >= 0) confirmedPositionMs else pendingSeekMs ?: 0L,
            playWhenReady = playIntent && phase != Player.STATE_ENDED && phase != Player.STATE_IDLE,
            repeatMode = repeat,
            shuffleModeEnabled = shuffle,
            playbackParameters = parameters,
        )
    }

    override fun getState(): State {
        val effectivePhase = if (items.isEmpty() && phase != Player.STATE_IDLE) Player.STATE_ENDED else phase
        val playlist = items.indices.map { i ->
            MediaItemData.Builder(uids[i])
                .setMediaItem(items[i])
                .setDurationUs(durations[uids[i]]?.let(Util::msToUs) ?: C.TIME_UNSET)
                .setIsSeekable(true)
                .setIsDynamic(false)
                .build()
        }
        val builder = State.Builder()
            .setAvailableCommands(AVAILABLE_COMMANDS)
            .setPlayWhenReady(playIntent, playIntentReason)
            .setPlaybackState(effectivePhase)
            .setIsLoading(effectivePhase == Player.STATE_BUFFERING)
            .setRepeatMode(repeat)
            .setShuffleModeEnabled(shuffle)
            .setPlaybackParameters(parameters)
            .setDeviceInfo(REMOTE_DEVICE)
            .setPlaylist(playlist)
        if (items.isNotEmpty()) {
            builder.setCurrentMediaItemIndex(index).setContentPositionMs(displayPositionMs())
        }
        if (autoTransition) {
            autoTransition = false
            builder.setPositionDiscontinuity(Player.DISCONTINUITY_REASON_AUTO_TRANSITION, 0L)
        }
        return builder.build()
    }

    override fun handleSetPlayWhenReady(playWhenReady: Boolean): ListenableFuture<*> {
        playIntent = playWhenReady
        playIntentReason = Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST
        return touch()
    }

    override fun handlePrepare(): ListenableFuture<*> {
        if (phase == Player.STATE_IDLE && items.isNotEmpty()) {
            phase = Player.STATE_BUFFERING
            reloadRequired = true
        }
        return touch()
    }

    override fun handleStop(): ListenableFuture<*> {
        if (items.isNotEmpty()) pendingSeekMs = displayPositionMs()
        expectation = null
        reloadRequired = true
        phase = Player.STATE_IDLE
        return touch()
    }

    override fun handleRelease(): ListenableFuture<*> {
        job.cancel()
        return Futures.immediateVoidFuture()
    }

    override fun handleSetRepeatMode(repeatMode: Int): ListenableFuture<*> {
        repeat = repeatMode
        return touch()
    }

    override fun handleSetPlaybackParameters(playbackParameters: PlaybackParameters): ListenableFuture<*> {
        if (playbackParameters.speed != parameters.speed && items.isNotEmpty()) {
            pendingSeekMs = displayPositionMs()
            expectation = null
            if (phase == Player.STATE_READY) phase = Player.STATE_BUFFERING
        }
        parameters = playbackParameters
        return touch()
    }

    override fun handleSeek(mediaItemIndex: Int, positionMs: Long, seekCommand: Int): ListenableFuture<*> {
        if (mediaItemIndex == C.INDEX_UNSET || mediaItemIndex >= items.size) return Futures.immediateVoidFuture()
        index = mediaItemIndex
        pendingSeekMs = if (positionMs == C.TIME_UNSET) 0L else positionMs.coerceAtLeast(0L)
        expectation = null
        confirmAttempts = 0
        if (phase == Player.STATE_READY || phase == Player.STATE_ENDED) phase = Player.STATE_BUFFERING
        return touch()
    }

    override fun handleSetMediaItems(
        mediaItems: List<MediaItem>,
        startIndex: Int,
        startPositionMs: Long,
    ): ListenableFuture<*> {
        val keepPosition = startIndex == C.INDEX_UNSET
        val keptPositionMs = if (items.isEmpty()) 0L else displayPositionMs()
        durations.clear()
        items.clear()
        uids.clear()
        items.addAll(mediaItems)
        mediaItems.mapTo(uids, ::newUid)
        expectation = null
        if (items.isEmpty()) {
            index = 0
            pendingSeekMs = null
            if (phase != Player.STATE_IDLE) phase = Player.STATE_ENDED
        } else {
            index = (if (keepPosition) index else startIndex).coerceIn(0, items.lastIndex)
            pendingSeekMs = when {
                keepPosition -> keptPositionMs
                startPositionMs == C.TIME_UNSET -> 0L
                else -> startPositionMs.coerceAtLeast(0L)
            }
            confirmedUid = currentUid()
            confirmedPositionMs = pendingSeekMs ?: 0L
            confirmedPlaying = false
            if (phase != Player.STATE_IDLE) phase = Player.STATE_BUFFERING
        }
        return touch()
    }

    override fun handleAddMediaItems(index: Int, mediaItems: List<MediaItem>): ListenableFuture<*> {
        val wasEmpty = items.isEmpty()
        items.addAll(index, mediaItems)
        uids.addAll(index, mediaItems.map(::newUid))
        if (wasEmpty) {
            this.index = 0
            pendingSeekMs = 0L
            if (phase == Player.STATE_ENDED) phase = Player.STATE_BUFFERING
        } else if (index <= this.index) {
            this.index += mediaItems.size
        }
        return touch()
    }

    override fun handleMoveMediaItems(fromIndex: Int, toIndex: Int, newIndex: Int): ListenableFuture<*> {
        val currentUid = currentUid()
        val movedItems = items.subList(fromIndex, toIndex).toList()
        val movedUids = uids.subList(fromIndex, toIndex).toList()
        items.subList(fromIndex, toIndex).clear()
        uids.subList(fromIndex, toIndex).clear()
        items.addAll(newIndex, movedItems)
        uids.addAll(newIndex, movedUids)
        index = uids.indexOfFirst { it === currentUid }.coerceAtLeast(0)
        return touch()
    }

    override fun handleRemoveMediaItems(fromIndex: Int, toIndex: Int): ListenableFuture<*> {
        val currentRemoved = index in fromIndex until toIndex
        uids.subList(fromIndex, toIndex).forEach { durations.remove(it) }
        items.subList(fromIndex, toIndex).clear()
        uids.subList(fromIndex, toIndex).clear()
        when {
            items.isEmpty() -> {
                index = 0
                pendingSeekMs = null
                expectation = null
                if (phase != Player.STATE_IDLE) phase = Player.STATE_ENDED
            }
            currentRemoved && fromIndex <= items.lastIndex -> {
                index = fromIndex
                pendingSeekMs = 0L
                expectation = null
                if (phase != Player.STATE_IDLE) phase = Player.STATE_BUFFERING
            }
            currentRemoved -> {
                index = items.lastIndex
                pendingSeekMs = null
                expectation = null
                if (phase != Player.STATE_IDLE) phase = Player.STATE_ENDED
            }
            index >= toIndex -> index -= toIndex - fromIndex
        }
        return touch()
    }

    private fun touch(): ListenableFuture<*> {
        revision++
        wakeups.trySend(Unit)
        return Futures.immediateVoidFuture()
    }

    private fun newUid(item: MediaItem): Any = Any().also { uid ->
        item.mediaMetadata.durationMs?.takeIf { it > 0L }?.let { durations[uid] = it }
    }

    private fun now(): Long = SystemClock.elapsedRealtime()

    private fun currentUid(): Any? = uids.getOrNull(index)

    private fun displayPositionMs(): Long {
        pendingSeekMs?.let { return it }
        expectation?.let { return it.targetMs }
        val uid = currentUid() ?: return 0L
        return if (uid === confirmedUid) estimatedConfirmedPositionMs() else 0L
    }

    private fun estimatedConfirmedPositionMs(): Long {
        val advancedMs = if (confirmedPlaying) ((now() - confirmedAtMs) * confirmedSpeed).toLong() else 0L
        val positionMs = confirmedPositionMs + advancedMs.coerceAtLeast(0L)
        return durations[confirmedUid]?.let { positionMs.coerceAtMost(it) } ?: positionMs
    }

    private suspend fun drive() {
        var failures = 0
        while (!failed) {
            try {
                reconcile()
                poll()
                failures = 0
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (++failures > MAX_TRANSIENT_FAILURES) {
                    fail()
                    return
                }
                delay(RETRY_DELAY_MS * failures)
                continue
            }
            if (failed) return
            withTimeoutOrNull(pollIntervalMs()) { wakeups.receive() }
        }
    }

    private fun pollIntervalMs(): Long = when {
        expectation != null || phase == Player.STATE_BUFFERING -> CONFIRMING_POLL_MS
        phase == Player.STATE_READY && playIntent -> PLAYING_POLL_MS
        else -> IDLE_POLL_MS
    }

    private suspend fun reconcile() {
        while (true) {
            val uid = currentUid()
            if (uid == null || phase == Player.STATE_IDLE || phase == Player.STATE_ENDED) {
                if (sentPlay) {
                    output.pause()
                    sentPlay = false
                    commandAtMs = now()
                }
                return
            }
            val resumeFromStop = speakerStopped && (playIntent || pendingSeekMs != null)
            if (uid !== loadedUid || reloadRequired || resumeFromStop || parameters.speed != loadedSpeed) {
                load(uid)
                continue
            }
            val seekMs = pendingSeekMs
            if (seekMs != null) {
                output.seek(seekMs, playIntent)
                if (pendingSeekMs == seekMs) pendingSeekMs = null
                commandAtMs = now()
                expectation = LanSpeakerExpectation(seekMs, commandAtMs, sentPlay, staleUri = null, reload = false)
                continue
            }
            if (sentPlay != playIntent) {
                val play = playIntent
                if (play) output.play() else output.pause()
                sentPlay = play
                commandAtMs = now()
                expectation = expectation?.copy(playing = play, issuedAtMs = commandAtMs)
                continue
            }
            return
        }
    }

    private suspend fun load(uid: Any) {
        val item = items[uids.indexOfFirst { it === uid }]
        val positionMs = displayPositionMs()
        val play = playIntent
        val speed = parameters.speed
        val staleUri = if (uid === confirmedUid) null else confirmedUri
        output.load(item, durations[uid] ?: C.TIME_UNSET, positionMs, play, speed)
        loadedUid = uid
        loadedSpeed = speed
        reloadRequired = false
        speakerStopped = false
        sentPlay = play
        if (pendingSeekMs == positionMs) pendingSeekMs = null
        commandAtMs = now()
        expectation = LanSpeakerExpectation(positionMs, commandAtMs, play, staleUri, reload = true)
    }

    private suspend fun poll() {
        val uid = loadedUid ?: return
        if (uid !== currentUid()) return
        if (phase != Player.STATE_BUFFERING && phase != Player.STATE_READY) return
        val requestRevision = revision
        val status = output.status()
        if (requestRevision != revision || uid !== loadedUid) return
        status.durationMs?.takeIf { it > 0L }?.let { durations[uid] = it }
        val nowMs = now()
        val estimateMs = if (uid === confirmedUid) estimatedConfirmedPositionMs() else 0L
        val reading = status.read(expectation, nowMs, parameters.speed, estimateMs, durations[uid])
        if (reading !is LanSpeakerReading.Pending) missingPositionSince = null
        when (reading) {
            LanSpeakerReading.Pending -> awaitConfirmation(nowMs)
            is LanSpeakerReading.Progress -> {
                confirm(uid, reading.positionMs, reading.playing, status.uri, nowMs)
                speakerStopped = status.state == "STOPPED"
            }
            is LanSpeakerReading.Regressed -> if (++regressionStrikes >= REGRESSION_STRIKES) fail()
            LanSpeakerReading.Completed ->
                if (confirmedPlaying) complete(uid, estimateMs, nowMs) else stoppedExternally(nowMs)
            LanSpeakerReading.Stopped -> stoppedExternally(nowMs)
        }
        if (!failed) invalidateState()
    }

    private fun awaitConfirmation(nowMs: Long) {
        val pending = expectation
        if (pending == null) {
            val since = missingPositionSince ?: nowMs.also { missingPositionSince = it }
            if (nowMs - since >= CONFIRM_TIMEOUT_MS) fail()
            return
        }
        if (nowMs - pending.issuedAtMs < CONFIRM_TIMEOUT_MS) return
        if (++confirmAttempts > MAX_CONFIRM_ATTEMPTS) {
            fail()
            return
        }
        expectation = null
        pendingSeekMs = pending.targetMs
        if (pending.reload) reloadRequired = true
    }

    private fun confirm(uid: Any, positionMs: Long, playing: Boolean, uri: String?, nowMs: Long) {
        expectation = null
        confirmAttempts = 0
        regressionStrikes = 0
        speakerStopped = false
        confirmedUid = uid
        confirmedPositionMs = positionMs
        confirmedAtMs = nowMs
        confirmedPlaying = playing
        confirmedSpeed = parameters.speed
        confirmedUri = uri
        if (phase == Player.STATE_BUFFERING) phase = Player.STATE_READY
        if (playing != playIntent && nowMs - commandAtMs > COMMAND_GRACE_MS) {
            playIntent = playing
            playIntentReason = Player.PLAY_WHEN_READY_CHANGE_REASON_REMOTE
            sentPlay = playing
        }
    }

    private fun complete(uid: Any, estimateMs: Long, nowMs: Long) {
        expectation = null
        reloadRequired = true
        speakerStopped = true
        sentPlay = false
        confirmedPlaying = false
        confirmedAtMs = nowMs
        val next = nextIndexAfterCompletion()
        if (next == null) {
            confirmedUid = uid
            confirmedPositionMs = durations[uid] ?: estimateMs
            phase = Player.STATE_ENDED
            return
        }
        index = next
        pendingSeekMs = 0L
        confirmedUid = uids[next]
        confirmedPositionMs = 0L
        phase = Player.STATE_BUFFERING
        autoTransition = true
        wakeups.trySend(Unit)
    }

    private fun nextIndexAfterCompletion(): Int? = when (repeat) {
        Player.REPEAT_MODE_ONE -> index
        Player.REPEAT_MODE_ALL -> (index + 1) % items.size
        else -> (index + 1).takeIf { it < items.size }
    }

    private fun stoppedExternally(nowMs: Long) {
        if (playIntent && nowMs - commandAtMs <= COMMAND_GRACE_MS) return
        speakerStopped = true
        sentPlay = false
        confirmedPlaying = false
        if (playIntent) {
            playIntent = false
            playIntentReason = Player.PLAY_WHEN_READY_CHANGE_REASON_REMOTE
        }
    }

    private fun fail() {
        if (failed) return
        failed = true
        onFailure()
    }

    private companion object {
        val AVAILABLE_COMMANDS: Player.Commands = Player.Commands.Builder()
            .addAll(
                Player.COMMAND_PLAY_PAUSE,
                Player.COMMAND_PREPARE,
                Player.COMMAND_STOP,
                Player.COMMAND_RELEASE,
                Player.COMMAND_SEEK_TO_DEFAULT_POSITION,
                Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM,
                Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM,
                Player.COMMAND_SEEK_TO_PREVIOUS,
                Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM,
                Player.COMMAND_SEEK_TO_NEXT,
                Player.COMMAND_SEEK_TO_MEDIA_ITEM,
                Player.COMMAND_SEEK_BACK,
                Player.COMMAND_SEEK_FORWARD,
                Player.COMMAND_SET_SPEED_AND_PITCH,
                Player.COMMAND_SET_REPEAT_MODE,
                Player.COMMAND_GET_CURRENT_MEDIA_ITEM,
                Player.COMMAND_GET_TIMELINE,
                Player.COMMAND_GET_METADATA,
                Player.COMMAND_SET_MEDIA_ITEM,
                Player.COMMAND_CHANGE_MEDIA_ITEMS,
            )
            .build()
        val REMOTE_DEVICE: DeviceInfo = DeviceInfo.Builder(DeviceInfo.PLAYBACK_TYPE_REMOTE).build()
        const val CONFIRMING_POLL_MS = 500L
        const val PLAYING_POLL_MS = 1_000L
        const val IDLE_POLL_MS = 2_500L
        const val COMMAND_GRACE_MS = 3_000L
        const val CONFIRM_TIMEOUT_MS = 10_000L
        const val MAX_CONFIRM_ATTEMPTS = 2
        const val MAX_TRANSIENT_FAILURES = 3
        const val RETRY_DELAY_MS = 750L
        const val REGRESSION_STRIKES = 3
    }
}

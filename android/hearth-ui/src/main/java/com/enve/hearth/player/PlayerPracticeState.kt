package com.enve.hearth.player

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.os.SystemClock
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.enve.engine.playback.PlaybackStop
import com.enve.engine.playback.ReadAloudLyricLine
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

@Stable
class PlayerPracticeState internal constructor() {
    private var loopState by mutableStateOf<PracticeLoop?>(null)
    var loop: PracticeLoop?
        get() = loopState
        set(value) {
            if (value == loopState) return
            loopState = value
            edited()
        }
    private var recoveryState by mutableStateOf<PlayerRecovery?>(null)
    var recovery: PlayerRecovery?
        get() = recoveryState
        set(value) {
            if (value == recoveryState) return
            recoveryState = value
            edited()
        }
    var previewMs by mutableStateOf<Long?>(null)
    var held by mutableStateOf<BookPosition?>(null)
        private set
    var browse by mutableStateOf<BookPosition?>(null)
        private set
    var browsing by mutableStateOf(false)
        private set
    private var hiddenState by mutableStateOf<Set<LandmarkKind>>(emptySet())
    var hiddenLandmarks: Set<LandmarkKind>
        get() = hiddenState
        set(value) {
            if (value == hiddenState) return
            hiddenState = value
            edited()
        }
    var sleepStarts by mutableStateOf<List<BookPosition>>(emptyList())
        private set
    var ownStops by mutableStateOf<List<StopPoint>>(emptyList())
        private set
    var clubStops by mutableStateOf<List<StopPoint>>(emptyList())
        private set
    var autoStop by mutableStateOf(true)
        private set
    var stopReached by mutableStateOf<StopPoint?>(null)
        private set
    val stops: List<StopPoint>
        get() = (ownStops + clubStops).sortedBy { it.positionMs }
    internal var restoringLoop = false
        private set
    internal var releasedStopId: String? = null
        private set
    private val tracker = PlayerRecoveryTracker()
    private val launchChecked = HashSet<String>()
    private val revisions = MutableStateFlow(0L)
    internal val edits: StateFlow<Long> = revisions.asStateFlow()
    private var saved = PlayerRecall()
    internal var bookKey: String? = null
        private set

    fun observe(sample: PlaybackSample, clockMs: Long) {
        val key = sample.bookKey
        if (key != null && key != bookKey) switchBook(key)
        tracker.observe(sample, clockMs)?.let { recovery = it }
        val started = tracker.sleepStartedMs
        if (key != null && started != null) {
            val start = BookPosition(key, started)
            if (start !in sleepStarts) {
                sleepStarts = (sleepStarts + start).takeLast(MAX_SLEEP_STARTS)
                edited()
            }
        }
        if (sample.playing && previewMs == null) recovery = null
        if (recovery == null) offerLongBreak(clockMs)
        val released = releasedStopId
        if (key != null && released != null && PlayerPracticePolicy.rearms(stops.firstOrNull { it.id == released }, sample.positionMs)) {
            releasedStopId = null
            edited()
        }
    }

    internal fun restore(recall: PlayerRecall) {
        saved = recall
        hiddenState = recall.hiddenLandmarks
        bookKey?.let(::loadBook)
    }

    internal fun snapshot(): PlayerRecall {
        val base = saved.copy(hiddenLandmarks = hiddenLandmarks)
        saved = bookKey?.let { base.with(it, currentBook(it)) } ?: base
        return saved
    }

    internal fun armedStops(lines: List<ReadAloudLyricLine>): List<Long> =
        if (autoStop) PlayerPracticePolicy.armedStops(stops, releasedStopId, lines) else emptyList()

    fun addStop(positionMs: Long, label: String) {
        if (bookKey == null) return
        val stop = PlayerPracticePolicy.ownStop(positionMs, label, ownStops) ?: return
        ownStops = (ownStops + stop).sortedBy { it.positionMs }
        edited()
    }

    fun removeStop(stop: StopPoint) {
        ownStops = ownStops.filterNot { it.id == stop.id }
        if (releasedStopId == stop.id) releasedStopId = null
        if (stopReached?.id == stop.id) stopReached = null
        edited()
    }

    fun enableAutoStop(enabled: Boolean) {
        if (enabled == autoStop) return
        autoStop = enabled
        edited()
    }

    internal fun replaceClubStops(bookKey: String, stops: List<StopPoint>) {
        if (bookKey != this.bookKey || stops == clubStops) return
        clubStops = stops
        if (stopReached?.checkpoint != null && stops.none { it.id == stopReached?.id }) stopReached = null
        edited()
    }

    internal fun reached(stop: PlaybackStop, lines: List<ReadAloudLyricLine>) {
        if (stop.bookKey != bookKey) return
        val point = PlayerPracticePolicy.stopReached(stops, lines, stop.positionMs) ?: return
        stopReached = point
        releasedStopId = point.id
        edited()
    }

    fun continuePastStop(vm: HearthPlayerViewModel) {
        val point = stopReached ?: return
        stopReached = null
        if (bookKey == vm.nowPlaying.value?.bookKey && releasedStopId == point.id && !vm.transport.value.isPlaying) vm.togglePlay()
    }

    fun dismissStop() {
        stopReached = null
    }

    fun completeClubStop(stop: StopPoint) {
        val key = bookKey ?: return
        replaceClubStops(key, clubStops.filterNot { it.id == stop.id })
        if (stopReached?.id == stop.id) stopReached = null
    }

    fun offerLongBreak(clockMs: Long) {
        tracker.longBreak(clockMs)?.let { recovery = it }
    }

    fun offerLaunchBreak(bookKey: String, positionMs: Long, lastListenedAtMs: Long?, nowMs: Long) {
        if (!launchChecked.add(bookKey) || recovery != null) return
        PlayerPracticePolicy.launchBreak(bookKey, positionMs, lastListenedAtMs, nowMs)?.let {
            recovery = it
            tracker.markOffered()
        }
    }

    fun startLoop(vm: HearthPlayerViewModel) {
        val current = loop?.takeIf { it.ready && it.bookKey == vm.nowPlaying.value?.bookKey } ?: return
        val start = current.startMs ?: return
        restoringLoop = true
        loop = current.copy(running = true)
        browse = null
        vm.setSpeed(current.speed)
        vm.seekTo(start)
        if (!vm.transport.value.isPlaying) vm.togglePlay()
    }

    fun setLoopSpeed(vm: HearthPlayerViewModel, speed: Float) {
        val current = loop ?: return
        loop = current.copy(speed = speed)
        if (current.running && current.bookKey == vm.nowPlaying.value?.bookKey) vm.setSpeed(speed)
    }

    fun releaseLoop(vm: HearthPlayerViewModel) {
        val current = loop ?: return
        loop = current.copy(running = false)
        if (restoringLoop && current.bookKey == vm.nowPlaying.value?.bookKey) vm.setSpeed(current.returnSpeed)
        restoringLoop = false
    }

    fun exitLoop(vm: HearthPlayerViewModel) {
        val current = loop ?: return
        loop = null
        val restoreSpeed = restoringLoop
        restoringLoop = false
        if (current.bookKey != vm.nowPlaying.value?.bookKey) return
        if (restoreSpeed) vm.setSpeed(current.returnSpeed)
        vm.seekTo(current.returnPositionMs)
    }

    fun resumeAt(vm: HearthPlayerViewModel, positionMs: Long) {
        val current = recovery ?: return
        if (current.bookKey != vm.nowPlaying.value?.bookKey) return
        recovery = null
        previewMs = null
        vm.seekTo(positionMs)
        if (!vm.transport.value.isPlaying) vm.togglePlay()
    }

    fun jumpTo(vm: HearthPlayerViewModel, targetMs: Long) {
        val key = vm.nowPlaying.value?.bookKey ?: return
        held = PlayerTimelinePolicy.holdBeforeJump(held, key, vm.transport.value.positionMs, targetMs)
        browse = null
        vm.seekTo(targetMs)
    }

    fun holdHere(vm: HearthPlayerViewModel) {
        val key = vm.nowPlaying.value?.bookKey ?: return
        held = BookPosition(key, vm.transport.value.positionMs)
    }

    fun returnToHeld(vm: HearthPlayerViewModel) {
        val target = held?.takeIf { it.bookKey == vm.nowPlaying.value?.bookKey } ?: return
        held = null
        browse = null
        vm.seekTo(target.positionMs)
    }

    fun keepLive() {
        held = null
    }

    fun enableBrowsing(enabled: Boolean) {
        browsing = enabled
        if (!enabled) browse = null
    }

    fun browseTo(vm: HearthPlayerViewModel, positionMs: Long) {
        val key = vm.nowPlaying.value?.bookKey ?: return
        browse = BookPosition(key, positionMs.coerceIn(0L, vm.transport.value.durationMs.coerceAtLeast(0L)))
    }

    fun followAudio() {
        browse = null
    }

    internal fun leavePlayer(vm: HearthPlayerViewModel) {
        browse = null
        if (restoringLoop && loop?.bookKey == vm.nowPlaying.value?.bookKey) exitLoop(vm)
    }

    private fun switchBook(key: String) {
        bookKey?.let { saved = saved.with(it, currentBook(it)) }
        bookKey = key
        if (recoveryState?.bookKey != key) recoveryState = null
        if (held?.bookKey != key) held = null
        if (browse?.bookKey != key) browse = null
        previewMs = null
        loadBook(key)
        edited()
    }

    private fun loadBook(key: String) {
        val book = saved.books[key] ?: BookRecall()
        loopState = book.loop?.takeIf { it.bookKey == key }
        restoringLoop = book.loopOwnsSpeed && loopState != null
        sleepStarts = book.sleepStarts.map { BookPosition(key, it) }
        if (recoveryState == null) recoveryState = book.sleepStop?.takeIf { it.bookKey == key }
        ownStops = book.ownStops
        clubStops = book.clubStops
        autoStop = book.autoStop
        releasedStopId = book.releasedStopId
        stopReached = null
    }

    private fun currentBook(key: String) = BookRecall(
        loop = loop?.takeIf { it.bookKey == key },
        loopOwnsSpeed = restoringLoop && loop?.bookKey == key,
        sleepStarts = sleepStarts.filter { it.bookKey == key }.map { it.positionMs },
        sleepStop = (recovery as? PlayerRecovery.SleepStop)?.takeIf { it.bookKey == key },
        ownStops = ownStops,
        clubStops = clubStops,
        autoStop = autoStop,
        releasedStopId = releasedStopId,
    )

    private fun edited() {
        revisions.value += 1
    }

    private companion object {
        const val MAX_SLEEP_STARTS = 12
    }
}

@Composable
fun PlayerPracticeEffects(vm: HearthPlayerViewModel, practice: PlayerPracticeState) {
    val loop = practice.loop
    val loopStart = loop?.startMs
    val loopEnd = loop?.endMs
    val loopRunning = loop?.running == true
    LaunchedEffect(practice, loopRunning, loopStart, loopEnd) {
        if (!loopRunning || loopStart == null || loopEnd == null) return@LaunchedEffect
        var entered = false
        vm.transport.collectLatest { transport ->
            if (!transport.isPlaying) return@collectLatest
            val wait = PlayerPracticePolicy.wrapDelayMs(transport.positionMs, transport.speed, loopStart, loopEnd)
            if (wait == null) {
                if (entered) practice.releaseLoop(vm)
                return@collectLatest
            }
            entered = true
            delay(wait)
            if (vm.nowPlaying.value?.bookKey == loop.bookKey && vm.transport.value.isPlaying) vm.seekTo(loopStart)
        }
    }

    val context = LocalContext.current
    DisposableEffect(practice) {
        onDispose {
            practice.previewMs = null
            if (context.findActivity()?.isChangingConfigurations != true) practice.leavePlayer(vm)
        }
    }

    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(practice, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                if (practice.recovery == null) practice.offerLongBreak(SystemClock.elapsedRealtime())
                delay(LONG_BREAK_POLL_MS)
            }
        }
    }

    val bookKey = vm.nowPlaying.collectAsStateWithLifecycle().value?.bookKey
    LaunchedEffect(practice, bookKey) {
        val key = bookKey ?: return@LaunchedEffect
        val ready = withTimeoutOrNull(LAUNCH_SETTLE_MS) { vm.transport.first { it.hasMedia && it.durationMs > 0 } }
        if (ready == null || ready.isPlaying || vm.nowPlaying.value?.bookKey != key) return@LaunchedEffect
        practice.offerLaunchBreak(key, ready.positionMs, vm.lastListenedAtMs(key), System.currentTimeMillis())
    }

    val preview = practice.previewMs
    LaunchedEffect(practice, preview) {
        if (preview == null) return@LaunchedEffect
        val recovery = practice.recovery
        if (recovery == null || recovery.bookKey != vm.nowPlaying.value?.bookKey || vm.transport.value.isPlaying) {
            practice.previewMs = null
            return@LaunchedEffect
        }
        try {
            vm.seekTo(preview)
            if (!vm.transport.value.isPlaying) vm.togglePlay()
            withTimeoutOrNull(PREVIEW_SETTLE_MS) { vm.transport.first { it.isPlaying } }
            delay(PlayerPracticePolicy.PREVIEW_MS)
        } finally {
            if (PlayerPracticePolicy.restoresAfterAudition(recovery, practice.recovery, vm.nowPlaying.value?.bookKey)) {
                vm.seekTo(recovery.stoppedMs)
                if (vm.transport.value.isPlaying) vm.togglePlay()
            }
        }
        withTimeoutOrNull(PREVIEW_SETTLE_MS) { vm.transport.first { !it.isPlaying } }
        practice.previewMs = null
    }
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

private const val LONG_BREAK_POLL_MS = 30_000L
private const val PREVIEW_SETTLE_MS = 2_000L
private const val LAUNCH_SETTLE_MS = 5_000L

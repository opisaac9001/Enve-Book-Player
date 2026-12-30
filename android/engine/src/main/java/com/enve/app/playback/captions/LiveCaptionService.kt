package com.enve.app.playback.captions

import com.enve.app.playback.clips.AudiobookClipService
import com.enve.app.playback.clips.ClipSourceTrack
import com.enve.app.playback.clips.clipSegments
import com.enve.app.storyalign.audio.AudioWindowDecoder
import com.enve.app.storyalign.transcribe.WhisperContext
import com.enve.core.data.local.BookCacheDao
import com.enve.core.data.local.toBook
import com.enve.core.di.ApplicationScope
import com.enve.engine.playback.AudiobookClipException
import com.enve.engine.playback.ClipTranscriptionModel
import com.enve.engine.playback.LiveCaptionCue
import com.enve.engine.playback.LiveCaptionPause
import com.enve.engine.playback.LiveCaptionsFacade
import com.enve.engine.playback.LiveCaptionsState
import com.enve.engine.playback.PlaybackFacade
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class LiveCaptionService @Inject constructor(
    private val clips: AudiobookClipService,
    private val decoder: AudioWindowDecoder,
    private val playback: PlaybackFacade,
    private val bookCache: BookCacheDao,
    private val constraints: LiveCaptionConstraints,
    @ApplicationScope parentScope: CoroutineScope,
) : LiveCaptionsFacade {
    private val scope = CoroutineScope(SupervisorJob(parentScope.coroutineContext[Job]) + Dispatchers.Default)
    private val lock = Any()
    private var session = 0L
    private var job: Job? = null
    private val threads = (Runtime.getRuntime().availableProcessors() / 2).coerceIn(1, 2)
    private val _state = MutableStateFlow<LiveCaptionsState>(LiveCaptionsState.Off)
    override val state: StateFlow<LiveCaptionsState> = _state.asStateFlow()

    override fun start(bookKey: String) {
        synchronized(lock) {
            val current = _state.value
            if (job?.isActive == true && current is LiveCaptionsState.Active && current.bookKey == bookKey) return
            job?.cancel()
            val id = ++session
            _state.value = LiveCaptionsState.Active(bookKey, transcribing = true)
            job = scope.launch {
                try {
                    run(id, bookKey)
                } catch (error: CancellationException) {
                    throw error
                } catch (_: Exception) {
                    publish(id, LiveCaptionsState.Unavailable("This recording could not be transcribed."))
                }
            }
        }
    }

    override fun stop() = end(null)

    private fun end(id: Long?) {
        synchronized(lock) {
            if (id != null && id != session) return
            session++
            job?.cancel()
            job = null
            _state.value = LiveCaptionsState.Off
        }
    }

    private fun publish(id: Long, value: LiveCaptionsState) {
        synchronized(lock) { if (id == session) _state.value = value }
    }

    private suspend fun run(id: Long, bookKey: String) {
        val book = bookCache.getByCacheKey(bookKey)?.toBook()?.takeIf { it.uniqueKey == bookKey }
            ?: return publish(id, LiveCaptionsState.Unavailable("This book is no longer in your library."))
        if (clips.transcriptionModel.first { it !is ClipTranscriptionModel.Checking } !is ClipTranscriptionModel.Ready) {
            return publish(id, LiveCaptionsState.NeedsModel)
        }
        val tracks = try {
            clips.resolvedLocalTracks(book)
        } catch (_: AudiobookClipException) {
            null
        } ?: return publish(id, LiveCaptionsState.Unavailable("Download this book to show live captions."))
        val totalMs = tracks.sumOf { it.durationMs }
        val speech = try {
            clips.openSpeechContext()
        } catch (_: IllegalStateException) {
            return publish(id, LiveCaptionsState.Unavailable("The speech model couldn't be loaded."))
        }
        val windows = mutableMapOf<Long, List<LiveCaptionCue>>()
        try {
            coroutineScope {
                launch {
                    playback.nowPlaying.first { it?.bookKey != bookKey }
                    end(id)
                }
                combine(
                    playback.transport.map { captionWindowAt(it.positionMs) }.distinctUntilChanged(),
                    constraints.pause,
                ) { window, pause -> window to pause }
                    .collectLatest { (window, pause) ->
                        windows.keys.retainAll(captionWindowsToKeep(windows.keys, window))
                        if (pause == null) {
                            for (index in captionWindowPlan(window, totalMs).filterNot(windows::containsKey)) {
                                publish(id, active(bookKey, windows, transcribing = true, pause = null))
                                windows[index] = recognize(speech, tracks, index, totalMs)
                            }
                        }
                        publish(id, active(bookKey, windows, transcribing = false, pause = pause))
                    }
            }
        } finally {
            withContext(NonCancellable) { speech.release() }
        }
    }

    private suspend fun recognize(speech: WhisperContext, tracks: List<ClipSourceTrack>, index: Long, totalMs: Long): List<LiveCaptionCue> {
        val startMs = index * CAPTION_WINDOW_MS
        var offsetMs = startMs
        return clipSegments(tracks, startMs, minOf(startMs + CAPTION_WINDOW_MS, totalMs)).flatMap { segment ->
            val segmentStartMs = offsetMs
            offsetMs += segment.durationMs
            val pcm = try {
                decoder.decode(segment.uri, null, segment.startMs / 1000.0, segment.durationMs / 1000.0)
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                return@flatMap emptyList()
            }
            currentCoroutineContext().ensureActive()
            if (pcm.isEmpty() || speech.transcribe(pcm, "en", threads) != 0) return@flatMap emptyList()
            val spoken = List(speech.segmentCount()) {
                SpokenSegment(
                    (speech.segmentStartSec(it) * 1000).toLong(),
                    (speech.segmentEndSec(it) * 1000).toLong(),
                    speech.segmentText(it),
                )
            }
            captionCues(spoken, segmentStartMs, segmentStartMs + segment.durationMs)
        }
    }

    private fun active(bookKey: String, windows: Map<Long, List<LiveCaptionCue>>, transcribing: Boolean, pause: LiveCaptionPause?) =
        LiveCaptionsState.Active(bookKey, windows.toSortedMap().values.flatten(), transcribing, pause)
}

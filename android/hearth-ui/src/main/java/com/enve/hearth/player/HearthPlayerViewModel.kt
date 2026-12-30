package com.enve.hearth.player

import android.os.SystemClock
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.enve.core.data.model.AppMediaType
import com.enve.core.data.model.AudiobookBookmark
import com.enve.core.data.model.Book
import com.enve.core.data.model.Chapter
import com.enve.engine.companions.CompanionFacade
import com.enve.engine.library.LibraryDownloadState
import com.enve.engine.library.LibraryFacade
import com.enve.engine.playback.AmbientAudioState
import com.enve.engine.playback.AudiobookClip
import com.enve.engine.playback.AudiobookClipException
import com.enve.engine.playback.ClipShare
import com.enve.engine.playback.ClipTranscriptionModel
import com.enve.engine.playback.FindNarrationFacade
import com.enve.engine.playback.LiveCaptionsFacade
import com.enve.engine.playback.LiveCaptionsState
import com.enve.engine.playback.NowPlaying
import com.enve.engine.playback.PlayerExtrasFacade
import com.enve.engine.playback.SleepAutomationSettings
import com.enve.engine.playback.PlaybackFacade
import com.enve.engine.playback.PlaybackQueueItem
import com.enve.engine.playback.PlaybackTransport
import com.enve.engine.playback.PlayerReadAloudState
import com.enve.engine.playback.PlayerSessionFacade
import com.enve.engine.playback.ReadAloudLyricLine
import com.enve.engine.prefs.PreferencesFacade
import com.enve.engine.sleep.SleepDataFacade
import com.enve.hearth.library.matches
import com.enve.hearth.library.relatedBooks
import com.enve.hearth.library.seriesFilter
import com.enve.hearth.library.NextSeriesAudio
import com.enve.hearth.library.filterTitleGroups
import com.enve.hearth.library.nextSeriesAudio
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.io.IOException
import javax.inject.Inject

@HiltViewModel
class HearthPlayerViewModel @Inject constructor(
    private val playback: PlaybackFacade,
    private val session: PlayerSessionFacade,
    private val prefs: PreferencesFacade,
    private val sleepData: SleepDataFacade,
    private val library: LibraryFacade,
    private val extras: PlayerExtrasFacade,
    private val captions: LiveCaptionsFacade,
    private val recall: PlayerRecallStore,
    companionFacade: CompanionFacade,
    companionStore: PlayerCompanionStore,
    findNarration: FindNarrationFacade,
) : ViewModel() {
    val companions = PlayerCompanions(companionFacade, companionStore, viewModelScope)
    val transport: StateFlow<PlaybackTransport> = playback.transport
    val nowPlaying: StateFlow<NowPlaying?> = playback.nowPlaying
    val queue: StateFlow<List<PlaybackQueueItem>> = playback.queue
    val chapters: StateFlow<List<Chapter>> = session.chapters
    val currentChapterIndex: StateFlow<Int> = session.currentChapterIndex
    val bookmarks: StateFlow<List<AudiobookBookmark>> = session.bookmarks
    val sleepRemainingSec: StateFlow<Long?> = session.sleepRemainingSec
    val readAloud: StateFlow<PlayerReadAloudState> = session.readAloud
    private val mutableSleepTracker = MutableStateFlow(SleepTrackerUiState())
    val sleepTracker: StateFlow<SleepTrackerUiState> = mutableSleepTracker.asStateFlow()
    val scrubChapter: StateFlow<Boolean> =
        prefs.scrubScopeChapter.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), false)
    val skipForwardSeconds: StateFlow<Int> =
        prefs.skipForwardSeconds.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), 30)
    val skipBackwardSeconds: StateFlow<Int> =
        prefs.skipBackwardSeconds.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), 30)
    val practice = PlayerPracticeState()
    private val find = FindNarrationState(findNarration, viewModelScope)
    val findState: StateFlow<FindNarrationUiState> = find.state

    @OptIn(ExperimentalCoroutinesApi::class)
    val nowBook: StateFlow<Book?> = playback.nowPlaying
        .map { it?.bookKey }
        .distinctUntilChanged()
        .flatMapLatest { key -> key?.let(library::bookByKeyFlow) ?: flowOf(null) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    internal val nextInSeries: StateFlow<NextSeriesAudio?> = combine(
        nowBook,
        library.relatedBooks(nowBook.seriesFilter(), prefs, includeLinkedEditions = true),
        library.editionLinks,
    ) { current, (filter, books), links ->
        if (current == null || filter == null || !filter.matches(current)) return@combine null
        val groups = filterTitleGroups(filter, books, links)
        nextSeriesAudio(current, groups, library::supportsDownload)
    }.flowOn(Dispatchers.Default).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    @OptIn(ExperimentalCoroutinesApi::class)
    val nextDownloadState: StateFlow<LibraryDownloadState> = nextInSeries
        .map { it?.book }
        .distinctUntilChanged { old, new -> old?.uniqueKey == new?.uniqueKey }
        .flatMapLatest { book -> book?.let(library::downloadState) ?: flowOf(LibraryDownloadState()) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), LibraryDownloadState())

    private val mutableNextDownloadFailedKey = MutableStateFlow<String?>(null)
    val nextDownloadFailedKey: StateFlow<String?> = mutableNextDownloadFailedKey.asStateFlow()

    fun downloadNextInSeries() {
        val next = nextInSeries.value?.book ?: return
        if (nextDownloadState.value.isActive) return
        mutableNextDownloadFailedKey.value = null
        viewModelScope.launch {
            try {
                library.download(next)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                mutableNextDownloadFailedKey.value = next.uniqueKey
            }
        }
    }

    init {
        viewModelScope.launch {
            nowPlaying.map { it?.bookKey }.distinctUntilChanged().collect { find.bookChanged(it) }
        }
        viewModelScope.launch {
            practice.restore(recall.load())
            val restored = practice.edits.value
            launch {
                practice.edits.filter { it != restored }.collectLatest {
                    delay(SAVE_DELAY_MS)
                    try {
                        recall.save(practice.snapshot())
                    } catch (_: IOException) {
                        mutableClipMessage.value = "Player places couldn't be saved on this device."
                    }
                }
            }
            launch {
                combine(practice.edits, readAloud, nowPlaying) { _, read, now ->
                    practice.bookKey?.takeIf { it == now?.bookKey }?.let { key -> key to practice.armedStops(timedLines(read, key)) }
                }.filterNotNull().distinctUntilChanged().collect { (key, positions) -> playback.armStops(key, positions) }
            }
            launch {
                playback.stopsReached.collect { stop -> practice.reached(stop, timedLines(readAloud.value, stop.bookKey)) }
            }
            combine(transport, sleepRemainingSec, nowPlaying) { transport, sleep, now ->
                PlaybackSample(now?.bookKey, transport.isPlaying, transport.positionMs, sleep)
            }.collect { practice.observe(it, SystemClock.elapsedRealtime()) }
        }
    }

    private fun timedLines(state: PlayerReadAloudState, bookKey: String): List<ReadAloudLyricLine> =
        if (state.available && state.bookKey == bookKey) PlayerPracticePolicy.reliableLines(state.lines) else emptyList()

    suspend fun lastListenedAtMs(bookKey: String): Long? =
        library.historySessions.first()
            .filter { it.bookKey == bookKey && it.mediaType == AppMediaType.AUDIOBOOK }
            .maxOfOrNull { it.endTimeMs }

    fun togglePlay() = playback.togglePlayPause()
    fun seekTo(ms: Long) = playback.seekTo(ms)
    fun skipForward() = playback.skipForward()
    fun skipBackward() = playback.skipBackward()
    fun setSpeed(speed: Float) = playback.setSpeed(speed)
    fun playQueued(bookKey: String) = playback.playQueued(bookKey)
    fun removeQueued(bookKey: String) = playback.removeQueued(bookKey)
    fun moveQueuedUp(bookKey: String) = playback.moveQueued(bookKey, -1)
    fun moveQueuedDown(bookKey: String) = playback.moveQueued(bookKey, 1)
    fun clearQueue() = playback.clearQueue()

    fun seekToChapter(c: Chapter) = session.seekToChapter(c)
    fun nextChapter() = session.nextChapter()
    fun previousChapter() = session.previousChapter()
    fun seekToReadAloudLine(line: ReadAloudLyricLine) = session.seekToReadAloudLine(line)

    fun findNarration(query: String, heardOnly: Boolean) {
        val key = nowPlaying.value?.bookKey ?: return
        find.search(
            FindNarrationSource(
                bookKey = key,
                book = nowBook.value?.takeIf { it.uniqueKey == key },
                positionMs = transport.value.positionMs,
                lines = timedLines(readAloud.value, key),
                chapters = chapters.value,
            ),
            query,
            heardOnly,
        )
    }

    fun moreNarration() = find.more()
    fun jumpToNarration(hit: FindNarrationHit) =
        find.jump(hit, nowPlaying.value?.bookKey, transport.value.positionMs, playback::seekTo)
    fun returnFromNarration() = find.returnToListening(nowPlaying.value?.bookKey, playback::seekTo)
    fun keepNarrationPlace() = find.keepHere()

    fun addBookmark(note: String? = null) = session.addBookmark(note)
    fun deleteBookmark(b: AudiobookBookmark) = session.deleteBookmark(b)
    fun seekToBookmark(b: AudiobookBookmark) = session.seekToBookmark(b)

    fun startSleep(minutes: Int) = session.startSleepTimer(minutes)
    fun startChapterSleep(endPositionSec: Long) = session.startChapterSleepTimer(endPositionSec)
    fun cancelSleep() = session.cancelSleepTimer()

    fun refreshSleepTracker() {
        if (mutableSleepTracker.value.loading) return
        viewModelScope.launch {
            mutableSleepTracker.value = mutableSleepTracker.value.copy(loading = true)
            val snapshot = sleepData.load()
            val summary = SleepInsightsPolicy.build(
                periods = snapshot.periods,
                sessions = library.historySessions.first(),
                books = library.allBooks.first(),
            )
            mutableSleepTracker.value = SleepTrackerUiState(
                access = snapshot.access,
                loading = false,
                summary = summary,
            )
        }
    }

    fun setScrubChapter(chapter: Boolean) {
        viewModelScope.launch { prefs.setScrubScopeChapter(chapter) }
    }

    val clips: StateFlow<List<AudiobookClip>> = extras.clips
    val clipBookKey: StateFlow<String?> = extras.clipBookKey
    val transcriptionModel: StateFlow<ClipTranscriptionModel> = extras.transcriptionModel
    private val mutableClipBusyId = MutableStateFlow<String?>(null)
    val clipBusyId: StateFlow<String?> = mutableClipBusyId.asStateFlow()
    private val mutableClipMessage = MutableStateFlow<String?>(null)
    val clipMessage: StateFlow<String?> = mutableClipMessage.asStateFlow()
    private val mutableClipTranscript = MutableStateFlow<ClipTranscript?>(null)
    val clipTranscript: StateFlow<ClipTranscript?> = mutableClipTranscript.asStateFlow()
    private val mutableClipShares = MutableSharedFlow<ClipShare>(extraBufferCapacity = 1)
    val clipShares: SharedFlow<ClipShare> = mutableClipShares.asSharedFlow()

    fun saveClip(bookKey: String, bookmarkId: String?, anchorMs: Long, startMs: Long, endMs: Long, note: String?) =
        runClipAction(bookmarkId) { extras.saveClip(bookKey, bookmarkId, anchorMs, startMs, endMs, note) }

    fun deleteClip(clip: AudiobookClip) = runClipAction(clip.bookmarkId) { extras.deleteClip(clip.bookKey, clip.bookmarkId) }

    fun shareClip(clip: AudiobookClip) = runClipAction(clip.bookmarkId) {
        mutableClipShares.emit(extras.exportClip(clip.bookKey, clip.bookmarkId))
    }

    fun showTranscript(clip: AudiobookClip, title: String) = runClipAction(clip.bookmarkId) {
        mutableClipTranscript.value = ClipTranscript(title, extras.transcribeClip(clip.bookKey, clip.bookmarkId))
    }

    fun installModelAndTranscribe(clip: AudiobookClip, title: String) = runClipAction(clip.bookmarkId) {
        extras.installTranscriptionModel()
        mutableClipTranscript.value = ClipTranscript(title, extras.transcribeClip(clip.bookKey, clip.bookmarkId))
    }

    fun dismissClipMessage() {
        mutableClipMessage.value = null
    }

    fun dismissClipTranscript() {
        mutableClipTranscript.value = null
    }

    private fun runClipAction(bookmarkId: String?, action: suspend () -> Unit) {
        if (mutableClipBusyId.value != null) return
        mutableClipBusyId.value = bookmarkId ?: NEW_CLIP_ID
        viewModelScope.launch {
            try {
                action()
            } catch (error: AudiobookClipException) {
                mutableClipMessage.value = error.message
            } finally {
                mutableClipBusyId.value = null
            }
        }
    }

    val liveCaptions: StateFlow<LiveCaptionsState> = captions.state
    private val mutableCaptionMessage = MutableStateFlow<String?>(null)
    val captionMessage: StateFlow<String?> = mutableCaptionMessage.asStateFlow()
    fun startCaptions(bookKey: String) = captions.start(bookKey)
    fun stopCaptions() = captions.stop()

    fun installCaptionModel(bookKey: String) {
        mutableCaptionMessage.value = null
        viewModelScope.launch {
            try {
                extras.installTranscriptionModel()
                captions.start(bookKey)
            } catch (error: AudiobookClipException) {
                mutableCaptionMessage.value = error.message
            }
        }
    }

    override fun onCleared() = captions.stop()

    val sleepAutomation: StateFlow<SleepAutomationSettings> = extras.sleepAutomation
    val shakeAvailable: Boolean get() = extras.shakeAvailable

    fun updateSleepAutomation(transform: (SleepAutomationSettings) -> SleepAutomationSettings) {
        viewModelScope.launch {
            try {
                extras.updateSleepAutomation(transform(extras.sleepAutomation.value))
            } catch (_: IOException) {
                mutableClipMessage.value = "Sleep settings couldn't be saved on this device."
            }
        }
    }

    val ambient: StateFlow<AmbientAudioState> = extras.ambient
    fun attachAmbientPreset(presetId: String) = extras.attachAmbientPreset(presetId)
    fun attachAmbientTrack(uri: String) {
        viewModelScope.launch { extras.attachAmbientTrack(uri) }
    }
    fun removeAmbient() = extras.removeAmbient()
    fun setAmbientVolume(volume: Float) = extras.setAmbientVolume(volume)
    fun clearAmbientError() = extras.clearAmbientError()

    private companion object {
        const val NEW_CLIP_ID = "new-clip"
        const val SAVE_DELAY_MS = 400L
    }
}

data class ClipTranscript(val title: String, val text: String)

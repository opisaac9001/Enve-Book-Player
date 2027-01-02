package com.enve.app.viewmodel

import com.enve.core.data.local.hasSeparateListeningPosition
import com.enve.core.data.local.readerPercentage
import com.enve.core.data.local.readerUpdatedAt
import com.enve.core.data.local.toBook

import com.enve.core.reader.ReadAloudHighlightStyle
import android.graphics.Color
import com.enve.core.reader.highlightColorHex
import androidx.compose.ui.graphics.toArgb
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.enve.app.data.librarian.StoryGuide
import com.enve.app.playback.AutoMediaBrowserHelper
import com.enve.app.playback.PlaybackState
import com.enve.app.readium.MediaOverlayEngine
import com.enve.app.readium.AudioTrackNarratorOutput
import com.enve.app.readium.EbookTTSContent
import com.enve.app.readium.EbookTTSParagraph
import com.enve.app.readium.EbookTTSService
import com.enve.app.readium.LocalNarratorSpeaker
import com.enve.app.readium.ReadBackSleep
import com.enve.app.readium.ReadBackTuning
import com.enve.app.readium.SpeechCues
import com.enve.app.readium.ReaderPresetAuthorNotes
import com.enve.app.readium.ReaderPresetSpeech
import com.enve.app.readium.ReaderPresetStore
import com.enve.app.readium.ReaderPresets
import com.enve.app.readium.SYSTEM_SPEECH_ENGINE
import com.enve.app.readium.narrator.LocalNarratorRuntime
import com.enve.app.readium.narrator.NarratorAudio
import com.enve.app.readium.narrator.NarratorPack
import com.enve.app.readium.ReadiumManager
import com.enve.app.hearth.HearthPreferencesStore
import com.enve.app.readium.ReadAloudCheckpoint
import com.enve.app.readium.ReadAloudCheckpointRepository
import com.enve.app.readium.ReadAloudCheckpointToken
import com.enve.app.readium.ReadAloudLyricsBuilder
import com.enve.app.readium.ReadAloudPlaybackCoordinator
import com.enve.app.readium.ReadAloudPlaybackSession
import com.enve.app.readium.ReaderNarrationStore
import com.enve.core.reader.ReaderNarrationKey
import com.enve.app.readium.SmilClip
import com.enve.bookorbit.sync.BookOrbitHistorySessionSync
import com.enve.core.data.history.EnveHistorySync
import com.enve.core.data.local.PreferencesManager
import com.enve.app.data.local.ReaderDatabase
import com.enve.core.data.model.AnnotationKind
import com.enve.core.data.model.AnnotationMedia
import com.enve.core.data.model.AnnotationStyle
import com.enve.app.data.reader.search.EbookSearchService
import com.enve.app.data.reader.search.EbookSavedPlace
import com.enve.app.data.reader.search.LibrarySearchService
import com.enve.app.data.reader.ReaderPlace
import com.enve.app.data.reader.ReaderPlacesStore
import com.enve.app.data.reader.ReaderSearchPreferences
import com.enve.app.data.offline.offlineDownloadKey
import com.enve.app.readium.pronunciation.PronunciationRule
import com.enve.app.readium.pronunciation.PronunciationScope
import com.enve.app.readium.pronunciation.PronunciationStore
import com.enve.app.data.reader.ReaderStudioBackground
import com.enve.app.data.reader.ReaderStudioProfile
import com.enve.app.data.reader.ReaderStudioSettings
import com.enve.app.readium.NarrationStyle
import com.enve.app.data.reader.ReaderStudioStore
import com.enve.app.data.reader.ReaderStudioTheme
import com.enve.app.data.reader.resetAppearance
import com.enve.app.data.reader.restoring
import com.enve.core.data.model.ReaderAnnotation
import com.enve.app.data.reader.ReaderColumns
import com.enve.app.data.reader.ReaderFont
import com.enve.app.data.reader.ReaderPreferences
import com.enve.app.data.reader.ReaderTheme
import com.enve.app.data.history.HistorySessionStore
import com.enve.app.data.reader.EpubBridgeCheckpointStore
import com.enve.app.data.reader.ReaderCheckpointLease
import com.enve.app.data.sync.RemoteProgressWriteKey
import com.enve.app.data.sync.RemoteRewindTracker
import com.enve.core.data.model.Book
import com.enve.core.data.model.BookSource
import com.enve.core.data.provider.ProviderEbookResource
import com.enve.core.data.sync.ProgressConflictPassage
import com.enve.core.data.sync.SyncSnapshot
import com.enve.core.data.util.runSuspendCatching
import com.enve.core.di.ApplicationScope
import com.enve.core.reader.EpubBridgeCheckpoint
import com.enve.core.reader.EpubBridgeCheckpointCodec
import com.enve.core.reader.EpubBridgeRestoreMatcher
import com.enve.core.reader.EpubCfi
import com.enve.core.reader.EpubArchive
import com.enve.core.reader.EpubNarrationPosition
import com.enve.core.reader.EpubPackage
import com.enve.core.reader.MediaOverlayTimeline
import java.io.IOException
import kotlin.math.roundToLong
import com.enve.core.reader.ReaderCheckpointIdentity
import com.enve.core.reader.ReaderEngineKind
import com.enve.app.ui.screens.reader.ReadiumPortableAnchorScript
import com.enve.app.ui.screens.reader.ReaderEngineTocItem
import com.enve.app.ui.screens.reader.ReaderEngineLocation
import com.enve.app.ui.screens.reader.ReaderEngineNavigator
import com.enve.app.ui.screens.reader.ReaderSelectionBounds
import com.enve.app.ui.screens.reader.ReaderStripExcerpts
import kotlin.math.abs
import com.enve.app.data.repository.AnnotationRepository
import com.enve.app.data.repository.GrimmoryRepository
import com.enve.app.data.repository.LocatorAnchors
import com.enve.app.ui.screens.reader.BilingualPage
import com.enve.app.ui.screens.reader.LinkedAudioHandoff
import com.enve.app.ui.screens.reader.LinkedHandoffPreview
import com.enve.app.ui.screens.reader.ReadiumPassage
import com.enve.app.data.repository.SyncManager
import com.enve.hearth.design.parseHexColor
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.readium.r2.navigator.DecorableNavigator
import org.readium.r2.navigator.Decoration
import org.readium.r2.navigator.epub.EpubNavigatorFragment
import org.readium.r2.shared.ExperimentalReadiumApi
import org.readium.r2.shared.publication.Link
import org.readium.r2.shared.publication.Locator
import org.readium.r2.shared.publication.Publication
import org.readium.r2.shared.publication.epub.pageList
import org.readium.r2.shared.publication.services.positionsByReadingOrder
import org.readium.r2.shared.util.getOrElse
import android.util.Log
import org.readium.r2.shared.util.Url
import org.readium.r2.shared.util.mediatype.MediaType
import javax.inject.Inject
import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlin.math.roundToInt

private data class ViewportAnchor(val locator: Locator, val page: String?)

private fun Locator.toJSONOrNull(): String? =
    try { toJSON().toString() } catch (_: Exception) { null }

internal fun annotationRenderColorHex(
    storedColorHex: String,
    einkActive: Boolean,
    theme: ReaderTheme,
): String {
    if (!einkActive) return highlightColorHex(storedColorHex) ?: storedColorHex
    return when (theme) {
        ReaderTheme.LIGHT, ReaderTheme.SEPIA -> "#000000"
        ReaderTheme.DARK, ReaderTheme.OLED -> "#FFFFFF"
    }
}

data class CachedReaderProgress(
    val progress: Float,
    val locator: String?,
    val currentTimeSec: Long,
    val updatedAt: Long = 0L,
    val separateListeningPosition: Boolean = false,
)

data class EpubOpenPlan(
    val resource: ProviderEbookResource,
    val lease: ReaderCheckpointLease,
    val initialCheckpoint: EpubBridgeCheckpoint?,
    val identity: EpubBridgeCheckpoint,
)

enum class OpenProgressAuthority { AUTOMATIC, LOCAL, REMOTE }

data class OpenRemoteProgress(
    val snapshot: SyncSnapshot?,
    val authority: OpenProgressAuthority,
)

internal fun selectOpenCheckpoint(
    authority: OpenProgressAuthority,
    local: CheckpointCandidate?,
    remote: CheckpointCandidate?,
    launcher: CheckpointCandidate?,
): EpubBridgeCheckpoint? {
    if (authority == OpenProgressAuthority.REMOTE && remote != null) return remote.checkpoint
    return selectCheckpointCandidate(
        listOfNotNull(
            local,
            remote.takeIf { authority != OpenProgressAuthority.LOCAL },
            launcher,
        ),
    )
}

data class ProgressConflictPrompt(
    val localPercentage: Float,
    val localUpdatedAt: Long?,
    val remotePercentage: Float,
    val remoteUpdatedAt: Long?,
    val remoteSource: String,
    val localPassage: ProgressConflictPassage? = null,
    val remotePassage: ProgressConflictPassage? = null,
    val live: Boolean = false,
)

enum class ProgressConflictChoice { LOCAL, REMOTE, LATER }

internal fun isReadAloudOnlyPreferenceChange(old: ReaderPreferences, new: ReaderPreferences): Boolean =
    new == old.copy(
        readAloudSpeed = new.readAloudSpeed,
        readAloudSyncOffsetMs = new.readAloudSyncOffsetMs,
        studio = old.studio.copy(
            narrationFollow = new.studio.narrationFollow,
            narrationHighlight = new.studio.narrationHighlight,
            narrationStrength = new.studio.narrationStrength,
        ),
        readAloudAutoTurn = new.readAloudAutoTurn,
        readAloudSkipOnPageTurn = new.readAloudSkipOnPageTurn,
        readAloudHighlight = new.readAloudHighlight,
        readAloudHighlightStyle = new.readAloudHighlightStyle,
        readAloudHighlightHex = new.readAloudHighlightHex,
        readAloudSkipAsides = new.readAloudSkipAsides,
        ttsSpeed = new.ttsSpeed,
    )

internal fun isStudioOnlyPreferenceChange(old: ReaderPreferences, new: ReaderPreferences): Boolean =
    new.studio.customTheme == old.studio.customTheme && new == old.copy(studio = new.studio)

internal suspend fun sourceOwnedEbookDownloadUrl(
    source: BookSource,
    providerUrl: String?,
    legacyGrimmoryUrl: suspend () -> String,
): String {
    if (providerUrl != null) return providerUrl
    if (source != BookSource.GRIMMORY) {
        error("${source.displayName} did not provide a download URL for this book.")
    }
    return legacyGrimmoryUrl()
}

@HiltViewModel
class ReaderViewModel @Inject constructor(
    @ApplicationContext private val appContext: Context,
    private val prefs: PreferencesManager,
    private val repository: GrimmoryRepository,
    bookOrbitHistorySync: BookOrbitHistorySessionSync,
    enveHistorySync: EnveHistorySync,
    private val aggregatorRepository: com.enve.app.data.repository.AggregatorRepository,
    private val syncManager: SyncManager,
    private val einkManager: com.enve.app.eink.EinkManager,
    private val annotationRepo: AnnotationRepository,
    private val koreaderHub: com.enve.app.data.sync.KOReaderHubService,
    private val rewindTracker: RemoteRewindTracker,
    private val vocabRepo: com.enve.app.data.repository.VocabRepository,
    private val tagIndex: com.enve.app.data.repository.TagIndexStore,
    private val customFontRepository: com.enve.app.data.repository.CustomFontRepository,
    private val definitionLookup: com.enve.app.data.vocab.DefinitionLookupService,
    private val vocabExplanations: com.enve.app.data.vocab.VocabExplanationService,
    private val audioPlaybackManager: com.enve.app.playback.AudioPlaybackManager,
    private val readAloudPlayback: ReadAloudPlaybackCoordinator,
    private val readAloudCheckpoints: ReadAloudCheckpointRepository,
    private val narrationStore: ReaderNarrationStore,
    private val epubBridgeCheckpoints: EpubBridgeCheckpointStore,
    history: HistorySessionStore,
    ebookSearch: EbookSearchService,
    searchPreferences: ReaderSearchPreferences,
    private val studioStore: ReaderStudioStore,
    @ApplicationScope private val applicationScope: CoroutineScope,
    database: ReaderDatabase,
    private val readium: ReadiumManager,
    private val hearthPreferences: HearthPreferencesStore,
    private val hardcoverSync: com.enve.app.data.hardcover.HardcoverSyncService,
    private val passageAlignment: com.enve.app.storyalign.PassageAlignmentService,
    private val bookLinks: com.enve.app.data.links.BookLinkRepository,
    private val playbackFacade: com.enve.engine.playback.PlaybackFacade,
    private val clubs: com.enve.app.clubs.ClubsStore,
    private val placesStore: ReaderPlacesStore,
    private val pronunciationStore: PronunciationStore,
    librarySearchService: LibrarySearchService,
    private val presetStore: ReaderPresetStore,
) : ViewModel() {

    val clubsFacade: com.enve.engine.clubs.ClubsFacade get() = clubs
    val bookClubCopyKey: String get() = "${bookConnectionId ?: bookSource.name}:$bookId"

    private val einkBoldActive: Boolean
        get() = einkManager.einkActive && einkManager.boldText.value

    private val einkSingleColumnActive: Boolean
        get() = einkManager.einkActive
    companion object {
        private const val TAG = "ReaderViewModel"
        private const val READ_ALONG_DECORATION_GROUP = "readAlong"
        private const val READ_ALONG_WORD_DECORATION_GROUP = "readAlongWord"
        private const val SPEECH_DECORATION_GROUP = "speech"
        private const val SPEECH_DECORATION_ID = "speech-current"
        private const val SPEECH_FOLLOW_INTERVAL_MS = 1_000L
        private const val TTS_CONTROLS_HIDE_MS = 4_000L
        private const val READ_ALONG_WORD_DECORATION_ID = "readAlong-word"
        private const val LINKED_HANDOFF_DECORATION_GROUP = "linkedHandoff"
        private const val LINKED_HANDOFF_DECORATION_ID = "linkedHandoff-target"
        private const val PROGRESS_PUSH_DEBOUNCE_MS = 5_000L
        private const val PROGRESS_PUSH_MAX_WAIT_MS = 15_000L
        private const val RESTORED_SENTENCE_WINDOW_MS = 120_000L
        private const val VIEWPORT_SETTLE_MS = 350L
        private const val SYSTEM_SPEECH_INPUT_LENGTH = 4_000
        private const val NARRATOR_INPUT_LENGTH = 200
        private const val VOICE_SAMPLE = "This is how your book will sound. Every chapter, read aloud on this device."
    }

    private val _state = MutableStateFlow(ReaderUiState())
    val state: StateFlow<ReaderUiState> = _state.asStateFlow()

    val knownTags: StateFlow<List<String>> = tagIndex.tagsByUsage
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val customFonts: StateFlow<List<com.enve.app.data.reader.CustomFont>> = customFontRepository.observeFonts()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private val db: ReaderDatabase? = database
    private var navigator: EpubNavigatorFragment? = null
    private var engineNavigator: ReaderEngineNavigator? = null
    private var epubCheckpointLease: ReaderCheckpointLease? = null
    private var latestEpubCheckpoint: EpubBridgeCheckpoint? = null
    private var foliateExpectedCheckpoint: EpubBridgeCheckpoint? = null
    private var foliateRestoreConfirmed = false
    private val foliateCheckpointSync = FoliateCheckpointSync()
    private var readiumRestoreConfirmed = false
    var readerMovedSinceOpen = false
        private set
    val openRestoreSettled: Boolean get() = foliateRestoreConfirmed || readiumRestoreConfirmed
    private var readiumCheckpointDirty = false
    private var readiumCheckpointFingerprint: String? = null
    internal var readiumUserNavigationGeneration = 0L
        private set
    private var readiumUserInteractionPending = false
        set(value) {
            if (value) invalidateReadiumLayoutAnchor()
            field = value
        }
    private val unleasedReadiumPosition = ReaderPositionBaseline()
    private val heldReadingPosition = HeldReadingPosition()
    private var readiumCaptureJob: Job? = null
    private var readiumScrollEndCaptureJob: Job? = null
    private var readiumScrollCaptureJob: Job? = null
    private var readiumLocatorJob: Job? = null
    private val readingSpeedTracker = com.enve.core.reader.ReadingSpeedTracker()
    private val readingSession = ReaderReadingSession(
        history = history,
        grimmory = repository,
        bookOrbitHistorySync = bookOrbitHistorySync,
        enveHistorySync = enveHistorySync,
        database = database,
        pace = readingSpeedTracker,
        applicationScope = applicationScope,
    )

    private var readiumRestoreJob: Job? = null
    private var viewportAnchor: ViewportAnchor? = null
    private var viewportReanchorJob: Job? = null
    private var readiumLayoutGeneration = 0L
    private val readiumLayouts = mutableSetOf<Long>()
    private val readiumLayoutInProgress get() = readiumLayouts.isNotEmpty()
    private var textSelectionActive = false
    private var publication: Publication? = null
    private val _peeking = MutableStateFlow(false)
    val peeking = _peeking.asStateFlow()
    private var bookId: String = ""
    private var bookTitle: String = ""
    private var bookAuthor: String? = null
    private var bookSource: com.enve.core.data.model.BookSource = com.enve.core.data.model.BookSource.GRIMMORY
    private var bookConnectionId: String? = null
    private var syncJob: Job? = null
    private var savePrefsJob: Job? = null
    private var preferencesLoaded = false
    private var mediaOverlayEngine: MediaOverlayEngine? = null
    private var readAloudCheckpointToken: ReadAloudCheckpointToken? = null
    private var readAloudCheckpointRevision: Long = 0L
    private var latestReadAloudLocator: Locator? = null
    private var readAlongClipUiJob: Job? = null
    private var readAlongHighlightJob: Job? = null
    private var readAlongPageFlipJob: Job? = null
    private var readAloudTimelinePrepared: Boolean = false
    private var restoredNarration: EpubNarrationPosition? = null
    private var storytellerStart: EpubBridgeCheckpoint? = null
    private val storytellerConflicts = kotlinx.coroutines.channels.Channel<SyncSnapshot>(kotlinx.coroutines.channels.Channel.CONFLATED)

    suspend fun nextStorytellerConflict(): SyncSnapshot = storytellerConflicts.receive()
    private var narrationTimeline: Pair<EpubPackage, MediaOverlayTimeline>? = null
    private var latestReadAloudLocatorJson: String? = null
    private var restoredReadAloudFragment: String? = null
    private var restoredReadAloudFragmentAtMs: Long = 0L

    private var positions: List<Locator> = emptyList()
    private var pageMarkers: List<EpubPageMarker> = emptyList()
    private var readiumTocStarts: Map<String, Double> = emptyMap()
    private var tocPageCountsJob: Job? = null
    private var foliateTocProgressions: List<Double?> = emptyList()

    private var lastLocator: Locator? = null
    private val stripExcerpts = ReaderStripExcerpts()


    private var autoScrollJob: Job? = null

    private var einkBoldObserverJob: Job? = null

    private var ttsEngine: android.speech.tts.TextToSpeech? = null
    private var ttsBookFile: java.io.File? = null
    private var ttsPublication: Publication? = null
    private val publicationOpenLock = Mutex()
    private var ttsUnavailableReason = "Text-to-speech is still starting. Try again in a moment."
    private val ttsAudioManager = appContext.getSystemService(android.media.AudioManager::class.java)
    private val ttsAudioFocus: android.media.AudioFocusRequest = android.media.AudioFocusRequest.Builder(android.media.AudioManager.AUDIOFOCUS_GAIN)
        .setAudioAttributes(android.media.AudioAttributes.Builder()
            .setUsage(android.media.AudioAttributes.USAGE_MEDIA)
            .setContentType(android.media.AudioAttributes.CONTENT_TYPE_SPEECH).build())
        .setWillPauseWhenDucked(true)
        .setOnAudioFocusChangeListener { change ->
            if (change != android.media.AudioManager.AUDIOFOCUS_GAIN) {
                viewModelScope.launch { ttsPlayback.pause() }
            }
        }.build()
    private val narratorRuntimeHandle = lazy { LocalNarratorRuntime(appContext) }
    private val narratorRuntime by narratorRuntimeHandle
    private val narratorRuntimeLock = Mutex()
    private var narratorSelectionJob: Job? = null
    private val narratorOutput = AudioTrackNarratorOutput()
    private val narratorSpeaker = LocalNarratorSpeaker(
        scope = viewModelScope,
        synthesize = ::synthesizeNarration,
        output = narratorOutput,
        onStart = { ttsPlayback.onStart(it) },
        onRangeStart = { id, start -> ttsPlayback.onRangeStart(id, start) },
        onDone = { ttsPlayback.onDone(it) },
        onError = { ttsPlayback.onError(it) },
    )
    private val ttsPlayback: EbookTTSService = EbookTTSService(
        scope = viewModelScope,
        speak = { text, id ->
            ttsAudioManager.requestAudioFocus(ttsAudioFocus) == android.media.AudioManager.AUDIOFOCUS_REQUEST_GRANTED &&
                if (_state.value.ttsNarratorPack != null) {
                    narratorSpeaker.speak(text, id)
                } else {
                    ttsEngine?.speak(text, android.speech.tts.TextToSpeech.QUEUE_FLUSH, null, id) ==
                        android.speech.tts.TextToSpeech.SUCCESS
                }
        },
        stopSpeech = {
            ttsEngine?.stop()
            narratorSpeaker.stop()
            ttsAudioManager.abandonAudioFocusRequest(ttsAudioFocus)
        },
        onNavigate = ::onSpeechParagraph,
        startTimeoutMs = { if (_state.value.ttsNarratorPack == null) 15_000L else null },
        onFailure = ::postTransientMessage,
        prepareSpeech = { text -> if (_state.value.ttsNarratorPack != null) narratorSpeaker.prepare(text) },
        pauseSpeech = {
            narratorSpeaker.pause().also { held -> if (held) ttsAudioManager.abandonAudioFocusRequest(ttsAudioFocus) }
        },
        resumeSpeech = {
            ttsAudioManager.requestAudioFocus(ttsAudioFocus) == android.media.AudioManager.AUDIOFOCUS_REQUEST_GRANTED &&
                narratorSpeaker.resume()
        },
        pronounce = { text ->
            if (readerPresets.value.skipAuthorNotes && ReaderPresetAuthorNotes.isAuthorNote(text)) {
                ReaderPresetAuthorNotes.silenced(text)
            } else {
                pronunciations.speak(text)
            }
        },
    )
    private var audioIsNavigating: Boolean = false
    private var readAlongSyncJob: Job? = null
    private var readAlongStartJob: Job? = null
    private var liveReadAlongJob: Job? = null
    private var liveReadAlongBooks: Pair<Book, Book>? = null
    private var liveReadAlongSentence: Int? = null
    private var liveReadAlongLocator: Locator? = null
    private var liveReadAlongWord: com.enve.app.storyalign.PassageWordTiming? = null
    private var liveReadAlongHandoffJob: Job? = null
    @Volatile private var liveReadAlongForeground = true
    private var liveReadAlongGeneration = 0
    private var handoffOwnsSession = false
    private val _linkedHandoff = MutableStateFlow<LinkedHandoffPreview?>(null)
    val linkedHandoff: StateFlow<LinkedHandoffPreview?> = _linkedHandoff.asStateFlow()
    val liveNarrationPositionMs: StateFlow<Long> = playbackFacade.transport
        .map { it.positionMs / 1_000 * 1_000 }
        .distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), 0L)
    private var definitionRequest = 0L
    private var explainJob: Job? = null
    private var explainConsent: kotlinx.coroutines.CompletableDeferred<Boolean>? = null
    private var publicationFile: java.io.File? = null
    private val readerSearch = ReaderSearch(
        scope = viewModelScope,
        ebookSearch = ebookSearch,
        preferences = searchPreferences,
        currentReadingPosition = ::captureSearchReadingPosition,
    ) { searchState ->
        _state.update { it.copy(search = searchState) }
    }
    private val recentPlaces = ReaderRecentPlaces(viewModelScope, placesStore)
    private var markRecovery: ReaderMarkRecovery? = null
    private var decorationJob: Job? = null
    val places: StateFlow<ReaderPlacesState> = recentPlaces.state
    private val pronunciations = ReaderPronunciations(viewModelScope, pronunciationStore) {
        narratorSpeaker.invalidate()
        ttsPlayback.refreshPronunciations()
    }
    val pronunciationState: StateFlow<ReaderPronunciationState> = pronunciations.state
    val readBackTuning: StateFlow<ReadBackTuning> =
        pronunciationStore.readBack.stateIn(viewModelScope, SharingStarted.Eagerly, ReadBackTuning())
    val readerPresets: StateFlow<ReaderPresets> =
        presetStore.presets.stateIn(viewModelScope, SharingStarted.Eagerly, ReaderPresets())
    private val librarySearch = ReaderLibrarySearch(viewModelScope, librarySearchService, searchPreferences)
    val librarySearchState: StateFlow<ReaderLibrarySearchState> = librarySearch.state
    private val textCopy = ReaderTextCopy(viewModelScope, appContext, ::readablePublication, ::postTransientMessage)
    val copyState: StateFlow<ReaderCopyState> = textCopy.state
    val bookKey: String get() = offlineDownloadKey(bookSource, bookConnectionId, bookId)

    fun postTransientMessage(message: String) {
        _state.update { it.copy(transientMessage = message) }
    }
    fun consumeTransientMessage() {
        _state.update { it.copy(transientMessage = null) }
    }

    fun showSearch(show: Boolean) {
        if (!show) {
            readerSearch.dismiss()
            _state.update { it.copy(showSearchSheet = false) }
        } else {
            readerSearch.captureReadingPosition(captureSearchReadingPosition())
            _state.update { it.copy(showSearchSheet = true, showMoreMenu = false) }
        }
    }

    private fun captureSearchReadingPosition(): ReaderSearchReadingPosition? {
        val locator = heldReadingPosition.locator()
            ?: lastLocator
            ?: navigator?.currentLocator?.value
        val readingOrder = ReaderSearchReadingOrder(
            engineNavigator?.readingOrder ?: publication?.readingOrder.orEmpty().map { it.url().toString() },
        )
        return captureReadingPosition(
            locator = locator,
            readingOrder = readingOrder,
            sectionTitle = _state.value.currentSection,
        )
    }

    fun updateSearchQuery(query: String) = readerSearch.updateQuery(query)

    fun updateSearchWholeWords(wholeWords: Boolean) = readerSearch.updateWholeWords(wholeWords)

    fun updateSearchHideUnread(hideUnread: Boolean) = readerSearch.updateHideUnread(hideUnread)

    fun cancelSearch() = readerSearch.cancel()

    fun loadMoreSearchResults() = readerSearch.loadMore()

    fun runSearch(query: String = state.value.search.query) = readerSearch.run(query)

    fun seekToSearchResult(result: ReaderSearchResult) {
        seekToPassage(result.locator)
    }

    suspend fun storyGuide(selection: Locator): StoryGuide? {
        val book = readerDocument() ?: return null
        return StoryGuide.lookup(book, selection)
    }

    fun seekToPassage(locator: Locator) {
        readingSpeedTracker.pause()
        cancelSearch()
        _state.update { it.copy(showSearchSheet = false, showChrome = false) }
        viewModelScope.launch {
            rememberPlace(locator.locations.totalProgression)
            delay(1_000)
            engineNavigator?.goToLocator(locator) ?: navigator?.let { nav ->
                beginReadiumUserNavigation()
                val sameResource = EpubBridgeRestoreMatcher.hrefMatches(
                    expected = locator.href.toString(),
                    actual = nav.currentLocator.value.href.toString(),
                )
                if (sameResource || nav.go(locator, animated = false)) {
                    val restored = kotlinx.coroutines.withTimeoutOrNull(10_000L) {
                        nav.currentLocator.first { current ->
                            EpubBridgeRestoreMatcher.hrefMatches(
                                expected = locator.href.toString(),
                                actual = current.href.toString(),
                            )
                        }
                        val response = nav.evaluateJavascript(
                            ReadiumPortableAnchorScript.restore(
                                locator.toJSON().toString(),
                                searchResult = true,
                            ),
                        )
                        response?.toBooleanStrictOrNull()
                            ?: decodeJavaScriptStringResult(response)?.toBooleanStrictOrNull()
                            ?: false
                    }
                    if (restored != true && !nav.go(locator, animated = false)) {
                        readiumUserInteractionPending = false
                    }
                } else {
                    readiumUserInteractionPending = false
                }
            }
            engineNavigator?.clearSearch()
        }
    }

    fun init(
        bookId: String,
        source: com.enve.core.data.model.BookSource = com.enve.core.data.model.BookSource.GRIMMORY,
        connectionId: String? = null,
        title: String = "",
        author: String? = null,
        peek: Boolean = false,
    ) {
        bookTitle = title
        bookAuthor = author
        if (this.bookId == bookId) return
        this.bookId = bookId
        _peeking.value = peek
        this.bookSource = source
        this.bookConnectionId = connectionId
        recentPlaces.attach(bookKey)
        pronunciations.attach(bookKey)
        viewModelScope.launch {
            readBackTuning.collect { tuning ->
                ttsPlayback.pauses = tuning.pauses
                ttsPlayback.speechCues = tuning.speechCues
                ttsPlayback.prepareAhead = tuning.narratorBuffer
                narratorSpeaker.capacity = tuning.narratorBuffer + 1
                narratorOutput.preservesPitch = tuning.preservesPitch
            }
        }
        viewModelScope.launch {
            var wasActive = false
            ttsPlayback.state.collect { playback ->
                _state.update { it.copy(ttsPlayback = playback) }
                if (playback.active == wasActive) return@collect
                wasActive = playback.active
                if (playback.active) {
                    _state.update { it.copy(showChrome = false) }
                    showTtsControls()
                } else {
                    ttsControlsHideJob?.cancel()
                    _state.update { it.copy(ttsControlsVisible = false) }
                }
            }
        }
        viewModelScope.launch {
            ttsPlayback.state.map { it.spoken }.distinctUntilChanged().collect(::applySpeechHighlight)
        }
        val startedAt = if (peek) null else readingSession.start()
        viewModelScope.launch {
            if (startedAt != null) {
                val initialProgress = cachedReaderProgress()?.progress ?: currentReadingProgress().toFloat()
                readingSession.recordStartProgress(startedAt, initialProgress)
            }
            loadPreferences()
            loadAnnotations()
            loadLayoutPresets()
            _state.update { it.copy(isReady = true) }
        }
    }

    suspend fun getEbookDownloadUrl(readaloud: Boolean = false): String {
        val providerUrl = if (readaloud) {
            aggregatorRepository.getReadaloudDownloadUrl(bookId, bookSource, bookConnectionId)
        } else {
            aggregatorRepository.getEbookDownloadUrl(bookId, bookSource, bookConnectionId)
        }
        return sourceOwnedEbookDownloadUrl(bookSource, providerUrl) {
            repository.getEbookDownloadUrl(bookId)
        }
    }

    suspend fun getEbookResource(): ProviderEbookResource? =
        aggregatorRepository.getEbookResource(bookId, bookSource, bookConnectionId)
            ?: if (bookSource == BookSource.GRIMMORY) {
                runCatching { repository.getEbookResource(bookId) }.getOrNull()
            } else {
                null
            }

    suspend fun prepareEpubEngineOpen(
        engine: ReaderEngineKind,
        resource: ProviderEbookResource,
        publicationSha256: String,
        launcherLocator: String?,
        launcherProgress: Float,
        launcherUpdatedAt: Long,
        remote: OpenRemoteProgress,
        readiumEpubFile: java.io.File? = null,
    ): EpubOpenPlan {
        val bookKey = ReaderCheckpointIdentity.key(
            source = bookSource,
            connectionId = bookConnectionId,
            bookId = bookId,
            providerFileId = resource.providerFileId,
            publicationSha256 = publicationSha256,
        )
        val lease = epubBridgeCheckpoints.beginSession(
            readOnly = peeking.value,
            bookKey = bookKey,
            publicationSha256 = publicationSha256,
            providerFileId = resource.providerFileId,
            engine = engine,
            grimmoryBookPrefix = if (bookSource == BookSource.GRIMMORY) {
                ReaderCheckpointIdentity.bookPrefix(bookSource, bookConnectionId, bookId)
            } else null,
        )
        val now = System.currentTimeMillis()
        val remoteCandidate = remote.snapshot?.let { snapshot ->
            checkpointFromProviderSnapshot(
                locator = snapshot.locatorJson,
                epubCfi = snapshot.epubCfi,
                href = snapshot.href,
                progression = snapshot.percentage,
                publicationSha256 = publicationSha256,
                providerFileId = resource.providerFileId,
                writerEpoch = lease.writerEpoch,
                observedAt = snapshot.updatedAt ?: 0L,
                engine = engine,
            )?.let { CheckpointCandidate(it, snapshot.updatedAt ?: 0L) }
        }
        val launcherCandidate = checkpointFromProviderSnapshot(
            locator = launcherLocator,
            epubCfi = null,
            href = EpubBridgeCheckpointCodec.href(launcherLocator),
            progression = launcherProgress,
            publicationSha256 = publicationSha256,
            providerFileId = resource.providerFileId,
            writerEpoch = lease.writerEpoch,
            observedAt = launcherUpdatedAt.takeIf { it > 0L } ?: 0L,
            engine = engine,
        )?.let { CheckpointCandidate(it, it.observedAt) }
        val selected = selectOpenCheckpoint(
            authority = remote.authority,
            local = lease.checkpoint?.let { CheckpointCandidate(it, it.observedAt, local = true) },
            remote = remoteCandidate,
            launcher = launcherCandidate,
        )?.let { checkpoint ->
            if (resource.format.equals("AZW3", ignoreCase = true) && checkpoint.sourceEngine == ReaderEngineKind.READIUM) {
                checkpoint.copy(
                    href = null,
                    epubCfi = null,
                    cssSelector = null,
                    domRange = null,
                    resourceProgression = null,
                    textQuote = null,
                    nativeReadiumLocatorJson = null,
                )
            } else checkpoint
        }?.copy(
            publicationSha256 = publicationSha256,
            providerFileId = resource.providerFileId,
            revision = lease.checkpoint?.revision ?: 0L,
            writerEpoch = lease.writerEpoch,
        )?.let { checkpoint ->
            if (engine == ReaderEngineKind.READIUM && readiumEpubFile != null) {
                withContext(Dispatchers.IO) { EpubCfi.withReadiumAnchor(checkpoint, readiumEpubFile) }
            } else checkpoint
        }
        val identity = EpubBridgeCheckpoint(
            publicationSha256 = publicationSha256,
            providerFileId = resource.providerFileId,
            revision = lease.checkpoint?.revision ?: 0L,
            writerEpoch = lease.writerEpoch,
            observedAt = selected?.observedAt ?: now,
            sourceEngine = engine,
        )
        epubCheckpointLease = lease
        readerMovedSinceOpen = false
        latestEpubCheckpoint = selected
        storytellerStart = selected?.takeIf { bookSource == BookSource.STORYTELLER }
        restoredNarration = selected?.narration
        restoredReadAloudFragment = selected?.let(::narratedFragmentId)
        restoredReadAloudFragmentAtMs = android.os.SystemClock.elapsedRealtime()
        foliateRestoreConfirmed = false
        foliateCheckpointSync.reset()
        readiumRestoreConfirmed = false
        readiumCheckpointDirty = false
        readiumCheckpointFingerprint = null
        readiumUserInteractionPending = false
        readiumRestoreJob?.cancel()
        readiumRestoreJob = null
        return EpubOpenPlan(
            resource = resource,
            lease = lease,
            initialCheckpoint = selected,
            identity = identity,
        )
    }

    private fun checkpointFromProviderSnapshot(
        locator: String?,
        epubCfi: String?,
        href: String?,
        progression: Float,
        publicationSha256: String,
        providerFileId: String?,
        writerEpoch: Long,
        observedAt: Long,
        engine: ReaderEngineKind,
    ): EpubBridgeCheckpoint? {
        EpubBridgeCheckpointCodec.decode(locator)?.let {
            val rebound = it.forPublication(publicationSha256, providerFileId).copy(
                writerEpoch = writerEpoch,
                observedAt = observedAt,
            )
            return rebound.takeIf { checkpoint ->
                checkpoint.hasPreciseAnchor ||
                    !checkpoint.href.isNullOrBlank() ||
                    checkpoint.resourceProgression != null ||
                    checkpoint.totalProgression != null || checkpoint.narration != null
            }
        }
        val exactCfi = epubCfi
            ?.takeIf(EpubBridgeCheckpointCodec::isFullEpubCfi)
        val exactHref = href?.takeIf { it.isNotBlank() } ?: EpubBridgeCheckpointCodec.href(locator)
        if (exactCfi != null && EpubBridgeCheckpointCodec.narration(locator) == null) {
            return EpubBridgeCheckpoint(
                publicationSha256 = publicationSha256,
                providerFileId = providerFileId,
                writerEpoch = writerEpoch,
                observedAt = observedAt,
                sourceEngine = ReaderEngineKind.FOLIATE,
                href = exactHref,
                epubCfi = exactCfi,
                totalProgression = progression.toDouble().coerceIn(0.0, 1.0),
            )
        }
        locator
            ?.takeIf { it.trimStart().startsWith("{") }
            ?.let {
                EpubBridgeCheckpointCodec.fromReadiumLocator(
                    locatorJson = it,
                    publicationSha256 = publicationSha256,
                    providerFileId = providerFileId,
                    writerEpoch = writerEpoch,
                    revision = 0L,
                    observedAt = observedAt,
                )
            }
            ?.let { return it }
        if (exactHref == null && progression <= 0f) return null
        return EpubBridgeCheckpoint(
            publicationSha256 = publicationSha256,
            providerFileId = providerFileId,
            writerEpoch = writerEpoch,
            observedAt = observedAt,
            sourceEngine = engine,
            href = exactHref,
            totalProgression = progression.toDouble().coerceIn(0.0, 1.0),
        )
    }

    private suspend fun loadPreferences() {
        val theme = when (prefs.readerTheme.first()) {
            "LIGHT" -> ReaderTheme.LIGHT
            "SEPIA" -> ReaderTheme.SEPIA
            "OLED"  -> ReaderTheme.OLED
            else    -> ReaderTheme.DARK
        }
        val wordSpacing = prefs.readerWordSpacing.first()
        val letterSpacing = prefs.readerLetterSpacing.first()
        val paragraphSpacing = prefs.readerParagraphSpacing.first()
        val paragraphIndent = prefs.readerParagraphIndent.first()
        val publisherStyles = prefs.readerPublisherStyles.first()

        val font = when (prefs.readerFontFamily.first()) {
            "SANS"     -> ReaderFont.SANS
            "DYSLEXIC" -> ReaderFont.DYSLEXIC
            "MONO"     -> ReaderFont.MONO
            "LITERATA" -> ReaderFont.LITERATA
            "ATKINSON" -> ReaderFont.ATKINSON
            "LEXEND"   -> ReaderFont.LEXEND
            "IA_WRITER" -> ReaderFont.IA_WRITER
            else       -> ReaderFont.SERIF
        }
        val customFontName = prefs.readerCustomFontName.first().takeIf { it.isNotBlank() }
        val cols = when (prefs.readerColumnCount.first()) {
            "ONE" -> ReaderColumns.ONE
            "TWO" -> ReaderColumns.TWO
            else  -> ReaderColumns.AUTO
        }
        val toolbarBtnStr = prefs.readerToolbarButtons.first()
        val toolbarButtons = if (toolbarBtnStr.isNotBlank()) {
            toolbarBtnStr.split(",").mapNotNull { name ->
                try { com.enve.app.data.reader.ReaderToolbarButton.valueOf(name) } catch (_: Exception) { null }
            }.toSet()
        } else com.enve.app.data.reader.ReaderToolbarButton.DEFAULT_SET

        val progressDisplay = runCatching {
            com.enve.app.data.reader.ReaderProgressDisplay.valueOf(prefs.readerProgressDisplay.first())
        }.getOrDefault(com.enve.app.data.reader.ReaderProgressDisplay.NONE)

        _state.update { it.copy(prefs = ReaderPreferences(
            theme            = theme,
            font             = font,
            customFontName   = customFontName,
            fontSize         = prefs.readerFontSize.first(),
            lineHeight       = prefs.readerLineHeight.first(),
            pageMargins      = prefs.readerPageMargins.first(),
            verticalMargins  = prefs.readerVerticalPageMargins.first(),
            wordSpacing      = wordSpacing,
            letterSpacing    = letterSpacing,
            fontWeight       = prefs.readerFontWeight.first(),
            paragraphSpacing = paragraphSpacing,
            paragraphIndent  = paragraphIndent,
            scroll           = prefs.readerScroll.first(),
            publisherStyles  = publisherStyles,
            justified        = prefs.readerJustified.first(),
            hyphenate        = prefs.readerHyphenate.first(),
            animatedPageTurns = prefs.readerAnimatedPageTurns.first(),
            columns          = cols,
            volumeButtonNavigation = prefs.readerVolumeButtonNav.first(),
            autoScrollSpeed  = prefs.readerAutoScrollSpeed.first(),
            toolbarButtons   = toolbarButtons,
            ttsEnabled       = prefs.readerTtsEnabled.first(),
            ttsSpeed         = prefs.readerTtsSpeed.first(),
            readAloudSpeed        = prefs.readAloudSpeed.first().takeIf { it.isFinite() }?.coerceIn(0.5f, 3.0f) ?: 1.0f,
            readAloudSyncOffsetMs = prefs.readAloudSyncOffsetMs.first(),
            readAloudAutoTurn     = prefs.readAloudAutoTurn.first(),
            readAloudSkipOnPageTurn = prefs.readAloudSkipOnPageTurn.first(),
            readAloudHighlight    = prefs.readAloudHighlight.first(),
            readAloudHighlightStyle = prefs.readAloudHighlightStyle.first(),
            readAloudHighlightHex = prefs.readAloudHighlightHex.first(),
            readAloudSkipAsides   = prefs.readAloudSkipAsides.first(),
            screenBrightness = prefs.readerScreenBrightness.first(),
            showClock        = prefs.readerShowClock.first(),
            showBattery      = prefs.readerShowBattery.first(),
            progressDisplay  = progressDisplay,
            tapZoneWidth     = prefs.readerTapZoneWidth.first(),
            edgeBrightnessSwipe = prefs.readerEdgeBrightnessSwipe.first(),
            bionicReading    = prefs.readerBionicReading.first(),
            studio           = studioStore.settings(),
        ))}
        preferencesLoaded = true
        val voice = hearthPreferences.readerTtsVoice.first()
        if (voice != null) selectTtsVoice(voice, persist = false)
        loadNarrator()
        ttsEngine?.setSpeechRate(_state.value.prefs.ttsSpeed)
        mediaOverlayEngine?.let { applyReadAloudSettings(it, _state.value.prefs) }
    }

    private fun loadAnnotations() {
        viewModelScope.launch {
            annotationRepo.byBook(bookId, bookConnectionId).collect { list ->
                val annotations = list.filter { AnnotationKind.parse(it.kind) != AnnotationKind.BOOKMARK }
                val bookmarks   = list.filter { AnnotationKind.parse(it.kind) == AnnotationKind.BOOKMARK }
                _state.update { it.copy(annotations = annotations, bookmarks = bookmarks) }
                applyDecorations()
            }
        }
    }

    fun annotationForDecoration(id: String): ReaderAnnotation? =
        _state.value.annotations.firstOrNull { it.id == id }
            ?: _state.value.bookmarks.firstOrNull { it.id == id }

    private fun prepareLinkedAudio(epubFile: java.io.File?, supportsReadAlong: Boolean) {
        val nav = navigator
        val renderer = engineNavigator
        stopLiveReadAlong()
        liveReadAlongBooks = null
        _state.update { it.copy(liveReadAlongAvailable = false) }
        if (!peeking.value && !supportsReadAlong && epubFile != null) {
            viewModelScope.launch {
                val key = Book(id = bookId, title = bookTitle, source = bookSource,
                    mediaType = com.enve.core.data.model.AppMediaType.EBOOK, connectionId = bookConnectionId).uniqueKey
                val cached = db?.bookCacheDao()?.getByCacheKey(key)
                val ebook = cached?.toBook()
                val audiobook = ebook?.let { bookLinks.linkedAudiobook(it) }
                if (navigator === nav && engineNavigator === renderer && ebook != null && audiobook != null) {
                    liveReadAlongBooks = ebook to audiobook
                    _state.update { it.copy(liveReadAlongAvailable = true) }
                }
            }
        }
    }

    fun attachEngineNavigator(
        engine: ReaderEngineNavigator,
        plan: EpubOpenPlan,
        epubFile: java.io.File?,
    ) {
        publicationFile = epubFile
        heldReadingPosition.retire()
        markRecovery = null
        readiumRestoreJob?.cancel()
        readiumRestoreJob = null
        readiumUserInteractionPending = false
        navigator = null
        engineNavigator?.takeIf { it !== engine }?.close()
        engineNavigator = engine
        prepareLinkedAudio(epubFile, supportsReadAlong = false)
        engine.onAnnotationResolution = { resolution ->
            if (engineNavigator === engine) {
                val unresolved = resolution.count { !it.value }
                if (unresolved > 0) {
                    _state.update { it.copy(transientMessage = "$unresolved saved highlight(s) need location repair. They will be retried when the book opens.") }
                }
            }
        }
        epubCheckpointLease = plan.lease
        latestEpubCheckpoint = plan.initialCheckpoint
        foliateExpectedCheckpoint = plan.initialCheckpoint
        foliateRestoreConfirmed = false
        foliateCheckpointSync.reset()
        positions = emptyList()
        pageMarkers = emptyList()
        readiumTocStarts = emptyMap()
        tocPageCountsJob?.cancel()
        foliateTocProgressions = emptyList()
        lastLocator = null
        submitCurrentReadAloudCheckpoint()
        mediaOverlayEngine?.release()
        mediaOverlayEngine = null
        _state.update {
            it.copy(
                readAlongSupported = false,
                readAlongActive = false,
                readAlongPlaying = false,
                readAlongPreparing = false,
                hasPageList = false,
                currentPageLabel = null,
                lastPageLabel = null,
                pageMarks = emptyList(),
                tocPageCounts = emptyMap(),
            )
        }
        engine.applyPreferences(foliatePreferences())
        applyDecorations()
    }

    fun onFoliateReady(
        toc: List<ReaderEngineTocItem>,
        actualCheckpoint: EpubBridgeCheckpoint?,
        restoreMethod: String,
    ): Boolean {
        val entries = toc.mapIndexed { index, item ->
            TocEntry(
                id = "$index:${item.depth}:${item.href}",
                title = item.title,
                href = item.href,
                depth = item.depth,
            )
        }
        val expected = foliateExpectedCheckpoint
        val bootstrappedCheckpoint = if (expected != null && actualCheckpoint != null &&
            EpubBridgeRestoreMatcher.canBootstrapFoliateCfi(
                expected,
                actualCheckpoint,
                restoreMethod,
            )
        ) {
            epubCheckpointLease?.let { lease ->
                actualCheckpoint.copy(
                    publicationSha256 = lease.publicationSha256,
                    providerFileId = lease.providerFileId,
                    revision = latestEpubCheckpoint?.revision ?: lease.checkpoint?.revision ?: 0L,
                    writerEpoch = lease.writerEpoch,
                    observedAt = expected.observedAt,
                    sourceEngine = ReaderEngineKind.FOLIATE,
                )
            }
        } else {
            null
        }
        val confirmed = when {
            expected == null -> true
            EpubBridgeRestoreMatcher.restoredWithFoliateCfi(expected, restoreMethod) ->
                true
            expected.hasPortableAnchor &&
                EpubBridgeRestoreMatcher.restoredWithPortableAnchor(expected, restoreMethod) ->
                true
            bootstrappedCheckpoint != null -> true
            actualCheckpoint != null ->
                EpubBridgeRestoreMatcher.matches(expected, actualCheckpoint)
            else -> false
        }
        if (!confirmed) {
            return false
        }
        engineNavigator?.let(readerSearch::attach)
        foliateRestoreConfirmed = true
        foliateExpectedCheckpoint = null
        if (bootstrappedCheckpoint != null && !peeking.value) {
            latestEpubCheckpoint = bootstrappedCheckpoint
        }
        _state.update { it.copy(tocEntries = entries) }
        foliateTocProgressions = toc.map { it.progression }
        refreshFoliateTocPageCounts()
        engineNavigator?.applyPreferences(foliatePreferences())
        applyDecorations()
        return true
    }

    fun onFoliateLocation(location: ReaderEngineLocation) {
        val lease = epubCheckpointLease ?: return
        val checkpoint = location.checkpoint.copy(
            publicationSha256 = lease.publicationSha256,
            providerFileId = lease.providerFileId,
            revision = latestEpubCheckpoint?.revision ?: lease.checkpoint?.revision ?: 0L,
            writerEpoch = lease.writerEpoch,
            observedAt = System.currentTimeMillis(),
            sourceEngine = ReaderEngineKind.FOLIATE,
        )
        latestEpubCheckpoint = checkpoint
        lastLocator = location.locator
        val currentToc = findCurrentTocEntry(location.locator)
        val totalPagesChanged = location.totalPages != _state.value.totalPages
        _state.update {
            it.copy(
                progressPct = ((checkpoint.totalProgression ?: 0.0) * 100.0)
                    .roundToInt()
                    .coerceIn(0, 100),
                currentPage = location.currentPage,
                totalPages = location.totalPages,
                hasPageList = false,
                currentPageLabel = null,
                lastPageLabel = null,
                pageMarks = emptyList(),
                currentSection = location.sectionTitle.ifBlank {
                    currentToc?.title.orEmpty()
                },
                currentTocEntryId = currentToc?.id,
            )
        }
        if (totalPagesChanged) refreshFoliateTocPageCounts()
        if (!foliateRestoreConfirmed) return
        if (!location.userInitiated || peeking.value) return
        readerMovedSinceOpen = true
        if (readingSession.isRunning && !_state.value.readAlongActive) {
            recordReadingPace(checkpoint.totalProgression ?: 0.0)
        }
        foliateCheckpointSync.submit(checkpoint)
        scheduleFoliateSync()
    }

    fun onFoliateSelectionChanged() {
        val selection = engineNavigator?.currentSelection
        if (selection == null) {
            clearSelectionState()
            return
        }
        val text = selection.text.highlight.orEmpty()
        _state.update {
            it.copy(
                pendingSelection = selection,
                selectionText = text,
                selectionBounds = engineNavigator?.currentSelectionBounds,
                showSelectionPopup = true,
                showChrome = false,
            )
        }
    }

    fun attachNavigator(
        nav: EpubNavigatorFragment,
        pub: Publication,
        epubFile: java.io.File? = null,
        markRevision: String? = null,
    ) {
        markRecovery = if (bookSource == BookSource.STORYTELLER) {
            ReaderMarkRecovery(viewModelScope, placesStore, bookKey, pub, markRevision, peeking.value)
        } else null
        readiumLocatorJob?.cancel()
        readiumCaptureJob?.cancel()
        readiumScrollEndCaptureJob?.cancel()
        readiumScrollEndCaptureJob = null
        setReadiumScrollActive(false)
        heldReadingPosition.retire()
        readingSpeedTracker.pause()
        readerSearch.attach(pub, epubFile)
        publicationFile = epubFile
        readiumRestoreJob?.cancel()
        readiumRestoreJob = null
        readiumUserInteractionPending = false
        unleasedReadiumPosition.reset()
        foliateExpectedCheckpoint = null
        engineNavigator?.close()
        engineNavigator = null
        navigator   = nav
        positions = emptyList()
        pageMarkers = emptyList()
        readiumTocStarts = emptyMap()
        tocPageCountsJob?.cancel()
        _state.update {
            it.copy(
                totalPages = 0,
                currentPage = 0,
                hasPageList = false,
                currentPageLabel = null,
                lastPageLabel = null,
                pageMarks = emptyList(),
                tocPageCounts = emptyMap(),
            )
        }

        val previous = publication
        if (previous != null && previous !== pub) {
            viewModelScope.launch(Dispatchers.IO) {
                runCatching { previous.close() }
            }
        }
        publication = pub

        submitCurrentReadAloudCheckpoint()
        mediaOverlayEngine?.release()
        val checkpointToken = readAloudCheckpoints.beginSession(bookId, bookSource, bookConnectionId)
        readAloudCheckpointToken = checkpointToken
        readAloudCheckpointRevision = 0L
        latestReadAloudLocator = null
        latestReadAloudLocatorJson = null
        narrationTimeline = null
        readAloudTimelinePrepared = false
        val engine = buildMediaOverlayEngine(pub, epubFile, checkpointToken)
        mediaOverlayEngine = engine
        val supportsReadAlong = !peeking.value && engine.detectsSmil()
        prepareLinkedAudio(epubFile, supportsReadAlong)
        if (supportsReadAlong) {
            viewModelScope.launch(Dispatchers.IO) {
                db?.bookCacheDao()?.markReadAlongAvailable("${bookConnectionId ?: bookSource.name}:$bookId")
            }
        }
        Log.i(TAG, "ReadAlong detection: $supportsReadAlong for bookId=$bookId")
        _state.update {
            it.copy(
                readAlongSupported = supportsReadAlong,
                readAlongActive = false,
                readAlongPlaying = false,
                readAlongClipIndex = 0,
                readAlongClipCount = 0,
            )
        }
        clearReadAlongHighlight()
        buildToc(pub)

        applyDecorations()

        einkBoldObserverJob?.cancel()
        einkBoldObserverJob = viewModelScope.launch {
            einkManager.boldText
                .drop(1)
                .collect {
                    navigator?.submitPreferences(_state.value.prefs.toEpubPreferences(einkBoldText = einkBoldActive, einkActive = einkSingleColumnActive))
                }
        }
        startLocatorObserver(nav)

        viewModelScope.launch {
            try {
                val byOrder = pub.positionsByReadingOrder()
                positions = byOrder.flatten()
                pageMarkers = resolvePageMarkers(pub.pageList, positions)
                val totalPages = pageMarkers.size.takeIf { it > 0 } ?: positions.size
                _state.update {
                    it.copy(
                        totalPages = totalPages,
                        hasPageList = pageMarkers.isNotEmpty(),
                        lastPageLabel = pageMarkers.lastOrNull()?.label,
                        pageMarks = pageMarkers.map { marker -> PageMark(marker.progression.toFloat(), marker.label) },
                    )
                }
                refreshReadiumTocPageCounts(pub)
                lastLocator?.let { loc ->
                    val totalProg = loc.locations.totalProgression ?: 0.0
                    val page = currentPositionIndex(totalProg)
                    _state.update {
                        it.copy(
                            currentPage = page,
                            currentPageLabel = pageMarkers.getOrNull(page - 1)?.label,
                        )
                    }
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {}
        }
    }

    private fun buildMediaOverlayEngine(
        pub: Publication,
        epubFile: java.io.File?,
        checkpointToken: ReadAloudCheckpointToken,
    ): MediaOverlayEngine = MediaOverlayEngine(
        context = appContext,
        publication = pub,
        parentScope = viewModelScope,
        sourceFile = epubFile,
        playback = readAloudPlayback,
        playbackSession = ReadAloudPlaybackSession(
            id = checkpointToken.sessionId,
            bookKey = checkpointToken.bookKey,
            title = bookTitle,
            author = bookAuthor,
        ),
    ).apply {
        onClipChanged = { clip, _ -> onReadAlongClipChanged(checkpointToken, clip) }
        onPlaybackChanged = { isPlaying, playWhenReady ->
            _state.update { current ->
                current.copy(
                    readAlongPlaying = isPlaying,
                    readAlongPreparing = !isPlaying && playWhenReady && current.readAlongActive,
                )
            }
            if (isPlaying) {
                followCurrentReadAlongClip()
            } else {
                readAlongPageFlipJob?.cancel()
                readAlongPageFlipJob = null
            }
            if (!isPlaying && !playWhenReady) {
                submitCurrentReadAloudCheckpoint()
                if (bookSource == BookSource.STORYTELLER && _state.value.readAlongActive &&
                    _state.value.pendingProgressConflict == null
                ) latestReadAloudLocator?.let(::scheduleSync)
            }
        }
        onPlaybackCompleted = {
            submitCurrentReadAloudCheckpoint()
            handleReadAlongStopped(clearHighlight = true)
            latestReadAloudLocator?.let { locator ->
                applicationScope.launch(Dispatchers.Main.immediate) {
                    readAloudCheckpoints.flush(bookId, bookSource, bookConnectionId)
                    pushProgress(locator, readAlongActive = bookSource.usesLibraryApi || bookSource == BookSource.STORYTELLER)
                }
            }
        }
        onPlaybackSessionLost = {
            submitCurrentReadAloudCheckpoint()
            handleReadAlongStopped(clearHighlight = true)
        }
        onPlaybackFailed = { message ->
            Log.w(TAG, message)
            postTransientMessage(message)
            handleReadAlongStopped(clearHighlight = true)
        }
        onPlaybackInfo = { message ->
            postTransientMessage(message)
        }
        applyReadAloudSettings(this, _state.value.prefs)

    }

    private fun applyReadAloudSettings(engine: MediaOverlayEngine, p: ReaderPreferences) {
        engine.setPlaybackSpeed(p.readAloudSpeed)
        engine.syncOffsetMs = p.readAloudSyncOffsetMs.toLong()
        engine.skipSkippableClips = p.readAloudSkipAsides
    }

    private fun startLocatorObserver(nav: EpubNavigatorFragment) {
        if (epubCheckpointLease != null) {
            readiumRestoreJob?.cancel()
            readiumRestoreJob = viewModelScope.launch {
                confirmReadiumRestore(nav)
            }
        }
        readiumLocatorJob = viewModelScope.launch {
            nav.currentLocator.collect { locator ->
                if (readiumLayoutInProgress && !_state.value.readAlongActive) return@collect
                lastLocator = locator
                val captureGeneration = heldReadingPosition.observe(locator)
                val userMoved = readiumUserInteractionPending
                readiumCaptureJob?.cancel()
                if (!_state.value.readAlongActive && epubCheckpointLease != null) {
                    readiumCaptureJob = viewModelScope.launch {
                        captureHeldReadingPosition(nav, locator, captureGeneration, userMoved)
                    }
                }
                if (readiumUserInteractionPending && readingSession.isRunning && !_state.value.readAlongActive) {
                    recordReadingPace(locator.locations.totalProgression ?: 0.0)
                }

                if (_state.value.liveReadAlongActive && readiumUserInteractionPending && !audioIsNavigating) {
                    _state.update { it.copy(liveReadAlongFollowing = false) }
                }
                val totalProg = locator.locations.totalProgression ?: 0.0
                val pct = (totalProg * 100).toInt()

                val page = if (pageMarkers.isNotEmpty() || positions.isNotEmpty()) {
                    currentPositionIndex(totalProg)
                } else {
                    _state.value.currentPage.takeIf { it > 0 } ?: 1
                }

                val tocEntry = findCurrentTocEntry(locator)

                val section = tocEntry?.title?.takeIf { it.isNotBlank() }
                    ?: locator.title.orEmpty()

                _state.update {
                    it.copy(
                        progressPct    = pct,
                        currentPage    = page,
                        currentPageLabel = pageMarkers.getOrNull(page - 1)?.label,
                        currentSection = section,
                        currentTocEntryId = tocEntry?.id,
                    )
                }
                if (_state.value.readAlongActive) {
                    if (!audioIsNavigating) {
                        readAlongPageFlipJob?.cancel()
                        readAlongPageFlipJob = null
                    }
                    if (_state.value.prefs.readAloudSkipOnPageTurn && viewportReanchorJob?.isActive != true) {
                        if (_state.value.readAlongPlaying && !audioIsNavigating) {
                            syncReadAlongToVisiblePage(nav, locator)
                        } else if (!_state.value.readAlongPlaying && !_state.value.readAlongPreparing) {
                            presyncReadAlongToReadingPosition(nav, locator)
                        }
                    }
                }
                val lease = epubCheckpointLease
                if (lease == null) {
                    if (readiumUserInteractionPending) {
                        scheduleSync(locator)
                    } else {
                        unleasedReadiumPosition.confirm(locator.toJSONOrNull())
                    }
                } else if (readiumUserInteractionPending) {
                    readiumRestoreJob?.cancel()
                    readiumRestoreConfirmed = true
                    readiumUserInteractionPending = false
                    if (bookSource == BookSource.STORYTELLER) recordStorytellerMovement()
                    readiumCheckpointDirty = true
                    scheduleReadiumCheckpointSync(nav)
                }
            }
        }
    }

    fun pauseReadingPace() = readingSpeedTracker.pause()

    private fun recordReadingPace(progression: Double) {
        readingSpeedTracker.recordPageTurn(progression, positions.size.takeIf { it > 0 } ?: _state.value.totalPages,
            android.os.SystemClock.elapsedRealtime())
        _state.update { it.copy(minutesLeftInBook = readingSpeedTracker.minutesRemaining(progression)) }
    }

    private fun currentPositionIndex(totalProgression: Double): Int = when {
        pageMarkers.isNotEmpty() ->
            pageMarkers.indexOfLast { it.progression <= totalProgression + 0.000_001 }
                .plus(1)
                .coerceAtLeast(1)
        positions.isNotEmpty() ->
            positions.indexOfLast { (it.locations.totalProgression ?: 0.0) <= totalProgression }
                .plus(1)
                .coerceAtLeast(1)
        else -> 1
    }

    private fun resolvePageMarkers(
        pageList: List<Link>,
        positions: List<Locator>,
    ): List<EpubPageMarker> {
        if (pageList.isEmpty()) return emptyList()
        val positionsByHref = positions.groupBy { it.href.toString().substringBefore('#') }
        val pagesByHref = pageList.groupBy { it.href.toString().substringBefore('#') }
        val pageOffsetByHref = mutableMapOf<String, Int>()

        return pageList.mapIndexed { index, link ->
            val href = link.href.toString().substringBefore('#')
            val resourcePositions = positionsByHref[href].orEmpty()
            val resourcePageCount = pagesByHref[href].orEmpty().size
            val resourcePageIndex = pageOffsetByHref.getOrDefault(href, 0)
            pageOffsetByHref[href] = resourcePageIndex + 1

            val position = if (resourcePositions.isNotEmpty() && resourcePageCount > 0) {
                val positionIndex = (resourcePageIndex * resourcePositions.size / resourcePageCount)
                    .coerceIn(0, resourcePositions.lastIndex)
                resourcePositions[positionIndex]
            } else {
                val positionIndex = if (positions.isEmpty()) 0 else
                    (index * positions.size / pageList.size).coerceIn(0, positions.lastIndex)
                positions.getOrNull(positionIndex)
            }
            val rawLabel = link.title?.trim().orEmpty()
            val label = rawLabel
                .removePrefix("Page ")
                .removePrefix("page ")
                .ifBlank { (index + 1).toString() }
            EpubPageMarker(
                label = label,
                progression = position?.locations?.totalProgression
                    ?: index.toDouble() / pageList.size.coerceAtLeast(1).toDouble(),
            )
        }
    }

    private suspend fun confirmReadiumRestore(nav: EpubNavigatorFragment) {
        val lease = epubCheckpointLease ?: return
        val expected = latestEpubCheckpoint
        val initialLocator = if (expected?.href.isNullOrBlank()) {
            nav.currentLocator.value
        } else {
            kotlinx.coroutines.withTimeoutOrNull(10_000L) {
                nav.currentLocator.first { locator ->
                    EpubBridgeRestoreMatcher.hrefMatches(
                        expected = expected.href,
                        actual = locator.href.toString(),
                    )
                }
            } ?: return
        }
        val javaScriptReady = kotlinx.coroutines.withTimeoutOrNull(5_000L) {
            var ready = false
            while (!ready) {
                val result = nav.evaluateJavascript("(function(){ return 'ready'; })();")
                ready = decodeJavaScriptStringResult(result) == "ready"
                if (!ready) delay(100)
            }
            true
        } == true
        if (!javaScriptReady) return

        if (expected == null) {
            val capture = captureReadiumCheckpoint(nav, initialLocator)
            if (capture != null) {
                latestEpubCheckpoint = capture.checkpoint
                readiumCheckpointFingerprint = checkpointFingerprint(capture.checkpoint)
            }
            readiumRestoreConfirmed = true
            return
        }

        val locatorJson = EpubBridgeCheckpointCodec.toReadiumLocatorJson(expected)
        val target = locatorJson?.let { runCatching { Locator.fromJSON(org.json.JSONObject(it)) }.getOrNull() }
        val storyteller = bookSource == BookSource.STORYTELLER
        val hasFragment = storyteller && !target?.locations?.fragments.isNullOrEmpty()
        val script = if (expected.hasPortableAnchor || hasFragment) {
            ReadiumPortableAnchorScript.restore(locatorJson ?: return, storyteller = storyteller)
        } else null

        if (script != null) {
            val result = nav.evaluateJavascript(script)
            if (!storyteller && decodeJavaScriptStringResult(result) != "true") return
            delay(300)
        }

        repeat(5) { attempt ->
            if (attempt > 0) delay(250)
            val usedProgression = if (script != null && storyteller) {
                if (!EpubBridgeRestoreMatcher.hrefMatches(expected.href, nav.currentLocator.value.href.toString())) return
                when (decodeJavaScriptStringResult(nav.evaluateJavascript(script))) {
                    "true" -> false
                    "progression" -> true
                    else -> return@repeat
                }
            } else false
            val capture = captureReadiumCheckpoint(nav)
            val captureMatches = capture != null && when {
                expected.hasPortableAnchor -> EpubBridgeRestoreMatcher.matchesPortableRestoreCapture(expected, capture.checkpoint)
                hasFragment -> capture.checkpoint.hasPortableAnchor &&
                    EpubBridgeRestoreMatcher.hrefMatches(expected.href, capture.checkpoint.href)
                else -> EpubBridgeRestoreMatcher.matches(expected, capture.checkpoint)
            }
            if (capture != null && captureMatches) {
                latestEpubCheckpoint = capture.checkpoint
                readiumCheckpointFingerprint = checkpointFingerprint(capture.checkpoint)
                val anchor = if (usedProgression) capture.locator else target
                viewportAnchor = anchor?.let { ViewportAnchor(it, page = nav.currentLocator.value.pageKey()) }
                readiumRestoreConfirmed = true
                return
            }
        }
        Log.w(TAG, "Readium restore did not resolve to the selected EPUB checkpoint")
    }

    private suspend fun captureReadiumCheckpoint(
        nav: EpubNavigatorFragment,
        locator: Locator = nav.currentLocator.value,
    ): ReadiumCheckpointCapture? {
        val lease = epubCheckpointLease ?: return null
        val locatorJson = runCatching { locator.toJSON().toString() }.getOrNull() ?: return null
        val visibleAnchor = decodeJavaScriptStringResult(
            nav.evaluateJavascript(ReadiumPortableAnchorScript.capture),
        )?.let(EpubBridgeCheckpointCodec::decodeVisibleAnchor)
        val enrichedLocator = visibleAnchor
            ?.let { EpubBridgeCheckpointCodec.withVisibleAnchor(locatorJson, it) }
            ?: locatorJson
        val checkpoint = EpubBridgeCheckpointCodec.fromReadiumLocator(
            locatorJson = enrichedLocator,
            publicationSha256 = lease.publicationSha256,
            providerFileId = lease.providerFileId,
            writerEpoch = lease.writerEpoch,
            revision = latestEpubCheckpoint?.revision ?: lease.checkpoint?.revision ?: 0L,
            observedAt = System.currentTimeMillis(),
        ) ?: return null
        val anchoredLocator = Locator.fromJSON(org.json.JSONObject(enrichedLocator)) ?: locator
        return ReadiumCheckpointCapture(anchoredLocator, checkpoint)
    }

    private fun checkpointFingerprint(checkpoint: EpubBridgeCheckpoint): String =
        checkpoint.copy(
            revision = 0L,
            observedAt = 0L,
        ).let(EpubBridgeCheckpointCodec::encode)

    private fun findCurrentTocEntry(locator: Locator): TocEntry? =
        currentTocEntry(_state.value.tocEntries, readiumTocStarts, locator)

    private fun buildToc(pub: Publication) {
        viewModelScope.launch {
            val entries = publicationTocEntries(pub)
            _state.update { it.copy(tocEntries = entries) }
            refreshReadiumTocPageCounts(pub)
            lastLocator?.let { locator ->
                val current = findCurrentTocEntry(locator)
                _state.update { it.copy(currentTocEntryId = current?.id) }
            }
        }
    }

    private fun refreshReadiumTocPageCounts(pub: Publication) {
        if (publication !== pub || engineNavigator != null) return
        tocPageCountsJob?.cancel()
        val entries = _state.value.tocEntries
        val positions = positions
        val pageMarkers = pageMarkers
        if (entries.isEmpty() || positions.isEmpty()) return
        tocPageCountsJob = viewModelScope.launch {
            val layout = withContext(Dispatchers.Default) { readiumTocLayout(pub, entries, positions, pageMarkers) }
            if (publication !== pub || engineNavigator != null ||
                _state.value.tocEntries !== entries || this@ReaderViewModel.positions !== positions
            ) return@launch
            readiumTocStarts = layout.entryStarts
            val current = lastLocator?.let(::findCurrentTocEntry)
            _state.update { state ->
                state.copy(
                    tocPageCounts = layout.pageCounts,
                    chapterMarks = layout.chapterMarks,
                    currentTocEntryId = current?.id ?: state.currentTocEntryId,
                    currentSection = current?.title?.takeIf(String::isNotBlank) ?: state.currentSection,
                )
            }
        }
    }

    private fun refreshFoliateTocPageCounts() {
        val entries = _state.value.tocEntries
        val counts = foliateTocPageCounts(entries, foliateTocProgressions, _state.value.totalPages)
        val marks = foliateChapterMarks(entries, foliateTocProgressions)
        _state.update { it.copy(tocPageCounts = counts, chapterMarks = marks) }
    }

    fun navigateTo(entry: TocEntry) {
        readingSpeedTracker.pause()
        engineNavigator?.let {
            it.currentLocator?.let { leaving -> recordPlace(foliateTocProgressions.getOrNull(_state.value.tocEntries.indexOf(entry)), leaving) }
            it.goToHref(entry.href)
            return
        }
        viewModelScope.launch {
            rememberPlace(null)
            val pub  = publication ?: return@launch
            val nav  = navigator  ?: return@launch
            fun find(links: List<org.readium.r2.shared.publication.Link>): org.readium.r2.shared.publication.Link? {
                links.forEach { link ->
                    if (link.url().toString() == entry.href) return link
                    find(link.children)?.let { return it }
                }
                return null
            }
            val link = find(pub.tableOfContents)
                ?: pub.readingOrder.firstOrNull { it.url().toString() == entry.href }
                ?: return@launch
            beginReadiumUserNavigation()
            if (!nav.go(link)) readiumUserInteractionPending = false
        }
    }

    fun applyPreferences() {
        engineNavigator?.let {
            it.applyPreferences(foliatePreferences())
            return
        }
        navigator?.submitPreferences(
            _state.value.prefs.toEpubPreferences(
                einkBoldText = einkBoldActive,
                einkActive = einkSingleColumnActive,
            ),
        )
    }

    fun updatePreferences(newPrefs: ReaderPreferences) {
        setReadiumScrollActive(false)
        readingSpeedTracker.pause()
        heldReadingPosition.invalidate()
        val oldPrefs = _state.value.prefs
        _state.update { it.copy(prefs = newPrefs) }
        if (newPrefs.publisherStyles != oldPrefs.publisherStyles) {
            prefs.saveReaderPublisherStyles(newPrefs.publisherStyles)
        }
        if (newPrefs.readAloudSpeed != oldPrefs.readAloudSpeed ||
            newPrefs.readAloudSyncOffsetMs != oldPrefs.readAloudSyncOffsetMs ||
            newPrefs.readAloudSkipAsides != oldPrefs.readAloudSkipAsides
        ) {
            mediaOverlayEngine?.let { applyReadAloudSettings(it, newPrefs) }
        }
        val followChanged = newPrefs.readAloudAutoTurn != oldPrefs.readAloudAutoTurn ||
            newPrefs.studio.narrationFollow != oldPrefs.studio.narrationFollow ||
            newPrefs.scroll != oldPrefs.scroll
        if (followChanged || newPrefs.readAloudSpeed != oldPrefs.readAloudSpeed) {
            readAlongPageFlipJob?.cancel()
            readAlongPageFlipJob = null
            readAlongClipUiJob?.cancel()
            if (newPrefs.readAloudAutoTurn && _state.value.readAlongPlaying) followCurrentReadAlongClip()
        }
        if (followChanged || newPrefs.studio.narrationStrength != oldPrefs.studio.narrationStrength ||
            newPrefs.studio.narrationHighlight != oldPrefs.studio.narrationHighlight ||
            newPrefs.readAloudHighlight != oldPrefs.readAloudHighlight ||
            newPrefs.readAloudHighlightStyle != oldPrefs.readAloudHighlightStyle ||
            newPrefs.readAloudHighlightHex != oldPrefs.readAloudHighlightHex
        ) {
            refreshReadAlongHighlight()
            if (_state.value.ttsPlayback.active) {
                if (followChanged) speechFollowedAtMs = 0L
                viewModelScope.launch { applySpeechHighlight(ttsPlayback.state.value.spoken) }
            }
        }
        if (!isReadAloudOnlyPreferenceChange(oldPrefs, newPrefs)) {
            if (!isStudioOnlyPreferenceChange(oldPrefs, newPrefs)) {
                val apply = {
                    navigator?.submitPreferences(newPrefs.toEpubPreferences(einkBoldText = einkBoldActive, einkActive = einkSingleColumnActive))
                    Unit
                }
                if (_state.value.readAlongActive) apply() else preserveReadiumPositionAcross(apply)
            }
            engineNavigator?.applyPreferences(foliatePreferences(newPrefs))
        }

        savePrefsJob?.cancel()
        savePrefsJob = viewModelScope.launch {
            if (newPrefs.bionicReading == oldPrefs.bionicReading) delay(150)
            persistPreferences(newPrefs)
        }

        if (newPrefs.ttsSpeed != oldPrefs.ttsSpeed) {
            val engine = speechEngineKey()
            saveReadBack { it.withSpeed(engine, newPrefs.ttsSpeed) }
            ttsEngine?.setSpeechRate(newPrefs.ttsSpeed)
            narratorSpeaker.invalidate()
            ttsPlayback.restart()
        }
    }

    fun flushPreferences() {
        if (!preferencesLoaded || savePrefsJob?.isActive != true) return
        val snapshot = _state.value.prefs
        savePrefsJob?.cancel()
        savePrefsJob = applicationScope.launch(start = CoroutineStart.UNDISPATCHED) {
            persistPreferences(snapshot)
        }
    }

    private suspend fun persistPreferences(readerPrefs: ReaderPreferences) {
        prefs.saveReaderPreferences(
            theme = readerPrefs.theme.name,
            fontFamily = readerPrefs.font.name,
            customFontName = readerPrefs.customFontName.orEmpty(),
            fontSize = readerPrefs.fontSize,
            lineHeight = readerPrefs.lineHeight,
            pageMargins = readerPrefs.pageMargins,
            verticalPageMargins = readerPrefs.verticalMargins,
            wordSpacing = readerPrefs.wordSpacing,
            letterSpacing = readerPrefs.letterSpacing,
            fontWeight = readerPrefs.fontWeight,
            paragraphSpacing = readerPrefs.paragraphSpacing,
            paragraphIndent = readerPrefs.paragraphIndent,
            scroll = readerPrefs.scroll,
            publisherStyles = readerPrefs.publisherStyles,
            justified = readerPrefs.justified,
            hyphenate = readerPrefs.hyphenate,
            animatedPageTurns = readerPrefs.animatedPageTurns,
            columnCount = readerPrefs.columns.name,
            volumeButtonNav = readerPrefs.volumeButtonNavigation,
            autoScrollSpeed = readerPrefs.autoScrollSpeed,
            toolbarButtons = readerPrefs.toolbarButtons.joinToString(",") { it.name },
            ttsEnabled = readerPrefs.ttsEnabled,
            ttsSpeed = readerPrefs.ttsSpeed,
            readAloudSpeed = readerPrefs.readAloudSpeed,
            readAloudSyncOffsetMs = readerPrefs.readAloudSyncOffsetMs,
            readAloudAutoTurn = readerPrefs.readAloudAutoTurn,
            readAloudSkipOnPageTurn = readerPrefs.readAloudSkipOnPageTurn,
            readAloudHighlight = readerPrefs.readAloudHighlight,
            readAloudHighlightStyle = readerPrefs.readAloudHighlightStyle,
            readAloudHighlightHex = readerPrefs.readAloudHighlightHex,
            readAloudSkipAsides = readerPrefs.readAloudSkipAsides,
            screenBrightness = readerPrefs.screenBrightness,
            showClock = readerPrefs.showClock,
            showBattery = readerPrefs.showBattery,
            progressDisplay = readerPrefs.progressDisplay.name,
            tapZoneWidth = readerPrefs.tapZoneWidth,
            edgeBrightnessSwipe = readerPrefs.edgeBrightnessSwipe,
            bionicReading = readerPrefs.bionicReading,
        )
        studioStore.saveSettings(readerPrefs.studio)
    }

    val studioThemes: StateFlow<List<ReaderStudioTheme>> = studioStore.themes
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val studioProfiles: StateFlow<List<ReaderStudioProfile>> = studioStore.profiles
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    fun studioBackgroundFile(background: ReaderStudioBackground): java.io.File =
        studioStore.backgroundFile(background)

    fun updateStudio(transform: (ReaderStudioSettings) -> ReaderStudioSettings) {
        val current = _state.value.prefs
        val next = transform(current.studio)
        if (next != current.studio) updatePreferences(current.copy(studio = next))
    }

    fun createStudioTheme(name: String, text: Int, background: Int, accent: Int) {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) return
        val theme = ReaderStudioTheme(name = trimmed, text = text, background = background, accent = accent)
        updateStudio { it.copy(customTheme = theme) }
        viewModelScope.launch { studioStore.upsertTheme(theme) }
    }

    fun editStudioTheme(theme: ReaderStudioTheme) {
        updateStudio { it.copy(customTheme = theme) }
        viewModelScope.launch { studioStore.upsertTheme(theme) }
    }

    fun deleteStudioTheme(id: String) {
        updateStudio { if (it.customTheme?.id == id) it.copy(customTheme = null) else it }
        viewModelScope.launch { studioStore.deleteTheme(id) }
    }

    fun saveStudioProfile(name: String) {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) return
        val snapshot = _state.value.prefs
        val current = _state.value
        val speech = ReaderPresetSpeech(
            voice = current.ttsVoice,
            narratorPack = current.ttsNarratorPack?.name,
            narratorVoice = current.ttsNarratorVoice,
            skipAuthorNotes = readerPresets.value.skipAuthorNotes,
        )
        viewModelScope.launch {
            studioStore.saveProfile(trimmed, snapshot)
            val id = studioStore.profiles.first().firstOrNull { it.name == trimmed }?.id ?: return@launch
            editPresets { it.saving(id, speech) }
        }
    }

    fun applyStudioProfile(profile: ReaderStudioProfile) {
        val previous = _state.value.prefs.studio.background
        updatePreferences(_state.value.prefs.restoring(profile))
        previous?.let(::releaseStudioBackground)
        readerPresets.value.speech[profile.id]?.let(::applyPresetSpeech)
    }

    fun setSkipAuthorNotes(skip: Boolean) {
        viewModelScope.launch {
            editPresets { it.copy(skipAuthorNotes = skip) }
            readerPresets.first { it.skipAuthorNotes == skip }
            ttsPlayback.refreshPronunciations()
        }
    }

    private fun applyPresetSpeech(speech: ReaderPresetSpeech) {
        if (speech.skipAuthorNotes != readerPresets.value.skipAuthorNotes) setSkipAuthorNotes(speech.skipAuthorNotes)
        val pack = speech.narratorPack?.let { name -> NarratorPack.entries.firstOrNull { it.name == name } }
        val systemVoice = speech.voice
        when {
            pack != null && _state.value.ttsNarratorPacks[pack] == ReaderNarratorPackState.Installed -> {
                val voice = speech.narratorVoice?.takeIf { it in pack.voices }
                if (pack == _state.value.ttsNarratorPack) {
                    voice?.let(::selectNarratorVoice)
                } else {
                    viewModelScope.launch {
                        voice?.let { hearthPreferences.setReaderNarratorVoice(pack, it) }
                        selectNarrator(pack)
                    }
                }
            }
            pack == null && systemVoice != null && systemVoice != _state.value.ttsVoice -> selectTtsVoice(systemVoice)
            pack == null && _state.value.ttsNarratorPack != null -> selectNarrator(null)
        }
    }

    private suspend fun editPresets(transform: (ReaderPresets) -> ReaderPresets) {
        try {
            presetStore.edit(transform)
        } catch (_: java.io.IOException) {
            postTransientMessage("Enve couldn't save reading profiles on this device.")
        }
    }

    fun deleteStudioProfile(profile: ReaderStudioProfile) {
        viewModelScope.launch {
            editPresets { it.deleting(profile.id) }
            studioStore.deleteProfile(profile.id)
            profile.preferences.studio.background?.let {
                studioStore.removeBackgroundIfUnused(it, _state.value.prefs.studio)
            }
        }
    }

    fun importStudioBackground(uri: android.net.Uri) {
        viewModelScope.launch {
            val previous = _state.value.prefs.studio.background
            val saved = runSuspendCatching {
                studioStore.importBackground({ appContext.contentResolver.openInputStream(uri) }, previous)
            }.getOrNull()
            if (saved == null) {
                _state.update { it.copy(transientMessage = "Couldn't load this photo. Choose another image.") }
                return@launch
            }
            updateStudio { it.copy(background = saved) }
            previous?.let { studioStore.removeBackgroundIfUnused(it, _state.value.prefs.studio) }
        }
    }

    fun removeStudioBackground() {
        val background = _state.value.prefs.studio.background ?: return
        updateStudio { it.copy(background = null) }
        releaseStudioBackground(background)
    }

    fun resetStudioAppearance() {
        val background = _state.value.prefs.studio.background
        updatePreferences(_state.value.prefs.resetAppearance())
        background?.let(::releaseStudioBackground)
    }

    private fun releaseStudioBackground(background: ReaderStudioBackground) {
        viewModelScope.launch { studioStore.removeBackgroundIfUnused(background, _state.value.prefs.studio) }
    }

    fun toggleChrome() {
        _state.update { it.copy(showChrome = !it.showChrome) }
        if (!_state.value.showChrome && _state.value.ttsPlayback.active) showTtsControls()
    }
    fun revealChrome() {
        if (chromeRevealed) return
        chromeRevealed = true
        _state.update { it.copy(showChrome = true) }
    }
    private var chromeRevealed = false

    fun hideChrome() {
        _state.update { it.copy(showChrome = false) }
        if (_state.value.ttsPlayback.active) showTtsControls()
    }

    private var ttsControlsHideJob: Job? = null

    fun showTtsControls() {
        ttsControlsHideJob?.cancel()
        _state.update { it.copy(ttsControlsVisible = true) }
        ttsControlsHideJob = viewModelScope.launch {
            delay(TTS_CONTROLS_HIDE_MS)
            val current = _state.value
            if (current.ttsPlayback.playing && !current.showChrome && !current.showTtsSheet && current.pendingSelection == null) {
                _state.update { it.copy(ttsControlsVisible = false) }
            }
        }
    }

    private fun noteTtsInteraction() {
        if (!_state.value.showChrome) showTtsControls()
    }

    fun showAppearance(show: Boolean) = _state.update { it.copy(showAppearanceSheet = show, showChrome = if (show) true else it.showChrome) }
    fun showMoreMenu(show: Boolean) = _state.update { it.copy(showMoreMenu = show, showChrome = if (show) true else it.showChrome) }
    fun showToc(show: Boolean)        = _state.update { it.copy(showTocSheet = show, showChrome = if (show) true else it.showChrome) }
    fun showAnnotationDialog(show: Boolean) = _state.update { it.copy(showAnnotationDialog = show) }
    fun showAnnotationsSheet(show: Boolean) = _state.update { it.copy(showAnnotationsSheet = show, showChrome = if (show) true else it.showChrome) }

    fun showSelectionPopup() {
        viewModelScope.launch {
            val engineSelection = engineNavigator?.currentSelection
            val readium = navigator
                ?.let { it as? org.readium.r2.navigator.SelectableNavigator }
                ?.currentSelection()
            val locator = engineSelection ?: readium?.locator?.let { enrichReadiumSelectionLocator(it) }
            val bounds = engineNavigator?.currentSelectionBounds ?: readium?.rect?.let { rect ->
                val origin = IntArray(2).also { navigator?.view?.getLocationInWindow(it) }[1]
                ReaderSelectionBounds(top = origin + rect.top, bottom = origin + rect.bottom)
            }
            if (locator != null) {
                val text = locator.text.highlight ?: ""
                _state.update {
                    it.copy(
                        pendingSelection = locator,
                        selectionText = text,
                        selectionBounds = bounds,
                        showSelectionPopup = true,
                        showChrome = false,
                    )
                }
            } else {
                clearSelectionState()
            }
        }
    }

    private suspend fun enrichReadiumSelectionLocator(locator: Locator): Locator {
        val nav = navigator ?: return locator
        val locatorJson = runCatching { locator.toJSON().toString() }.getOrNull() ?: return locator
        val raw = decodeJavaScriptStringResult(
            nav.evaluateJavascript(ReadiumPortableAnchorScript.selection),
        ) ?: return locator
        val anchor = EpubBridgeCheckpointCodec.decodeVisibleAnchor(raw) ?: return locator
        val enriched = EpubBridgeCheckpointCodec.withVisibleAnchor(
            locatorJson,
            anchor,
            epubCfi = readiumSelectionCfi(raw, locator),
        ) ?: return locator
        return runCatching { Locator.fromJSON(org.json.JSONObject(enriched)) }
            .getOrNull()
            ?: locator
    }

    private fun readiumSelectionCfi(rawAnchorJson: String, locator: Locator): String? {
        val root = runCatching { org.json.JSONObject(rawAnchorJson) }.getOrNull() ?: return null
        fun field(name: String): String? =
            if (root.isNull(name)) null else root.optString(name).takeIf { it.isNotBlank() }
        val parent = field("cfiParent") ?: return null
        val start = field("cfiStart") ?: return null
        val end = field("cfiEnd") ?: return null
        val index = publication?.readingOrder
            ?.indexOfFirst { it.url().toString() == locator.href.toString() }
            ?.takeIf { it >= 0 }
            ?: return null
        return "epubcfi(/6/${2 * (index + 1)}!$parent,$start,$end)"
    }

    fun hideSelectionPopup() {
        _state.update { it.copy(showSelectionPopup = false) }
    }

    fun showAutoScrollPanel(show: Boolean) {
        _state.update { it.copy(showAutoScrollPanel = show, showChrome = if (show) true else it.showChrome) }
        if (!show) stopAutoScroll()
    }

    fun stopAutoScroll() {
        autoScrollJob?.cancel()
        autoScrollJob = null
        _state.update { it.copy(autoScrollActive = false) }
    }

    fun showToolbarCustomizer(show: Boolean) {
        _state.update { it.copy(showToolbarCustomizer = show, showChrome = if (show) true else it.showChrome) }
    }

    fun setTtsEngine(engine: android.speech.tts.TextToSpeech?) {
        if (_state.value.ttsNarratorPack == null) ttsPlayback.pause()
        ttsEngine = engine
        ttsPlayback.setReady(speechReady())
        if (engine == null) {
            _state.update { it.copy(ttsReady = false) }
            return
        }
        engine.setSpeechRate(_state.value.prefs.ttsSpeed)
        engine.setAudioAttributes(
            android.media.AudioAttributes.Builder()
                .setUsage(android.media.AudioAttributes.USAGE_MEDIA)
                .setContentType(android.media.AudioAttributes.CONTENT_TYPE_SPEECH)
                .build(),
        )
        engine.setOnUtteranceProgressListener(object : android.speech.tts.UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) {
                viewModelScope.launch { ttsPlayback.onStart(utteranceId) }
            }
            override fun onRangeStart(utteranceId: String?, start: Int, end: Int, frame: Int) {
                viewModelScope.launch { ttsPlayback.onRangeStart(utteranceId, start) }
            }
            override fun onDone(utteranceId: String?) {
                viewModelScope.launch { ttsPlayback.onDone(utteranceId) }
            }
            override fun onError(utteranceId: String?, errorCode: Int) {
                viewModelScope.launch { ttsPlayback.onError(utteranceId) }
            }
            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) {
                viewModelScope.launch { ttsPlayback.onError(utteranceId) }
            }
        })
        val voices = engine.voices.orEmpty()
            .filterNot { android.speech.tts.TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED in it.features.orEmpty() }
            .sortedWith(compareBy({ it.locale.displayName }, { it.name }))
            .groupBy { it.locale }
            .flatMap { (locale, variants) ->
                variants.mapIndexed { index, voice ->
                    val variant = if (variants.size > 1) " · ${index + 1}" else ""
                    val network = if (voice.isNetworkConnectionRequired) " · Online" else ""
                    val quality = when {
                        voice.quality >= android.speech.tts.Voice.QUALITY_VERY_HIGH -> "Best"
                        voice.quality >= android.speech.tts.Voice.QUALITY_HIGH -> "High"
                        voice.quality >= android.speech.tts.Voice.QUALITY_NORMAL -> "Standard"
                        else -> "Basic"
                    }
                    ReaderTTSVoice(
                        name = voice.name,
                        label = "${locale.displayName}$variant$network",
                        title = "Voice ${index + 1}",
                        detail = listOfNotNull(
                            locale.displayCountry.takeIf(String::isNotBlank),
                            quality,
                            "Online".takeIf { voice.isNetworkConnectionRequired },
                        ).joinToString(" · "),
                        language = locale.language,
                        languageName = locale.getDisplayLanguage(locale).replaceFirstChar { it.titlecase(locale) },
                    )
                }
            }
        _state.update { it.copy(ttsReady = true, ttsVoices = voices, ttsVoice = engine.voice?.name) }
        viewModelScope.launch {
            hearthPreferences.readerTtsVoice.first()?.let { selectTtsVoice(it, persist = false) }
        }
    }

    fun setTtsUnavailable(message: String) {
        ttsUnavailableReason = message
        _state.update { it.copy(ttsReady = false) }
        if (_state.value.ttsNarratorPack == null) {
            ttsPlayback.pause()
            postTransientMessage(message)
        }
    }

    fun setTtsBookFile(file: java.io.File) {
        ttsBookFile = file
    }

    fun showTtsSheet(show: Boolean) {
        _state.update { it.copy(showTtsSheet = show, showChrome = if (show) true else it.showChrome) }
    }

    fun selectTtsVoice(name: String, persist: Boolean = true) {
        val engine = ttsEngine ?: return
        val voice = engine.voices?.firstOrNull { it.name == name } ?: return
        if (engine.setVoice(voice) != android.speech.tts.TextToSpeech.SUCCESS) {
            postTransientMessage("Couldn't use this voice. Try another voice.")
            return
        }
        _state.update { it.copy(ttsVoice = name) }
        if (persist) {
            viewModelScope.launch { hearthPreferences.setReaderTtsVoice(name) }
            if (_state.value.ttsNarratorPack != null) {
                selectNarrator(null)
                return
            }
        }
        if (_state.value.ttsNarratorPack == null) ttsPlayback.restart()
    }

    fun selectNarrator(pack: NarratorPack?) {
        narratorSelectionJob?.cancel()
        if (pack == _state.value.ttsNarratorPack) return
        narratorSelectionJob = viewModelScope.launch {
            applyNarrator(pack, pack?.let { hearthPreferences.readerNarratorVoice(it).first() ?: it.voices.first() })
            hearthPreferences.setReaderNarratorPack(pack)
        }
    }

    fun selectNarratorVoice(voice: String) {
        val pack = _state.value.ttsNarratorPack ?: return
        if (voice !in pack.voices || voice == _state.value.ttsNarratorVoice) return
        _state.update { it.copy(ttsNarratorVoice = voice) }
        viewModelScope.launch { hearthPreferences.setReaderNarratorVoice(pack, voice) }
        narratorSpeaker.invalidate()
        ttsPlayback.restart()
    }

    fun downloadNarrator(pack: NarratorPack) {
        when (_state.value.ttsNarratorPacks[pack]) {
            is ReaderNarratorPackState.Downloading, ReaderNarratorPackState.Removing, ReaderNarratorPackState.Installed -> return
            else -> setNarratorPackState(pack, ReaderNarratorPackState.Downloading(0f))
        }
        viewModelScope.launch {
            val installed = try {
                withContext(Dispatchers.IO) {
                    narratorRuntime.install(pack) { progress ->
                        _state.update { s ->
                            if (s.ttsNarratorPacks[pack] !is ReaderNarratorPackState.Downloading) s
                            else s.copy(ttsNarratorPacks = s.ttsNarratorPacks + (pack to ReaderNarratorPackState.Downloading(progress.coerceIn(0f, 1f))))
                        }
                    }
                }
                true
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                false
            }
            setNarratorPackState(
                pack,
                if (installed) ReaderNarratorPackState.Installed
                else ReaderNarratorPackState.Failed("Couldn't download ${pack.title}. Check your connection and storage, then try again."),
            )
            ttsPlayback.setReady(speechReady())
        }
    }

    fun removeNarrator(pack: NarratorPack) {
        if (_state.value.ttsNarratorPacks[pack] != ReaderNarratorPackState.Installed) return
        if (pack == _state.value.ttsNarratorPack) {
            ttsPlayback.stop()
            narratorSpeaker.invalidate()
        }
        setNarratorPackState(pack, ReaderNarratorPackState.Removing)
        ttsPlayback.setReady(speechReady())
        viewModelScope.launch {
            val removed = try {
                narratorRuntimeLock.withLock { withContext(Dispatchers.IO) { narratorRuntime.remove(pack) } }
                true
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                false
            }
            val installed = !removed && withContext(Dispatchers.IO) { narratorRuntime.isInstalled(pack) }
            setNarratorPackState(pack, if (installed) ReaderNarratorPackState.Installed else ReaderNarratorPackState.NotInstalled)
            if (!removed) postTransientMessage("Couldn't remove ${pack.title}. Try again.")
            ttsPlayback.setReady(speechReady())
        }
    }

    private suspend fun loadNarrator() {
        val packs = withContext(Dispatchers.IO) {
            NarratorPack.available.associateWith {
                if (narratorRuntime.isInstalled(it)) ReaderNarratorPackState.Installed else ReaderNarratorPackState.NotInstalled
            }
        }
        _state.update { it.copy(ttsNarratorPacks = packs + it.ttsNarratorPacks) }
        val pack = hearthPreferences.readerNarratorPack.first()?.takeIf { it in NarratorPack.available }
        if (narratorSelectionJob?.isActive != true) {
            applyNarrator(pack, pack?.let { hearthPreferences.readerNarratorVoice(it).first() ?: it.voices.first() })
        }
    }

    private fun applyNarrator(pack: NarratorPack?, voice: String?) {
        val previous = speechEngineKey()
        _state.update { it.copy(ttsNarratorPack = pack, ttsNarratorVoice = voice) }
        restoreEngineSpeed(previous, speechEngineKey())
        ttsPlayback.maxInputLength = if (pack == null) SYSTEM_SPEECH_INPUT_LENGTH else NARRATOR_INPUT_LENGTH
        narratorSpeaker.invalidate()
        val ready = speechReady()
        if (!ready) ttsPlayback.pause()
        ttsPlayback.setReady(ready)
        ttsPlayback.restart()
    }

    private fun speechEngineKey(): String = _state.value.ttsNarratorPack?.name ?: SYSTEM_SPEECH_ENGINE

    private fun restoreEngineSpeed(from: String, to: String) {
        if (from == to) return
        val current = _state.value.prefs.ttsSpeed
        viewModelScope.launch {
            val stored = editReadBack { it.rememberingSpeed(from, current) }?.speed(to) ?: return@launch
            if (speechEngineKey() == to && stored != _state.value.prefs.ttsSpeed) {
                updatePreferences(_state.value.prefs.copy(ttsSpeed = stored))
            }
        }
    }

    private suspend fun editReadBack(transform: (ReadBackTuning) -> ReadBackTuning): ReadBackTuning? =
        try {
            pronunciationStore.editReadBack(transform)
        } catch (_: java.io.IOException) {
            postTransientMessage("Enve couldn't save read back settings on this device.")
            null
        }

    private fun saveReadBack(transform: (ReadBackTuning) -> ReadBackTuning) {
        viewModelScope.launch { editReadBack(transform) }
    }

    fun setSpeechCues(cues: SpeechCues) = saveReadBack { it.copy(speechCues = cues) }

    fun setSentencePause(ms: Int) = saveReadBack { it.copy(sentencePauseMs = ms) }

    fun setEllipsisPause(ms: Int) = saveReadBack { it.copy(ellipsisPauseMs = ms) }

    fun setPreservesPitch(enabled: Boolean) = saveReadBack { it.copy(preservesPitch = enabled) }

    fun setNarratorBuffer(chunks: Int) = saveReadBack { it.copy(narratorBuffer = chunks) }

    private fun setNarratorPackState(pack: NarratorPack, packState: ReaderNarratorPackState) {
        _state.update { it.copy(ttsNarratorPacks = it.ttsNarratorPacks + (pack to packState)) }
    }

    private fun speechReady(): Boolean {
        val pack = _state.value.ttsNarratorPack ?: return ttsEngine != null
        return _state.value.ttsNarratorPacks[pack] == ReaderNarratorPackState.Installed
    }

    private fun canStartSpeech(): Boolean {
        val pack = _state.value.ttsNarratorPack
        if (pack == null) {
            if (!_state.value.ttsReady) {
                postTransientMessage(ttsUnavailableReason)
                showTtsSheet(true)
            }
            return _state.value.ttsReady
        }
        if (_state.value.ttsNarratorPacks[pack] == ReaderNarratorPackState.Installed) return true
        postTransientMessage("Download ${pack.title} in Read back settings to use this narrator.")
        showTtsSheet(true)
        return false
    }

    private suspend fun synthesizeNarration(text: String): NarratorAudio {
        val pack = checkNotNull(_state.value.ttsNarratorPack)
        val voice = _state.value.ttsNarratorVoice ?: pack.voices.first()
        val speed = _state.value.prefs.ttsSpeed
        val language = (publication ?: ttsPublication)?.metadata?.languages?.firstOrNull()
            ?: java.util.Locale.getDefault().toLanguageTag()
        return narratorRuntimeLock.withLock {
            withContext(Dispatchers.Default) { narratorRuntime.synthesize(pack, voice, text, language, speed) }
        }
    }

    fun toggleTtsPlayback() {
        when {
            ttsPlayback.state.value.playing -> ttsPlayback.pause()
            ttsPlayback.state.value.active -> ttsPlayback.resume()
            else -> startTts()
        }
        noteTtsInteraction()
    }

    fun listenFromSpeech() {
        if (!_state.value.liveReadAlongAvailable) return
        val anchor = ttsPlayback.narrationAnchor()
        if (anchor == null) {
            postTransientMessage("Play a passage before switching to the audiobook.")
            return
        }
        ttsPlayback.pause()
        showTtsSheet(false)
        listenFromHere(anchor)
    }

    fun pauseTts() = ttsPlayback.pause()
    fun setTtsSleep(sleep: ReadBackSleep?) { ttsPlayback.setSleep(sleep); noteTtsInteraction() }
    fun previousTtsParagraph() { ttsPlayback.previous(); noteTtsInteraction() }
    fun nextTtsParagraph() { ttsPlayback.next(); noteTtsInteraction() }

    @OptIn(ExperimentalReadiumApi::class)
    fun startTts() {
        if (_state.value.liveReadAlongActive) stopLiveReadAlong()
        if (!canStartSpeech()) return
        if (_state.value.readAlongActive) stopReadAlongMode()
        if (audioPlaybackManager.state.value.isPlaying) audioPlaybackManager.togglePlayPause()
        var content: EbookTTSContent? = null
        ttsPlayback.start {
            val speech = content ?: readBackContent().also { content = it }
            withContext(Dispatchers.Default) { speech.next(readBackTuning.value.speechCues.active) }
        }
    }

    internal suspend fun readBackContent(): EbookTTSContent {
        val anchor = readBackAnchor() ?: error("No visible text anchor")
        return EbookTTSContent(readablePublication(), anchor)
    }

    suspend fun readBackAnchor(): Locator? {
        val engine = engineNavigator
        val nav = navigator
        return kotlinx.coroutines.withTimeoutOrNull(5_000) {
            while (engineNavigator === engine && navigator === nav) {
                val anchor = engine?.readingAnchor() ?: nav?.let { firstVisibleTextLocator(it) }
                if (!anchor?.text?.highlight.isNullOrBlank()) return@withTimeoutOrNull anchor
                delay(50)
            }
            null
        }
    }

    fun speakSelection(text: String) {
        if (text.isBlank()) return
        if (!canStartSpeech()) return
        if (_state.value.liveReadAlongActive) stopLiveReadAlong()
        if (_state.value.readAlongActive) stopReadAlongMode()
        if (audioPlaybackManager.state.value.isPlaying) audioPlaybackManager.togglePlayPause()
        var pending = true
        ttsPlayback.start {
            if (pending) {
                pending = false
                EbookTTSParagraph(text)
            } else null
        }
    }

    fun stopTts() {
        ttsPlayback.stop()
    }

    fun showPronunciations(show: Boolean) {
        pronunciations.showSheet(show)
        if (show) _state.update { it.copy(showMoreMenu = false, showTtsSheet = false) }
    }

    suspend fun savePronunciation(scope: PronunciationScope, rule: PronunciationRule): Boolean =
        pronunciations.save(scope, rule)

    suspend fun deletePronunciation(scope: PronunciationScope, id: String): Boolean =
        pronunciations.delete(scope, id)

    fun setBookPronunciationsEnabled(enabled: Boolean) = pronunciations.setBookEnabled(enabled)

    fun setPronunciationEnabled(id: String, enabled: Boolean) = pronunciations.setRuleEnabled(id, enabled)

    fun clearPronunciationError() = pronunciations.clearError()

    fun findPronunciationNames() = pronunciations.findNames { readablePublication() }

    fun previewVoice() = previewPronunciation(VOICE_SAMPLE)

    fun previewPronunciation(text: String) {
        if (text.isBlank() || !canStartSpeech()) return
        if (_state.value.liveReadAlongActive) stopLiveReadAlong()
        if (_state.value.readAlongActive) stopReadAlongMode()
        if (audioPlaybackManager.state.value.isPlaying) audioPlaybackManager.togglePlayPause()
        var pending = true
        ttsPlayback.start {
            if (pending) {
                pending = false
                EbookTTSParagraph(text.trim(), literal = true)
            } else null
        }
    }

    fun showLibrarySearch() {
        _state.update { it.copy(showSearchSheet = false, showMoreMenu = false) }
        readerSearch.dismiss()
        if (librarySearch.open(_state.value.search.query)) {
            librarySearch.run(bookKey, currentLibrarySearchPlace())
        }
    }

    fun closeLibrarySearch() = librarySearch.close()

    fun updateLibrarySearchQuery(query: String) = librarySearch.updateQuery(query)

    fun updateLibrarySearchHideUnread(hideUnread: Boolean) = librarySearch.updateHideUnread(hideUnread)

    fun rememberLibrarySearchHit(hitKey: String, book: Book) = librarySearch.rememberOpenedHit(hitKey, !isCurrentBook(book))

    fun rememberLibrarySearchScroll(index: Int, offset: Int) = librarySearch.rememberScroll(index, offset)

    fun runLibrarySearch() = librarySearch.run(bookKey, currentLibrarySearchPlace())

    fun cancelLibrarySearch() = librarySearch.cancel()

    fun isCurrentBook(book: Book): Boolean =
        offlineDownloadKey(book.source, book.connectionId, book.id) == bookKey

    private fun currentLibrarySearchPlace(): EbookSavedPlace? =
        captureSearchReadingPosition()?.let { position ->
            EbookSavedPlace(
                href = position.href,
                progression = position.progression,
                totalProgression = position.totalProgression,
                sectionTitle = position.sectionTitle,
            )
        }

    fun showCopyText() {
        _state.update { it.copy(showMoreMenu = false) }
        textCopy.open()
    }

    fun closeCopyText() = textCopy.close()

    fun copyBookText() = textCopy.copyBook()

    fun copyChapterText(first: Int, last: Int) = textCopy.copyChapters(first, last)

    private suspend fun readerDocument(): Publication? {
        publication?.let { return it }
        if (engineNavigator == null || publicationFile == null) return null
        return try {
            readablePublication()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
    }

    private suspend fun readablePublication(): Publication = publication ?: publicationOpenLock.withLock {
        ttsPublication ?: run {
            val file = ttsBookFile ?: publicationFile ?: error("Reader is still loading")
            val asset = readium.assetRetriever.retrieve(file).getOrElse { error("Cannot read this format") }
            readium.publicationOpener.open(asset, allowUserInteraction = false)
                .getOrElse {
                    asset.close()
                    error("Cannot extract this format")
                }
                .also { ttsPublication = it }
        }
    }

    fun resumeLiveReadAlongFollowing() {
        val prefs = _state.value.prefs
        if (!prefs.readAloudAutoTurn) updatePreferences(prefs.copy(readAloudAutoTurn = true))
        handoffOwnsSession = false
        clearLinkedHandoff()
        liveReadAlongSentence = null
        _state.update { it.copy(liveReadAlongFollowing = true) }
    }

    fun retryLiveReadAlong() {
        passageAlignment.retryPreparation()
    }

    fun listenFromSelection() {
        listenFromHere(_state.value.pendingSelection ?: return)
    }

    fun listenFromHere(selection: Locator? = null) = handOffToAudio(selection, previewOnly = false)

    fun previewListenFromHere(selection: Locator? = null) = handOffToAudio(selection, previewOnly = true)

    fun confirmLinkedHandoff() {
        val preview = _linkedHandoff.value ?: return
        if (!_state.value.liveReadAlongActive) return
        handoffOwnsSession = false
        clearLinkedHandoff()
        val generation = liveReadAlongGeneration
        liveReadAlongHandoffJob?.cancel()
        liveReadAlongHandoffJob = viewModelScope.launch { seekLinkedAudio(preview.positionMs, generation) }
    }

    fun dismissLinkedHandoff() {
        if (_linkedHandoff.value == null) return
        clearLinkedHandoff()
        if (handoffOwnsSession) stopLiveReadAlong()
    }

    private fun clearLinkedHandoff() {
        if (_linkedHandoff.value == null) return
        _linkedHandoff.value = null
        engineNavigator?.applySpeechHighlight(null, _state.value.prefs.readAloudHighlightHex)
        val nav = navigator as? DecorableNavigator ?: return
        viewModelScope.launch { nav.applyDecorations(emptyList(), LINKED_HANDOFF_DECORATION_GROUP) }
    }

    private fun showLinkedHandoff(preview: LinkedHandoffPreview, mapping: com.enve.app.storyalign.PassageMapping?) {
        _state.update { it.copy(liveReadAlongFollowing = false) }
        _linkedHandoff.value = preview
        val target = mapping?.let(::passageLocator) ?: return
        engineNavigator?.applySpeechHighlight(target, _state.value.prefs.readAloudHighlightHex)
        val nav = navigator as? DecorableNavigator ?: return
        val p = _state.value.prefs
        val tint = parseHexColor(annotationRenderColorHex(p.readAloudHighlightHex, einkManager.einkActive, p.theme))?.toArgb()
            ?: 0xFFFFF59D.toInt()
        val decoration = Decoration(LINKED_HANDOFF_DECORATION_ID, target, Decoration.Style.Underline(tint = tint, isActive = true))
        viewModelScope.launch { nav.applyDecorations(listOf(decoration), LINKED_HANDOFF_DECORATION_GROUP) }
    }

    private suspend fun seekLinkedAudio(target: Long, generation: Int) {
        playbackFacade.seekTo(target)
        if (!audioPlaybackManager.state.value.isPlaying) playbackFacade.togglePlayPause()
        kotlinx.coroutines.withTimeoutOrNull(2_000) {
            audioPlaybackManager.state.first { kotlin.math.abs(it.currentPositionMs - target) < 1_500 }
        }
        if (generation != liveReadAlongGeneration) return
        liveReadAlongSentence = null
        _state.update { it.copy(liveReadAlongFollowing = true) }
    }

    private fun passageLocator(mapping: com.enve.app.storyalign.PassageMapping): Locator? {
        val href = parsePublicationHref(mapping.href) ?: return null
        val book = publication ?: ttsPublication ?: return null
        val link = book.linkWithHref(href) ?: return null
        val base = book.locatorFromLink(link) ?: return null
        return base.copy(
            locations = base.locations.copy(progression = mapping.progression),
            text = Locator.Text(highlight = mapping.text,
                before = mapping.before.takeLast(120).takeIf(String::isNotEmpty),
                after = mapping.after.take(120).takeIf(String::isNotEmpty)),
        )
    }

    private fun handOffToAudio(selection: Locator?, previewOnly: Boolean) {
        val books = liveReadAlongBooks ?: return
        val audiobook = books.second
        val nav = navigator
        val renderer = engineNavigator
        if (publicationFile == null || (renderer == null && nav == null)) return
        clearLinkedHandoff()
        liveReadAlongHandoffJob?.cancel()
        liveReadAlongHandoffJob = viewModelScope.launch {
            if (renderer != null && readerDocument() == null) return@launch
            val anchor = selection ?: renderer?.readingAnchor() ?: nav?.let { firstVisibleTextLocator(it) }
            if (liveReadAlongBooks != books || navigator !== nav) return@launch
            val quote = anchor?.text?.highlight?.takeIf(String::isNotBlank)
            if (anchor == null || quote == null) {
                postTransientMessage("Enve couldn't read the text on this page.")
                if (handoffOwnsSession) stopLiveReadAlong()
                return@launch
            }
            _state.update { it.copy(liveReadAlongFinding = true, liveReadAlongStatus = "Finding this passage in the audiobook…", showChrome = true) }
            try {
                if (!_state.value.liveReadAlongActive) {
                    startLiveReadAlong(holdPlayback = true)
                    handoffOwnsSession = true
                }
                val generation = liveReadAlongGeneration
                val search = async {
                    passageAlignment.findListeningPosition(books.first, audiobook, anchor.href.toString(), quote,
                        anchor.text.before, anchor.text.after, anchor.locations.progression)
                }
                val ended = async { _state.first { !it.liveReadAlongActive } }
                val resolution = select<com.enve.app.storyalign.PassageTextResolution?> {
                    search.onAwait { it }
                    ended.onAwait { null }
                }
                search.cancel()
                ended.cancel()
                if (liveReadAlongGeneration != generation || liveReadAlongBooks != books || navigator !== nav) return@launch
                if (resolution == null) return@launch
                val ebookChapter = anchor.title?.takeIf(String::isNotBlank) ?: _state.value.currentSection
                val preview = when (resolution) {
                    is com.enve.app.storyalign.PassageTextResolution.Matched ->
                        LinkedAudioHandoff.passage(resolution.seekSeconds, resolution.mapping.text, audiobook.chapters)
                    is com.enve.app.storyalign.PassageTextResolution.NotSpoken,
                    is com.enve.app.storyalign.PassageTextResolution.Unprepared ->
                        LinkedAudioHandoff.chapterStart(ebookChapter, audiobook.chapters)
                    com.enve.app.storyalign.PassageTextResolution.Ambiguous -> null
                }
                when {
                    preview == null -> {
                        postTransientMessage(when (resolution) {
                            is com.enve.app.storyalign.PassageTextResolution.NotSpoken -> "This text has no corresponding narration."
                            is com.enve.app.storyalign.PassageTextResolution.Unprepared ->
                                if (resolution.sentence == null) "Enve couldn't find this text in the linked book."
                                else "Enve couldn't find a reliable audio match for this passage."
                            else -> "This text appears more than once nearby. Select a few more words to start there."
                        })
                        if (handoffOwnsSession) stopLiveReadAlong()
                    }
                    !previewOnly && resolution is com.enve.app.storyalign.PassageTextResolution.Matched -> {
                        handoffOwnsSession = false
                        seekLinkedAudio(preview.positionMs, generation)
                    }
                    else -> showLinkedHandoff(preview, (resolution as? com.enve.app.storyalign.PassageTextResolution.Matched)?.mapping)
                }
            } finally {
                if (liveReadAlongHandoffJob === coroutineContext[Job]) _state.update { it.copy(liveReadAlongFinding = false) }
            }
        }
    }

    private fun applyLiveReadAlongWord(mapping: com.enve.app.storyalign.PassageMapping, word: com.enve.app.storyalign.PassageWordTiming?) {
        if (word == liveReadAlongWord) return
        liveReadAlongWord = word
        val p = _state.value.prefs
        val base = liveReadAlongLocator
        val decoration = if (word != null && base != null && p.readAloudHighlight) {
            val quote = mapping.quote(word)
            Decoration(
                id = READ_ALONG_WORD_DECORATION_ID,
                locator = base.copy(text = Locator.Text(highlight = quote.highlight,
                    before = quote.before.takeIf(String::isNotEmpty), after = quote.after.takeIf(String::isNotEmpty))),
                style = narrationStyle(p),
            )
        } else null
        engineNavigator?.let {
            it.applySpeechHighlight(decoration?.locator ?: base, p.readAloudHighlightHex, p.readAloudAutoTurn, p.readAloudHighlight)
            return
        }
        val nav = navigator as? DecorableNavigator ?: return
        viewModelScope.launch {
            nav.applyDecorations(listOfNotNull(decoration), READ_ALONG_WORD_DECORATION_GROUP)
        }
    }

    private var speechFollowedAtMs = 0L

    private suspend fun applySpeechHighlight(spoken: Locator?) {
        val prefs = _state.value.prefs
        val target = spoken?.takeIf { prefs.readAloudHighlight }
        engineNavigator?.let {
            val follow = prefs.readAloudAutoTurn && liveReadAlongForeground && !isTextSelectionActive()
            it.applySpeechHighlight(spoken, prefs.readAloudHighlightHex, follow, prefs.readAloudHighlight)
            return
        }
        val nav = navigator ?: return
        val decoration = target?.let {
            Decoration(
                id = SPEECH_DECORATION_ID,
                locator = it,
                style = narrationStyle(prefs),
            )
        }
        nav.applyDecorations(listOfNotNull(decoration), SPEECH_DECORATION_GROUP)
        val now = android.os.SystemClock.elapsedRealtime()
        if (spoken == null) {
            speechFollowedAtMs = 0L
            return
        }
        if (now - speechFollowedAtMs < SPEECH_FOLLOW_INTERVAL_MS && speechFollowedAtMs != 0L) return
        if (!prefs.readAloudAutoTurn || isTextSelectionActive() || !liveReadAlongForeground) return
        speechFollowedAtMs = now
        followSpokenText(nav, ttsPlayback.narrationAnchor() ?: spoken, ttsPlayback.narrationParagraph(), spoken)
    }

    private fun onSpeechParagraph(locator: Locator) {
        if (!_state.value.prefs.readAloudAutoTurn || !liveReadAlongForeground || isTextSelectionActive()) return
        engineNavigator?.let {
            it.goToLocator(locator)
            return
        }
        if (ttsPlayback.state.value.spoken == null) {
            viewModelScope.launch { navigator?.go(locator, animated = false) }
        } else {
            speechFollowedAtMs = 0L
        }
    }

    private suspend fun followSpokenText(
        nav: EpubNavigatorFragment,
        sentence: Locator,
        paragraph: Locator? = null,
        word: Locator? = null,
    ): Boolean {
        val prefs = _state.value.prefs
        if (!prefs.readAloudAutoTurn || isTextSelectionActive()) return false
        val viewport = if (nav.currentLocator.value.href.isEquivalent(sentence.href)) {
            nav.narrationViewport(sentence = sentence, paragraph = paragraph, word = word)
        } else null
        if (navigator !== nav || !_state.value.prefs.readAloudAutoTurn || isTextSelectionActive()) return false
        if (viewport != null) {
            if (prefs.scroll) {
                nav.followNarration(viewport.target(prefs.studio.narrationFollow), viewport.height)
                return true
            }
            if (viewport.visible) return true
        }
        return nav.go(word ?: sentence, animated = false)
    }

    fun skipLiveReadAlongBackward() = playbackFacade.skipBackward()
    fun skipLiveReadAlongForward() = playbackFacade.skipForward()

    private fun startLiveReadAlong(holdPlayback: Boolean = false) {
        val pair = liveReadAlongBooks ?: return
        val epub = publicationFile ?: return
        val nav = navigator
        val renderer = engineNavigator
        if (nav == null && renderer == null) return
        stopLiveReadAlong()
        stopTts()
        stopAutoScroll()
        val ebook = pair.first
        val audiobook = pair.second
        _state.update { it.copy(liveReadAlongActive = true, liveReadAlongFollowing = true,
            liveReadAlongStatus = "Preparing read along…", showChrome = true) }
        val generation = liveReadAlongGeneration
        liveReadAlongJob = viewModelScope.launch {
            try {
                if (renderer != null && readerDocument() == null) {
                    postTransientMessage("Couldn’t open this book for read along.")
                    return@launch
                }
                var lastLinkProbe = 0L
                fun isLinkedAudiobook(state: PlaybackState): Boolean =
                    state.mediaId?.let(AutoMediaBrowserHelper::cacheKeyFrom) == audiobook.uniqueKey

                val current = audioPlaybackManager.state.value
                val opening = !isLinkedAudiobook(current) || current.playbackCompleted || current.errorMessage != null
                if (opening) playbackFacade.open(audiobook)
                kotlinx.coroutines.withTimeout(15_000) {
                    audioPlaybackManager.state.first { it.isReady && isLinkedAudiobook(it) }
                }
                if (holdPlayback && opening) {
                    kotlinx.coroutines.withTimeoutOrNull(1_500) { audioPlaybackManager.state.first { it.isPlaying } }
                        ?.let { playbackFacade.togglePlayPause() }
                }
                passageAlignment.follow(ebook, audiobook, epub, audioPlaybackManager.currentAudioTracks(),
                    playback = { audioPlaybackManager.state.value },
                    isForeground = { liveReadAlongForeground },
                    onUpdate = update@{ prepared ->
                        kotlinx.coroutines.currentCoroutineContext().ensureActive()
                        if (generation != liveReadAlongGeneration || navigator !== nav || engineNavigator !== renderer || !isLinkedAudiobook(audioPlaybackManager.state.value)) {
                            throw CancellationException("Read-along playback changed")
                        }
                        val now = android.os.SystemClock.elapsedRealtime()
                        if (now - lastLinkProbe >= 1_000) {
                            lastLinkProbe = now
                            if (bookLinks.linkedAudiobook(ebook)?.uniqueKey != audiobook.uniqueKey) {
                                throw CancellationException("Books were unlinked")
                            }
                        }
                        _state.update { it.copy(
                            liveReadAlongPlaying = audioPlaybackManager.state.value.isPlaying,
                            liveReadAlongPreparing = prepared.preparing || it.liveReadAlongFinding,
                            liveReadAlongRetryable = prepared.retryable && !it.liveReadAlongFinding && it.liveReadAlongFollowing,
                            liveReadAlongStatus = when {
                                it.liveReadAlongFinding -> "Finding this passage in the audiobook…"
                                !it.liveReadAlongFollowing || !it.prefs.readAloudAutoTurn -> "Browsing independently"
                                prepared.cannotKeepUp -> "Preparing more slowly than playback. Lower the speed for fewer gaps."
                                else -> prepared.message
                            },
                        ) }
                        if (!liveReadAlongForeground || _state.value.liveReadAlongFinding) return@update
                        val mapping = prepared.mapping
                        if (mapping == null) {
                            liveReadAlongSentence = null
                            clearReadAlongHighlight()
                            return@update
                        }
                        if (isTextSelectionActive() || !_state.value.liveReadAlongFollowing) return@update
                        if (mapping.sentence == liveReadAlongSentence) {
                            applyLiveReadAlongWord(mapping, prepared.word)
                            return@update
                        }
                        applyLiveReadAlongWord(mapping, null)
                        val locator = passageLocator(mapping) ?: return@update
                        if (renderer != null) {
                            val prefs = _state.value.prefs
                            liveReadAlongLocator = locator
                            liveReadAlongSentence = mapping.sentence
                            renderer.applySpeechHighlight(locator, prefs.readAloudHighlightHex, prefs.readAloudAutoTurn, prefs.readAloudHighlight)
                            applyLiveReadAlongWord(mapping, prepared.word)
                            return@update
                        }
                        if (nav == null) return@update
                        if (!_state.value.prefs.readAloudAutoTurn) {
                            applyReadAlongHighlight(locator)
                            liveReadAlongLocator = locator
                            liveReadAlongSentence = mapping.sentence
                            applyLiveReadAlongWord(mapping, prepared.word)
                            return@update
                        }
                        readiumUserInteractionPending = false
                        audioIsNavigating = true
                        try {
                            invalidateReadiumLayoutAnchor()
                            readerMovedSinceOpen = true
                            if (!followSpokenText(nav, locator)) return@update
                            val reached = kotlinx.coroutines.withTimeoutOrNull(10_000) {
                                nav.currentLocator.first { it.href.isEquivalent(locator.href) }
                                nav.evaluateJavascript("true")
                                true
                            } == true
                            if (!reached || generation != liveReadAlongGeneration || navigator !== nav || !_state.value.liveReadAlongFollowing) return@update
                            applyReadAlongHighlight(locator)
                            liveReadAlongSentence = mapping.sentence
                            liveReadAlongLocator = locator
                            applyLiveReadAlongWord(mapping, prepared.word)
                            if (bookSource == BookSource.STORYTELLER) recordStorytellerMovement()
                            if (epubCheckpointLease == null) scheduleSync(locator) else {
                                readiumCheckpointDirty = true
                                scheduleReadiumCheckpointSync(nav)
                            }
                        } finally { if (generation == liveReadAlongGeneration) audioIsNavigating = false }
                    },
                )
            } catch (_: kotlinx.coroutines.TimeoutCancellationException) {
                postTransientMessage("The linked audiobook couldn't start. Check its source connection and try again.")
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (error: com.enve.app.storyalign.PassagePreparationException) {
                postTransientMessage(error.message.orEmpty())
            }
            catch (_: Exception) {
                postTransientMessage("Couldn't prepare read along. Check the linked audiobook, connection and free storage, then try again.")
            } finally {
                if (generation == liveReadAlongGeneration) {
                    _state.update { it.copy(liveReadAlongActive = false, liveReadAlongPlaying = false, liveReadAlongPreparing = false, liveReadAlongRetryable = false) }
                    clearReadAlongHighlight()
                    handoffOwnsSession = false
                    clearLinkedHandoff()
                }
            }
        }
    }

    private fun stopLiveReadAlong() {
        liveReadAlongGeneration++
        liveReadAlongJob?.cancel()
        liveReadAlongJob = null
        liveReadAlongSentence = null
        liveReadAlongLocator = null
        audioIsNavigating = false
        _state.update { it.copy(liveReadAlongActive = false, liveReadAlongPlaying = false, liveReadAlongPreparing = false, liveReadAlongRetryable = false) }
        clearReadAlongHighlight()
        handoffOwnsSession = false
        clearLinkedHandoff()
    }

    fun toggleReadAlongPlayback() {
        if (!_state.value.readAlongSupported && _state.value.liveReadAlongAvailable) {
            handoffOwnsSession = false
            if (_state.value.liveReadAlongActive) playbackFacade.togglePlayPause() else startLiveReadAlong()
            return
        }
        if (!_state.value.readAlongActive) {
            startReadAlongMode()
            return
        }

        val engine = mediaOverlayEngine
        if (engine == null) {
            postTransientMessage("Read-along is unavailable for this book.")
            return
        }
        if (_state.value.readAlongPreparing) return
        if (_state.value.readAlongPlaying) {
            if (bookSource == BookSource.STORYTELLER) recordStorytellerMovement()
            submitCurrentReadAloudCheckpoint()
            readAlongPageFlipJob?.cancel()
            readAlongPageFlipJob = null
            engine.pause()
            if (bookSource.usesLibraryApi || bookSource == BookSource.STORYTELLER) latestReadAloudLocator?.let(::scheduleSync)
        } else {
            _state.update { it.copy(readAlongPreparing = true) }
            engine.resume()
        }
    }

    fun toggleReadAlongMode() {
        if (_state.value.liveReadAlongActive) {
            stopLiveReadAlong()
            return
        }
        if (!_state.value.readAlongSupported && _state.value.liveReadAlongAvailable) {
            startLiveReadAlong()
            return
        }
        if (!_state.value.readAlongSupported) {
            postTransientMessage("This book doesn't have read-aloud audio.")
            return
        }
        if (_state.value.readAlongActive) {
            stopReadAlongMode()
            return
        }

        startReadAlongMode()
    }

    private fun startReadAlongMode() {
        stopTts()
        val engine = mediaOverlayEngine
        if (engine == null) {
            postTransientMessage("Read-along isn't ready yet.")
            return
        }

        val locator = lastLocator ?: navigator?.currentLocator?.value
        val targetHref = locator?.href?.toString()
            ?: publication?.readingOrder?.firstOrNull()?.url()?.toString()
            ?: run {
                postTransientMessage("Couldn't find a starting point for read aloud.")
                return
            }
        val targetProgression = locator?.locations?.progression ?: locator?.locations?.totalProgression

        readAlongStartJob?.cancel()
        beginReadAlongRequest(engine)
        val storytellerCheckpoint = storytellerStart
        val restoredFragment = restoredReadAloudFragment?.takeIf { bookSource != BookSource.STORYTELLER &&
            android.os.SystemClock.elapsedRealtime() - restoredReadAloudFragmentAtMs < RESTORED_SENTENCE_WINDOW_MS
        }
        restoredReadAloudFragment = null
        val narration = restoredNarration.takeUnless { readerMovedSinceOpen }
        restoredNarration = null

        postTransientMessage("Preparing read aloud…")
        readAlongStartJob = viewModelScope.launch {
            val startMs = android.os.SystemClock.elapsedRealtime()
            fun phase(name: String) {
                Log.i(TAG, "readAloudStart phase=$name ms=${android.os.SystemClock.elapsedRealtime() - startMs}")
            }
            val nav = navigator
            prepareStorytellerReadAloudTimeline(engine)
            if ((bookSource.usesLibraryApi || bookSource == BookSource.STORYTELLER) && narrationTimeline == null) {
                val file = publicationFile
                narrationTimeline = withContext(Dispatchers.IO) {
                    try {
                        file?.let { EpubArchive.open(it).use { archive ->
                            MediaOverlayTimeline.load(archive, includeTextProgressions = false)
                                ?.let { archive.epubPackage to it }
                        } }
                    } catch (_: IOException) {
                        null
                    }
                }
            }
            val timeline = narrationTimeline
            val sentence = storytellerCheckpoint?.let(::narratedFragmentId)
            val sentenceHref = storytellerCheckpoint?.href
            if (sentence != null && sentenceHref != null && storytellerStart === storytellerCheckpoint &&
                EpubBridgeRestoreMatcher.hrefMatches(sentenceHref, targetHref)
            ) {
                val clip = engine.bestClipForFragment(sentence, sentenceHref)
                if (clip != null && storytellerStart === storytellerCheckpoint) {
                    val overlay = timeline?.second
                    val timing = overlay?.narrationClipIndex(sentenceHref, sentence)?.let { overlay.clipTimings[it] }
                    val offset = timing?.let {
                        storytellerOffsetInClip(storytellerCheckpoint, it.spokenStart, it.spokenEnd)
                    }
                    storytellerStart = null
                    engine.play(clip.textHref, sentence, clip.resourceProgression, offsetInClipMs = offset)
                    return@launch
                }
            }
            storytellerStart = null
            if (bookSource.usesLibraryApi && narration != null && timeline != null && !readerMovedSinceOpen) {
                val (epubPackage, overlay) = timeline
                val href = epubPackage.spine.getOrNull(narration.spineIndex)?.href
                val clip = href?.let { engine.bestClipForFragment(narration.fragment, it) }
                if (href != null && clip != null) {
                    val timing = overlay.narrationClipIndex(href, narration.fragment)?.let { overlay.clipTimings[it] }
                    val offset = timing?.let {
                        val duration = ((it.spokenEnd - it.spokenStart) * 1000).roundToLong()
                        narration.audioTimeMs?.minus((it.spokenStart * 1000).roundToLong())
                            ?.takeIf { offset -> offset in 0 until duration }
                    }
                    engine.play(clip.textHref, narration.fragment, clip.resourceProgression, offsetInClipMs = offset)
                    return@launch
                }
            }
            phase("findVisibleClip:begin")
            val visibleClip = nav?.let {
                restoredVisibleReadAlongClip(it, restoredFragment, targetHref)
                    ?: firstVisibleReadAlongClip(it, targetHref, targetProgression)
            } ?: engine.firstClipForHref(targetHref, targetProgression)
            phase("findVisibleClip:end")
            if (visibleClip != null) {
                engine.play(
                    textHref = visibleClip.textHref,
                    fragmentId = visibleClip.textFragmentId,
                    resourceProgression = visibleClip.resourceProgression,
                )
            } else {
                engine.play(targetHref, locator?.locations?.fragments?.firstOrNull(), targetProgression)
            }
            phase("engine.play:returned")
        }
    }

    private fun beginReadAlongRequest(engine: MediaOverlayEngine) {
        _state.update {
            it.copy(
                readAlongActive = true,
                readAlongPreparing = true,
                showChrome = true,
            )
        }
        engine.beginPlaybackPreparation()
        if (!readAloudPlayback.state.value.hasMediaItem) audioPlaybackManager.stop()
        readAloudPlayback.connect()
    }

    private suspend fun prepareStorytellerReadAloudTimeline(engine: MediaOverlayEngine) {
        if (readAloudTimelinePrepared || bookSource != BookSource.STORYTELLER) return
        val tracks = loadStorytellerReadAloudAudioTracks()
        if (tracks.isNotEmpty()) {
            engine.setAudioTimeline(tracks)
            readAloudTimelinePrepared = true
        }
    }

    suspend fun loadStorytellerReadAloudAudioTracks(): List<com.enve.core.data.model.AudioTrack> {
        if (bookSource != BookSource.STORYTELLER) return emptyList()
        val book = Book(
            id = bookId,
            title = bookTitle.ifBlank { bookId },
            author = bookAuthor,
            source = BookSource.STORYTELLER,
            mediaType = com.enve.core.data.model.AppMediaType.EBOOK,
            connectionId = bookConnectionId,
            hasAudio = true,
            hasEbook = true,
            readAlongAvailable = true,
        )
        return aggregatorRepository.getAudioTracks(book).getOrNull().orEmpty()
    }

    private fun stopReadAlongMode() {
        readAlongStartJob?.cancel()
        readAlongStartJob = null
        submitCurrentReadAloudCheckpoint()
        mediaOverlayEngine?.stop(clearPlaybackQueue = true)
        handleReadAlongStopped(clearHighlight = true)
        if (bookSource.usesLibraryApi || bookSource == BookSource.STORYTELLER) {
            val locator = latestReadAloudLocator ?: return
            val json = latestReadAloudLocatorJson
            viewModelScope.launch { runProgressPush { pushProgress(locator, json, readAlongActive = true) } }
        }
    }

    fun onReaderBackgrounded() {
        liveReadAlongForeground = false
        readAlongPageFlipJob?.cancel()
        if (_state.value.liveReadAlongActive) clearReadAlongHighlight()
        submitCurrentReadAloudCheckpoint()
    }

    fun onReaderForegrounded() {
        liveReadAlongForeground = true
        if (_state.value.liveReadAlongActive) liveReadAlongSentence = null
        if (_state.value.readAlongActive) {
            mediaOverlayEngine?.reconcilePlaybackPosition()
            if (_state.value.readAlongPlaying) followCurrentReadAlongClip()
        }
        if (_state.value.ttsPlayback.active) {
            speechFollowedAtMs = 0L
            viewModelScope.launch { applySpeechHighlight(ttsPlayback.state.value.spoken) }
        }
    }

    fun setReadAlongSpeed(speed: Float) {
        if (!speed.isFinite()) return
        updatePreferences(_state.value.prefs.copy(readAloudSpeed = speed.coerceIn(0.5f, 3.0f)))
    }

    fun showReadAloudSheet(show: Boolean) {
        _state.update { it.copy(showReadAloudSheet = show, showChrome = if (show) true else it.showChrome) }
        if (show && !_state.value.liveReadAlongActive) loadReadAlongChapterClips()
    }

    private fun loadReadAlongChapterClips() {
        val engine = mediaOverlayEngine ?: return
        viewModelScope.launch {
            val preferredHref = engine.currentClip()?.textHref
                ?: navigator?.currentLocator?.value?.href?.toString()
            val clips = engine.chapterClips(preferredHref)
            val chapterHref = clips.firstOrNull()?.textHref ?: preferredHref
            val textByFragment = chapterHref
                ?.let { href -> chapterHtml(href)?.let { html -> href to html } }
                ?.let { (href, html) ->
                    ReadAloudLyricsBuilder.lines(clips, html, href).associate { it.id to it.text }
                }
                .orEmpty()
            val rows = clips.mapIndexed { i, c ->
                ReadAloudClipRow(
                    index = i,
                    startMs = c.clipBeginMs,
                    skippable = c.skippable,
                    textHref = c.textHref,
                    fragmentId = c.textFragmentId,
                    resourceProgression = c.resourceProgression,
                    text = c.textFragmentId?.let { textByFragment[it] }.orEmpty(),
                )
            }
            _state.update { it.copy(readAlongChapterClips = rows) }
        }
    }

    private suspend fun chapterHtml(href: String): String? {
        val pub = publication ?: return null
        val wanted = href.substringBefore('#').substringAfterLast('/')
        val link = pub.readingOrder.firstOrNull {
            it.url().toString().substringBefore('#').substringAfterLast('/') == wanted
        } ?: return null
        return readResourceText(pub, link)
    }

    fun showReadAloudLyrics(show: Boolean) {
        _state.update { it.copy(showReadAloudLyrics = show, showChrome = if (show) true else it.showChrome) }
        if (show) loadReadAlongChapterClips()
    }

    fun jumpToReadAlongClip(row: ReadAloudClipRow) {
        if (_state.value.readAlongPreparing) return
        val engine = mediaOverlayEngine ?: return
        readAlongStartJob?.cancel()
        beginReadAlongRequest(engine)
        readAlongStartJob = viewModelScope.launch {
            prepareStorytellerReadAloudTimeline(engine)
            if (!_state.value.readAlongActive) return@launch
            engine.play(
                textHref = row.textHref,
                fragmentId = row.fragmentId,
                resourceProgression = row.resourceProgression,
            )
        }
    }

    fun skipReadAlongForward() {
        if (!_state.value.readAlongSupported || _state.value.readAlongPreparing) return
        _state.update { it.copy(showChrome = true) }
        mediaOverlayEngine?.skipForward()
    }

    fun skipReadAlongBackward() {
        if (!_state.value.readAlongSupported || _state.value.readAlongPreparing) return
        _state.update { it.copy(showChrome = true) }
        mediaOverlayEngine?.skipBackward()
    }

    fun handleReadAlongDoubleTap(viewX: Float, viewY: Float) {
        val engine = mediaOverlayEngine ?: return
        val nav = navigator ?: return
        if (!_state.value.readAlongSupported || _state.value.readAlongPreparing) return

        readAlongStartJob?.cancel()
        readAlongStartJob = viewModelScope.launch {
            val script = """
                (function() {
                    var el = document.elementFromPoint($viewX, $viewY);
                    while (el && !el.id && el.parentElement) {
                        el = el.parentElement;
                    }
                    return (el && el.id) ? el.id : null;
                })();
            """.trimIndent()

            val rawResult = nav.evaluateJavascript(script)
            val fragmentId = decodeJavaScriptStringResult(rawResult) ?: return@launch
            val preferredHref = nav.currentLocator.value.href.toString()
            val clip = engine.bestClipForFragment(fragmentId, preferredHref) ?: return@launch
            if (_state.value.readAlongPreparing) return@launch

            beginReadAlongRequest(engine)
            prepareStorytellerReadAloudTimeline(engine)
            if (!_state.value.readAlongActive) return@launch
            engine.play(
                textHref = clip.textHref,
                fragmentId = clip.textFragmentId,
                resourceProgression = clip.resourceProgression,
            )
        }
    }

    private fun onReadAlongClipChanged(token: ReadAloudCheckpointToken, clip: SmilClip) {
        if (token != readAloudCheckpointToken) return
        val engine = mediaOverlayEngine ?: return
        _state.update {
            it.copy(
                readAlongClipIndex = (engine.currentClipIndex ?: 0).coerceAtLeast(0),
                readAlongClipCount = engine.clipCount,
            )
        }
        val locator = buildReadAlongLocator(clip) ?: return
        if (bookSource == BookSource.STORYTELLER) recordStorytellerMovement()
        submitReadAloudCheckpoint(token, locator)
        scheduleSync(locator)
        applyReadAlongHighlight(locator, clip)
        val nav = navigator ?: return
        readAlongClipUiJob?.cancel()
        readAlongClipUiJob = viewModelScope.launch {
            if (token != readAloudCheckpointToken) return@launch
            autoNavigateReadAlongClip(clip, nav, locator)
            scheduleReadAlongPagePreflip(clip, nav)
        }
    }

    private fun scheduleReadAlongPagePreflip(clip: SmilClip, nav: EpubNavigatorFragment) {
        readAlongPageFlipJob?.cancel()
        readAlongPageFlipJob = null
        val fragmentId = clip.textFragmentId ?: return
        val engine = mediaOverlayEngine ?: return
        fun canAdvance() = navigator === nav && mediaOverlayEngine === engine &&
            engine.currentClipSnapshot() == clip && _state.value.readAlongPlaying &&
            _state.value.prefs.readAloudAutoTurn && !isTextSelectionActive() && liveReadAlongForeground
        if (!canAdvance()) return
        val scroll = _state.value.prefs.scroll
        readAlongPageFlipJob = viewModelScope.launch {
            var previous = -1.0
            while (canAdvance()) {
                val fraction = if (scroll) {
                    nav.narrationViewport(fragmentId)?.nextFraction()
                } else {
                    readAlongFragmentSplit(fragmentId, nav)
                } ?: break
                if (fraction <= previous + 0.0001) break
                previous = fraction
                delay(engine.currentPageFlipDelayMs(fraction, leadMs = if (scroll) 250L else 1_000L) ?: break)
                if (!canAdvance()) break
                if (scroll) {
                    val viewport = nav.narrationViewport(fragmentId) ?: break
                    if (viewport.sentence.height <= viewport.height || !canAdvance()) break
                    navigateWithAudio { nav.followNarration(viewport.sentence, viewport.height, fraction) }
                } else {
                    navigateWithAudio { nav.goForward(animated = true) }
                }
                delay(if (scroll) 120L else 650L)
            }
        }
    }

    private suspend fun autoNavigateReadAlongClip(
        clip: SmilClip,
        nav: EpubNavigatorFragment,
        locator: Locator,
    ) {
        val prefs = _state.value.prefs
        if (!prefs.readAloudAutoTurn || isTextSelectionActive() || !liveReadAlongForeground) return
        val fragmentId = clip.textFragmentId ?: return
        val currentHref = normalizePublicationHref(nav.currentLocator.value.href.toString())
        val clipHref = normalizePublicationHref(clip.textHref)
        if (clipHref == currentHref) {
            if (prefs.scroll) {
                val viewport = nav.narrationViewport(fragmentId)
                if (viewport != null) {
                    val target = viewport.target(prefs.studio.narrationFollow)
                    if (target.scrollDistance(viewport.height) != 0.0 && !isTextSelectionActive()) {
                        navigateWithAudio { nav.followNarration(target, viewport.height) }
                    }
                    return
                }
            } else if (isReadAlongFragmentVisible(fragmentId, nav)) return
        }
        val destination = locator.overlayTarget(fragmentId) { script ->
            decodeJavaScriptStringResult(nav.evaluateJavascript(script))
        } ?: locator
        if (!isTextSelectionActive()) navigateWithAudio { nav.go(destination) }
    }

    private suspend fun navigateWithAudio(action: suspend () -> Unit) {
        audioIsNavigating = true
        try {
            action()
        } finally {
            readAlongSyncJob?.cancel()
            readAlongSyncJob = viewModelScope.launch {
                delay(800)
                audioIsNavigating = false
            }
        }
    }

    private fun followCurrentReadAlongClip() {
        val clip = mediaOverlayEngine?.currentClipSnapshot() ?: return
        val nav = navigator ?: return
        readAlongClipUiJob?.cancel()
        readAlongClipUiJob = viewModelScope.launch {
            autoNavigateReadAlongClip(clip, nav, buildReadAlongLocator(clip) ?: return@launch)
            scheduleReadAlongPagePreflip(clip, nav)
        }
    }

    private fun isTextSelectionActive(): Boolean =
        textSelectionActive || _state.value.showSelectionPopup || _state.value.showAnnotationDialog

    fun onTextSelectionStarted() {
        textSelectionActive = true
        readAlongPageFlipJob?.cancel()
        readAlongPageFlipJob = null
    }

    private fun buildReadAlongLocator(clip: SmilClip): Locator? {
        val pub = publication ?: return null
        val href = parsePublicationHref(clip.textHref) ?: return null
        val manifestLink = pub.linkWithHref(href)
        val baseLocator = manifestLink
            ?.let(pub::locatorFromLink)
            ?: Locator(
                href = href,
                mediaType = manifestLink?.mediaType ?: MediaType.XHTML,
            )

        val fragmentId = clip.textFragmentId
        val fragments = fragmentId?.let(::listOf) ?: emptyList()
        val totalProgression = mediaOverlayEngine?.readingProgression(clip)
            ?: lastLocator?.locations?.totalProgression
            ?: baseLocator.locations.totalProgression
        return baseLocator.copyWithLocations(
            fragments = fragments,
            progression = clip.resourceProgression ?: baseLocator.locations.progression,
            totalProgression = totalProgression,
        )
    }

    private fun narrationStyle(prefs: ReaderPreferences): NarrationStyle {
        val hex = annotationRenderColorHex(prefs.readAloudHighlightHex, einkManager.einkActive, prefs.theme)
        return NarrationStyle(
            tint = parseHexColor(hex)?.toArgb() ?: 0xFFFFF59D.toInt(),
            strength = prefs.studio.narrationStrength,
            underline = prefs.readAloudHighlightStyle == ReadAloudHighlightStyle.UNDERLINE,
        )
    }

    private fun applyReadAlongHighlight(locator: Locator, clip: SmilClip? = null) {
        val nav = navigator as? DecorableNavigator ?: return
        val p = _state.value.prefs
        if (!p.readAloudHighlight) {
            clearReadAlongHighlight()
            return
        }
        readAlongHighlightJob?.cancel()
        readAlongHighlightJob = viewModelScope.launch {
            val decorations = narrationDecorations(locator, clip, p.studio.narrationHighlight, narrationStyle(p)) { script ->
                decodeJavaScriptStringResult(navigator?.evaluateJavascript(script))
            }
            if (!isActive) return@launch
            nav.applyDecorations(listOf(decorations.passage), READ_ALONG_DECORATION_GROUP)
            if (clip != null && isActive) {
                nav.applyDecorations(listOfNotNull(decorations.word), READ_ALONG_WORD_DECORATION_GROUP)
            }
        }
    }

    private fun narrationKey() = ReaderNarrationKey(bookSource, bookConnectionId, bookId)

    private fun submitCurrentReadAloudCheckpoint() {
        val engine = mediaOverlayEngine ?: return
        val token = readAloudCheckpointToken ?: return
        val clip = engine.currentClipSnapshot() ?: return
        val locator = buildReadAlongLocator(clip) ?: return
        submitReadAloudCheckpoint(token, locator)
    }

    private fun submitReadAloudCheckpoint(token: ReadAloudCheckpointToken, locator: Locator) {
        if (peeking.value || token != readAloudCheckpointToken || _state.value.pendingProgressConflict?.live == true) return
        val engine = mediaOverlayEngine ?: return
        val progress = (locator.locations.totalProgression ?: currentReadingProgress()).toFloat().coerceIn(0f, 1f)
        latestReadAloudLocator = locator
        val audioPositionMs = engine.currentAbsoluteAudioPositionMs()
        if (audioPositionMs != null) narrationStore.recordNarration(narrationKey(), audioPositionMs / 1000.0)
        val currentTimeSec = when {
            bookSource.usesLibraryApi -> -1L
            audioPositionMs != null -> (audioPositionMs / 1000L).coerceAtLeast(0L)
            bookSource == BookSource.STORYTELLER -> -1L
            else -> return
        }
        val raw = locator.toJSONOrNull() ?: return
        val narration = narrationTimeline?.let { (epubPackage, timeline) ->
            val href = locator.href.toString()
            val fragment = locator.locations.fragments.firstOrNull() ?: return@let null
            val section = epubPackage.spineIndex(href) ?: return@let null
            val index = timeline.narrationClipIndex(epubPackage.spine[section].href, fragment) ?: return@let null
            val clip = timeline.clips[index]
            val timing = timeline.clipTimings[index]
            val position = engine.currentAudioFilePositionMs()?.let { ms ->
                val offset = (ms / 1000.0 - clip.clipBegin).coerceIn(0.0, clip.duration.coerceAtLeast(0.0))
                ((timing.spokenStart + offset) * 1000).roundToLong()
            }
            EpubNarrationPosition(section, fragment, position)
        }
        val locatorJson = narration?.let { marker ->
            EpubCfi.jsonObject(raw)?.let { EpubBridgeCheckpointCodec.withNarration(it, marker).toString() }
        } ?: raw
        val json = readerLocatorJson(locatorJson)
        latestReadAloudLocatorJson = json
        readAloudCheckpointRevision += 1L
        readAloudCheckpoints.submit(
            token = token,
            revision = readAloudCheckpointRevision,
            checkpoint = ReadAloudCheckpoint(
                bookId = bookId,
                connectionId = bookConnectionId,
                progress = progress,
                currentTimeSec = currentTimeSec,
                locatorJson = json,
                updatedAtMs = progressObservationTime(),
            ),
        )
    }

    private fun refreshReadAlongHighlight() {
        if (_state.value.liveReadAlongActive) {
            liveReadAlongSentence = null
            liveReadAlongWord = null
            if (!_state.value.prefs.readAloudHighlight) clearReadAlongHighlight()
            else liveReadAlongLocator?.let { applyReadAlongHighlight(it) }
            return
        }
        val engine = mediaOverlayEngine ?: return
        if (!_state.value.readAlongActive) return
        viewModelScope.launch {
            val clip = engine.currentClip() ?: return@launch
            val locator = buildReadAlongLocator(clip) ?: return@launch
            applyReadAlongHighlight(locator, clip)
        }
    }

    private fun clearReadAlongHighlight() {
        readAlongHighlightJob?.cancel()
        liveReadAlongWord = null
        engineNavigator?.applySpeechHighlight(null, _state.value.prefs.readAloudHighlightHex)
        val nav = navigator as? DecorableNavigator ?: return
        viewModelScope.launch {
            nav.applyDecorations(emptyList(), READ_ALONG_DECORATION_GROUP)
            nav.applyDecorations(emptyList(), READ_ALONG_WORD_DECORATION_GROUP)
        }
    }

    private fun handleReadAlongStopped(clearHighlight: Boolean) {
        cancelScheduledProgressPush()
        syncJob = null
        narrationStore.clearNarration(narrationKey())
        readAlongSyncJob?.cancel()
        readAlongStartJob?.cancel()
        readAlongStartJob = null
        readAlongClipUiJob?.cancel()
        readAlongPageFlipJob?.cancel()
        readAlongPageFlipJob = null
        audioIsNavigating = false
        _state.update {
            it.copy(
                readAlongActive = false,
                readAlongPlaying = false,
                readAlongPreparing = false,
                readAlongClipIndex = 0,
                readAlongClipCount = 0,
            )
        }
        if (clearHighlight) {
            clearReadAlongHighlight()
        }
    }

    private fun presyncReadAlongToReadingPosition(nav: EpubNavigatorFragment, locator: Locator) {
        val engine = mediaOverlayEngine ?: return
        readAlongSyncJob?.cancel()
        readAlongSyncJob = viewModelScope.launch {
            val targetHref = locator.href.toString()
            val targetProgression = locator.locations.progression ?: locator.locations.totalProgression
            val visibleClip = firstVisibleReadAlongClip(nav, targetHref, targetProgression)
                ?: engine.firstClipForHref(targetHref, targetProgression)
            visibleClip?.let {
                engine.syncToLocation(
                    textHref = it.textHref,
                    fragmentId = it.textFragmentId,
                    resourceProgression = it.resourceProgression,
                )
            }
        }
    }

    private fun syncReadAlongToVisiblePage(nav: EpubNavigatorFragment, locator: Locator) {
        val engine = mediaOverlayEngine ?: return
        readAlongSyncJob?.cancel()
        readAlongSyncJob = viewModelScope.launch {
            delay(300)
            if (!_state.value.prefs.readAloudSkipOnPageTurn) return@launch
            val currentClip = engine.currentClip()
            val fragId = currentClip?.textFragmentId
            if (currentClip != null && fragId != null &&
                normalizePublicationHref(currentClip.textHref) == normalizePublicationHref(nav.currentLocator.value.href.toString()) &&
                isReadAlongFragmentVisible(fragId, nav)
            ) {
                return@launch
            }

            val targetHref = locator.href.toString()
            val targetProgression = locator.locations.progression ?: locator.locations.totalProgression
            val visibleClip = firstVisibleReadAlongClip(nav, targetHref, targetProgression)
                ?: engine.firstClipForHref(targetHref, targetProgression)
                ?: return@launch

            engine.play(
                textHref = visibleClip.textHref,
                fragmentId = visibleClip.textFragmentId,
                resourceProgression = visibleClip.resourceProgression,
            )
        }
    }

    private fun storytellerOffsetInClip(checkpoint: EpubBridgeCheckpoint, start: Double, end: Double): Long? {
        val time = checkpoint.narration?.audioTimeMs ?: checkpoint.nativeReadiumLocatorJson?.let { raw ->
            val seconds = runCatching { org.json.JSONObject(raw).optJSONObject("locations")?.optDouble("enveSpokenTime") }
                .getOrNull()?.takeIf { it.isFinite() && it >= 0.0 } ?: return null
            (seconds * 1000).roundToLong()
        } ?: return null
        val begin = (start * 1000).roundToLong()
        return (time - begin).takeIf { time in begin until (end * 1000).roundToLong() }
    }

    private fun narratedFragmentId(checkpoint: EpubBridgeCheckpoint): String? =
        checkpoint.cssSelector
            ?.takeIf { it.length > 1 && it.startsWith("#") && it.drop(1).none { c -> c in " >.:[" } }
            ?.drop(1)
            ?: checkpoint.nativeReadiumLocatorJson
                ?.let { runCatching { Locator.fromJSON(org.json.JSONObject(it)) }.getOrNull() }
                ?.locations
                ?.fragments
                ?.firstOrNull { it.isNotBlank() && !it.startsWith("epubcfi(") && '=' !in it }

    private suspend fun restoredVisibleReadAlongClip(
        nav: EpubNavigatorFragment,
        fragmentId: String?,
        preferredHref: String,
    ): SmilClip? {
        if (fragmentId == null || !isReadAlongFragmentVisible(fragmentId, nav)) return null
        return mediaOverlayEngine?.bestClipForFragment(fragmentId, preferredHref)
    }

    private suspend fun firstVisibleReadAlongClip(
        nav: EpubNavigatorFragment,
        preferredHref: String,
        resourceProgression: Double?,
    ): SmilClip? {
        val engine = mediaOverlayEngine ?: return null
        for (fullyVisible in listOf(true, false)) {
            val visibleIds = visibleReadAlongFragmentIds(nav, fullyVisible) ?: continue
            engine.firstVisibleClip(visibleIds, preferredHref)?.let { return it }
        }
        return engine.firstClipForHref(preferredHref, resourceProgression)
    }

    private suspend fun visibleReadAlongFragmentIds(nav: EpubNavigatorFragment, fullyVisible: Boolean): List<String>? {
        val script = """
            (function() {
                const fullyVisible = $fullyVisible;
                const elements = Array.from(document.querySelectorAll('[id]'));
                return elements.filter((el) => {
                    const rect = el.getBoundingClientRect();
                    if (rect.width <= 0 && rect.height <= 0) return false;
                    if (fullyVisible) {
                        return rect.top >= 0 && rect.bottom <= window.innerHeight && rect.left >= 0 && rect.right <= window.innerWidth;
                    }
                    return rect.bottom > 0 && rect.top < window.innerHeight && rect.right > 0 && rect.left < window.innerWidth;
                }).sort((a, b) => {
                    const ar = a.getBoundingClientRect();
                    const br = b.getBoundingClientRect();
                    if (Math.abs(ar.top - br.top) > 1) return ar.top - br.top;
                    return ar.left - br.left;
                }).map((el) => el.id).slice(0, 64);
            })();
        """.trimIndent()

        val result = nav.evaluateJavascript(script) ?: return null
        val json = runCatching { org.json.JSONArray(result) }.getOrNull() ?: return null
        return (0 until json.length()).map(json::optString).filter { it.isNotBlank() }.ifEmpty { null }
    }

    private suspend fun isReadAlongFragmentVisible(fragmentId: String, nav: EpubNavigatorFragment): Boolean {
        val script = """
            (function() {
                const el = ${narrationTargetScript(fragmentId)};
                if (!el) return false;
                const rect = el.getBoundingClientRect();
                return rect.bottom > 0 && rect.top < window.innerHeight && rect.right > 0 && rect.left < window.innerWidth && (rect.width > 0 || rect.height > 0);
            })();
        """.trimIndent()
        return nav.evaluateJavascript(script)?.toBooleanStrictOrNull() ?: false
    }

    private suspend fun readAlongFragmentSplit(
        fragmentId: String,
        nav: EpubNavigatorFragment,
    ): Double? {
        val script = """
            (function() {
                const el = ${narrationTargetScript(fragmentId)};
                if (!el) return null;
                const writingMode = window.getComputedStyle(document.body).writingMode || '';
                if (writingMode.startsWith('vertical')) return null;
                const rects = Array.from(el.getClientRects()).filter((r) => r.width > 0 && r.height > 0);
                if (!rects.length) return null;
                const viewport = { left: 0, right: window.innerWidth, top: 0, bottom: window.innerHeight };
                const rtl = window.getComputedStyle(document.documentElement).direction === 'rtl';
                let totalArea = 0;
                let visibleArea = 0;
                let forwardArea = 0;
                for (const rect of rects) {
                    const area = rect.width * rect.height;
                    totalArea += area;
                    const overlapWidth = Math.max(0, Math.min(rect.right, viewport.right) - Math.max(rect.left, viewport.left));
                    const overlapHeight = Math.max(0, Math.min(rect.bottom, viewport.bottom) - Math.max(rect.top, viewport.top));
                    visibleArea += overlapWidth * overlapHeight;
                    if (overlapHeight <= 0) continue;
                    const forwardWidth = rtl
                        ? Math.max(0, Math.min(rect.width, viewport.left - rect.left))
                        : Math.max(0, Math.min(rect.width, rect.right - viewport.right));
                    forwardArea += forwardWidth * overlapHeight;
                }
                if (!totalArea || !visibleArea) return null;
                const visibleRatio = visibleArea / totalArea;
                if (visibleRatio >= 0.98) return null;
                const forwardRatio = forwardArea / totalArea;
                if (forwardRatio < 0.02) return null;
                return JSON.stringify({ fraction:1 - forwardRatio });
            })();
        """.trimIndent()
        val decoded = decodeJavaScriptStringResult(nav.evaluateJavascript(script)) ?: return null
        val json = runCatching { org.json.JSONObject(decoded) }.getOrNull() ?: return null
        return json.optDouble("fraction").takeIf { it.isFinite() && it in 0.0..1.0 }
    }

    private fun decodeJavaScriptStringResult(result: String?): String? {
        if (result.isNullOrBlank() || result == "null") return null
        return runCatching {
            org.json.JSONArray("[$result]").optString(0)
        }.getOrNull()?.takeIf { it.isNotBlank() }
    }

    private fun invalidateReadiumLayoutAnchor() {
        readiumUserNavigationGeneration++
        heldReadingPosition.invalidate()
        readiumLayoutGeneration++
        readiumLayouts.clear()
        viewportAnchor = null
        viewportReanchorJob?.cancel()
    }

    internal fun beginReadiumLayout(): Long {
        val generation = ++readiumLayoutGeneration
        if (!_state.value.readAlongActive) readiumLayouts.add(generation)
        heldReadingPosition.invalidate()
        readingSpeedTracker.pause()
        return generation
    }

    internal fun endReadiumLayout(generation: Long) {
        readiumLayouts.remove(generation)
    }

    fun preserveReadiumPositionAcross(viewportChange: () -> Unit) {
        val nav = navigator
        if (nav == null || engineNavigator != null || (!readiumRestoreConfirmed && epubCheckpointLease != null) ||
            (_state.value.liveReadAlongActive && _state.value.liveReadAlongFollowing)) {
            viewportChange()
            return
        }
        viewportReanchorJob?.cancel()
        val navigationGeneration = readiumUserNavigationGeneration
        val layoutGeneration = beginReadiumLayout()
        viewportReanchorJob = viewModelScope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                val narration = narrationViewportAnchor()
                val reused = viewportAnchor?.takeIf { it.page == null || it.page == nav.currentLocator.value.pageKey() }
                val anchor = narration ?: reused?.locator ?: heldReadingPosition.locator() ?: firstVisibleTextLocator(nav)
                if (anchor == null) {
                    viewportAnchor = null
                    viewportChange()
                    return@launch
                }
                viewportAnchor = ViewportAnchor(anchor, page = null)
                viewportChange()
                delay(VIEWPORT_SETTLE_MS)
                if (navigationGeneration != readiumUserNavigationGeneration ||
                    normalizePublicationHref(nav.currentLocator.value.href.toString()) != normalizePublicationHref(anchor.href.toString())
                ) {
                    viewportAnchor = null
                    return@launch
                }
                nav.go(anchor, animated = false)
                delay(VIEWPORT_SETTLE_MS)
                viewportAnchor = ViewportAnchor(anchor, page = nav.currentLocator.value.pageKey())
            } finally {
                endReadiumLayout(layoutGeneration)
            }
        }
    }

    private fun narrationViewportAnchor(): Locator? {
        if (!_state.value.readAlongPlaying || !_state.value.prefs.readAloudAutoTurn) return null
        return mediaOverlayEngine?.currentClipSnapshot()?.let(::buildReadAlongLocator)
    }

    private fun Locator.pageKey(): String = "$href|${locations.progression}"

    private suspend fun firstVisibleTextLocator(nav: EpubNavigatorFragment): Locator? {
        val current = nav.currentLocator.value
        val expectedPath = org.json.JSONObject.quote(current.href.toString())
        val script = """
            (function() {
                if (!decodeURIComponent(window.location.pathname).endsWith(decodeURIComponent($expectedPath))) return null;
                const visible = (r) => r.width > 0 && r.height > 0 && r.right > 0 && r.left < window.innerWidth && r.bottom > 0 && r.top < window.innerHeight;
                const selectorFor = (element) => {
                    const path = [];
                    for (let el = element; el && el !== document.body; el = el.parentElement) {
                        if (el.id) {
                            path.unshift('#' + CSS.escape(el.id));
                            return path.join(' > ');
                        }
                        path.unshift(el.localName + ':nth-child(' + (Array.prototype.indexOf.call(el.parentElement.children, el) + 1) + ')');
                    }
                    path.unshift('body');
                    return path.join(' > ');
                };
                const textAround = (node, start, end) => {
                    const before = document.createRange();
                    before.setStart(document.body, 0);
                    before.setEnd(node, start);
                    const after = document.createRange();
                    after.setStart(node, end);
                    after.setEnd(document.body, document.body.childNodes.length);
                    return { before: before.toString().slice(-64), after: after.toString().slice(0, 64) };
                };
                const walker = document.createTreeWalker(document.body, NodeFilter.SHOW_TEXT);
                const range = document.createRange();
                for (let node = walker.nextNode(); node; node = walker.nextNode()) {
                    const text = node.textContent;
                    if (!text.trim()) continue;
                    range.selectNodeContents(node);
                    if (!Array.from(range.getClientRects()).some(visible)) continue;
                    for (let i = 0; i < text.length; i++) {
                        if (!text[i].trim()) continue;
                        range.setStart(node, i);
                        range.setEnd(node, i + 1);
                        if (Array.from(range.getClientRects()).some(visible)) {
                            const end = Math.min(text.length, i + 64);
                            if (!/[\p{L}\p{N}]/u.test(text.slice(i, end))) break;
                            const context = textAround(node, i, end);
                            return {
                                selector: selectorFor(node.parentElement),
                                before: context.before,
                                highlight: text.slice(i, end),
                                after: context.after,
                            };
                        }
                    }
                }
                return null;
            })();
        """.trimIndent()
        val json = nav.evaluateJavascript(script)
            ?.let { runCatching { org.json.JSONObject(it) }.getOrNull() }
            ?: return null
        val selector = json.optString("selector").ifEmpty { null }
        return current.copy(
            locations = current.locations.copy(
                otherLocations = current.locations.otherLocations - "cssSelector" +
                    listOfNotNull(selector?.let { "cssSelector" to it }),
            ),
            text = Locator.Text(
                before = json.optString("before").ifEmpty { null },
                highlight = json.optString("highlight"),
                after = json.optString("after").ifEmpty { null },
            ),
        )
    }

    suspend fun readiumReadingAnchor(requireVisibleText: Boolean = false): Locator? {
        val nav = navigator ?: return null
        return firstVisibleTextLocator(nav) ?: nav.currentLocator.value.takeUnless { requireVisibleText }
    }

    fun noteInternalLinkJump(returnLocator: Locator) {
        recordPlace(null, leaving = returnLocator, offerUndo = false)
        _state.update { it.copy(linkReturnLocator = returnLocator) }
    }

    fun showRecentPlaces(show: Boolean) {
        recentPlaces.showSheet(show)
        if (show) _state.update { it.copy(showMoreMenu = false) }
    }

    fun goToRecentPlace(place: ReaderPlace) {
        recentPlaces.showSheet(false)
        recentPlaces.dismissUndo()
        engineNavigator?.let { engine ->
            val target = place.locator() ?: return postTransientMessage("Couldn’t find this place in the current edition.")
            engine.currentLocator?.let { recordPlace(place.progression, it, offerUndo = false) }
            readingSpeedTracker.pause()
            engine.goToLocator(target)
            return
        }
        val nav = navigator ?: return
        val generation = heldReadingPosition.generation
        viewModelScope.launch {
            val recovery = markRecovery
            val target = if (recovery == null) place.locator() else recovery.resolve(place.locatorJson)
            if (navigator !== nav || generation != heldReadingPosition.generation) return@launch
            if (target == null) {
                postTransientMessage("Couldn’t find this place in the current edition.")
                return@launch
            }
            rememberPlace(target.locations.totalProgression ?: place.progression, offerUndo = false)
            readingSpeedTracker.pause()
            beginReadiumUserNavigation()
            if (!nav.go(target, animated = false)) readiumUserInteractionPending = false
        }
    }

    fun undoJump() {
        recentPlaces.consumeUndo()?.let(::goToRecentPlace)
    }

    fun dismissJumpUndo() = recentPlaces.dismissUndo()

    private suspend fun rememberPlace(destination: Double?, offerUndo: Boolean = true) {
        if (peeking.value || !openRestoreSettled) return
        engineNavigator?.currentLocator?.let {
            recordPlace(destination, it, offerUndo)
            return
        }
        val nav = navigator ?: return
        val leaving = nav.currentLocator.value
        val origin = if (markRecovery != null && leaving.text.highlight.isNullOrBlank()) {
            heldReadingPosition.locator()?.takeIf { it.href.isEquivalent(leaving.href) && !it.text.highlight.isNullOrBlank() }
                ?: firstVisibleTextLocator(nav) ?: leaving
        } else leaving
        if (navigator === nav && nav.currentLocator.value == leaving) recordPlace(destination, origin, offerUndo)
    }

    private fun recordPlace(destination: Double?, leaving: Locator, offerUndo: Boolean = true) {
        if (peeking.value || !openRestoreSettled) return
        recentPlaces.remember(
            leaving = markRecovery?.stamp(leaving) ?: leaving,
            progression = leaving.locations.totalProgression ?: currentReadingProgress(),
            label = _state.value.currentSection,
            destination = destination,
            offerUndo = offerUndo,
        )
    }

    fun returnFromInternalLink() {
        val locator = _state.value.linkReturnLocator ?: return
        _state.update { it.copy(linkReturnLocator = null) }
        engineNavigator?.let {
            it.goToLocator(locator)
            return
        }
        val nav = navigator ?: return
        viewModelScope.launch {
            beginReadiumUserNavigation()
            if (!nav.go(locator, animated = false)) {
                readiumUserInteractionPending = false
                return@launch
            }
            delay(VIEWPORT_SETTLE_MS)
            if (normalizePublicationHref(nav.currentLocator.value.href.toString()) == normalizePublicationHref(locator.href.toString())) {
                nav.go(locator, animated = false)
            }
        }
    }

    fun dismissInternalLinkReturn() {
        _state.update { it.copy(linkReturnLocator = null) }
    }

    private suspend fun beginReadiumUserNavigation() {
        if (_state.value.liveReadAlongActive) {
            _state.update { it.copy(liveReadAlongFollowing = false) }
            while (audioIsNavigating) delay(16)
        }
        noteReadiumUserInteraction()
    }

    fun noteReadiumUserInteraction() {
        if (navigator != null && engineNavigator == null) {
            readiumUserInteractionPending = true
            readerMovedSinceOpen = true
        }
    }

    var storytellerActivityAt = 0L
        private set

    private fun recordStorytellerMovement() {
        storytellerStart = null
        storytellerActivityAt = System.currentTimeMillis()
    }

    private fun progressObservationTime(): Long =
        if (bookSource == BookSource.STORYTELLER && storytellerActivityAt > 0L) storytellerActivityAt
        else System.currentTimeMillis()

    fun storytellerLocator(): Locator? =
        latestReadAloudLocator?.takeIf { _state.value.readAlongActive } ?: navigator?.currentLocator?.value

    suspend fun fetchStorytellerPosition(book: Book): SyncSnapshot? {
        if (progressPushesHeld || peeking.value || book.source != BookSource.STORYTELLER ||
            book.id != bookId || book.connectionId != bookConnectionId
        ) return null
        return runSuspendCatching { aggregatorRepository.fetchEbookProgress(book).getOrThrow() }.getOrNull()
    }

    suspend fun chooseStorytellerPosition(prompt: ProgressConflictPrompt, remote: SyncSnapshot, target: Locator): Boolean {
        val nav = navigator ?: return false
        if (peeking.value || progressPushesHeld || _state.value.pendingProgressConflict != null) return false
        val playing = _state.value.readAlongPlaying
        if (playing) mediaOverlayEngine?.pause()
        cancelScheduledProgressPush()
        val choice = awaitProgressConflictChoice(prompt)
        if (progressPushesHeld || peeking.value || nav !== navigator) return false
        when (choice) {
            ProgressConflictChoice.LATER -> return true
            ProgressConflictChoice.LOCAL -> {
                storytellerActivityAt = System.currentTimeMillis()
                if (_state.value.readAlongActive) submitCurrentReadAloudCheckpoint()
                runProgressPush {
                    val capture = if (_state.value.readAlongActive) null else captureReadiumCheckpoint(nav)
                    if (capture != null) {
                        persistReadiumCheckpoint(capture.locator, capture.checkpoint, heldReadingPosition.generation, explicitChoice = true)
                    } else {
                        pushProgress(nav.currentLocator.value, explicitChoice = true)
                    }
                    ebookProgressSync.flush()
                }
                if (playing && _state.value.readAlongActive) mediaOverlayEngine?.resume()
            }
            ProgressConflictChoice.REMOTE -> {
                val observedAt = remote.updatedAt ?: return false
                val lease = epubCheckpointLease ?: return false
                val checkpoint = lateRemoteCheckpoint(remote.copy(locatorJson = target.toJSON().toString())) ?: return false
                val origin = nav.currentLocator.value
                if (_state.value.readAlongActive) {
                    mediaOverlayEngine?.stop(clearPlaybackQueue = true)
                    handleReadAlongStopped(clearHighlight = true)
                    latestReadAloudLocator = null
                    latestReadAloudLocatorJson = null
                }
                readiumCaptureJob?.cancel()
                readiumRestoreJob?.cancel()
                readiumUserInteractionPending = false
                if (!nav.go(target, animated = false)) return false
                recordPlace(target.locations.totalProgression, leaving = origin)
                heldReadingPosition.invalidate()
                readerMovedSinceOpen = true
                readiumCheckpointDirty = false
                val saved = epubBridgeCheckpoints.commit(lease, checkpoint.copy(
                    revision = latestEpubCheckpoint?.revision ?: lease.checkpoint?.revision ?: 0L,
                )) ?: return false
                latestEpubCheckpoint = saved
                readiumCheckpointFingerprint = checkpointFingerprint(saved)
                storytellerStart = saved
                restoredReadAloudFragment = narratedFragmentId(saved)
                restoredReadAloudFragmentAtMs = android.os.SystemClock.elapsedRealtime()
                lastPushedPct = remote.percentage
                lastPushedLocatorJson = EpubBridgeCheckpointCodec.encode(saved)
                db?.bookCacheDao()?.updateUnifiedProgress(
                    bookId, bookConnectionId, remote.percentage, remote.positionMs?.div(1000) ?: -1L,
                    lastPushedLocatorJson, observedAt,
                )
                readiumRestoreJob = viewModelScope.launch { confirmReadiumRestore(nav) }
            }
        }
        return true
    }

    fun lateRemoteCheckpoint(snapshot: SyncSnapshot): EpubBridgeCheckpoint? {
        val lease = epubCheckpointLease ?: return null
        return checkpointFromProviderSnapshot(
            locator = snapshot.locatorJson,
            epubCfi = snapshot.epubCfi,
            href = snapshot.href,
            progression = snapshot.percentage,
            publicationSha256 = lease.publicationSha256,
            providerFileId = lease.providerFileId,
            writerEpoch = lease.writerEpoch,
            observedAt = snapshot.updatedAt ?: 0L,
            engine = engineNavigator?.kind ?: ReaderEngineKind.READIUM,
        )
    }

    fun goToLateFoliateCheckpoint(checkpoint: EpubBridgeCheckpoint): Boolean {
        val nav = engineNavigator ?: return false
        checkpoint.epubCfi?.let {
            nav.goToCfi(it)
            return true
        }
        EpubBridgeCheckpointCodec.toReadiumLocatorJson(checkpoint)
            ?.let { runCatching { Locator.fromJSON(org.json.JSONObject(it)) }.getOrNull() }
            ?.let {
                nav.goToLocator(it)
                return true
            }
        val progression = checkpoint.totalProgression ?: return false
        nav.goToProgress(progression.toFloat())
        return true
    }

    fun goToLateReadiumLocator(locator: Locator, checkpoint: EpubBridgeCheckpoint): Boolean {
        if (readerMovedSinceOpen || _state.value.readAlongActive || navigator?.go(locator) != true) return false
        storytellerStart = checkpoint.takeIf { bookSource == BookSource.STORYTELLER }
        restoredNarration = checkpoint.narration
        return true
    }

    fun setReadiumScrollActive(active: Boolean) {
        if (!active) {
            readiumScrollCaptureJob?.cancel()
            readiumScrollCaptureJob = null
            return
        }
        if (readiumScrollCaptureJob?.isActive == true || !_state.value.prefs.scroll ||
            _state.value.readAlongActive || readiumLayoutInProgress) return
        val nav = navigator ?: return
        if (_state.value.liveReadAlongActive) _state.update { it.copy(liveReadAlongFollowing = false) }
        readiumScrollCaptureJob = viewModelScope.launch {
            while (navigator === nav && readingSession.isRunning && !readiumLayoutInProgress) {
                captureHeldReadingPosition(nav, nav.currentLocator.value, heldReadingPosition.generation, userMoved = true)
                delay(120)
            }
        }
    }

    fun finishReadiumScroll() {
        setReadiumScrollActive(false)
        if (!_state.value.prefs.scroll || _state.value.readAlongActive || readiumLayoutInProgress) return
        val nav = navigator ?: return
        val generation = heldReadingPosition.generation
        readiumCaptureJob?.cancel()
        readiumScrollEndCaptureJob?.cancel()
        val finalCapture = applicationScope.launch(Dispatchers.Main.immediate, start = CoroutineStart.UNDISPATCHED) {
            kotlinx.coroutines.withTimeoutOrNull(FINAL_READING_CAPTURE_TIMEOUT_MS) {
                captureHeldReadingPosition(nav, nav.currentLocator.value, generation, userMoved = true)
            }
        }
        readiumCaptureJob = finalCapture
        readiumScrollEndCaptureJob = finalCapture
    }

    private suspend fun captureHeldReadingPosition(
        nav: EpubNavigatorFragment,
        locator: Locator,
        generation: Long,
        userMoved: Boolean,
    ) {
        val capture = captureReadiumCheckpoint(nav, locator) ?: return
        if (navigator !== nav || readiumLayoutInProgress || !heldReadingPosition.hold(capture, generation)) return
        if (userMoved && checkpointFingerprint(capture.checkpoint) != readiumCheckpointFingerprint) {
            if (bookSource == BookSource.STORYTELLER) recordStorytellerMovement()
            readiumRestoreJob?.cancel()
            readiumRestoreConfirmed = true
            readiumCheckpointDirty = true
            scheduleReadiumCheckpointSync(nav)
        }
    }

    fun foliatePreferences(prefs: ReaderPreferences = _state.value.prefs): ReaderPreferences =
        prefs.copy(animatedPageTurns = prefs.animatedPageTurns && !einkSingleColumnActive)

    private val readiumTurnsAnimated: Boolean
        get() = _state.value.prefs.animatedPageTurns && !einkSingleColumnActive

    internal val bilingualSourceLanguage: String?
        get() = engineNavigator?.language ?: (publication ?: ttsPublication)?.metadata?.languages?.firstOrNull()

    internal suspend fun bilingualPage(forward: Boolean? = null): BilingualPage? {
        val engine = engineNavigator
        val nav = navigator
        fun location() = engine?.currentLocator ?: nav?.currentLocator?.value
        suspend fun read(): String? {
            if (engine != null) return engine.currentPageText()
            val result = nav?.evaluateJavascript(ReadiumPassage.script) ?: return null
            return if (result == "\"\"") "" else decodeJavaScriptStringResult(result)
        }
        val before = location()
        val original = read()
        if (forward == null) return original?.let { BilingualPage.from(it, bilingualSourceLanguage) }
        if (forward) pageForward() else pageBackward()
        var last: String? = null
        repeat(28) { attempt ->
            delay(90)
            if (engine !== engineNavigator || nav !== navigator) return null
            val text = read() ?: return@repeat
            if (text == last && (text != original || attempt >= 6 && before != location())) {
                return BilingualPage.from(text, bilingualSourceLanguage)
            }
            last = text
        }
        return null
    }

    fun pageForward() {
        engineNavigator?.let {
            it.goForward()
            return
        }
        viewModelScope.launch {
            navigator?.let {
                beginReadiumUserNavigation()
                if (_state.value.prefs.scroll) {
                    if (!scrollReadiumPage(it, forward = true)) readiumUserInteractionPending = false
                } else if (!it.goForward(animated = readiumTurnsAnimated)) {
                    readiumUserInteractionPending = false
                }
            }
        }
    }

    fun pageBackward() {
        engineNavigator?.let {
            it.goBackward()
            return
        }
        viewModelScope.launch {
            navigator?.let {
                beginReadiumUserNavigation()
                if (_state.value.prefs.scroll) {
                    if (!scrollReadiumPage(it, forward = false)) readiumUserInteractionPending = false
                } else if (!it.goBackward(animated = readiumTurnsAnimated)) {
                    readiumUserInteractionPending = false
                }
            }
        }
    }

    private suspend fun scrollReadiumPage(nav: EpubNavigatorFragment, forward: Boolean): Boolean =
        nav.evaluateJavascript("""
            (function() {
                const before = window.scrollY;
                window.scrollBy({ top: ${if (forward) 1 else -1} * window.innerHeight * 0.9, behavior: 'auto' });
                return window.scrollY !== before;
            })();
        """.trimIndent()) == "true"

    fun seekToProgress(fraction: Float, animate: Boolean = false) {
        readingSpeedTracker.pause()
        val f = fraction.coerceIn(0f, 1f)
        engineNavigator?.let {
            it.currentLocator?.let { leaving -> recordPlace(f.toDouble(), leaving) }
            it.goToProgress(f)
            return
        }
        viewModelScope.launch {
            rememberPlace(f.toDouble())
            if (positions.isNotEmpty()) {
                val idx = (f * positions.size).toInt().coerceIn(0, positions.size - 1)
                navigator?.let {
                    beginReadiumUserNavigation()
                    if (!landAt(it, idx, animate)) readiumUserInteractionPending = false
                }
            } else {
                val pub = publication ?: return@launch
                val order = pub.readingOrder
                if (order.isEmpty()) return@launch
                val linkIdx = (f * order.size).toInt().coerceIn(0, order.size - 1)
                navigator?.let {
                    beginReadiumUserNavigation()
                    if (!it.go(order[linkIdx])) readiumUserInteractionPending = false
                }
            }
        }
    }

    private suspend fun landAt(nav: EpubNavigatorFragment, index: Int, animate: Boolean): Boolean {
        val target = positions[index]
        if (!animate) return nav.go(target)
        if (_state.value.prefs.scroll) return glideTo(nav, target) || nav.go(target)
        val from = lastLocator?.locations?.totalProgression?.let { (it * positions.size).toInt() }
        return nav.go(target, animated = from != null && abs(index - from) <= 1)
    }

    private suspend fun glideTo(nav: EpubNavigatorFragment, target: Locator): Boolean {
        val progression = target.locations.progression ?: return false
        val here = normalizePublicationHref(nav.currentLocator.value.href.toString())
        if (here == null || here != normalizePublicationHref(target.href.toString())) return false
        return nav.evaluateJavascript("""
            (function() {
                const page = document.scrollingElement;
                window.scrollTo({ top: page.scrollHeight * $progression, behavior: 'smooth' });
                return true;
            })();
        """.trimIndent()) == "true"
    }

    suspend fun stripExcerpt(fraction: Float): String? {
        val pub = readerDocument() ?: return null
        if (engineNavigator != null && positions.isEmpty()) {
            val available = withContext(Dispatchers.IO) { pub.positionsByReadingOrder().flatten() }
            if (ttsPublication !== pub || engineNavigator == null) return null
            positions = available
        }
        val index = (fraction.coerceIn(0f, 1f) * positions.size).toInt().coerceAtMost(positions.lastIndex)
        val target = positions.getOrNull(index) ?: return null
        val link = pub.linkWithHref(target.href) ?: return null
        return stripExcerpts.excerpt(pub, target.href.toString(), target.locations.progression ?: 0.0) {
            readResourceText(pub, link)
        }
    }

    fun clearSelection() {
        engineNavigator?.clearSelection()
        navigator?.clearSelection()
        clearSelectionState()
    }

    private fun clearSelectionState() {
        val resumeFollowing = isTextSelectionActive() && _state.value.readAlongPlaying
        textSelectionActive = false
        _state.update {
            it.copy(
                pendingSelection = null,
                selectionText = "",
                showSelectionPopup = false,
            )
        }
        if (resumeFollowing) followCurrentReadAlongClip()
    }

    private suspend fun libraryAnnotationAnchors(locator: Locator): LocatorAnchors {
        val anchors = LocatorAnchors.fromReadium(locator)
        if (bookSource != BookSource.ENVE_LIBRARY) return anchors
        if (anchors.cfi?.let { EpubBridgeCheckpointCodec.isFullEpubCfi("epubcfi($it)") } == true) return anchors
        val file = publicationFile ?: return anchors
        val json = locator.toJSON().toString()
        val cfi = withContext(Dispatchers.IO) {
            try { EpubCfi.providerCfi(json, file) } catch (_: IOException) { null }
        }
        return anchors.copy(cfi = cfi?.removePrefix("epubcfi(")?.removeSuffix(")"))
    }

    internal fun voiceNoteLocator(json: String?): String? {
        val recovery = markRecovery ?: return json
        val locator = json?.let { runCatching { Locator.fromJSON(org.json.JSONObject(it)) }.getOrNull() } ?: return json
        return recovery.stamp(locator).toJSON().toString()
    }

    private suspend fun markLocator(original: Locator): Locator {
        val recovery = markRecovery ?: return original
        val nav = navigator
        val visible = if (nav != null && original.text.highlight.isNullOrBlank() && original == nav.currentLocator.value) {
            firstVisibleTextLocator(nav)?.takeIf { navigator === nav && nav.currentLocator.value == original }
        } else null
        return recovery.stamp(visible ?: original)
    }

    fun addAnnotation(
        locator: Locator,
        style: AnnotationStyle,
        colorHex: String,
        note: String,
        selectedText: String,
    ) {
        viewModelScope.launch {
            val saved = markLocator(locator)
            val kind = if (selectedText.isBlank() && note.isNotBlank()) AnnotationKind.NOTE
                       else AnnotationKind.HIGHLIGHT
            annotationRepo.create(
                bookId = bookId,
                connectionId = bookConnectionId,
                kind = kind,
                media = AnnotationMedia.EPUB,
                style = style,
                colorHex = colorHex,
                locatorJson = saved.toJSON().toString(),
                selectedText = selectedText,
                note = note,
                chapterId = state.value.currentSection.takeIf { it.isNotBlank() },
                anchors = libraryAnnotationAnchors(saved),
                providerSource = bookSource.name.lowercase(),
            )
            clearSelection()
        }
    }

    fun define() {
        val locator = state.value.pendingSelection ?: return
        val term = state.value.selectionText.trim()
        if (term.isBlank()) return
        explainJob?.cancel()
        val request = ReaderDefinition(
            id = ++definitionRequest,
            language = bilingualSourceLanguage,
            sentence = com.enve.core.data.vocab.SentenceExtractor.enclosingSentence(
                locator.text.before.orEmpty(), term, locator.text.after.orEmpty(),
            ),
            term = term,
            locator = locator,
            chapterTitle = state.value.currentSection.takeIf { it.isNotBlank() },
        )
        clearSelection()
        _state.update { it.copy(definition = request) }
        viewModelScope.launch {
            val entryId = if (prefs.vocabAutoLogLookups.first()) {
                try {
                    saveVocab(request)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    updateDefinitionState(request.id) { it.copy(saveError = true) }
                    null
                }
            } else null
            val text = try {
                if (prefs.vocabOfflineOnly.first()) definitionLookup.offlineDefinition(term)
                else definitionLookup.readerDefinition(term, request.language)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
            if (entryId != null && !text.isNullOrBlank()) vocabRepo.updateDefinition(entryId, text, onlyIfMissing = true)
            val likelyMeaning = withContext(Dispatchers.Default) {
                com.enve.app.data.vocab.ContextualDefinition.suggest(term, request.sentence, text)
            }
            updateDefinitionState(request.id) { it.copy(text = text, likelyMeaning = likelyMeaning, loading = false) }
        }
    }

    fun saveDefinedWord() = persistDefinition(null)

    fun keepDefinition(gloss: String) = persistDefinition(gloss)

    private fun persistDefinition(gloss: String?) {
        val definition = state.value.definition ?: return
        if (definition.saving || definition.loading || (definition.savedEntryId != null && gloss == null)) return
        updateDefinitionState(definition.id) { it.copy(saving = true, saveError = false) }
        viewModelScope.launch {
            try {
                val entryId = definition.savedEntryId
                val stored = if (entryId == null) {
                    saveVocab(definition, snapshot = gloss ?: definition.text)
                    true
                } else {
                    vocabRepo.updateDefinition(entryId, gloss)
                }
                updateDefinitionState(definition.id) {
                    it.copy(keptDefinition = if (stored) gloss else it.keptDefinition, saveError = !stored)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                updateDefinitionState(definition.id) { it.copy(saveError = true) }
            } finally {
                updateDefinitionState(definition.id) { it.copy(saving = false) }
            }
        }
    }

    fun explainInContext() {
        val definition = state.value.definition ?: return
        if (!definition.hasContextSentence || definition.explaining) return
        explainJob?.cancel()
        explainJob = viewModelScope.launch {
            updateDefinitionState(definition.id) { it.copy(explaining = true, explainError = null) }
            try {
                val explanation = vocabExplanations.explain(
                    term = definition.term,
                    sentence = definition.sentence,
                    allowRemote = !prefs.vocabOfflineOnly.first(),
                    requestRemoteConsent = { endpoint -> requestExplainConsent(definition.id, endpoint) },
                )
                updateDefinitionState(definition.id) {
                    it.copy(explaining = false, explanation = explanation.text, explanationEngine = explanation.engineTitle)
                }
            } catch (e: CancellationException) {
                updateDefinitionState(definition.id) { it.copy(explaining = false) }
                throw e
            } catch (_: com.enve.app.data.librarian.LibrarianRemoteConsentDeclined) {
                updateDefinitionState(definition.id) { it.copy(explaining = false) }
            } catch (e: Exception) {
                updateDefinitionState(definition.id) {
                    it.copy(explaining = false, explainError = e.message ?: "Enve couldn't explain this word right now.")
                }
            }
        }
    }

    private suspend fun requestExplainConsent(definitionId: Long, endpoint: String): Boolean =
        withContext(Dispatchers.Main.immediate) {
            val decision = kotlinx.coroutines.CompletableDeferred<Boolean>()
            explainConsent = decision
            updateDefinitionState(definitionId) { it.copy(consentEndpoint = endpoint) }
            try {
                decision.await()
            } finally {
                if (explainConsent === decision) explainConsent = null
                updateDefinitionState(definitionId) { it.copy(consentEndpoint = null) }
            }
        }

    fun confirmExplainConsent() {
        explainConsent?.complete(true)
    }

    fun dismissExplainConsent() {
        explainConsent?.complete(false)
    }

    fun dismissDefinition() {
        explainJob?.cancel()
        explainJob = null
        _state.update { it.copy(definition = null) }
    }

    private suspend fun saveVocab(definition: ReaderDefinition, snapshot: String? = definition.text): String {
        val locator = definition.locator
        val before = locator.text.before.orEmpty()
        val after = locator.text.after.orEmpty()
        val entryId = vocabRepo.create(
            bookStableId = bookId,
            word = definition.term,
            sentence = definition.sentence,
            sentenceBefore = before,
            sentenceAfter = after,
            locator = locator.toJSON().toString(),
            position = locator.locations.totalProgression ?: locator.locations.progression ?: 0.0,
            chapterTitle = definition.chapterTitle,
            sourceLanguage = definition.language,
            definitionSnapshot = snapshot,
        ).id
        updateDefinitionState(definition.id) { it.copy(savedEntryId = entryId) }
        return entryId
    }

    private fun updateDefinitionState(id: Long, transform: (ReaderDefinition) -> ReaderDefinition) =
        _state.update { current ->
            current.definition?.takeIf { it.id == id }?.let { current.copy(definition = transform(it)) } ?: current
        }

    fun updateAnnotation(a: ReaderAnnotation, style: AnnotationStyle, colorHex: String, note: String) {
        viewModelScope.launch {
            annotationRepo.update(a, style = style, colorHex = colorHex, note = note)
        }
    }

    fun updateAnnotation(
        a: ReaderAnnotation,
        style: AnnotationStyle,
        colorHex: String,
        note: String,
        tags: List<String>,
    ) {
        viewModelScope.launch {
            annotationRepo.update(a, style = style, colorHex = colorHex, note = note, tags = tags)
        }
    }

    fun deleteAnnotation(a: ReaderAnnotation) {
        viewModelScope.launch { annotationRepo.delete(a.id) }
        _state.update { it.copy(undoableDelete = a) }
    }

    fun showDecorationPopover(annotationId: String) {
        val a = _state.value.annotations.firstOrNull { it.id == annotationId }
            ?: _state.value.bookmarks.firstOrNull { it.id == annotationId }
            ?: return
        _state.update { it.copy(activeDecorationAnnotation = a, showChrome = true) }
    }

    fun hideDecorationPopover() {
        _state.update { it.copy(activeDecorationAnnotation = null) }
    }

    fun addBookmark(note: String = ""): Boolean {
        val locator = engineNavigator?.currentLocator
            ?: navigator?.currentLocator?.value
            ?: return false
        viewModelScope.launch {
            val saved = markLocator(locator)
            annotationRepo.create(
                bookId = bookId,
                connectionId = bookConnectionId,
                kind = AnnotationKind.BOOKMARK,
                media = AnnotationMedia.EPUB,
                style = AnnotationStyle.NONE,
                locatorJson = saved.toJSON().toString(),
                selectedText = state.value.currentSection,
                note = note,
                chapterId = state.value.currentSection.takeIf { it.isNotBlank() },
                anchors = libraryAnnotationAnchors(saved),
                providerSource = bookSource.name.lowercase(),
            )
        }
        return true
    }

    fun addStandaloneNote() {
        val locator = engineNavigator?.currentLocator
            ?: navigator?.currentLocator?.value
            ?: return
        viewModelScope.launch {
            val saved = markLocator(locator)
            val row = annotationRepo.create(
                bookId = bookId,
                connectionId = bookConnectionId,
                kind = AnnotationKind.NOTE,
                media = AnnotationMedia.EPUB,
                style = AnnotationStyle.NONE,
                locatorJson = saved.toJSON().toString(),
                selectedText = "",
                note = "",
                chapterId = state.value.currentSection.takeIf { it.isNotBlank() },
                anchors = libraryAnnotationAnchors(saved),
                providerSource = bookSource.name.lowercase(),
            )
            _state.update { it.copy(activeDecorationAnnotation = row, showChrome = true) }
        }
    }

    suspend fun cachedReaderProgress(): CachedReaderProgress? {
        val dao = db?.bookCacheDao() ?: return null
        val cached = dao.getByIdAndConnection(bookId, bookConnectionId) ?: return null
        return CachedReaderProgress(
            progress = cached.readerPercentage,
            locator = cached.epubLocator,
            currentTimeSec = cached.currentTime,
            updatedAt = cached.readerUpdatedAt,
            separateListeningPosition = cached.hasSeparateListeningPosition,
        )
    }

    fun currentReadingProgress(): Double {
        val locatorProgress = lastLocator?.locations?.totalProgression
            ?: engineNavigator?.currentLocator?.locations?.totalProgression
            ?: navigator?.currentLocator?.value?.locations?.totalProgression
        return locatorProgress
            ?: (_state.value.progressPct.toDouble() / 100.0)
    }

    fun seekToAnnotation(a: ReaderAnnotation) {
        readingSpeedTracker.pause()
        engineNavigator?.let { engine ->
            viewModelScope.launch {
                val saved = a.locatorJson
                    ?.let { runCatching { Locator.fromJSON(org.json.JSONObject(it)) }.getOrNull() }
                val href = saved?.href?.toString()
                    ?: a.locatorJson?.let { EpubBridgeCheckpointCodec.href(it) }
                    ?.takeIf { it.isNotBlank() }
                val cfi = a.cfi
                    ?.let { if (it.startsWith("epubcfi(")) it else "epubcfi($it)" }
                if (href != null && cfi != null) {
                    val locator = Locator(
                        href = Url(href) ?: return@launch,
                        mediaType = MediaType.XHTML,
                        locations = Locator.Locations(
                            progression = a.progression,
                            totalProgression = a.totalProgression,
                            otherLocations = buildMap {
                                put("cfi", cfi)
                                a.cssSelector?.let { put("cssSelector", it) }
                            },
                        ),
                    )
                    engine.goToLocator(locator)
                } else if (cfi != null) {
                    engine.goToCfi(cfi)
                } else if (saved != null) {
                    engine.goToLocator(saved)
                }
            }
            return
        }
        val nav = navigator ?: return
        val generation = heldReadingPosition.generation
        viewModelScope.launch {
            val recovery = markRecovery
            if (recovery != null && recovery.needsRecovery(a.locatorJson)) {
                val target = recovery.resolve(a)
                if (navigator !== nav || generation != heldReadingPosition.generation) return@launch
                if (target == null) {
                    postTransientMessage("Couldn’t find this passage in the current edition. Your mark is still saved.")
                    return@launch
                }
                readingSpeedTracker.pause()
                rememberPlace(target.locations.totalProgression)
                beginReadiumUserNavigation()
                if (!nav.go(target)) readiumUserInteractionPending = false
                return@launch
            }
            if (navigator !== nav || generation != heldReadingPosition.generation) return@launch
            readingSpeedTracker.pause()
            rememberPlace(a.totalProgression)
            beginReadiumUserNavigation()

            a.locatorJson?.takeIf { it.isNotBlank() }?.let { json ->
                runCatching { Locator.fromJSON(org.json.JSONObject(json)) }
                    .getOrNull()?.let { if (nav.go(it)) return@launch }
            }

            val file = publicationFile
            if (bookSource == BookSource.ENVE_LIBRARY && file != null && a.cfi != null) {
                val cfi = a.cfi.orEmpty().let { if (it.startsWith("epubcfi(")) it else "epubcfi($it)" }
                val resolved = withContext(Dispatchers.IO) {
                    try {
                        EpubCfi.readiumLocatorJson(cfi, a.totalProgression ?: 0.0, file)
                    } catch (_: IOException) {
                        null
                    }
                }
                val target = resolved?.let { runCatching { Locator.fromJSON(org.json.JSONObject(it)) }.getOrNull() }
                if (target != null && navigator === nav && nav.go(target)) return@launch
            }

            val href = a.locatorJson?.let { json ->
                runCatching { org.json.JSONObject(json).optString("href") }
                    .getOrNull()
                    ?.takeIf { it.isNotBlank() }
                    ?.let { Url(it) }
            }

            if (href != null && !a.cfi.isNullOrBlank()) {
                runCatching {
                    Locator(
                        href = href,
                        mediaType = MediaType.XHTML,
                        locations = Locator.Locations(
                            fragments = listOf("epubcfi(${a.cfi})"),
                            progression = a.progression,
                            totalProgression = a.totalProgression,
                        ),
                    )
                }.getOrNull()?.let { loc ->
                    if (nav.go(loc)) { Log.d(TAG, "seek: CFI fallback hit for ${a.id}"); return@launch }
                }
            }

            if (href != null && (a.cssSelector != null || a.progression != null)) {
                runCatching {
                    Locator(
                        href = href,
                        mediaType = MediaType.XHTML,
                        locations = Locator.Locations(
                            progression = a.progression,
                            totalProgression = a.totalProgression,
                            otherLocations = a.cssSelector?.let { mapOf("cssSelector" to it) } ?: emptyMap(),
                        ),
                    )
                }.getOrNull()?.let { loc ->
                    if (nav.go(loc)) { Log.d(TAG, "seek: CSS+progression fallback hit for ${a.id}"); return@launch }
                }
            }
            readiumUserInteractionPending = false
            Log.w(TAG, "seekToAnnotation: all fallbacks failed for ${a.id}")
        }
    }

    private fun applyDecorations() {
        val einkActive = einkManager.einkActive
        val theme = _state.value.prefs.theme
        engineNavigator?.let {
            val annotations = if (!einkActive) {
                _state.value.annotations
            } else {
                _state.value.annotations.map { annotation ->
                    annotation.copy(
                        colorHex = annotationRenderColorHex(annotation.colorHex, einkActive, theme),
                    )
                }
            }
            it.applyAnnotations(annotations)
            return
        }
        val nav = navigator as? DecorableNavigator ?: return
        decorationJob?.cancel()
        val recovery = markRecovery
        decorationJob = viewModelScope.launch {
            val decorations = _state.value.annotations.mapNotNull { a ->
                if (AnnotationKind.parse(a.kind) != AnnotationKind.HIGHLIGHT) return@mapNotNull null
                val locator = if (recovery != null) {
                    recovery.resolve(a)
                } else {
                    a.locatorJson?.let { runCatching { Locator.fromJSON(org.json.JSONObject(it)) }.getOrNull() }
                } ?: return@mapNotNull null
                val tint = parseHexColor(annotationRenderColorHex(a.colorHex, einkActive, theme))?.toArgb() ?: Color.YELLOW
                val style: Decoration.Style = when (AnnotationStyle.parse(a.style)) {
                    AnnotationStyle.HIGHLIGHT     -> Decoration.Style.Highlight(tint = tint, isActive = false)
                    AnnotationStyle.UNDERLINE     -> Decoration.Style.Underline(tint = tint, isActive = false)
                    AnnotationStyle.STRIKETHROUGH -> com.enve.app.readium.StrikethroughStyle(tint = tint)
                    AnnotationStyle.SQUIGGLY      -> com.enve.app.readium.SquigglyStyle(tint = tint)
                    AnnotationStyle.NONE          -> return@mapNotNull null
                }
                Decoration(id = a.id, locator = locator, style = style)
            }
            if (navigator === nav) nav.applyDecorations(decorations, "annotations")
        }
    }

    private var pendingConflictResolver: kotlinx.coroutines.CompletableDeferred<ProgressConflictChoice>? = null

    suspend fun awaitProgressConflictChoice(prompt: ProgressConflictPrompt): ProgressConflictChoice {
        val deferred = kotlinx.coroutines.CompletableDeferred<ProgressConflictChoice>()
        pendingConflictResolver = deferred
        _state.update { it.copy(pendingProgressConflict = prompt) }
        return try {
            deferred.await()
        } finally {
            pendingConflictResolver = null
            _state.update { it.copy(pendingProgressConflict = null) }
        }
    }

    fun resolveProgressConflict(choice: ProgressConflictChoice) {
        pendingConflictResolver?.complete(choice)
    }

    private val ebookProgressSync = EbookProgressSyncQueue(applicationScope) {
        android.os.SystemClock.elapsedRealtime()
    }
    private val progressPushMutex = Mutex()

    private suspend fun runProgressPush(push: suspend () -> Unit) {
        progressPushMutex.withLock { push() }
    }

    private val progressPushWindow = ProgressPushWindow(PROGRESS_PUSH_DEBOUNCE_MS, PROGRESS_PUSH_MAX_WAIT_MS)

    private fun scheduleProgressPush(push: suspend () -> Unit) {
        if (peeking.value) return
        val waitMs = progressPushWindow.delayMs(android.os.SystemClock.elapsedRealtime())
        syncJob?.cancel()
        syncJob = viewModelScope.launch {
            delay(waitMs)
            progressPushWindow.reset()
            runProgressPush(push)
        }
    }

    private fun cancelScheduledProgressPush() {
        syncJob?.cancel()
        progressPushWindow.reset()
    }

    private fun scheduleSync(locator: Locator) = scheduleProgressPush { pushProgress(locator) }

    private fun scheduleFoliateSync() = scheduleProgressPush { persistFoliateCheckpoint() }

    private fun scheduleReadiumCheckpointSync(nav: EpubNavigatorFragment) =
        scheduleProgressPush { persistCurrentReadiumCheckpoint(nav) }

    fun trackFromHere(onTrack: suspend () -> Unit) {
        if (!peeking.value) return
        val nav = navigator ?: return
        viewModelScope.launch {
            progressPushMutex.withLock {
                if (!peeking.value || progressPushesHeld || nav !== navigator) return@withLock
                val lease = epubCheckpointLease
                val locator = nav.currentLocator.value
                val capture = if (lease == null) null else captureReadiumCheckpoint(nav, locator)
                if (lease != null && capture == null) {
                    postTransientMessage("Wait for this page to load before tracking.")
                    return@withLock
                }
                onTrack()
                if (lease != null) {
                    epubCheckpointLease = epubBridgeCheckpoints.beginSession(
                        lease.bookKey, lease.publicationSha256, lease.providerFileId, ReaderEngineKind.READIUM,
                        grimmoryBookPrefix = if (bookSource == BookSource.GRIMMORY) {
                            ReaderCheckpointIdentity.bookPrefix(bookSource, bookConnectionId, bookId)
                        } else null,
                    )
                    latestEpubCheckpoint = epubCheckpointLease?.checkpoint
                }
                _peeking.value = false
                val started = readingSession.start()
                readingSession.recordStartProgress(started, currentReadingProgress().toFloat())
                if (capture == null) {
                    pushProgress(locator, explicitChoice = true)
                } else {
                    readiumRestoreConfirmed = true
                    persistReadiumCheckpoint(capture.locator, capture.checkpoint, heldReadingPosition.generation, explicitChoice = true)
                }
            }
        }
    }

    suspend fun checkpointForProfileSwitch() {
        val canStage = !progressPushesHeld && _state.value.pendingProgressConflict == null
        progressPushesHeld = true
        cancelScheduledProgressPush()
        syncJob?.join()
        ebookProgressSync.discard()
        savePrefsJob?.cancel()
        savePrefsJob?.join()
        stopAutoScroll()
        stopTts()
        pauseReadingSession()
        if (preferencesLoaded) persistPreferences(_state.value.prefs)
        if (peeking.value || bookId.isBlank()) return
        if (_state.value.readAlongActive) {
            submitCurrentReadAloudCheckpoint()
            readAloudCheckpoints.flush(bookId, bookSource, bookConnectionId)
        } else if (engineNavigator != null) {
            persistFoliateCheckpoint()
        } else {
            awaitStartedReadingCapture(readiumScrollEndCaptureJob)
            heldReadingPosition.invalidate()
            readiumCaptureJob?.cancel()
            readiumScrollEndCaptureJob = null
            navigator?.let { persistCurrentReadiumCheckpoint(it) }
        }
        if (bookSource == BookSource.STORYTELLER) {
            if (canStage && storytellerActivityAt > 0L) {
                cachedReaderProgress()?.takeIf { it.updatedAt == storytellerActivityAt && it.locator != null }?.let {
                    aggregatorRepository.stageGrimmoryReaderCheckpoint(readingSessionBook(), it.progress, it.locator, it.updatedAt)
                }
            }
        } else if (bookId.isNotBlank()) {
            val checkpoint = latestEpubCheckpoint
            val locator = checkpoint?.let(EpubBridgeCheckpointCodec::encode)
                ?: navigator?.currentLocator?.value?.toJSONOrNull()
            val progress = currentReadingProgress().toFloat().coerceIn(0f, 1f)
            val now = System.currentTimeMillis()
            db?.bookCacheDao()?.updateUnifiedProgress(bookId, bookConnectionId, progress, -1L, locator, now)
            if (aggregatorRepository.serverSyncEnabled) db?.pendingProgressPushDao()?.upsert(com.enve.core.data.local.PendingProgressPush(
                bookId = bookId,
                source = bookSource.name,
                connectionKey = bookConnectionId.orEmpty(),
                mediaType = com.enve.core.data.model.AppMediaType.EBOOK.name,
                percentage = progress,
                isFinished = progress >= 1f,
                createdAt = now,
            ))
        }
        readingSession.checkpoint(readingSessionBook(), currentReadingProgress().toFloat(), _state.value.totalPages)
    }

    fun flushProgress() {
        if (peeking.value || bookId.isBlank()) return
        setReadiumScrollActive(false)
        val finalCapture = readiumScrollEndCaptureJob?.takeIf {
            engineNavigator == null && !_state.value.readAlongActive
        }
        if (finalCapture == null) {
            heldReadingPosition.invalidate()
            readiumCaptureJob?.cancel()
        }
        ebookProgressSync.setReaderActive(false)
        if (_state.value.readAlongActive) {
            submitCurrentReadAloudCheckpoint()
            val locator = latestReadAloudLocator ?: return
            applicationScope.launch(Dispatchers.Main.immediate) {
                readAloudCheckpoints.flush(bookId, bookSource, bookConnectionId)
                runProgressPush { pushProgress(locator) }
            }
            return
        }
        if (engineNavigator != null) {
            if (foliateRestoreConfirmed && foliateCheckpointSync.hasPending) {
                cancelScheduledProgressPush()
                syncJob = viewModelScope.launch(start = CoroutineStart.UNDISPATCHED) {
                    runProgressPush {
                        persistFoliateCheckpoint()
                        ebookProgressSync.flush()
                    }
                }
            } else {
                applicationScope.launch { ebookProgressSync.flush() }
            }
            return
        }
        val nav = navigator ?: return
        cancelScheduledProgressPush()
        applicationScope.launch(Dispatchers.Main.immediate) {
            runProgressPush {
                awaitStartedReadingCapture(finalCapture)
                heldReadingPosition.invalidate()
                readiumCaptureJob?.cancel()
                if (readiumScrollEndCaptureJob === finalCapture) readiumScrollEndCaptureJob = null
                cancelScheduledProgressPush()
                if (
                    readiumRestoreConfirmed &&
                    readiumCheckpointDirty &&
                    epubCheckpointLease != null
                ) {
                    persistCurrentReadiumCheckpoint(nav)
                } else if (epubCheckpointLease == null) {
                    heldReadingPosition.locator()?.let { pushProgress(it) }
                }
                ebookProgressSync.flush()
            }
        }
    }

    private var lastPushedPct: Float = -1f
    private var lastPushedLocatorJson: String? = null

    private suspend fun persistFoliateCheckpoint() {
        if (peeking.value || !foliateRestoreConfirmed || !foliateCheckpointSync.hasPending) return
        val lease = epubCheckpointLease ?: return
        foliateCheckpointSync.flush(
            commit = { epubBridgeCheckpoints.commit(lease, it) },
            onCommitted = { checkpoint, committed ->
                latestEpubCheckpoint = if (latestEpubCheckpoint === checkpoint) committed
                else latestEpubCheckpoint?.copy(revision = committed.revision)
            },
            push = ::pushCanonicalProgress,
        )
    }

    private suspend fun persistReadiumCheckpoint(
        locator: Locator,
        checkpoint: EpubBridgeCheckpoint,
        generation: Long,
        explicitChoice: Boolean = false,
    ) {
        if (peeking.value) return
        val lease = epubCheckpointLease ?: return
        var candidate = checkpoint.copy(revision = latestEpubCheckpoint?.revision ?: checkpoint.revision)
        val file = publicationFile
        val native = candidate.nativeReadiumLocatorJson
        if (bookSource.usesLibraryApi && bookSource != BookSource.ENVE_LIBRARY &&
            candidate.epubCfi == null && native != null && file != null
        ) {
            val cfi = withContext(Dispatchers.IO) {
                try { EpubCfi.providerCfi(native, file) } catch (_: IOException) { null }
            }
            if (cfi != null) candidate = candidate.copy(epubCfi = cfi, sourceEngine = ReaderEngineKind.FOLIATE)
        }
        val committed = epubBridgeCheckpoints.commit(lease, candidate) ?: return
        latestEpubCheckpoint = committed
        readiumCheckpointFingerprint = checkpointFingerprint(checkpoint)
        readiumCheckpointDirty = heldReadingPosition.generation != generation
        pushProgress(
            locator = locator,
            locatorJsonOverride = EpubBridgeCheckpointCodec.encode(committed),
            explicitChoice = explicitChoice,
        )
    }

    private suspend fun persistCurrentReadiumCheckpoint(nav: EpubNavigatorFragment) {
        if (!readiumRestoreConfirmed || !readiumCheckpointDirty) return
        if (navigator !== nav) return
        val capture = heldReadingPosition.current() ?: run {
            val locator = heldReadingPosition.locator() ?: return
            val lease = epubCheckpointLease ?: return
            val checkpoint = EpubBridgeCheckpointCodec.fromReadiumLocator(
                locator.toJSONOrNull() ?: return, lease.publicationSha256, lease.providerFileId,
                lease.writerEpoch, latestEpubCheckpoint?.revision ?: 0L, System.currentTimeMillis(),
            ) ?: return
            ReadiumCheckpointCapture(locator, checkpoint)
        }
        val fingerprint = checkpointFingerprint(capture.checkpoint)
        if (fingerprint == readiumCheckpointFingerprint) {
            readiumCheckpointDirty = false
            return
        }
        persistReadiumCheckpoint(capture.locator, capture.checkpoint, heldReadingPosition.generation)
    }

    private var progressPushesHeld = false

    fun holdProgressPushes() {
        progressPushesHeld = true
    }

    private suspend fun pushCanonicalProgress(checkpoint: EpubBridgeCheckpoint): Result<Unit> {
        val pct = checkpoint.totalProgression?.toFloat()?.coerceIn(0f, 1f)
            ?: return Result.failure(IllegalArgumentException("Missing reading progress"))
        if (peeking.value || progressPushesHeld) return Result.success(Unit)
        val encoded = EpubBridgeCheckpointCodec.encode(checkpoint)
        val book = Book(
            id = bookId,
            title = bookTitle.ifBlank { bookId },
            source = bookSource,
            mediaType = com.enve.core.data.model.AppMediaType.EBOOK,
            connectionId = bookConnectionId,
        )
        return queueEbookProgress(book, pct, encoded, observedAt = checkpoint.observedAt)
    }

    private suspend fun queueEbookProgress(
        book: Book,
        pct: Float,
        locatorJson: String?,
        legacySync: Boolean = false,
        observedAt: Long = progressObservationTime(),
    ): Result<Unit> {
        val page = _state.value.currentPage.takeIf { it > 0 }
        val pageCount = _state.value.totalPages.takeIf { it > 0 }
        val interval = if (_state.value.readAlongActive) 0L else hearthPreferences.ebookSyncInterval.first().milliseconds
        aggregatorRepository.stageGrimmoryReaderCheckpoint(book, pct, locatorJson, observedAt)
        var sinksSubmitted = false
        return ebookProgressSync.submit(interval) {
            if (progressPushesHeld) return@submit Result.success(Unit)
            if (!sinksSubmitted) {
                if (clubs.available) {
                    val reading = _state.value
                    clubs.recordReading(book, pct.toDouble(), reading.currentSection, reading.tocEntries.map { it.title })
                }
                runSuspendCatching { koreaderHub.pushIfConfigured(book, pct, locatorJson) }
                hardcoverSync.submitProgress(book, pct)
                sinksSubmitted = true
            }
            if (progressPushesHeld) return@submit Result.success(Unit)
            if (legacySync) {
                syncManager.pushEbookProgress(bookId = book.id, percentage = pct, cfi = locatorJson)
                Result.success(Unit)
            } else {
                aggregatorRepository.syncEbookProgress(
                    bookId = book.id,
                    source = book.source,
                    percentage = pct,
                    locator = locatorJson,
                    page = page,
                    pageCount = pageCount,
                    connectionId = book.connectionId,
                    observedAt = observedAt,
                ).onFailure { failure ->
                    if (book.source == BookSource.STORYTELLER && failure is com.enve.core.data.sync.SupersededReadingProgress) {
                        failure.progress?.let { storytellerConflicts.trySend(it) }
                    }
                }.onSuccess {
                    rewindTracker.recordOutboundWrite(
                        key = RemoteProgressWriteKey.of(book),
                        percentage = pct,
                        positionMs = null,
                        locatorJson = locatorJson,
                    )
                }
            }
        }
    }

    private fun readerLocatorJson(json: String): String {
        val lease = epubCheckpointLease ?: return json
        if (!bookSource.usesLibraryApi && bookSource != BookSource.STORYTELLER) return json
        return EpubBridgeCheckpointCodec.fromReadiumLocator(
            json, lease.publicationSha256, lease.providerFileId, lease.writerEpoch,
            latestEpubCheckpoint?.revision ?: 0L, System.currentTimeMillis(),
        )?.let(EpubBridgeCheckpointCodec::encode) ?: json
    }

    private suspend fun pushProgress(
        locator: Locator,
        locatorJsonOverride: String? = null,
        readAlongActive: Boolean = _state.value.readAlongActive,
        explicitChoice: Boolean = false,
    ) {
        if (peeking.value || _state.value.pendingProgressConflict?.live == true) return
        val effectiveLocator = if (readAlongActive) latestReadAloudLocator ?: return else locator
        val pct = if (readAlongActive) {
            effectiveLocator.locations.totalProgression?.toFloat() ?: return
        } else {
            effectiveLocator.locations.totalProgression?.toFloat() ?: 0f
        }
        val json = locatorJsonOverride ?: if (readAlongActive) latestReadAloudLocatorJson
            else effectiveLocator.toJSONOrNull()?.let(::readerLocatorJson)
        val tracksUnleasedPosition = !readAlongActive && epubCheckpointLease == null
        if (!explicitChoice && tracksUnleasedPosition && unleasedReadiumPosition.isUnchanged(json)) return

        val isLikelyInitialEmit = !explicitChoice && pct < 0.005f && lastPushedPct < 0f &&
            epubCheckpointLease == null && !readiumUserInteractionPending
        if (readAlongActive) {
            readAloudCheckpoints.flush(bookId, bookSource, bookConnectionId)
        } else if (!isLikelyInitialEmit) {
            runSuspendCatching {
                db?.bookCacheDao()?.updateUnifiedProgress(
                    bookId = bookId,
                    connectionId = bookConnectionId,
                    progress = pct,
                    currentTimeSec = -1L,
                    locatorJson = json,
                    nowMs = progressObservationTime(),
                )
            }
            if (tracksUnleasedPosition) unleasedReadiumPosition.confirm(json)
        }

        fun readiumAnchor(value: String?) = EpubBridgeCheckpointCodec.decode(value)
            ?.takeIf { it.hasPortableAnchor }
            ?.run { listOf(href, cssSelector, domRange, textQuote?.exact) }
        val hasExactPosition = (bookSource == BookSource.STORYTELLER && readAlongActive) || bookSource.usesLibraryApi && (
            readAlongActive ||
                EpubBridgeCheckpointCodec.foliateCfi(json) != null ||
                (bookSource == BookSource.ENVE_LIBRARY && readiumAnchor(json) != null)
            )
        if (progressPushesHeld || (!explicitChoice && pct < 0.005f && !hasExactPosition)) return
        val previousLocator = EpubBridgeCheckpointCodec.decode(lastPushedLocatorJson)?.nativeReadiumLocatorJson ?: lastPushedLocatorJson
        val exactPositionMoved = if (bookSource.usesLibraryApi) {
            EpubBridgeCheckpointCodec.narration(json) != EpubBridgeCheckpointCodec.narration(lastPushedLocatorJson) ||
                EpubBridgeCheckpointCodec.foliateCfi(json) != EpubBridgeCheckpointCodec.foliateCfi(lastPushedLocatorJson) ||
                (bookSource == BookSource.ENVE_LIBRARY && readiumAnchor(json) != readiumAnchor(lastPushedLocatorJson))
        } else if (bookSource == BookSource.STORYTELLER && readAlongActive) {
            val current = EpubBridgeCheckpointCodec.decode(json)?.nativeReadiumLocatorJson ?: json
            current != previousLocator
        } else readAlongActive && effectiveLocator.toJSONOrNull() != previousLocator
        if (!explicitChoice && kotlin.math.abs(pct - lastPushedPct) < 0.001f && !exactPositionMoved) return
        lastPushedPct = pct
        lastPushedLocatorJson = json

        queueEbookProgress(
            Book(
                id = bookId,
                title = bookTitle.ifBlank { bookId },
                source = bookSource,
                mediaType = com.enve.core.data.model.AppMediaType.EBOOK,
                connectionId = bookConnectionId,
            ),
            pct,
            json,
            legacySync = bookConnectionId == null && bookSource == BookSource.GRIMMORY,
        )
    }

    private fun loadLayoutPresets() {
        viewModelScope.launch {
            db?.layoutPresetDao()?.flowAll()?.collect { presets ->
                _state.update { it.copy(layoutPresets = presets) }
            }
        }
    }

    override fun onCleared() {
        stopLiveReadAlong()
        ebookProgressSync.setReaderActive(false)
        applicationScope.launch { ebookProgressSync.flush() }
        submitCurrentReadAloudCheckpoint()
        narrationStore.clearNarration(narrationKey())
        super.onCleared()
        syncJob?.cancel()
        readiumRestoreJob?.cancel()
        autoScrollJob?.cancel()
        readAlongSyncJob?.cancel()
        readAlongStartJob?.cancel()
        readAlongClipUiJob?.cancel()
        engineNavigator?.close()
        engineNavigator = null
        mediaOverlayEngine?.release()
        ttsPlayback.stop()
        narratorSpeaker.release()
        if (narratorRuntimeHandle.isInitialized()) {
            applicationScope.launch { narratorRuntimeLock.withLock { narratorRuntime.close() } }
        }

        val pubToClose = publication
        publication = null
        if (pubToClose != null) {
            applicationScope.launch(Dispatchers.IO) {
                runCatching { pubToClose.close() }
            }
        }
        val ttsPubToClose = ttsPublication
        ttsPublication = null
        if (ttsPubToClose != null && ttsPubToClose !== pubToClose) {
            applicationScope.launch(Dispatchers.IO) { ttsPubToClose.close() }
        }
        if (peeking.value) return
        readingSession.close(
            book = readingSessionBook().copy(
                epubLocator = latestReadAloudLocatorJson ?: latestEpubCheckpoint?.let(EpubBridgeCheckpointCodec::encode),
            ),
            endProgress = currentReadingProgress().toFloat(),
            totalPages = _state.value.totalPages,
            endPage = _state.value.currentPage,
        )
    }

    private fun readingSessionBook() = Book(
        id = bookId,
        title = bookTitle,
        source = bookSource,
        mediaType = com.enve.core.data.model.AppMediaType.EBOOK,
        connectionId = bookConnectionId,
    )

    fun pauseReadingSession() = readingSession.pause()

    fun resumeReadingSession() {
        ebookProgressSync.setReaderActive(true)
        readingSession.resume()
    }
}

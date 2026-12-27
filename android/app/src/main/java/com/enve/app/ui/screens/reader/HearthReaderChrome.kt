package com.enve.app.ui.screens.reader

import com.enve.app.data.reader.SeriesContinuation
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.material.icons.outlined.Flag
import androidx.compose.material.icons.outlined.School
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.liveRegion
import com.enve.app.data.reader.ReaderControlContrast
import com.enve.app.data.reader.ReaderDockAction
import com.enve.app.data.reader.ReaderDockAlignment
import com.enve.app.data.reader.ReaderLesson
import com.enve.app.data.reader.ReaderPreferences
import com.enve.app.data.reader.isDarkPage
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.statusBars
import androidx.compose.ui.layout.layout
import androidx.compose.animation.core.tween
import androidx.compose.ui.graphics.Brush
import androidx.compose.material.icons.outlined.BookmarkAdd
import androidx.compose.material.icons.automirrored.outlined.StickyNote2
import com.enve.app.data.reader.ReaderPlace
import com.enve.app.packs.PackUnavailable
import com.enve.app.viewmodel.ChapterMark
import com.enve.core.data.model.ReaderAnnotation
import androidx.compose.ui.text.style.TextOverflow
import org.readium.r2.shared.publication.Locator
import kotlin.math.roundToInt
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.List
import androidx.compose.material.icons.automirrored.outlined.MenuBook
import androidx.compose.material.icons.automirrored.outlined.Subject
import androidx.compose.material.icons.outlined.AutoStories
import androidx.compose.material.icons.outlined.Bookmark
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.FormatStrikethrough
import androidx.compose.material.icons.outlined.FormatUnderlined
import androidx.compose.material.icons.outlined.Gesture
import androidx.compose.material.icons.outlined.Headphones
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.automirrored.outlined.ManageSearch
import androidx.compose.material.icons.outlined.KeyboardArrowUp
import androidx.compose.material.icons.outlined.MoreHoriz
import androidx.compose.material.icons.outlined.Public
import androidx.compose.material.icons.outlined.RecordVoiceOver
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.TextFields
import androidx.compose.material.icons.outlined.Translate
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.enve.app.readium.narrator.NarratorPack
import com.enve.app.data.reader.ReaderTheme
import com.enve.app.ui.components.AnnotationEditSheet
import com.enve.app.ui.screens.PerBookAnnotationsSheet
import com.enve.app.ui.screens.ReaderPlaceKeyCommand
import com.enve.app.ui.screens.ReaderStatusStrip
import com.enve.app.ui.screens.printedPageLabel
import com.enve.app.viewmodel.ReaderViewModel
import com.enve.core.data.local.ReaderPageTurnStyle
import com.enve.core.data.model.AnnotationStyle
import com.enve.core.data.model.Book
import com.enve.engine.prefs.ReadNextPosition
import com.enve.engine.theme.HearthPaletteStyle
import com.enve.hearth.design.Hearth
import com.enve.hearth.design.HearthEink
import com.enve.hearth.design.HearthMaterialTheme
import com.enve.hearth.design.HearthPalette
import com.enve.hearth.design.HearthText
import com.enve.hearth.design.LocalHearth
import com.enve.hearth.design.LocalHearthEink

@Composable
internal fun HearthReaderChrome(
    placeCommands: ReaderPlaceCommands,
    openNotebook: Boolean,
    finishedReflection: com.enve.core.data.local.FinishedBookReflection?,
    onSaveFinishedReflection: suspend (com.enve.core.data.local.FinishedBookReflection) -> Unit,
    notebookStore: ReaderNotebookStore,
    notebookBook: NotebookBook,
    vocab: com.enve.app.data.repository.VocabRepository,
    playback: com.enve.engine.playback.PlaybackFacade,
    dictionaries: com.enve.app.data.vocab.InstalledDictionariesStore,
    onOpenTrail: (TrailEnd) -> Unit,
    vm: ReaderViewModel,
    bilingualSession: BilingualSession,
    bookTitle: String,
    bookAuthor: String,
    accentColor: Color,
    paletteStyle: HearthPaletteStyle,
    onBack: () -> Unit,
    onTrack: () -> Unit,
    onAskLibrarian: () -> Unit,
    onLookupSelection: ((Locator) -> Unit)?,
    onMarkFinished: suspend () -> Boolean,
    onVerticalMarginsChanged: (Float) -> Unit,
    einkActive: Boolean,
    continuation: SeriesContinuation?,
    readNextPosition: ReadNextPosition = ReadNextPosition.BOTTOM,
    onReadNext: (Book) -> Unit = {},
    restReminder: ReaderRestReminderSpec,
    pageTurnStyle: ReaderPageTurnStyle,
    onPageTurnStyleChange: (ReaderPageTurnStyle) -> Unit,
    onOpenSearchMatch: (Book, Locator) -> Unit,
    onSearchBook: (Book, String) -> Unit,
    readingRightToLeft: Boolean = false,
    onTurnPage: (Boolean) -> Unit = { forward -> if (forward) vm.pageForward() else vm.pageBackward() },
) {
    val state by vm.state.collectAsStateWithLifecycle()
    val places by vm.places.collectAsStateWithLifecycle()
    val peeking by vm.peeking.collectAsStateWithLifecycle()
    val knownTags by vm.knownTags.collectAsStateWithLifecycle()
    val palette = readerChromePalette(state.prefs, einkActive, accentColor, paletteStyle)
    val chromeSettings = state.prefs.studio.chrome
    val snackbarHostState = remember { SnackbarHostState() }
    val context = LocalContext.current
    val configuration = LocalConfiguration.current
    val readingScope = rememberCoroutineScope()
    var guideSelection by remember { mutableStateOf<Locator?>(null) }
    var bilingualPage by remember { mutableStateOf<BilingualPage?>(null) }
    var fromSelection by remember { mutableStateOf(false) }
    var sourceLanguage by remember { mutableStateOf<String?>(null) }
    var openingPage by remember { mutableStateOf(false) }
    fun openPage(selection: String? = null) {
        if (openingPage) return
        openingPage = true
        readingScope.launch {
            try {
                val page = if (selection == null) vm.bilingualPage()
                else BilingualPage.from(selection, vm.bilingualSourceLanguage)
                if (page == null) {
                    vm.postTransientMessage("Couldn’t read the current page. Try selecting a passage.")
                } else {
                    sourceLanguage = bilingualSession.detectSource(vm.bilingualSourceLanguage, page.sentences)
                    fromSelection = selection != null
                    bilingualPage = page
                }
            } catch (e: PackUnavailable) {
                vm.postTransientMessage(e.message.orEmpty())
            } finally {
                openingPage = false
            }
        }
    }
    var webTranslation by remember { mutableStateOf<String?>(null) }
    var holdPin by rememberSaveable(stateSaver = ReaderPlaceSaver) { mutableStateOf<ReaderPlace?>(null) }
    var stripExpanded by rememberSaveable { mutableStateOf(false) }
    var spoilerSafe by rememberSaveable { mutableStateOf(false) }
    var removingBookmarks by remember { mutableStateOf(emptySet<String>()) }
    var dockHeight by remember { mutableIntStateOf(0) }
    var lesson by rememberSaveable { mutableStateOf<ReaderLesson?>(null) }
    var chapterGoal by rememberSaveable(stateSaver = ReaderChapterGoal.Saver) { mutableStateOf<ReaderChapterGoal?>(null) }
    var announcement by remember { mutableStateOf("") }
    val readingFraction = ReaderPageStripMath.readingFraction(state.progressPct, state.currentPage, state.totalPages, state.pageMarks)
    val goalArrived = chapterGoal?.reached(readingFraction) == true
    val bookmarks = remember(state.bookmarks, removingBookmarks) { state.bookmarks.filterNot { it.id in removingBookmarks } }
    fun addBookmark() {
        if (vm.addBookmark()) vm.postTransientMessage("Bookmark added.")
        else vm.postTransientMessage("Reader is still loading.")
    }
    fun startChapterGoal() {
        val goal = ReaderChapterGoal.start(readingFraction, state.chapterMarks)
        if (goal == null) {
            vm.postTransientMessage("This book has no chapters to finish.")
            return
        }
        chapterGoal = goal
        vm.postTransientMessage("Goal: finish ${goal.title.ifBlank { "this chapter" }} · ${goal.estimate(readingFraction, state.totalPages, state.minutesLeftInBook)}")
    }
    fun openChapter(step: Int) {
        val index = state.tocEntries.indexOfFirst { it.id == state.currentTocEntryId }
        val entry = state.tocEntries.getOrNull(if (index < 0 && step > 0) 0 else index + step)
        if (entry == null) {
            announcement = if (step > 0) "No later chapter" else "No earlier chapter"
            return
        }
        vm.navigateTo(entry)
        announcement = "Opened ${entry.title}"
    }
    fun holdPlace() {
        readingScope.launch {
            val anchor = vm.readiumReadingAnchor()
            if (anchor == null) {
                vm.postTransientMessage("Reader is still loading.")
                return@launch
            }
            holdPin = ReaderPlace(
                locatorJson = anchor.toJSON().toString(),
                progression = anchor.locations.totalProgression ?: vm.currentReadingProgress(),
                label = state.currentSection,
                savedAt = System.currentTimeMillis(),
            )
        }
    }
    fun returnToPin() {
        val place = holdPin ?: return
        holdPin = null
        vm.goToRecentPlace(place)
        announcement = "Back to ${placeTitle(place)}"
    }
    var pendingJump by remember { mutableStateOf<LinkedJump?>(null) }
    val liveChapter = rememberLiveNarrationChapter(state.liveReadAlongActive, state.liveReadAlongFollowing, state.currentSection)
    val handoff by vm.linkedHandoff.collectAsStateWithLifecycle()
    androidx.compose.runtime.SideEffect { placeCommands.previewPending = pendingJump != null || handoff != null }
    androidx.activity.compose.BackHandler(enabled = handoff != null || pendingJump != null) {
        if (handoff != null) vm.dismissLinkedHandoff() else pendingJump = null
    }
    LaunchedEffect(handoff) {
        if (handoff != null) {
            pendingJump = null
            if (!vm.state.value.showChrome) vm.toggleChrome()
        }
    }
    fun applyJump(jump: LinkedJump) {
        pendingJump = null
        when (jump) {
            LinkedJump.HELD_PLACE -> returnToPin()
            LinkedJump.LIVE_AUDIO -> vm.resumeLiveReadAlongFollowing()
        }
    }
    LaunchedEffect(placeCommands) {
        placeCommands.commands.collect { command ->
            if (vm.linkedHandoff.value != null) {
                when (command) {
                    ReaderPlaceKeyCommand.CONFIRM -> vm.confirmLinkedHandoff()
                    ReaderPlaceKeyCommand.CANCEL -> vm.dismissLinkedHandoff()
                    else -> Unit
                }
                return@collect
            }
            val current = vm.state.value
            when (val outcome = LinkedPlaceRouting.route(command, pendingJump, current.liveReadAlongActive, current.liveReadAlongFollowing, holdPin != null)) {
                LinkedPlaceOutcome.Save -> holdPlace()
                is LinkedPlaceOutcome.Preview -> {
                    pendingJump = outcome.jump
                    if (!current.showChrome) vm.toggleChrome()
                }
                is LinkedPlaceOutcome.Apply -> applyJump(outcome.jump)
                LinkedPlaceOutcome.Dismiss -> pendingJump = null
                is LinkedPlaceOutcome.Unavailable -> vm.postTransientMessage(outcome.message)
            }
        }
    }
    LaunchedEffect(state.liveReadAlongActive) {
        if (!state.liveReadAlongActive) pendingJump = null
    }
    var notebookOpen by rememberSaveable(notebookBook.key) { mutableStateOf(openNotebook) }
    var practiceId by rememberSaveable { mutableStateOf<String?>(null) }
    var voiceAnchor by remember { mutableStateOf<VoiceAnchor?>(null) }
    val notebook by notebookStore.state.collectAsStateWithLifecycle()
    LaunchedEffect(notebookStore) { notebookStore.load() }

    fun removeBookmark(mark: ReaderAnnotation) {
        removingBookmarks = removingBookmarks + mark.id
        readingScope.launch {
            var restored = false
            try {
                restored = snackbarHostState.showSnackbar(
                    message = "Bookmark removed.",
                    actionLabel = "Undo",
                    duration = SnackbarDuration.Short,
                ) == SnackbarResult.ActionPerformed
            } finally {
                if (restored) removingBookmarks = removingBookmarks - mark.id else vm.deleteAnnotation(mark)
            }
        }
    }

    LaunchedEffect(state.showChrome) {
        if (!state.showChrome) stripExpanded = false
    }
    LaunchedEffect(state.prefs.verticalMargins) {
        onVerticalMarginsChanged(state.prefs.verticalMargins)
    }
    LaunchedEffect(state.transientMessage) {
        val message = state.transientMessage ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(message = message, duration = SnackbarDuration.Short)
        vm.consumeTransientMessage()
    }
    LaunchedEffect(state.linkReturnLocator) {
        if (state.linkReturnLocator == null) return@LaunchedEffect
        val result = snackbarHostState.showSnackbar(
            message = "Opened linked section.",
            actionLabel = "Back to reading",
            duration = SnackbarDuration.Long,
        )
        if (result == SnackbarResult.ActionPerformed) vm.returnFromInternalLink() else vm.dismissInternalLinkReturn()
    }
    LaunchedEffect(places.undo) {
        val left = places.undo ?: return@LaunchedEffect
        if (holdPin != null) {
            vm.dismissJumpUndo()
            return@LaunchedEffect
        }
        val result = snackbarHostState.showSnackbar(
            message = "Jumped from ${placeTitle(left)} · ${(left.progression * 100).roundToInt()}%",
            actionLabel = "Go back",
            duration = SnackbarDuration.Long,
        )
        if (result == SnackbarResult.ActionPerformed) vm.undoJump() else vm.dismissJumpUndo()
    }

    val ambientTextStyle = LocalTextStyle.current
    CompositionLocalProvider(
        LocalHearth provides palette,
        LocalHearthEink provides if (einkActive) HearthEink(com.enve.engine.eink.EinkState(true, palette.bg == Color.White, com.enve.engine.eink.EinkMode.ON, false, 2)) else HearthEink.Inactive,
    ) {
        HearthMaterialTheme {
            CompositionLocalProvider(LocalTextStyle provides ambientTextStyle) {
                ReaderSceneHost(vm, state) {
                  Box(Modifier.fillMaxSize()) {
                    val dimmer = readerDimmerAlpha(state.prefs.screenBrightness)
                    if (dimmer > 0f) {
                        Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = dimmer)))
                    }

                    if (state.prefs.showClock || state.prefs.showBattery ||
                        state.prefs.progressDisplay != com.enve.app.data.reader.ReaderProgressDisplay.NONE) {
                        ReaderStatusStrip(
                            showClock = state.prefs.showClock,
                            showBattery = state.prefs.showBattery,
                            progressDisplay = state.prefs.progressDisplay,
                            currentPage = state.currentPage,
                            totalPages = state.totalPages,
                            hasPageList = state.hasPageList,
                            currentPageLabel = state.currentPageLabel,
                            lastPageLabel = state.lastPageLabel,
                            progressPct = state.progressPct,
                            chapter = state.currentSection,
                            minutesLeft = state.minutesLeftInBook,
                            chromeVisible = state.showChrome,
                            textColor = palette.textSecondary,
                            modifier = Modifier.align(Alignment.TopCenter),
                        )
                    }

                    ReaderSilkBookmark(
                        mark = remember(bookmarks, state.currentPage, state.totalPages, state.pageMarks) {
                            ReaderPageStripMath.markOnPage(bookmarks, state.currentPage, state.totalPages, state.pageMarks)
                        },
                        currentPage = state.currentPage,
                        onRemove = ::removeBookmark,
                        offerAdd = state.showChrome && state.isReady,
                        onAdd = {
                            if (vm.addBookmark()) vm.postTransientMessage("Bookmark added.")
                            else vm.postTransientMessage("Reader is still loading.")
                        },
                        modifier = Modifier.align(Alignment.TopEnd).padding(end = Hearth.Spacing.XXL),
                    )

                    val activeGoal = chapterGoal?.takeUnless { goalArrived }
                    if (!state.showChrome && (holdPin != null || activeGoal != null)) {
                        Column(
                            Modifier.align(Alignment.TopCenter).statusBarsPadding().padding(top = Hearth.Spacing.XXXL),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.S),
                        ) {
                            holdPin?.let { place ->
                                ReaderHoldPin(place = place, onReturn = ::returnToPin, onClear = { holdPin = null })
                            }
                            activeGoal?.let { goal ->
                                ChapterGoalPill(
                                    estimate = goal.estimate(readingFraction, state.totalPages, state.minutesLeftInBook),
                                    onClear = { chapterGoal = null },
                                )
                            }
                        }
                    }

                    val chromeFade = Hearth.reduceMotion
                    val topVeil: @Composable () -> Unit = {
                        TopVeil(
                            title = if (peeking) "Peek" else bookTitle,
                            onTrack = onTrack.takeIf { peeking },
                            menuExpanded = state.showMoreMenu,
                            onMenuExpandedChange = vm::showMoreMenu,
                            onBack = onBack,
                            onBookmark = ::addBookmark,
                            onAddNote = { vm.addStandaloneNote() },
                            onNotebook = { notebookOpen = true },
                            onAnnotations = { vm.showAnnotationsSheet(true) },
                            onLibrarian = onAskLibrarian,
                            onBilingual = { openPage() },
                            readerLibrarian = onLookupSelection != null,
                            showContents = state.readAlongActive,
                            onContents = { vm.showToc(true) },
                            onRecentPlaces = { vm.showRecentPlaces(true) },
                            onSearchDownloads = vm::showLibrarySearch,
                            onCopyText = vm::showCopyText,
                            chapterGoalActive = chapterGoal != null,
                            onChapterGoal = if (state.chapterMarks.isEmpty()) null else {
                                { if (chapterGoal == null) startChapterGoal() else { chapterGoal = null } }
                            },
                            onLessons = { lesson = ReaderLesson.TURN },
                        )
                    }
                    if (einkActive) {
                        if (state.showChrome) {
                            Box(Modifier.align(Alignment.TopCenter)) { topVeil() }
                        }
                    } else {
                        AnimatedVisibility(
                            visible = state.showChrome,
                            enter = if (chromeFade) fadeIn(tween(CHROME_FADE_MS)) else fadeIn(tween(CHROME_FADE_MS)) + slideInVertically(tween(CHROME_FADE_MS)) { -it / 6 },
                            exit = if (chromeFade) fadeOut(tween(CHROME_FADE_MS)) else fadeOut(tween(CHROME_FADE_MS)) + slideOutVertically(tween(CHROME_FADE_MS)) { -it / 6 },
                            modifier = Modifier.align(Alignment.TopCenter),
                        ) {
                            topVeil()
                        }
                    }

                    if (state.showReadAloudLyrics) {
                        HearthReadAloudLyrics(
                            rows = state.readAlongChapterClips,
                            activeIndex = state.readAlongClipIndex,
                            onSelect = { vm.jumpToReadAlongClip(it) },
                            onClose = { vm.showReadAloudLyrics(false) },
                            onToggleControls = vm::toggleChrome,
                            modifier = Modifier.matchParentSize(),
                        )
                    }

                    if (state.showChrome && state.readAlongActive) {
                        Box(Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = Hearth.Spacing.M).fillMaxWidth()) {
                            ReadAloudBar(
                                playing = state.readAlongPlaying,
                                preparing = state.readAlongPreparing,
                                clip = state.readAlongClipIndex,
                                clipCount = state.readAlongClipCount,
                                onToggle = vm::toggleReadAlongPlayback,
                                onBack = vm::skipReadAlongBackward,
                                onForward = vm::skipReadAlongForward,
                                onTune = { vm.showReadAloudSheet(true) },
                                onLyrics = { vm.showReadAloudLyrics(!state.showReadAloudLyrics) },
                                onClose = vm::toggleReadAlongMode,
                            )
                        }
                    }

                    val readAlongSupportedHere = state.readAlongSupported || state.liveReadAlongAvailable
                    val bottomVeil: @Composable () -> Unit = {
                        Column {
                            if (state.liveReadAlongActive || handoff != null) {
                                val livePositionMs by vm.liveNarrationPositionMs.collectAsStateWithLifecycle()
                                HearthLinkedReadAlongPanel(
                                    handoff = handoff,
                                    livePositionMs = livePositionMs,
                                    onConfirmHandoff = vm::confirmLinkedHandoff,
                                    onDismissHandoff = vm::dismissLinkedHandoff,
                                    currentChapter = state.currentSection,
                                    liveChapter = liveChapter,
                                    heldPlace = holdPin,
                                    pendingJump = pendingJump,
                                    onReturnToHeld = ::returnToPin,
                                    onConfirmJump = ::applyJump,
                                    onDismissJump = { pendingJump = null },
                                    status = state.liveReadAlongStatus,
                                    playing = state.liveReadAlongPlaying,
                                    following = state.liveReadAlongFollowing && state.prefs.readAloudAutoTurn,
                                    finding = state.liveReadAlongFinding,
                                    retryable = state.liveReadAlongRetryable,
                                    onTogglePlayback = vm::toggleReadAlongPlayback,
                                    onFollow = vm::resumeLiveReadAlongFollowing,
                                    onListenHere = { vm.previewListenFromHere() },
                                    onRetry = vm::retryLiveReadAlong,
                                    onClose = vm::toggleReadAlongMode,
                                )
                            }
                            BottomVeil(
                                summary = pageSummary(
                                    state.currentPage,
                                    state.totalPages,
                                    state.hasPageList,
                                    state.currentPageLabel,
                                    state.lastPageLabel,
                                    state.progressPct,
                                    state.currentSection,
                                    state.minutesLeftInBook,
                                ),
                                chapterSummary = chapterPagesLeft(state.currentPage, state.totalPages, state.chapterMarks),
                                goalSummary = chapterGoal?.let { goal ->
                                    if (goalArrived) "Chapter goal reached" else "Finish chapter · ${goal.estimate(readingFraction, state.totalPages, state.minutesLeftInBook)}"
                                },
                                actions = chromeSettings.dockOrder(DOCK_ACTIONS).filter { it != ReaderDockAction.READ_ALOUD || readAlongSupportedHere || !state.ttsPlayback.active },
                                alignment = chromeSettings.dockAlignment,
                                readAlongSupported = readAlongSupportedHere,
                                onAction = { action ->
                                    when (action) {
                                        ReaderDockAction.CONTENTS -> vm.showToc(true)
                                        ReaderDockAction.APPEARANCE -> vm.showAppearance(true)
                                        ReaderDockAction.SEARCH -> vm.showSearch(true)
                                        ReaderDockAction.READ_ALOUD -> if (readAlongSupportedHere) vm.toggleReadAlongPlayback() else vm.toggleTtsPlayback()
                                        ReaderDockAction.BOOKMARK -> addBookmark()
                                        ReaderDockAction.NOTE -> vm.addStandaloneNote()
                                        ReaderDockAction.HOLD -> if (holdPin == null) holdPlace() else returnToPin()
                                    }
                                },
                                alternatives = { action ->
                                    when (action) {
                                        ReaderDockAction.CONTENTS -> listOf(
                                            "Notes & highlights" to { vm.showAnnotationsSheet(true) },
                                            "Recent places" to { vm.showRecentPlaces(true) },
                                        )
                                        ReaderDockAction.SEARCH -> listOf("Search downloads" to vm::showLibrarySearch)
                                        ReaderDockAction.HOLD -> if (holdPin != null) listOf("Clear held place" to { holdPin = null }) else emptyList()
                                        else -> emptyList()
                                    }
                                },
                                holding = holdPin != null,
                                offersTour = chromeSettings.offersTour,
                                onTour = { lesson = ReaderLesson.TURN },
                                onSkipTour = { vm.updateStudio { it.copy(chrome = it.chrome.copy(tourSkipped = true)) } },
                                navigation = listOf(
                                    CustomAccessibilityAction("Previous page") { onTurnPage(false); true },
                                    CustomAccessibilityAction("Next page") { onTurnPage(true); true },
                                    CustomAccessibilityAction("Previous chapter") { openChapter(-1); true },
                                    CustomAccessibilityAction("Next chapter") { openChapter(1); true },
                                    CustomAccessibilityAction("Bookmark this page") { addBookmark(); true },
                                    if (holdPin == null) CustomAccessibilityAction("Hold this place") { holdPlace(); true }
                                    else CustomAccessibilityAction("Return to held place") { returnToPin(); true },
                                    CustomAccessibilityAction("Hide controls") { vm.hideChrome(); true },
                                ),
                                pinBar = {
                                    holdPin?.let { place ->
                                        ReaderHoldPin(place = place, onReturn = ::returnToPin, onClear = { holdPin = null })
                                    }
                                },
                                strip = {
                                    ReaderPageStrip(
                                        excerptAt = vm::stripExcerpt,
                                        progress = readingFraction,
                                        chapterMarks = state.chapterMarks,
                                        pageMarks = state.pageMarks,
                                        totalPages = state.totalPages,
                                        positionLabel = stripPositionLabel(
                                            state.currentPage,
                                            state.totalPages,
                                            state.currentPageLabel,
                                            state.progressPct,
                                        ),
                                        minutesLeft = state.minutesLeftInBook,
                                        marks = bookmarks,
                                        pin = holdPin,
                                        expanded = stripExpanded,
                                        onExpandedChange = { stripExpanded = it },
                                        spoilerSafe = spoilerSafe,
                                        onSpoilerSafeChange = { spoilerSafe = it },
                                        onSeek = vm::seekToProgress,
                                        onPageBackward = { onTurnPage(false) },
                                        onPageForward = { onTurnPage(true) },
                                        onHoldPlace = ::holdPlace,
                                        onReturnToPin = ::returnToPin,
                                        onOpenMark = vm::seekToAnnotation,
                                        onRemoveMark = ::removeBookmark,
                                        rightToLeft = readingRightToLeft,
                                    )
                                },
                                modifier = Modifier.onSizeChanged { dockHeight = it.height },
                                ttsActive = state.ttsPlayback.active,
                                ttsControls = {
                                    ReaderSpeechTransport(
                                        playing = state.ttsPlayback.playing,
                                        preparing = state.ttsPlayback.preparing,
                                        narrated = false,
                                        onToggle = vm::toggleTtsPlayback,
                                        onBack = vm::previousTtsParagraph,
                                        onForward = vm::nextTtsParagraph,
                                        onSettings = { vm.showTtsSheet(true) },
                                        pack = state.ttsNarratorPack,
                                    )
                                },
                            )
                        }
                    }

                    val live = state.liveReadAlongActive
                    val narrated = state.readAlongActive || live
                    AnimatedVisibility(
                        visible = !state.showChrome && (narrated || (state.ttsPlayback.active && state.ttsControlsVisible)),
                        enter = if (einkActive) EnterTransition.None else fadeIn() + slideInVertically { it / 2 },
                        exit = if (einkActive) ExitTransition.None else fadeOut() + slideOutVertically { it / 2 },
                        modifier = Modifier.align(Alignment.BottomCenter),
                    ) {
                        Box(Modifier.navigationBarsPadding().padding(Hearth.Spacing.M)) {
                            ReaderSpeechTransport(
                                playing = if (live) state.liveReadAlongPlaying else if (narrated) state.readAlongPlaying else state.ttsPlayback.playing,
                                preparing = if (live) state.liveReadAlongPreparing else if (narrated) state.readAlongPreparing else state.ttsPlayback.preparing,
                                narrated = narrated,
                                onToggle = if (narrated) vm::toggleReadAlongPlayback else vm::toggleTtsPlayback,
                                onBack = if (live) vm::skipLiveReadAlongBackward else if (narrated) vm::skipReadAlongBackward else vm::previousTtsParagraph,
                                onForward = if (live) vm::skipLiveReadAlongForward else if (narrated) vm::skipReadAlongForward else vm::nextTtsParagraph,
                                onSettings = { if (narrated) vm.showReadAloudSheet(true) else vm.showTtsSheet(true) },
                                onShowControls = { vm.toggleChrome() },
                                pack = state.ttsNarratorPack.takeUnless { narrated },
                            )
                        }
                    }
                    if (einkActive) {
                        if (state.showChrome && !state.readAlongActive) {
                            Box(Modifier.align(Alignment.BottomCenter)) { bottomVeil() }
                        }
                    } else {
                        AnimatedVisibility(
                            visible = state.showChrome && !state.readAlongActive,
                            enter = if (chromeFade) fadeIn(tween(CHROME_FADE_MS)) else fadeIn(tween(CHROME_FADE_MS)) + slideInVertically(tween(CHROME_FADE_MS)) { it / 6 },
                            exit = if (chromeFade) fadeOut(tween(CHROME_FADE_MS)) else fadeOut(tween(CHROME_FADE_MS)) + slideOutVertically(tween(CHROME_FADE_MS)) { it / 6 },
                            modifier = Modifier.align(Alignment.BottomCenter),
                        ) {
                            bottomVeil()
                        }
                    }

                    if (state.showSelectionPopup && state.pendingSelection != null) {
                        val translation = ReaderLookup.translationText(state.selectionText)
                        val wikipediaQuery = ReaderLookup.wikipediaQuery(state.selectionText)
                        val lookup = state.pendingSelection?.takeIf {
                            onLookupSelection != null && it.text.highlight.orEmpty().trim().length in 1..120
                        }
                        SelectionPalette(
                            ink = notebook.recentInks.firstOrNull() ?: "#FFF59D",
                            notebook = notebook,
                            onVoiceNote = {
                                voiceAnchor = VoiceAnchor.from(state.pendingSelection, state.selectionText, state.currentSection)
                                vm.hideSelectionPopup()
                            },
                            onInkChange = { hex ->
                                readingScope.launch { notebookStore.rememberInk(hex) }
                            },
                            onApply = { style, hex ->
                                vm.addAnnotation(state.pendingSelection!!, style, hex, "", state.selectionText)
                                vm.hideSelectionPopup()
                            },
                            onCopy = {
                                copySelection(context, state.selectionText)
                                vm.hideSelectionPopup()
                                vm.clearSelection()
                            },
                            onNote = {
                                vm.hideSelectionPopup()
                                vm.showAnnotationDialog(true)
                            },
                            onDictionary = vm::define,
                            onLookup = lookup?.let { locator -> { onLookupSelection?.invoke(locator) } },
                            onStoryGuide = lookup?.let { locator ->
                                {
                                    guideSelection = locator
                                    vm.hideSelectionPopup()
                                    vm.clearSelection()
                                }
                            },
                            onShare = {
                                val quote = state.selectionText
                                if (quote.isNotBlank()) {
                                    val intent = Intent(Intent.ACTION_SEND).apply {
                                        type = "text/plain"
                                        putExtra(Intent.EXTRA_TEXT, "“$quote”\n- from $bookTitle")
                                    }
                                    context.startActivity(Intent.createChooser(intent, "Share quote"))
                                }
                                vm.hideSelectionPopup()
                                vm.clearSelection()
                            },
                            onSpeak = {
                                vm.speakSelection(state.selectionText)
                                vm.hideSelectionPopup()
                                vm.clearSelection()
                            },
                            onListen = if (state.liveReadAlongAvailable && !state.readAlongSupported) {
                                {
                                    vm.listenFromSelection()
                                    vm.hideSelectionPopup()
                                    vm.clearSelection()
                                }
                            } else null,
                            onBilingual = {
                                openPage(state.selectionText)
                                vm.hideSelectionPopup()
                                vm.clearSelection()
                            },
                            onTranslate = translation?.let { text ->
                                {
                                    vm.hideSelectionPopup()
                                    vm.clearSelection()
                                    if (!ReaderLookup.openSystemTranslator(context, text)) webTranslation = text
                                }
                            },
                            onWikipedia = wikipediaQuery?.let { query ->
                                {
                                    vm.hideSelectionPopup()
                                    vm.clearSelection()
                                    val url = ReaderLookup.wikipediaUrl(query, configuration.locales[0])
                                    if (!ReaderLookup.openInBrowser(context, url)) {
                                        vm.postTransientMessage("No browser is available to open Wikipedia.")
                                    }
                                }
                            },
                            modifier = state.selectionBounds?.let { Modifier.anchoredToSelection(it) } ?: Modifier
                                .align(Alignment.BottomCenter)
                                .navigationBarsPadding()
                                .padding(horizontal = Hearth.Spacing.L, vertical = Hearth.Spacing.L),
                        )
                    }
                    guideSelection?.let { selection ->
                        StoryGuideSheet(
                            selection = selection,
                            lookup = vm::storyGuide,
                            open = vm::seekToPassage,
                            dismiss = { guideSelection = null },
                        )
                    }
                    bilingualPage?.let { page ->
                        BilingualReader(
                            initial = page,
                            sourceLanguage = sourceLanguage,
                            session = bilingualSession,
                            turn = if (fromSelection) null else { forward -> vm.bilingualPage(forward) },
                            close = { bilingualPage = null },
                        )
                    }
                    webTranslation?.let { text ->
                        WebTranslationDialog(
                            onConfirm = {
                                webTranslation = null
                                val url = ReaderLookup.webTranslationUrl(text, configuration.locales[0])
                                if (!ReaderLookup.openInBrowser(context, url)) {
                                    vm.postTransientMessage("No browser is available to translate.")
                                }
                            },
                            onDismiss = { webTranslation = null },
                        )
                    }

                    val atEnd = !peeking && (state.totalPages > 0 && state.currentPage >= state.totalPages ||
                        state.progressPct >= 98)
                    var finishedDismissed by remember { mutableStateOf(false) }
                    val deliberateFinish = rememberDeliberateFinish(atEnd, state.currentPage, state.totalPages, state.progressPct)
                    if (atEnd) {
                        SeriesEndActions(continuation, readNextPosition, onReadNext, deliberateFinish && !finishedDismissed) { openNext ->
                            if (!state.showChrome) {
                                FinishedBookCard(
                                    reflection = finishedReflection,
                                    onSaveReflection = onSaveFinishedReflection,
                                    nextInSeriesTitle = continuation?.next?.title,
                                    onOpenNextInSeries = {
                                        finishedDismissed = true
                                        openNext()
                                    },
                                    title = bookTitle,
                                    onMarkFinished = onMarkFinished,
                                    onDismiss = { finishedDismissed = true },
                                    onLeave = onBack,
                                    modifier = Modifier.align(Alignment.BottomCenter).navigationBarsPadding()
                                        .padding(bottom = Hearth.Spacing.XXL, start = Hearth.Spacing.XL, end = Hearth.Spacing.XL),
                                )
                            }
                        }
                    }

                    ReaderRestReminder(
                        spec = restReminder,
                        modifier = Modifier
                            .align(Alignment.Center)
                            .padding(horizontal = Hearth.Spacing.XL),
                    )

                    val arrivedGoal = chapterGoal?.takeIf { goalArrived && !state.showChrome }
                    AnimatedVisibility(
                        visible = arrivedGoal != null,
                        enter = when {
                            einkActive -> EnterTransition.None
                            chromeFade -> fadeIn(tween(CHROME_FADE_MS))
                            else -> fadeIn(tween(CHROME_FADE_MS)) + slideInVertically(tween(CHROME_FADE_MS)) { it / 8 }
                        },
                        exit = ExitTransition.None,
                        modifier = Modifier.align(Alignment.BottomCenter).navigationBarsPadding()
                            .padding(bottom = Hearth.Spacing.XXL, start = Hearth.Spacing.XL, end = Hearth.Spacing.XL),
                    ) {
                        val ttsActive = state.ttsPlayback.active
                        val narrating = state.readAlongPlaying || state.liveReadAlongPlaying
                        ChapterGoalCard(
                            title = arrivedGoal?.title.orEmpty(),
                            onContinue = { chapterGoal = null },
                            onStopAudio = if (ttsActive || narrating) {
                                {
                                    if (ttsActive) vm.stopTts() else vm.toggleReadAlongPlayback()
                                    chapterGoal = null
                                }
                            } else null,
                            onNote = {
                                chapterGoal = null
                                vm.addStandaloneNote()
                            },
                            onBookmark = {
                                chapterGoal = null
                                addBookmark()
                            },
                        )
                    }

                    if (announcement.isNotEmpty()) {
                        Box(
                            Modifier.size(1.dp).semantics {
                                liveRegion = LiveRegionMode.Polite
                                contentDescription = announcement
                            },
                        )
                        LaunchedEffect(announcement) {
                            kotlinx.coroutines.delay(ANNOUNCEMENT_MS)
                            announcement = ""
                        }
                    }

                    lesson?.let { start ->
                        ReaderLessonSheet(
                            start = start,
                            completed = chromeSettings.completedLessons,
                            offersSkip = chromeSettings.offersTour,
                            onComplete = { done ->
                                vm.updateStudio { it.copy(chrome = it.chrome.copy(completedLessons = it.chrome.completedLessons + done)) }
                            },
                            onSkip = {
                                vm.updateStudio { it.copy(chrome = it.chrome.copy(tourSkipped = true)) }
                                lesson = null
                            },
                            onClose = { lesson = null },
                        )
                    }

                    if (notebookOpen && state.isReady) {
                        ReaderNotebookSheet(
                            vm, notebookBook, notebookStore, vocab, playback,
                            onOpenTrail = onOpenTrail,
                            onDismiss = { notebookOpen = false; practiceId = null },
                            practiceWordId = practiceId,
                        )
                    }
                    voiceAnchor?.let { anchor ->
                        ReaderVoiceNoteSheet(anchor, notebookBook.key, notebookStore, vm, playback) {
                            voiceAnchor = null
                            vm.clearSelection()
                        }
                    }
                    HearthReaderSheets(
                        recentInk = notebook.recentInks.firstOrNull(),
                        rememberInk = { hex -> readingScope.launch { notebookStore.rememberInk(hex) } },
                        dictionaries = dictionaries,
                        vocabulary = vocab,
                        bookId = notebookBook.id,
                        onPractice = {
                            practiceId = it.id
                            vm.dismissDefinition()
                            notebookOpen = true
                        },
                        vm = vm,
                        state = state,
                        pageTurnStyle = pageTurnStyle,
                        onPageTurnStyleChange = onPageTurnStyleChange,
                    )
                    ReaderRecentPlacesSheet(vm)
                    ReaderPronunciationSheet(vm)
                    ReaderLibrarySearchSheet(vm, onOpenMatch = onOpenSearchMatch, onSearchBook = onSearchBook)
                    ReaderCopyTextSheet(vm, state.currentSection)
                    if (state.showAnnotationsSheet) {
                        PerBookAnnotationsSheet(
                            bookTitle = bookTitle,
                            bookAuthor = bookAuthor.takeIf { it.isNotBlank() },
                            annotations = state.annotations + state.bookmarks,
                            onDismiss = { vm.showAnnotationsSheet(false) },
                            onJumpTo = { ann ->
                                vm.seekToAnnotation(ann)
                                vm.showAnnotationsSheet(false)
                            },
                            onEdit = { ann ->
                                vm.showDecorationPopover(ann.id)
                                vm.showAnnotationsSheet(false)
                            },
                            onDelete = vm::deleteAnnotation,
                        )
                    }
                    state.activeDecorationAnnotation?.let { ann ->
                        val tags = remember(ann.id, ann.tagsJson) {
                            runCatching {
                                val arr = org.json.JSONArray(ann.tagsJson)
                                buildList {
                                    for (i in 0 until arr.length()) {
                                        arr.optString(i).takeIf { it.isNotBlank() }?.let(::add)
                                    }
                                }
                            }.getOrDefault(emptyList())
                        }
                        AnnotationEditSheet(
                            annotation = ann,
                            initialTags = tags,
                            onDismiss = { vm.hideDecorationPopover() },
                            onSave = { style, color, note, newTags ->
                                vm.updateAnnotation(ann, style, color, note, newTags)
                                vm.hideDecorationPopover()
                            },
                            onDelete = {
                                vm.deleteAnnotation(ann)
                                vm.hideDecorationPopover()
                            },
                            onJumpTo = {
                                vm.seekToAnnotation(ann)
                                vm.hideDecorationPopover()
                            },
                            knownTags = knownTags,
                        )
                    }
                    val dockClearance = with(LocalDensity.current) { dockHeight.toDp() } + Hearth.Spacing.S
                    SnackbarHost(
                        hostState = snackbarHostState,
                        modifier = Modifier.align(Alignment.BottomCenter)
                            .padding(bottom = if (state.showChrome && !state.readAlongActive) maxOf(104.dp, dockClearance) else 104.dp),
                    ) { data ->
                        Snackbar(
                            containerColor = palette.bgElevated,
                            contentColor = palette.text,
                            action = data.visuals.actionLabel?.let { label ->
                                {
                                    TextButton(onClick = data::performAction) {
                                        Text(label, color = if (Hearth.eink.monochrome) palette.text else palette.ember)
                                    }
                                }
                            },
                        ) {
                            Text(data.visuals.message)
                        }
                    }
                  }
                }
            }
        }
    }
}

@Composable
private fun TopVeil(
    title: String,
    onTrack: (() -> Unit)?,
    menuExpanded: Boolean,
    onMenuExpandedChange: (Boolean) -> Unit,
    onBack: () -> Unit,
    onBookmark: () -> Unit,
    onBilingual: () -> Unit,
    onAddNote: () -> Unit,
    onNotebook: () -> Unit,
    onAnnotations: () -> Unit,
    onLibrarian: () -> Unit,
    readerLibrarian: Boolean,
    showContents: Boolean,
    onContents: () -> Unit,
    onRecentPlaces: () -> Unit,
    onSearchDownloads: () -> Unit,
    onCopyText: () -> Unit,
    chapterGoalActive: Boolean,
    onChapterGoal: (() -> Unit)?,
    onLessons: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = Hearth.palette
    val eink = Hearth.eink
    val haptics = rememberReaderHaptics()
    val background = if (eink.active) Modifier.background(palette.bg) else Modifier.background(
        Brush.verticalGradient(0f to palette.bg, 0.7f to palette.bg, 1f to palette.bg.copy(alpha = 0f)),
    )
    Column(modifier.fillMaxWidth().then(background)) {
        Row(
            Modifier.fillMaxWidth().statusBarsPadding()
                .padding(start = Hearth.Spacing.S, end = Hearth.Spacing.S, top = Hearth.Spacing.XS, bottom = Hearth.Spacing.L),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            GlyphBtn(Icons.AutoMirrored.Outlined.ArrowBack, "Close", onBack, palette.text)
            Spacer(Modifier.width(Hearth.Spacing.S))
            Text(title.uppercase(), modifier = Modifier.weight(1f), style = HearthText.Overline,
                maxLines = 1, overflow = TextOverflow.Ellipsis, color = palette.textSecondary)
            if (readerLibrarian && LocalConfiguration.current.screenWidthDp >= 360) {
                Row(
                    Modifier.clip(RoundedCornerShape(if (eink.sharpCorners) 0.dp else Hearth.Radius.Inner))
                        .clickable(role = Role.Button, onClick = onLibrarian)
                        .height(48.dp).padding(horizontal = Hearth.Spacing.S),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(Hearth.Spacing.XS),
                ) {
                    Icon(Icons.Outlined.AutoStories, null, tint = palette.text, modifier = Modifier.size(18.dp))
                    Text("Librarian", style = HearthText.Label, color = palette.text)
                }
            } else if (readerLibrarian) GlyphBtn(Icons.Outlined.AutoStories, "Librarian", onLibrarian, palette.text)
            GlyphBtn(Icons.Outlined.BookmarkAdd, "Bookmark this page", { haptics.confirm(); onBookmark() }, palette.textSecondary)
            Box {
                GlyphBtn(Icons.Outlined.MoreHoriz, "More", { onMenuExpandedChange(true) }, palette.textSecondary)
                DropdownMenu(
                    expanded = menuExpanded,
                    onDismissRequest = { onMenuExpandedChange(false) },
                    shape = RoundedCornerShape(if (eink.sharpCorners) 0.dp else Hearth.Radius.Card),
                    containerColor = palette.bgElevated,
                    border = androidx.compose.foundation.BorderStroke(1.dp, palette.hairline),
                    shadowElevation = if (eink.borderInsteadOfShadow) 0.dp else 8.dp,
                ) {
                    val item: @Composable (String, ImageVector, () -> Unit) -> Unit = { label, icon, action ->
                        DropdownMenuItem(
                            text = { Text(label, style = HearthText.Body) },
                            leadingIcon = { Icon(icon, contentDescription = null) },
                            onClick = { onMenuExpandedChange(false); action() },
                            colors = androidx.compose.material3.MenuDefaults.itemColors(
                                textColor = palette.text,
                                leadingIconColor = palette.textSecondary,
                            ),
                        )
                    }
                    if (onTrack != null) {
                        item("Track from here", Icons.Outlined.Bookmark, onTrack)
                        item("Discard and close", Icons.AutoMirrored.Outlined.ArrowBack, onBack)
                    }
                    if (showContents) item("Contents", Icons.AutoMirrored.Outlined.List, onContents)
                    if (!readerLibrarian) item("Ask the Librarian", Icons.Outlined.AutoStories, onLibrarian)
                    item("Bilingual reading", Icons.Outlined.Translate, onBilingual)
                    item("New note", Icons.Outlined.Edit, onAddNote)
                    item("Notebook", Icons.AutoMirrored.Outlined.MenuBook, onNotebook)
                    item("Notes & highlights", Icons.AutoMirrored.Outlined.StickyNote2, onAnnotations)
                    item("Recent places", Icons.Outlined.History, onRecentPlaces)
                    item("Search downloads", Icons.AutoMirrored.Outlined.ManageSearch, onSearchDownloads)
                    item("Copy text", Icons.Outlined.ContentCopy, onCopyText)
                    onChapterGoal?.let {
                        item(if (chapterGoalActive) "End chapter goal" else "Finish this chapter", Icons.Outlined.Flag, it)
                    }
                    item("Reading lessons", Icons.Outlined.School, onLessons)
                }
            }
        }
        if (eink.active) Box(Modifier.fillMaxWidth().height(1.dp).background(palette.hairline))
    }
}

@Composable
private fun BottomVeil(
    summary: String,
    chapterSummary: String?,
    goalSummary: String?,
    actions: List<ReaderDockAction>,
    alignment: ReaderDockAlignment,
    readAlongSupported: Boolean,
    onAction: (ReaderDockAction) -> Unit,
    alternatives: (ReaderDockAction) -> List<Pair<String, () -> Unit>>,
    holding: Boolean,
    offersTour: Boolean,
    onTour: () -> Unit,
    onSkipTour: () -> Unit,
    navigation: List<CustomAccessibilityAction>,
    pinBar: @Composable () -> Unit,
    strip: @Composable () -> Unit,
    modifier: Modifier,
    ttsActive: Boolean,
    ttsControls: @Composable () -> Unit,
) {
    val palette = Hearth.palette
    val eink = Hearth.eink
    val shape = RoundedCornerShape(if (eink.sharpCorners) 0.dp else Hearth.Radius.Card)
    val wide = LocalConfiguration.current.screenWidthDp >= COMPACT_WIDTH_DP
    val dockAlignment = when (alignment) {
        ReaderDockAlignment.LEFT -> Alignment.BottomStart
        ReaderDockAlignment.CENTER -> Alignment.BottomCenter
        ReaderDockAlignment.RIGHT -> Alignment.BottomEnd
    }
    Box(
        modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = Hearth.Spacing.M, vertical = Hearth.Spacing.S),
        contentAlignment = dockAlignment,
    ) {
        Column(
            Modifier.then(if (wide) Modifier.widthIn(max = WIDE_DOCK_MAX) else Modifier).fillMaxWidth()
                .semantics { customActions = navigation }
                .then(if (eink.borderInsteadOfShadow) Modifier else Modifier.shadow(8.dp, shape, clip = false))
                .background(palette.bgElevated, shape)
                .border(1.dp, palette.hairline, shape)
                .padding(start = Hearth.Spacing.L, end = Hearth.Spacing.L, top = Hearth.Spacing.M, bottom = Hearth.Spacing.XS),
            verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.S),
        ) {
            pinBar()
            if (ttsActive) {
                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { ttsControls() }
            } else {
                strip()
                var chapterScope by rememberSaveable { mutableStateOf(false) }
                Text(
                    chapterSummary?.takeIf { chapterScope } ?: summary,
                    style = HearthText.Caption.copy(fontFeatureSettings = "tnum"),
                    color = palette.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.fillMaxWidth().then(
                        if (chapterSummary != null) {
                            Modifier.clickable(
                                role = Role.Button,
                                onClickLabel = if (chapterScope) "Show book position" else "Show pages left in chapter",
                            ) { chapterScope = !chapterScope }
                        } else Modifier,
                    ),
                )
            }
            goalSummary?.let {
                Text(
                    it,
                    style = HearthText.Caption.copy(fontFeatureSettings = "tnum"),
                    color = if (eink.monochrome) palette.text else palette.ember,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (offersTour) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("New to Enve? Try a one-minute sample book.", style = HearthText.Caption, color = palette.textSecondary, modifier = Modifier.weight(1f))
                    TextButton(onClick = onSkipTour) { Text("Skip", color = palette.textSecondary) }
                    TextButton(onClick = onTour) { Text("Start", color = if (eink.monochrome) palette.text else palette.ember) }
                }
            }
            ReaderDock(actions, alignment, readAlongSupported, onAction, alternatives)
        }
    }
}

@Composable
private fun ChapterGoalPill(estimate: String, onClear: () -> Unit) {
    val palette = Hearth.palette
    val shape = RoundedCornerShape(if (Hearth.eink.sharpCorners) 0.dp else Hearth.Radius.Bar)
    Row(
        Modifier.clip(shape).background(palette.bgElevated).border(1.dp, palette.hairline, shape)
            .padding(start = Hearth.Spacing.M),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Outlined.Flag, null, tint = if (Hearth.eink.monochrome) palette.text else palette.ember, modifier = Modifier.size(16.dp))
        Text(
            "Finish chapter · $estimate",
            style = HearthText.Caption.copy(fontFeatureSettings = "tnum"),
            color = palette.text,
            modifier = Modifier.padding(start = Hearth.Spacing.XS),
        )
        GlyphBtn(Icons.Outlined.Close, "End chapter goal", onClear, palette.textSecondary)
    }
}

@Composable
private fun ChapterGoalCard(
    title: String,
    onContinue: () -> Unit,
    onStopAudio: (() -> Unit)?,
    onNote: () -> Unit,
    onBookmark: () -> Unit,
) {
    val palette = Hearth.palette
    val eink = Hearth.eink
    val shape = RoundedCornerShape(if (eink.sharpCorners) 0.dp else Hearth.Radius.Card)
    Column(
        Modifier.widthIn(max = WIDE_DOCK_MAX).fillMaxWidth()
            .then(if (eink.borderInsteadOfShadow) Modifier else Modifier.shadow(8.dp, shape, clip = false))
            .background(palette.bgElevated, shape)
            .border(1.dp, palette.hairline, shape)
            .padding(Hearth.Spacing.L)
            .semantics { liveRegion = LiveRegionMode.Polite },
        verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.S),
    ) {
        Text("Chapter finished", style = HearthText.Label, color = palette.text)
        if (title.isNotBlank()) Text(title, style = HearthText.Caption, color = palette.textSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(Hearth.Spacing.XS)) {
            val accent = if (eink.monochrome) palette.text else palette.ember
            TextButton(onClick = onContinue) { Text("Keep reading", color = accent) }
            onStopAudio?.let { TextButton(onClick = it) { Text("Stop audio", color = palette.text) } }
            TextButton(onClick = onNote) { Text("Make a note", color = palette.text) }
            TextButton(onClick = onBookmark) { Text("Bookmark", color = palette.text) }
        }
    }
}

private fun chapterPagesLeft(currentPage: Int, totalPages: Int, marks: List<ChapterMark>): String? {
    if (totalPages <= 0 || marks.isEmpty()) return null
    val fraction = currentPage.toFloat() / totalPages
    val next = marks.firstOrNull { it.start > fraction + 0.0005f }?.start ?: 1f
    val left = ((next * totalPages).roundToInt() - currentPage).coerceAtLeast(0)
    val chapter = marks.lastOrNull { it.start <= fraction + 0.0005f }?.title?.takeIf(String::isNotBlank)
    val pages = if (left == 1) "1 page left in chapter" else "$left pages left in chapter"
    return listOfNotNull(pages, chapter).joinToString(" · ")
}

private fun stripPositionLabel(currentPage: Int, totalPages: Int, currentPageLabel: String?, progressPct: Int): String = when {
    currentPageLabel != null -> "p. ${printedPageLabel(currentPageLabel)}"
    totalPages > 0 && currentPage > 0 -> "$currentPage / $totalPages"
    else -> "$progressPct%"
}

private const val COMPACT_WIDTH_DP = 600
private val WIDE_DOCK_MAX = 680.dp
private val DOCK_ACTIONS = ReaderDockAction.entries
private const val ANNOUNCEMENT_MS = 2_500L
private const val CHROME_FADE_MS = 300

@Composable
private fun ReadAloudBar(
    playing: Boolean, preparing: Boolean, clip: Int, clipCount: Int,
    onToggle: () -> Unit, onBack: () -> Unit, onForward: () -> Unit,
    onTune: () -> Unit, onLyrics: () -> Unit, onClose: () -> Unit,
) {
    val palette = Hearth.palette
    val shape = RoundedCornerShape(if (Hearth.eink.sharpCorners) 0.dp else Hearth.Radius.Bar)
    Row(
        Modifier.padding(horizontal = Hearth.Spacing.M).fillMaxWidth().clip(shape)
            .background(palette.bgElevated).border(1.dp, palette.hairline, shape)
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = Hearth.Spacing.S, vertical = Hearth.Spacing.XS),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            if (preparing) "Preparing read aloud…" else "Clip ${clip + 1} / ${clipCount.coerceAtLeast(1)}",
            style = HearthText.Caption,
            color = palette.textSecondary,
            modifier = Modifier.weight(1f).padding(start = Hearth.Spacing.XS, end = Hearth.Spacing.XS),
        )
        GlyphBtn(Icons.Filled.SkipPrevious, "Previous clip", onBack, palette.text, enabled = !preparing)
        Box(
            Modifier.size(48.dp).clip(CircleShape)
                .clickable(enabled = !preparing, role = Role.Button, onClick = onToggle),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                if (playing) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                if (playing) "Pause read aloud" else "Play read aloud",
                tint = palette.ember,
                modifier = Modifier.size(30.dp).alpha(if (preparing) 0.38f else 1f),
            )
        }
        GlyphBtn(Icons.Filled.SkipNext, "Next clip", onForward, palette.text, enabled = !preparing)
        GlyphBtn(Icons.AutoMirrored.Outlined.Subject, "Read mode", onLyrics, palette.textSecondary)
        GlyphBtn(Icons.Outlined.Tune, "Read aloud settings", onTune, palette.textSecondary)
        GlyphBtn(Icons.Outlined.Close, "Stop read aloud", onClose, palette.textSecondary)
    }
}

@Composable
internal fun ReaderSpeechTransport(
    playing: Boolean,
    preparing: Boolean,
    narrated: Boolean,
    onToggle: () -> Unit,
    onBack: () -> Unit,
    onForward: () -> Unit,
    onSettings: (() -> Unit)?,
    onShowControls: (() -> Unit)? = null,
    pack: NarratorPack? = null,
) {
    val palette = Hearth.palette
    val shape = RoundedCornerShape(if (Hearth.eink.sharpCorners) 0.dp else Hearth.Radius.Bar)
    Column(
        Modifier.clip(shape).background(palette.bgElevated).border(1.dp, palette.hairline, shape),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        if (pack == NarratorPack.WOOF) WoofAttribution()
        Row(
            Modifier.padding(horizontal = Hearth.Spacing.S, vertical = Hearth.Spacing.XS),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            GlyphBtn(Icons.Filled.SkipPrevious, if (narrated) "Previous clip" else "Previous paragraph", onBack, palette.text, !preparing)
            GlyphBtn(
                if (playing) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                if (playing) "Pause read back" else "Resume read back",
                onToggle,
                palette.ember,
            )
            GlyphBtn(Icons.Filled.SkipNext, if (narrated) "Next clip" else "Next paragraph", onForward, palette.text, !preparing)
            onSettings?.let { GlyphBtn(Icons.Outlined.Tune, if (narrated) "Read aloud settings" else "Voice and speed", it, palette.textSecondary) }
            onShowControls?.let { GlyphBtn(Icons.Outlined.KeyboardArrowUp, "Show reader controls", it, palette.textSecondary) }
        }
    }
}

@Composable
private fun SelectionPalette(
    notebook: NotebookState,
    onVoiceNote: () -> Unit,
    ink: String,
    onInkChange: (String) -> Unit,
    onApply: (AnnotationStyle, String) -> Unit,
    onCopy: () -> Unit,
    onNote: () -> Unit,
    onDictionary: () -> Unit,
    onLookup: (() -> Unit)?,
    onStoryGuide: (() -> Unit)?,
    onShare: () -> Unit,
    onSpeak: () -> Unit,
    onListen: (() -> Unit)?,
    onTranslate: (() -> Unit)?,
    onBilingual: () -> Unit,
    onWikipedia: (() -> Unit)?,
    modifier: Modifier,
) {
    val palette = Hearth.palette
    val eink = Hearth.eink
    val haptics = rememberReaderHaptics()
    var moreMenu by remember { mutableStateOf(false) }
    ReaderSelectionPalette(
        inks = ReaderNotebook.recentInks(notebook.recentInks, notebook.meanings),
        meanings = notebook.meanings,
        selectedInk = ink,
        onInk = { hex ->
            haptics.confirm()
            onInkChange(hex)
            onApply(AnnotationStyle.HIGHLIGHT, hex)
        },
        onNote = onNote,
        onDefine = onDictionary,
        onTranslate = onTranslate,
        onShare = onShare,
        onVoiceNote = onVoiceNote,
        modifier = modifier,
    ) {
        Box {
            StyleGlyph(Icons.Outlined.MoreHoriz, "More") { moreMenu = true }
            DropdownMenu(
                expanded = moreMenu,
                onDismissRequest = { moreMenu = false },
                shape = RoundedCornerShape(if (eink.sharpCorners) 0.dp else Hearth.Radius.Card),
                containerColor = palette.bgElevated,
                border = androidx.compose.foundation.BorderStroke(1.dp, palette.hairline),
            ) {
                val item: @Composable (String, ImageVector, () -> Unit) -> Unit = { label, icon, action ->
                    DropdownMenuItem(
                        text = { Text(label, style = HearthText.Body) },
                        leadingIcon = { Icon(icon, contentDescription = null) },
                        onClick = { moreMenu = false; action() },
                        colors = androidx.compose.material3.MenuDefaults.itemColors(
                            textColor = palette.text,
                            leadingIconColor = palette.textSecondary,
                        ),
                    )
                }
                item("Copy", Icons.Outlined.ContentCopy, onCopy)
                if (onStoryGuide != null) item("Story Guide", Icons.Outlined.AutoStories, onStoryGuide)
                if (onLookup != null) item("Who is this?", Icons.Outlined.AutoStories, onLookup)
                item("Underline", Icons.Outlined.FormatUnderlined) { haptics.confirm(); onApply(AnnotationStyle.UNDERLINE, ink) }
                item("Strikethrough", Icons.Outlined.FormatStrikethrough) { haptics.confirm(); onApply(AnnotationStyle.STRIKETHROUGH, ink) }
                item("Squiggle", Icons.Outlined.Gesture) { haptics.confirm(); onApply(AnnotationStyle.SQUIGGLY, ink) }
                item("Bilingual reading", Icons.Outlined.AutoStories, onBilingual)
                onWikipedia?.let { item("Look up on Wikipedia", Icons.Outlined.Public, it) }
                item("Speak", Icons.Outlined.RecordVoiceOver, onSpeak)
                onListen?.let { item("Listen from here", Icons.Outlined.Headphones, it) }
            }
        }
    }
}

@Composable
private fun WebTranslationDialog(onConfirm: () -> Unit, onDismiss: () -> Unit) {
    val palette = Hearth.palette
    val eink = Hearth.eink
    AlertDialog(
        onDismissRequest = onDismiss,
        shape = RoundedCornerShape(if (eink.sharpCorners) 0.dp else Hearth.Radius.Card),
        containerColor = palette.bgElevated,
        titleContentColor = palette.text,
        textContentColor = palette.textSecondary,
        title = { Text("Translate in your browser?", style = HearthText.Label) },
        text = {
            Text(
                "No translation app is installed. Continuing sends the selected text to Google Translate.",
                style = HearthText.Body,
            )
        },
        confirmButton = {
            TextButton(onClick = onConfirm) {
                Text("Open browser", color = if (eink.monochrome) palette.text else palette.ember)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel", color = palette.textSecondary) }
        },
    )
}

@Composable
private fun StyleGlyph(icon: ImageVector, cd: String, onClick: () -> Unit) {
    val palette = Hearth.palette
    val eink = Hearth.eink
    val shape = RoundedCornerShape(if (eink.sharpCorners) 0.dp else Hearth.Radius.Inner)
    Box(
        Modifier.size(44.dp).clip(shape)
            .clickable(role = Role.Button, onClickLabel = cd, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, cd, tint = palette.textSecondary, modifier = Modifier.size(21.dp))
    }
}

private val dockLabelStyle = HearthText.Overline.copy(letterSpacing = 0.sp)

@Composable
internal fun ReaderDock(
    actions: List<ReaderDockAction>,
    alignment: ReaderDockAlignment,
    readAlongSupported: Boolean,
    onAction: (ReaderDockAction) -> Unit,
    alternatives: (ReaderDockAction) -> List<Pair<String, () -> Unit>>,
) {
    val speechLabel = if (readAlongSupported) "Read Aloud" else "Read back"
    val measurer = rememberTextMeasurer()
    val widestLabel = remember(measurer, actions, speechLabel) {
        actions.maxOf { action ->
            val label = if (action == ReaderDockAction.READ_ALOUD) speechLabel else action.label
            measurer.measure(label, style = dockLabelStyle).size.width
        }
    }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val cellWidth = maxOf(48.dp, with(LocalDensity.current) { widestLabel.toDp() } + Hearth.Spacing.S)
        val capacity = (maxWidth / cellWidth).toInt().coerceAtLeast(1)
        val rows = (actions.size + capacity - 1) / capacity
        val columns = (actions.size + rows - 1) / rows
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            maxItemsInEachRow = columns,
            horizontalArrangement = when (alignment) {
                ReaderDockAlignment.LEFT -> Arrangement.Start
                ReaderDockAlignment.CENTER -> Arrangement.SpaceEvenly
                ReaderDockAlignment.RIGHT -> Arrangement.End
            },
        ) {
            actions.forEach { action ->
                val icon = when (action) {
                    ReaderDockAction.CONTENTS -> Icons.AutoMirrored.Outlined.List
                    ReaderDockAction.APPEARANCE -> Icons.Outlined.TextFields
                    ReaderDockAction.SEARCH -> Icons.Outlined.Search
                    ReaderDockAction.READ_ALOUD -> Icons.Outlined.RecordVoiceOver
                    ReaderDockAction.BOOKMARK -> Icons.Outlined.BookmarkAdd
                    ReaderDockAction.NOTE -> Icons.Outlined.Edit
                    ReaderDockAction.HOLD -> Icons.Outlined.PushPin
                }
                val label = if (action == ReaderDockAction.READ_ALOUD) speechLabel else action.label
                ChromeBtn(icon, label, { onAction(action) }, alternatives(action), Modifier.width(cellWidth))
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ChromeBtn(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    alternatives: List<Pair<String, () -> Unit>>,
    modifier: Modifier,
) {
    val palette = Hearth.palette
    val eink = Hearth.eink
    val haptics = rememberReaderHaptics()
    var menu by remember { mutableStateOf(false) }
    Box(modifier) {
        Column(
            Modifier.fillMaxWidth().sizeIn(minHeight = 48.dp)
                .clip(RoundedCornerShape(if (eink.sharpCorners) 0.dp else Hearth.Radius.Inner))
                .combinedClickable(
                    role = Role.Button,
                    onClick = onClick,
                    onLongClickLabel = if (alternatives.isEmpty()) null else "More $label options",
                    onLongClick = if (alternatives.isEmpty()) null else {
                        {
                            haptics.confirm()
                            menu = true
                        }
                    },
                )
                .semantics {
                    if (alternatives.isNotEmpty()) {
                        customActions = alternatives.map { (name, action) -> CustomAccessibilityAction(name) { action(); true } }
                    }
                }
                .padding(vertical = Hearth.Spacing.XS),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(2.dp, Alignment.CenterVertically),
        ) {
            Icon(icon, label, tint = palette.textSecondary, modifier = Modifier.size(24.dp))
            Text(label, style = dockLabelStyle, color = palette.textSecondary, maxLines = 1)
        }
        DropdownMenu(
            expanded = menu,
            onDismissRequest = { menu = false },
            shape = RoundedCornerShape(if (eink.sharpCorners) 0.dp else Hearth.Radius.Card),
            containerColor = palette.bgElevated,
            border = androidx.compose.foundation.BorderStroke(1.dp, palette.hairline),
            shadowElevation = if (eink.borderInsteadOfShadow) 0.dp else 8.dp,
        ) {
            alternatives.forEach { (name, action) ->
                DropdownMenuItem(
                    text = { Text(name, style = HearthText.Body) },
                    onClick = { menu = false; action() },
                    colors = androidx.compose.material3.MenuDefaults.itemColors(textColor = palette.text),
                )
            }
        }
    }
}

@Composable
private fun GlyphBtn(icon: ImageVector, cd: String, onClick: () -> Unit, tint: Color, enabled: Boolean = true) {
    Box(
        Modifier.size(48.dp).clip(CircleShape).clickable(enabled = enabled, role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            icon,
            cd,
            tint = tint.copy(alpha = if (enabled) tint.alpha else tint.alpha * 0.38f),
            modifier = Modifier.size(24.dp),
        )
    }
}

private fun pageSummary(
    page: Int,
    total: Int,
    hasPageList: Boolean,
    currentPageLabel: String?,
    lastPageLabel: String?,
    pct: Int,
    section: String,
    minutesRemaining: Int?,
): String {
    val position = com.enve.app.ui.screens.readerPositionText(
        page,
        total,
        hasPageList,
        currentPageLabel,
        lastPageLabel,
    )
    val loc = if (position.isNotEmpty()) "$position · $pct%" else "$pct%"

    val left = minutesRemaining?.let { " · ${com.enve.app.ui.screens.readingTimeLeft(it)}" }.orEmpty()
    return if (section.isNotBlank()) "$loc$left · $section" else "$loc$left"
}

private fun copySelection(context: Context, text: String) {
    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    clipboard.setPrimaryClip(ClipData.newPlainText("Quote", text))
}

private fun readerDimmerAlpha(screenBrightness: Float): Float {
    if (screenBrightness < 0f) return 0f
    return (1f - screenBrightness.coerceIn(0.05f, 1f)).coerceIn(0f, 0.82f)
}

private fun annotationColorLabel(hex: String): String = when (hex.uppercase()) {
    "#FFF59D" -> "Yellow"
    "#A5D6A7" -> "Green"
    "#90CAF9" -> "Blue"
    "#F8BBD0" -> "Pink"
    "#FFCC80" -> "Orange"
    "#CE93D8" -> "Purple"
    else -> hex
}

internal fun readerChromePalette(
    prefs: ReaderPreferences,
    eink: Boolean,
    accent: Color,
    style: HearthPaletteStyle,
): HearthPalette {
    val contrast = prefs.studio.chrome.contrast
    return when {
        eink -> HearthPalette.eink()
        contrast == ReaderControlContrast.AUTO && prefs.studio.customTheme == null -> readerChromePalette(prefs.theme, false, accent, style)
        contrast.dark(prefs.isDarkPage) -> HearthPalette.ink(accent, style)
        else -> HearthPalette.paper(accent, style)
    }
}

internal fun readerChromePalette(
    theme: ReaderTheme,
    eink: Boolean,
    accent: Color,
    style: HearthPaletteStyle,
): HearthPalette = when {
    eink -> HearthPalette.eink()
    theme == ReaderTheme.LIGHT -> HearthPalette.paper(accent, style)
    theme == ReaderTheme.SEPIA -> HearthPalette.paper(accent, style).copy(
        bg = Color(0xFFF3E8D0), bgElevated = Color(0xFFEDD9B4), bgSunken = Color(0xFFE8DCC0),
        text = Color(0xFF4A3F30), textSecondary = Color(0xFF6E5F49), textTertiary = Color(0xFF9A8968),
    )
    theme == ReaderTheme.OLED -> HearthPalette.oled(accent, style)
    else -> HearthPalette.ink(accent, style)
}

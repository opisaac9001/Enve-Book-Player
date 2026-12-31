package com.enve.app.ui.screens

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.os.Bundle
import android.view.KeyEvent
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.enve.core.data.model.Book
import com.enve.core.data.model.BookSource
import com.enve.engine.prefs.ReadNextPosition
import com.enve.engine.theme.HearthPaletteStyle
import com.enve.core.data.local.LastOpenedBookStore
import com.enve.core.data.local.ReaderPageTurnStyle
import com.enve.hearth.design.LocalHearth
import com.enve.hearth.design.LocalHearthEink
import com.enve.hearth.design.LocalHearthReducedMotion
import com.enve.app.ui.screens.reader.ReaderPageCurlPolicy
import com.enve.app.ui.screens.reader.comicChromePalette
import com.enve.app.ui.screens.reader.hearthEinkFor
import com.enve.app.ui.theme.EnveTheme
import com.enve.app.viewmodel.ComicBackgroundTheme
import com.enve.app.viewmodel.ComicProgressionMode
import com.enve.app.viewmodel.ComicReaderArgs
import com.enve.app.viewmodel.ComicReaderSettings
import com.enve.app.viewmodel.ComicReaderUiState
import com.enve.app.viewmodel.ComicReaderViewModel
import com.enve.app.viewmodel.ComicReadingDirection
import com.enve.app.viewmodel.ComicSpreadMode
import com.enve.app.viewmodel.ThemeViewModel
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.launch

@AndroidEntryPoint
class ComicReaderActivity : ComponentActivity() {
    @javax.inject.Inject lateinit var profileCoordinator: com.enve.app.profiles.ProfileSwitchCoordinator
    @javax.inject.Inject lateinit var profileLifecycle: com.enve.app.profiles.ProfileLifecycleRegistry
    private lateinit var profileBinding: com.enve.app.profiles.ProfileActivityBinding


    private val vm: ComicReaderViewModel by viewModels { profileBinding.factory }
    private val themeViewModel: ThemeViewModel by viewModels { profileBinding.factory }
    private lateinit var insetsController: WindowInsetsControllerCompat
    private var pageEntries: List<List<Int>> = emptyList()
    private var memoryPressure by mutableIntStateOf(0)

    private val epdRefreshManager get() = profileBinding.runtime.component.epdRefreshManager()
    private val audioPlaybackManager get() = profileBinding.runtime.component.audioPlayback()
    private val lastOpenedBookStore get() = profileBinding.runtime.component.lastOpenedBookStore()
    private val hearthPreferences get() = profileBinding.runtime.component.preferencesFacade()
    private val pageTurnStore get() = profileBinding.runtime.component.readerPageTurnStore()

    fun refreshEinkAfterPageTurn() {
        if (themeViewModel.themeState.value.einkProfile.active) {
            epdRefreshManager.requestPageTurnRefresh(window.decorView, isFullPageBoundary = true)
        }
    }

    companion object {
        private const val EXTRA_BOOK_ID = "bookId"
        private const val EXTRA_BOOK_SOURCE = "bookSource"
        private const val EXTRA_CONNECTION_ID = "connectionId"
        private const val EXTRA_TITLE = "title"
        private const val EXTRA_AUTHOR = "author"
        private const val EXTRA_FORMAT = "format"
        private const val EXTRA_LOCATOR = "locator"
        private const val STATE_PAGE = "comic.page"
        private const val MEMORY_PRESSURE_LEVEL = 10

        fun createIntent(
            context: Context,
            bookId: String,
            bookSource: BookSource,
            connectionId: String? = null,
            title: String,
            author: String,
            format: String?,
            locator: String?,
        ): Intent = Intent(context, ComicReaderActivity::class.java).apply {
            com.enve.app.profiles.ProfileActivityBinding.capture(context, this)
            putExtra(EXTRA_BOOK_ID, bookId)
            putExtra(EXTRA_BOOK_SOURCE, bookSource.name)
            if (connectionId != null) {
                putExtra(EXTRA_CONNECTION_ID, connectionId)
            }
            putExtra(EXTRA_TITLE, title)
            putExtra(EXTRA_AUTHOR, author)
            if (format != null) putExtra(EXTRA_FORMAT, format)
            if (locator != null) putExtra(EXTRA_LOCATOR, locator)
        }
    }

    @Suppress("DEPRECATION")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        profileBinding = com.enve.app.profiles.ProfileActivityBinding.attach(this, profileCoordinator, profileLifecycle) {
            vm.checkpointForProfileSwitch()
        } ?: run { finish(); return }


        WindowCompat.setDecorFitsSystemWindows(window, false)
        window.statusBarColor = android.graphics.Color.BLACK
        window.navigationBarColor = android.graphics.Color.BLACK
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        insetsController = WindowInsetsControllerCompat(window, window.decorView)
        insetsController.systemBarsBehavior =
            WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE

        val bookId = intent.getStringExtra(EXTRA_BOOK_ID) ?: run {
            finish()
            return
        }
        val bookSource = intent.getStringExtra(EXTRA_BOOK_SOURCE)
            ?.let { runCatching { BookSource.valueOf(it) }.getOrNull() }
            ?: BookSource.GRIMMORY
        val connectionId = intent.getStringExtra(EXTRA_CONNECTION_ID)
        if (savedInstanceState == null) {
            lifecycleScope.launch { lastOpenedBookStore.record(bookId, bookSource, connectionId) }
        }
        val format = ReaderFormat.fromServerType(intent.getStringExtra(EXTRA_FORMAT))
            .takeIf { it.isComic }
            ?: ReaderFormat.CBZ

        vm.initialize(
            ComicReaderArgs(
                bookId = bookId,
                bookSource = bookSource,
                connectionId = connectionId,
                title = intent.getStringExtra(EXTRA_TITLE).orEmpty(),
                author = intent.getStringExtra(EXTRA_AUTHOR).orEmpty(),
                format = format,
                locator = intent.getStringExtra(EXTRA_LOCATOR),
                restoredPage = savedInstanceState?.takeIf { it.containsKey(STATE_PAGE) }?.getInt(STATE_PAGE),
            ),
        )

        setContent {
            val state by vm.state.collectAsStateWithLifecycle()
            val themeState by themeViewModel.themeState.collectAsStateWithLifecycle()
            val uiTextScale by hearthPreferences.uiTextScale.collectAsStateWithLifecycle(initialValue = 1f)
            val paletteStyle by hearthPreferences.paletteStyle.collectAsStateWithLifecycle(
                initialValue = HearthPaletteStyle.PARCHMENT,
            )
            val readNextEnabled by hearthPreferences.readNextEnabled.collectAsStateWithLifecycle(initialValue = true)
            val readNextPosition by hearthPreferences.readNextPosition.collectAsStateWithLifecycle(
                initialValue = ReadNextPosition.BOTTOM,
            )
            val restReminder = com.enve.app.ui.screens.reader.rememberReaderRestReminderSpec(hearthPreferences)
            val reduceMotion by hearthPreferences.reduceMotion.collectAsStateWithLifecycle(initialValue = false)
            val pageTurnStyle by pageTurnStore.style.collectAsStateWithLifecycle(initialValue = ReaderPageTurnStyle.STANDARD)

            val chromeVisible = (state.pages.isEmpty()) || (state.error != null) || state.showSettingsSheet

            LaunchedEffect(chromeVisible) {
                if (chromeVisible) {
                    insetsController.show(WindowInsetsCompat.Type.systemBars())
                } else {
                    insetsController.hide(WindowInsetsCompat.Type.systemBars())
                }
            }

            LaunchedEffect(readNextEnabled) { vm.setReadNextEnabled(readNextEnabled) }

            LaunchedEffect(state.pendingNextIssue) {
                state.pendingNextIssue?.let { next ->
                    startActivity(readerIntentForBook(next))
                    finish()
                }
            }

            LaunchedEffect(state.settings.brightness) {
                val lp = window.attributes
                lp.screenBrightness = if (state.settings.brightness < 0f) {
                    WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
                } else {
                    state.settings.brightness.coerceIn(0.05f, 1f)
                }
                window.attributes = lp
            }

            com.enve.hearth.design.HearthUiTextScale(uiTextScale) {
                EnveTheme(
                    appTheme = themeState.effectiveAppTheme,
                    themeColor = themeState.themeColor,
                    dynamicBackgroundEnabled = themeState.dynamicBackgroundEnabled,
                    einkProfile = themeState.einkProfile,
                ) {
                    CompositionLocalProvider(LocalHearthReducedMotion provides reduceMotion) {
                        ComicReaderScreen(
                            state = state,
                            paletteStyle = paletteStyle,
                            readNextEnabled = readNextEnabled,
                            readNextPosition = readNextPosition,
                            restReminder = restReminder,
                            pageTurnStyle = pageTurnStyle,
                            onPageTurnStyleChange = ::savePageTurnStyle,
                            onSettingsChange = vm::updateSettings,
                            onDirectionChange = vm::setReadingDirection,
                            onDefaultDirectionChange = vm::setDefaultReadingDirection,
                            onBack = { finish() },
                            onPageChange = vm::showPage,
                            onPagesNeeded = vm::requestPages,
                            onPageEntriesChange = {
                                pageEntries = it
                                vm.updatePageEntries(it)
                            },
                            onToggleBookmark = vm::toggleBookmark,
                            onOpenSettings = vm::openSettingsSheet,
                            onCloseSettings = vm::closeSettingsSheet,
                            onOpenNextInSeries = vm::openNextIssue,
                            onRequestSeriesFinish = vm::requestSeriesFinish,
                            onDismissSeriesPrompt = vm::dismissSeriesPrompt,
                            onOpenIssuePanel = vm::openIssuePanel,
                            onContinueSeriesChange = vm::setContinueSeries,
                            onInspectPowerChange = vm::setInspectPower,
                            onInspectContrastChange = vm::setInspectContrast,
                            memoryPressure = memoryPressure,
                        )
                    }
                }
            }
        }
    }

    private fun savePageTurnStyle(style: ReaderPageTurnStyle) {
        profileBinding.runtime.component.resources().scope.launch { pageTurnStore.save(style) }
    }

    override fun onPause() {
        super.onPause()
        if (!::profileBinding.isInitialized || profileBinding.retired) return
        vm.syncProgress()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        if (!::profileBinding.isInitialized || profileBinding.retired) return
        val state = vm.state.value
        if (state.pages.isNotEmpty()) outState.putInt(STATE_PAGE, state.currentPage)
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= MEMORY_PRESSURE_LEVEL) releaseBuffers()
    }

    override fun onLowMemory() {
        super.onLowMemory()
        releaseBuffers()
    }

    private fun releaseBuffers() {
        if (!::profileBinding.isInitialized || profileBinding.retired) return
        memoryPressure++
        vm.onMemoryPressure()
    }

    override fun onDestroy() {
        if (::profileBinding.isInitialized && !profileBinding.retired && isFinishing) vm.endStreamingSession()
        super.onDestroy()
    }

    @SuppressLint("RestrictedApi")
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val audioActive = audioPlaybackManager.state.value.isPlaying
        val volumeNav = vm.state.value.settings.volumeButtonNavigation
        val direction = ReaderHardwareKeyPolicy.directionFor(
            keyCode = event.keyCode,
            volumeButtonNavigation = volumeNav,
            audioActive = audioActive,
        )
        if (direction != null) {
            val state = vm.state.value
            if (state.pages.isNotEmpty() && ReaderHardwareKeyPolicy.shouldTriggerTurn(event.action, event.repeatCount)) {
                val isRtl = state.settings.readingDirection == ComicReadingDirection.RIGHT_TO_LEFT
                val offset = if (direction == ReaderPageKeyDirection.FORWARD) 1 else -1
                val step = if (isRtl) -offset else offset
                val entryIndex = pageEntries.indexOfFirst { state.currentPage in it }
                if (entryIndex < 0) {
                    vm.showPage(state.currentPage + step)
                } else if (entryIndex + step == pageEntries.size) {
                    vm.requestSeriesFinish()
                } else {
                    pageEntries.getOrNull(entryIndex + step)?.let { vm.showPage(it.first()) }
                }
            }
            return true
        }
        return super.dispatchKeyEvent(event)
    }

}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ComicReaderScreen(
    state: ComicReaderUiState,
    paletteStyle: HearthPaletteStyle,
    readNextEnabled: Boolean,
    readNextPosition: ReadNextPosition,
    restReminder: com.enve.app.ui.screens.reader.ReaderRestReminderSpec,
    pageTurnStyle: ReaderPageTurnStyle,
    onPageTurnStyleChange: (ReaderPageTurnStyle) -> Unit,
    onSettingsChange: (ComicReaderSettings) -> Unit,
    onDefaultDirectionChange: (ComicReadingDirection) -> Unit,
    onDirectionChange: (ComicReadingDirection?) -> Unit,
    onBack: () -> Unit,
    onPageChange: (Int) -> Unit,
    onPagesNeeded: (List<Int>) -> Unit,
    onPageEntriesChange: (List<List<Int>>) -> Unit,
    onToggleBookmark: (Int) -> Unit,
    onOpenSettings: () -> Unit,
    onCloseSettings: () -> Unit,
    onOpenNextInSeries: (Book) -> Unit,
    onRequestSeriesFinish: () -> Unit,
    onDismissSeriesPrompt: () -> Unit,
    onOpenIssuePanel: () -> Unit,
    onContinueSeriesChange: (Boolean) -> Unit,
    onInspectPowerChange: (ComicInspectPower) -> Unit,
    onInspectContrastChange: (Boolean) -> Unit,
    memoryPressure: Int,
) {
    val baseSettings = state.settings

    val settings = if (com.enve.app.ui.theme.EnveTheme.isEink) {
        baseSettings.copy(
            progressionMode = ComicProgressionMode.PAGED,
            zoomEnabled = false,
            backgroundTheme = ComicBackgroundTheme.WHITE,
        )
    } else {
        baseSettings
    }
    val bgColor = Color(settings.backgroundTheme.argb)
    val configuration = LocalConfiguration.current
    val isLandscape = configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
    val spreadActive = state.pages.size > 1 &&
        settings.progressionMode == ComicProgressionMode.PAGED &&
        settings.spreadMode != ComicSpreadMode.OFF &&
        (settings.spreadMode == ComicSpreadMode.ON || isLandscape)
    val pageEntries = remember(state.pages.size, spreadActive, state.widePages) {
        buildPageEntries(state.pages.size, spreadActive, state.widePages)
    }
    LaunchedEffect(pageEntries) { onPageEntriesChange(pageEntries) }
    val currentEntryIndex = remember(state.currentPage, pageEntries) {
        pageEntries.indexOfFirst { state.currentPage in it }.coerceAtLeast(0)
    }
    val currentEntry = pageEntries.getOrElse(currentEntryIndex) {
        listOf(state.currentPage.coerceIn(0, state.pages.lastIndex.coerceAtLeast(0)))
    }

    var showChrome by remember { mutableStateOf(value = true) }
    var flatReference by rememberSaveable { mutableStateOf(false) }
    var showUpcoming by rememberSaveable { mutableStateOf(false) }
    var heldPage by rememberSaveable { mutableStateOf<Int?>(null) }
    var furthestPage by rememberSaveable { mutableIntStateOf(-1) }
    var inspectPinned by rememberSaveable { mutableStateOf(false) }
    val inspect = remember { ComicInspectState() }
    val einkActive = com.enve.app.ui.theme.EnveTheme.isEink
    BackHandler(enabled = inspectPinned) { inspectPinned = false }
    val reduceMotion = LocalHearthReducedMotion.current
    val animatorsEnabled = ValueAnimator.areAnimatorsEnabled()

    LaunchedEffect(currentEntry, state.pages.size) {
        if (state.pages.isNotEmpty()) furthestPage = maxOf(furthestPage, currentEntry.max())
    }

    val chromeVisible = showChrome || state.pages.isEmpty() || state.error != null

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(bgColor),
    ) {

        when {
            state.error != null -> {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(
                        text = state.error,
                        color = Color.White,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.padding(24.dp),
                    )
                }
            }
            state.pages.isNotEmpty() && settings.progressionMode == ComicProgressionMode.VERTICAL_STRIP -> {
                ComicVerticalStrip(
                    pages = state.pages,
                    availablePages = state.availablePages,
                    currentPage = state.currentPage,
                    fit = settings.pageFit,
                    bgColor = bgColor,
                    onPageVisible = onPageChange,
                    onToggleChrome = { showChrome = !showChrome },
                    onPagesNeeded = onPagesNeeded,
                    inspect = inspect,
                    inspectPinned = inspectPinned,
                    modifier = Modifier.fillMaxSize(),
                )
            }
            state.pages.isNotEmpty() -> {
                ComicHorizontalPager(
                    pages = state.pages,
                    entries = pageEntries,
                    availablePages = state.availablePages,
                    widePages = state.widePages,
                    currentPage = state.currentPage,
                    spreadActive = spreadActive,
                    settings = settings,
                    bgColor = bgColor,
                    flatReference = flatReference,
                    curlEnabled = !flatReference && ReaderPageCurlPolicy.shouldCurl(
                        style = pageTurnStyle,
                        animatedPageTurns = true,
                        scrollMode = false,
                        reduceMotion = reduceMotion,
                        animatorsEnabled = animatorsEnabled,
                        einkActive = einkActive,
                    ),
                    quiet = reduceMotion || einkActive || !animatorsEnabled,
                    highContrast = einkActive,
                    onPageChange = onPageChange,
                    onToggleChrome = { showChrome = !showChrome },
                    tapZoneWidth = state.tapZoneWidth,
                    onPagesNeeded = onPagesNeeded,
                    onTurnPastEnd = onRequestSeriesFinish,
                    inspect = inspect,
                    inspectPinned = inspectPinned,
                    onToggleInspect = { inspectPinned = !inspectPinned },
                    memoryPressure = memoryPressure,
                    modifier = Modifier.fillMaxSize(),
                )
            }
            else -> {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        CircularProgressIndicator(color = MaterialTheme.colorScheme.primary)
                        Spacer(Modifier.height(16.dp))
                        Text(state.loadingText, color = Color.White.copy(alpha = 0.9f))
                        if (state.loadingProgress != null) {
                            Spacer(Modifier.height(8.dp))
                            Text("${state.loadingProgress}%", color = Color.White.copy(alpha = 0.55f), fontSize = 13.sp)
                        }
                    }
                }
            }
        }

        val continuation = state.seriesContinuation
        val nextBook = continuation?.next
        val onLastPage = state.pages.isNotEmpty() && currentEntry.max() >= state.pages.lastIndex
        val chromePalette = comicChromePalette(settings.backgroundTheme, einkActive, paletteStyle)
        CompositionLocalProvider(
            LocalHearth provides chromePalette,
            LocalHearthEink provides hearthEinkFor(chromePalette, einkActive),
        ) {
            ComicInspectOverlay(
                state = inspect,
                pinned = inspectPinned,
                power = state.inspectPower,
                contrast = state.inspectContrast,
                memoryPressure = memoryPressure,
            )
        }

        com.enve.app.ui.screens.reader.HearthComicChrome(
            state = state,
            onDefaultDirectionChange = onDefaultDirectionChange,
            visiblePageIndices = currentEntry,
            chromeVisible = chromeVisible,
            einkActive = com.enve.app.ui.theme.EnveTheme.isEink,
            paletteStyle = paletteStyle,
            onBack = onBack,
            onToggleBookmark = { onToggleBookmark(state.currentPage) },
            onOpenSettings = onOpenSettings,
            onCloseSettings = onCloseSettings,
            onSettingsChange = onSettingsChange,
            onDirectionChange = onDirectionChange,
            onPageChange = onPageChange,
            restReminder = restReminder,
            entries = pageEntries,
            furthestPage = furthestPage,
            navigation = com.enve.app.ui.screens.reader.ComicChromeNavigation(
                heldPage = heldPage,
                onJump = { page ->
                    if (heldPage == null) heldPage = state.currentPage
                    onPageChange(page)
                },
                onStep = { delta ->
                    ComicSpreadNavigation.stepTarget(pageEntries, state.currentPage, delta)?.let(onPageChange)
                },
                onHold = { heldPage = state.currentPage },
                onReturn = {
                    heldPage?.let(onPageChange)
                    heldPage = null
                },
                onClearHold = { heldPage = null },
            ),
            session = com.enve.app.ui.screens.reader.ComicSessionOptions(
                flatReference = flatReference,
                showUpcoming = showUpcoming,
                pageTurnStyle = pageTurnStyle,
                onFlatReferenceChange = { flatReference = it },
                onShowUpcomingChange = { showUpcoming = it },
                onPageTurnStyleChange = onPageTurnStyleChange,
            ),
            inspect = com.enve.app.ui.screens.reader.ComicInspectControls(
                pinned = inspectPinned,
                power = state.inspectPower,
                contrast = state.inspectContrast,
                onPinnedChange = { inspectPinned = it },
                onPowerChange = onInspectPowerChange,
                onContrastChange = onInspectContrastChange,
            ),
            issue = com.enve.app.ui.screens.reader.ComicIssueControls(
                panelVisible = state.seriesPromptVisible,
                finished = onLastPage,
                onOpenPanel = onOpenIssuePanel,
                onDismiss = onDismissSeriesPrompt,
                onContinue = onOpenNextInSeries,
                onContinueSeriesChange = onContinueSeriesChange,
            ),
        )

        if (continuation != null && nextBook != null && onLastPage && readNextEnabled &&
            !state.seriesPromptVisible && !inspectPinned
        ) {
            NextInSeriesButton(
                book = nextBook,
                onClick = {
                    val confirm = continuation.needsConfirmation || continuation.hasIssues ||
                        state.continuation.stops.isNotEmpty() || !state.continuation.canOpen
                    if (confirm) onOpenIssuePanel() else onOpenNextInSeries(nextBook)
                },
                modifier = Modifier
                    .align(
                        if (readNextPosition == ReadNextPosition.TOP) {
                            Alignment.TopCenter
                        } else {
                            Alignment.BottomCenter
                        },
                    )
                    .padding(
                        top = if (readNextPosition == ReadNextPosition.TOP) 96.dp else 0.dp,
                        bottom = if (readNextPosition == ReadNextPosition.BOTTOM) 96.dp else 0.dp,
                        start = 24.dp,
                        end = 24.dp,
                    ),
            )
        }
    }
}

internal fun pageLabel(indices: List<Int>, total: Int): String {
    if (indices.isEmpty()) return "…"
    val nums = indices.asSequence().map { it + 1 }.sorted().toList()
    return if (nums.size == 1) "Page ${nums.first()} of $total" else "Pages ${nums.first()}-${nums.last()} of $total"
}

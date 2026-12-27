package com.enve.app.ui.screens

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.pdf.PdfRenderer
import android.os.Build
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.provider.Settings
import android.util.LruCache
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.annotation.RequiresApi
import androidx.core.graphics.createBitmap
import androidx.core.graphics.scale
import androidx.core.view.WindowCompat
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.graphics.toAndroidRect
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.enve.app.packs.ReadingPacks
import com.enve.core.data.local.ReaderPageTurnStyle
import com.enve.core.data.model.Book
import com.enve.core.data.model.BookSource
import com.enve.core.reader.PdfReadingLayout
import com.enve.core.reader.PdfSpread
import com.enve.engine.prefs.ReadNextPosition
import com.enve.engine.theme.HearthPaletteStyle
import com.enve.app.ui.screens.reader.rememberSeriesContinuation
import com.enve.app.data.offline.offlineDownloadKey
import com.enve.app.ui.screens.reader.HearthPdfChrome
import com.enve.app.ui.screens.reader.PdfBookNotes
import com.enve.app.ui.screens.reader.PdfDirectionChoice
import com.enve.app.ui.screens.reader.PdfDocumentHintsParser
import com.enve.app.ui.screens.reader.PdfFlick
import com.enve.app.ui.screens.reader.PdfLanding
import com.enve.app.ui.screens.reader.PdfLandingPlanner
import com.enve.app.ui.screens.reader.PdfMark
import com.enve.app.ui.screens.reader.PdfMarkKind
import com.enve.app.ui.screens.reader.PdfMarkMapping
import com.enve.app.ui.screens.reader.PdfMarkPlacement
import com.enve.app.ui.screens.reader.PdfMarks
import com.enve.app.ui.screens.reader.PdfMotion
import com.enve.app.ui.screens.reader.PdfPageSlot
import com.enve.app.ui.screens.reader.PdfPaperDepth
import com.enve.app.ui.screens.reader.PdfReaderActions
import com.enve.app.ui.screens.reader.PdfReflow
import com.enve.app.ui.screens.reader.PdfReflowActions
import com.enve.app.ui.screens.reader.PdfReflowBlock
import com.enve.app.ui.screens.reader.PdfReflowPage
import com.enve.app.ui.screens.reader.PdfReflowUiState
import com.enve.app.ui.screens.reader.PdfScanCleanup
import com.enve.app.ui.screens.reader.PdfScanRange
import com.enve.app.ui.screens.reader.PdfScanState
import com.enve.app.ui.screens.reader.PdfSpreadGeometry
import com.enve.app.ui.screens.reader.PdfTextLine
import com.enve.app.ui.screens.reader.PdfTool
import com.enve.app.ui.screens.reader.PdfTurnPacer
import com.enve.app.ui.screens.reader.PdfView
import com.enve.app.ui.screens.reader.ReaderPageCurl
import com.enve.app.ui.screens.reader.ReaderPageCurlPolicy
import com.enve.app.ui.screens.reader.ReaderPageCurlRunner
import com.enve.app.viewmodel.ThemeViewModel
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.roundToInt

internal data class PdfReaderUiState(
    val title: String = "",
    val author: String = "",
    val isLoading: Boolean = true,
    val loadingText: String = "Preparing PDF…",
    val loadingProgress: Int? = null,
    val error: String? = null,
    val pageCount: Int = 0,
    val currentPage: Int = 0,
    val spread: PdfSpread = PdfSpread(0, 0),
    val layout: PdfReadingLayout = PdfReadingLayout(),
    val currentBitmap: Bitmap? = null,
    val slots: List<PdfPageSlot> = emptyList(),
    val previousBitmap: Bitmap? = null,
    val nextBitmap: Bitmap? = null,
    val meanLuminance: Float = 1f,
    val tool: PdfTool? = null,
    val reflow: PdfReflowUiState = PdfReflowUiState(),
    val notes: PdfBookNotes = PdfBookNotes(),
    val documentRightToLeft: Boolean = false,
    val flat: Boolean = false,
    val motion: PdfMotion = PdfMotion.FULL,
    val highContrast: Boolean = false,
    val flick: PdfFlick? = null,
    val returnPage: Int? = null,
    val pinned: PdfReflowBlock.Region? = null,
    val scan: PdfScanState = PdfScanState(),
) {
    val rightToLeft: Boolean get() = notes.direction.rightToLeft(documentRightToLeft)
}

private class PdfRenderedSpread(val bitmap: Bitmap, val slots: List<PdfPageSlot>, val luminance: Float)

@AndroidEntryPoint
class PdfReaderActivity : ComponentActivity() {
    @javax.inject.Inject lateinit var profileCoordinator: com.enve.app.profiles.ProfileSwitchCoordinator
    @javax.inject.Inject lateinit var profileLifecycle: com.enve.app.profiles.ProfileLifecycleRegistry
    private lateinit var profileBinding: com.enve.app.profiles.ProfileActivityBinding

    private val okHttpClient get() = profileBinding.runtime.component.httpClient()
    private val repository get() = profileBinding.runtime.component.grimmoryRepository()
    private val aggregatorRepository get() = profileBinding.runtime.component.aggregator()
    private val bookCacheDao get() = profileBinding.runtime.component.bookCacheDao()
    private val epdRefreshManager get() = profileBinding.runtime.component.epdRefreshManager()
    private val lastOpenedBookStore get() = profileBinding.runtime.component.lastOpenedBookStore()
    private val hearthPreferences get() = profileBinding.runtime.component.preferencesFacade()
    private val audioPlaybackManager get() = profileBinding.runtime.component.audioPlayback()
    private val pdfReadingPreferences get() = profileBinding.runtime.component.pdfReadingPreferencesStore()

    private var uiState by mutableStateOf(PdfReaderUiState())
    private var bookId: String = ""
    private var bookSource: BookSource = BookSource.GRIMMORY
    private var bookConnectionId: String? = null
    private val bookKey get() = Book(id = bookId, title = "", source = bookSource, connectionId = bookConnectionId).uniqueKey
    private var renderer: PdfRenderer? = null
    private var descriptor: ParcelFileDescriptor? = null
    private val renderDispatcher = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
    private var renderJob: Job? = null
    private var neighborJob: Job? = null
    private var renderGeneration = 0
    private val spreadCache = HashMap<PdfSpread, PdfRenderedSpread>()
    private val thumbnails = object : LruCache<Int, Bitmap>(THUMBNAIL_CACHE_KB) {
        override fun sizeOf(key: Int, value: Bitmap): Int = value.byteCount / 1024
    }
    private var movedSinceOpen = false
    private val themeViewModel: ThemeViewModel by viewModels { profileBinding.factory }
    private val pageCurl by lazy {
        ReaderPageCurl(this, lifecycleScope, host = { findViewById<android.view.ViewGroup>(android.R.id.content) }, viewport = { pageViewport })
    }
    private val pageTurnStore get() = profileBinding.runtime.component.readerPageTurnStore()
    private var pageTurnStyle by mutableStateOf(ReaderPageTurnStyle.STANDARD)
    private var pageViewport: android.graphics.Rect? = null
    private var reduceMotion by mutableStateOf(false)
    private val turnPacer = PdfTurnPacer()
    private var reflowJob: Job? = null
    private var scanJob: Job? = null
    private val reflowDir get() = File(profileBinding.runtime.component.storageLocations().cacheDirectory, "pdf-reflow")
    private lateinit var reflowKey: String
    private val reflowFile get() = File(reflowDir, "$reflowKey.txt")
    private val reflowPositionFile get() = File(reflowDir, "$reflowKey.pos")
    private val recognizedFile get() = File(reflowDir, "$reflowKey.ocr")
    private lateinit var notesFile: File
    private val notesLock = Mutex()
    @Volatile private var latestNotes = PdfBookNotes()
    private var reflowPages: List<PdfReflowPage> = emptyList()
    private val recognizedPages = HashMap<Int, PdfReflowPage>()
    private var restoredReflow: Pair<PdfView, Int>? = null
    private val reflowActions = PdfReflowActions(
        onToggleView = ::toggleReflowView,
        onConvert = { if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) convertAll() },
        onCancel = ::cancelConversion,
        onDismiss = { updateReflow { it.copy(sample = null, failed = null, supported = true) } },
        onDelete = ::deleteReflow,
        onAnchor = ::onReflowAnchor,
        onOpenPage = { page, anchor ->
            updateReflow { it.copy(view = PdfView.ORIGINAL, returnAnchor = anchor) }
            selectPage(page)
        },
        onReturnToText = { updateReflow { it.copy(view = PdfView.REFLOW, anchor = it.returnAnchor ?: it.anchor, returnAnchor = null) } },
        renderRegion = ::renderRegion,
    )
    private val readerActions = PdfReaderActions(
        thumbnail = ::thumbnail,
        cachedThumbnail = { thumbnails.get(it) },
        onOpenTool = { uiState = uiState.copy(tool = it) },
        onFoldTurn = { forward -> spreadTurnTarget(forward)?.let(::selectPage) },
        onFlickFinished = { uiState = uiState.copy(flick = null) },
        onReturn = ::returnToPrevious,
        onFirstPage = { landOn(0) },
        onLastPage = { landOn(uiState.pageCount - 1) },
        onToggleBookmark = ::toggleBookmark,
        onHighlight = ::toggleHighlight,
        onJumpToMark = ::jumpToMark,
        onReviewMark = ::reviewMark,
        onDeleteMark = { mark -> updateNotes { notes -> notes.copy(marks = notes.marks.filterNot { it.id == mark.id }) } },
        onDirectionChange = ::changeDirection,
        onFlatChange = { flat ->
            pageCurl.cancel()
            uiState = uiState.copy(flat = flat, flick = null)
        },
        onPin = { region -> uiState = uiState.copy(pinned = region, tool = null) },
        onPinPage = { uiState = uiState.copy(pinned = PdfReflowBlock.Region(uiState.currentPage, 0f, 1f, ""), tool = null) },
        onUnpin = { uiState = uiState.copy(pinned = null) },
        onPageTap = ::coupleFromOriginal,
        onScanPreview = ::previewScan,
        onScanApply = ::applyScan,
        onScanClear = ::clearScans,
        onScanCancel = ::cancelScan,
    )

    companion object {
        private const val EXTRA_BOOK_ID = "bookId"
        private const val EXTRA_BOOK_SOURCE = "bookSource"
        private const val EXTRA_CONNECTION_ID = "connectionId"
        private const val EXTRA_TITLE = "title"
        private const val EXTRA_AUTHOR = "author"
        private const val EXTRA_LOCATOR = "locator"
        private const val STATE_PAGE = "currentPage"
        private const val STATE_FLAT = "flatReference"
        private const val STATE_RETURN_PAGE = "returnPage"
        private const val STATE_REFLOW_VIEW = "reflowView"
        private const val STATE_REFLOW_ANCHOR = "reflowAnchor"
        private const val HIGH_TEXT_CONTRAST = "high_text_contrast_enabled"
        private const val THUMBNAIL_CACHE_KB = 16 * 1024
        private const val THUMBNAIL_WIDTH = 240
        private const val ANALYSIS_WIDTH = 480
        private const val LUMINANCE_SAMPLE_WIDTH = 64
        private const val SCAN_RENDER_WIDTH = 1800
        private const val OCR_RENDER_WIDTH = 2200
        private const val MIN_SKEW_DEGREES = 0.2f
        private const val BOOKMARK_EXCERPT_CHARS = 120

        fun createIntent(
            context: Context,
            bookId: String,
            bookSource: BookSource,
            connectionId: String? = null,
            title: String,
            author: String,
            locator: String?,
        ): Intent = Intent(context, PdfReaderActivity::class.java).apply {
            com.enve.app.profiles.ProfileActivityBinding.capture(context, this)
            putExtra(EXTRA_BOOK_ID, bookId)
            putExtra(EXTRA_BOOK_SOURCE, bookSource.name)
            if (connectionId != null) putExtra(EXTRA_CONNECTION_ID, connectionId)
            putExtra(EXTRA_TITLE, title)
            putExtra(EXTRA_AUTHOR, author)
            if (locator != null) putExtra(EXTRA_LOCATOR, locator)
        }
    }

    @Suppress("DEPRECATION")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        profileBinding = com.enve.app.profiles.ProfileActivityBinding.attach(this, profileCoordinator, profileLifecycle) {
            checkpointForProfileSwitch()
        } ?: run { finish(); return }

        WindowCompat.setDecorFitsSystemWindows(window, false)

        window.statusBarColor = android.graphics.Color.BLACK
        window.navigationBarColor = android.graphics.Color.BLACK

        bookId = intent.getStringExtra(EXTRA_BOOK_ID) ?: run {
            finish()
            return
        }
        bookSource = intent.getStringExtra(EXTRA_BOOK_SOURCE)?.let { runCatching { BookSource.valueOf(it) }.getOrNull() } ?: BookSource.GRIMMORY
        bookConnectionId = intent.getStringExtra(EXTRA_CONNECTION_ID)
        notesFile = File(profileBinding.runtime.component.storageLocations().filesDirectory, "pdf-notes/${digest(bookKey)}.tsv")
        if (savedInstanceState == null) {
            lifecycleScope.launch { lastOpenedBookStore.record(bookId, bookSource, bookConnectionId) }
        }
        val title = intent.getStringExtra(EXTRA_TITLE).orEmpty()
        val author = intent.getStringExtra(EXTRA_AUTHOR).orEmpty()
        val locator = intent.getStringExtra(EXTRA_LOCATOR)
        val restoredPage = savedInstanceState?.takeIf { it.containsKey(STATE_PAGE) }?.getInt(STATE_PAGE)
        restoredReflow = savedInstanceState?.getString(STATE_REFLOW_VIEW)?.let { name ->
            PdfView.entries.firstOrNull { it.name == name }?.let { it to savedInstanceState.getInt(STATE_REFLOW_ANCHOR) }
        }

        uiState = uiState.copy(
            title = title,
            author = author,
            flat = savedInstanceState?.getBoolean(STATE_FLAT) == true,
            returnPage = savedInstanceState?.takeIf { it.containsKey(STATE_RETURN_PAGE) }?.getInt(STATE_RETURN_PAGE),
        )
        lifecycleScope.launch { pageTurnStore.style.collect { pageTurnStyle = it } }
        lifecycleScope.launch { hearthPreferences.reduceMotion.collect { reduceMotion = it } }

        setContent {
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
            val openNext: (Book) -> Unit = { next ->
                startActivity(readerIntentForBook(next))
                finish()
            }
            com.enve.hearth.design.HearthUiTextScale(uiTextScale) {
                HearthPdfChrome(
                    state = uiState.copy(motion = currentMotion(themeState.einkProfile.active)),
                    einkActive = themeState.einkProfile.active,
                    paletteStyle = paletteStyle,
                    onBack = { finish() },
                    onPrevious = { turnSpread(forward = false) },
                    onNext = { turnSpread(forward = true) },
                    onSeekPage = ::landOn,
                    onOpenAppearance = { uiState = uiState.copy(tool = PdfTool.APPEARANCE) },
                    onCloseAppearance = { uiState = uiState.copy(tool = null) },
                    onLayoutChange = { updateLayout(it) },
                    pageTurnStyle = pageTurnStyle,
                    onPageTurnStyleChange = ::savePageTurnStyle,
                    onPageViewportChanged = { pageViewport = it.toAndroidRect() },
                    continuation = rememberSeriesContinuation(
                        profileBinding.runtime.component, bookId, bookConnectionId,
                        readNextEnabled && uiState.pageCount > 0 && uiState.currentPage >= uiState.pageCount - 2,
                    ),
                    readNextPosition = readNextPosition,
                    onReadNext = openNext,
                    restReminder = restReminder,
                    reflowActions = reflowActions,
                    actions = readerActions,
                )
            }
        }

        lifecycleScope.launch {
            openPdf(locator, restoredPage)
        }
    }

    override fun onResume() {
        super.onResume()
        uiState = uiState.copy(highContrast = Settings.Secure.getInt(contentResolver, HIGH_TEXT_CONTRAST, 0) == 1)
    }

    private fun currentMotion(einkActive: Boolean = themeViewModel.themeState.value.einkProfile.active): PdfMotion = when {
        einkActive || uiState.flat -> PdfMotion.NONE
        reduceMotion || !android.animation.ValueAnimator.areAnimatorsEnabled() -> PdfMotion.REDUCED
        else -> PdfMotion.FULL
    }

    private suspend fun openPdf(locator: String?, restoredPage: Int?) {
        uiState = uiState.copy(isLoading = true, loadingText = "Opening PDF…", error = null)

        val file = try {
            val offlineFile = withContext(Dispatchers.IO) {
                profileBinding.runtime.component.comicStorage().getDownloadedFile(offlineDownloadKey(bookSource, bookConnectionId, bookId))
            }
            offlineFile ?: withContext(com.enve.core.data.remote.ConnectionScope.asContextElement(bookConnectionId)) {
                val downloadUrl = aggregatorRepository.getEbookDownloadUrl(bookId, bookSource, bookConnectionId)
                    ?: repository.getEbookDownloadUrl(bookId)
                downloadReaderFile(
                    cacheDir = profileBinding.runtime.component.storageLocations().cacheDirectory,
                    okHttpClient = okHttpClient,
                    bookId = bookId,
                    format = ReaderFormat.PDF,
                    downloadUrl = downloadUrl,
                    contentResolver = contentResolver,
                    onStatus = { status -> uiState = uiState.copy(loadingText = status) },
                    onProgress = { progress -> uiState = uiState.copy(loadingProgress = progress) },
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            uiState = uiState.copy(isLoading = false, error = "Could not open PDF: ${e.message}")
            return
        }

        if (!file.looksLikePdfFile()) {
            uiState = uiState.copy(isLoading = false, error = "Downloaded file is not a valid PDF.")
            return
        }

        try {
            descriptor = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
            renderer = PdfRenderer(descriptor!!)
        } catch (e: Exception) {
            uiState = uiState.copy(isLoading = false, error = "Could not open PDF: ${e.message}")
            return
        }

        val totalPages = renderer?.pageCount ?: 0
        if (totalPages <= 0) {
            uiState = uiState.copy(isLoading = false, error = "PDF has no readable pages.")
            return
        }

        reflowKey = withContext(Dispatchers.IO) { digest("$bookKey\u0000${file.length()}\u0000${file.lastModified()}") }
        val hints = withContext(Dispatchers.IO) { PdfDocumentHintsParser.read(file) }
        val notes = loadNotes()
        latestNotes = notes
        val layout = pdfReadingPreferences.layout(bookKey)
        uiState = uiState.copy(
            pageCount = totalPages,
            layout = layout,
            notes = notes,
            documentRightToLeft = hints.rightToLeft,
            reflow = uiState.reflow.copy(extractionAllowed = hints.extractionAllowed),
        )
        loadReflow(totalPages)
        restoredReflow?.let { (view, anchor) -> if (uiState.reflow.complete) updateReflow { it.copy(view = view, anchor = anchor) } }
        val initialPage = restoredPage?.coerceIn(0, totalPages - 1) ?: resolveInitialPage(locator, totalPages)
        selectPage(initialPage, userInitiated = false)
    }

    private suspend fun resolveInitialPage(argsLocator: String?, totalPages: Int): Int {
        val lastIndex = (totalPages - 1).coerceAtLeast(0)
        val fromArgs = parseSavedPage(argsLocator, ReaderFormat.PDF).coerceAtLeast(0)

        val cached = runCatching {
            bookCacheDao.getByIdAndConnection(bookId, bookConnectionId)
                ?: if (bookSource == BookSource.ENVE_LIBRARY) null else bookCacheDao.getById(bookId)
        }.getOrNull()
        val pending = profileBinding.runtime.component.database().pendingProgressPushDao()
            .get(bookId, bookSource.name, bookConnectionId.orEmpty(), "EBOOK")
        commandReaderPage(cached, pending, ReaderFormat.PDF, totalPages, bookKey, bookSource.name, bookConnectionId)?.let { return it }
        val fromLocalLocator = cached?.epubLocator
            ?.let { parseSavedPage(it, ReaderFormat.PDF).coerceAtLeast(0) }
            ?: 0
        val fromLocalProgress = cached?.let { pageIndexFromProgress(it.epubProgress ?: it.readProgress, totalPages) } ?: 0

        val serverSnapshot = runCatching {
            aggregatorRepository.fetchEbookProgress(
                Book(
                    id = bookId,
                    title = "",
                    source = bookSource,
                    connectionId = bookConnectionId,
                    epubLocator = cached?.epubLocator ?: argsLocator,
                )
            ).getOrNull()
        }.getOrNull()
        if (bookSource == BookSource.ENVE_LIBRARY) {
            return libraryReaderPage(ReaderFormat.PDF, totalPages, cached, argsLocator, serverSnapshot)
        }
        val fromServerLocator = serverSnapshot?.locatorJson
            ?.let { parseSavedPage(it, ReaderFormat.PDF).coerceAtLeast(0) }
            ?: 0
        val fromServerProgress = pageIndexFromProgress(serverSnapshot?.percentage, totalPages)

        return maxOf(fromArgs, fromLocalLocator, fromLocalProgress, fromServerLocator, fromServerProgress)
            .coerceIn(0, lastIndex)
    }

    private fun selectPage(pageIndex: Int, userInitiated: Boolean = true) {
        val pageCount = uiState.pageCount
        if (pageCount <= 0) return
        val page = pageIndex.coerceIn(0, pageCount - 1)
        val spread = uiState.layout.spreadContaining(page, pageCount)
        uiState = uiState.copy(currentPage = page, spread = spread)
        movedSinceOpen = movedSinceOpen || userInitiated
        renderSpread(spread)
        syncProgress()
    }

    private fun landOn(pageIndex: Int) {
        val pageCount = uiState.pageCount
        if (pageCount <= 0) return
        val target = pageIndex.coerceIn(0, pageCount - 1)
        val origin = uiState.currentPage
        val layout = uiState.layout
        val motion = if (uiState.reflow.view == PdfView.ORIGINAL) currentMotion() else PdfMotion.NONE
        when (val landing = PdfLandingPlanner.plan(origin, target, layout, pageCount, motion)) {
            is PdfLanding.Turn -> turnSpread(landing.forward, selectedPage = target)
            is PdfLanding.Flick -> {
                pageCurl.cancel()
                uiState = uiState.copy(flick = PdfFlick(System.nanoTime(), landing.forward, landing.leaves), returnPage = origin)
                selectPage(target)
            }
            PdfLanding.Direct -> {
                val current = uiState.spread
                val destination = layout.spreadContaining(target, pageCount)
                val nearby = destination == current || destination == layout.nextSpread(current, pageCount) ||
                    destination == layout.previousSpread(current, pageCount)
                if (!nearby) uiState = uiState.copy(returnPage = origin)
                selectPage(target)
            }
        }
    }

    private fun returnToPrevious() {
        val page = uiState.returnPage ?: return
        uiState = uiState.copy(returnPage = null, flick = null)
        selectPage(page)
    }

    private fun turnSpread(forward: Boolean, selectedPage: Int? = null) {
        if (spreadTurnTarget(forward) == null) return
        val calm = turnPacer.calm(System.currentTimeMillis())
        if (uiState.flick != null) uiState = uiState.copy(flick = null)
        pageCurl.turn(
            forward = forward,
            curl = calm && !uiState.flat && ReaderPageCurlPolicy.shouldCurl(
                style = pageTurnStyle,
                animatedPageTurns = true,
                scrollMode = false,
                reduceMotion = reduceMotion,
                animatorsEnabled = android.animation.ValueAnimator.areAnimatorsEnabled(),
                einkActive = themeViewModel.themeState.value.einkProfile.active,
            ) && uiState.reflow.view == PdfView.ORIGINAL,
            awaitTurn = ::renderedSpreadSignal,
            perform = { (selectedPage ?: spreadTurnTarget(forward))?.let(::selectPage) },
        )
    }

    private fun spreadTurnTarget(forward: Boolean): Int? {
        val pageCount = uiState.pageCount
        if (pageCount <= 0) return null
        return if (forward) {
            uiState.layout.pageAfterTurningForward(uiState.currentPage, pageCount)
        } else {
            uiState.layout.pageAfterTurningBackward(uiState.currentPage, pageCount)
        }
    }

    private fun renderedSpreadSignal(): suspend () -> Unit {
        val before = uiState.currentBitmap
        return {
            snapshotFlow { uiState }.first { it.currentBitmap !== before && !it.isLoading }
            delay(ReaderPageCurlRunner.PAINT_SETTLE_MS)
        }
    }

    private fun savePageTurnStyle(style: ReaderPageTurnStyle) {
        pageTurnStyle = style
        profileBinding.runtime.component.resources().scope.launch { pageTurnStore.save(style) }
    }

    private fun updateLayout(layout: PdfReadingLayout) {
        if (layout == uiState.layout) return
        val pageCount = uiState.pageCount
        val spread = if (pageCount > 0) layout.spreadContaining(uiState.currentPage, pageCount) else uiState.spread
        val spreadChanged = spread != uiState.spread
        uiState = uiState.copy(layout = layout, spread = spread)
        if (spreadChanged) renderSpread(spread)
        profileBinding.runtime.component.resources().scope.launch { pdfReadingPreferences.save(bookKey, layout) }
    }

    private fun targetWidth(): Int = (resources.displayMetrics.widthPixels * 1.25f).toInt().coerceAtLeast(1200)

    private fun invalidateRenders() {
        neighborJob?.cancel()
        spreadCache.clear()
        uiState = uiState.copy(previousBitmap = null, nextBitmap = null)
    }

    private fun renderSpread(spread: PdfSpread) {
        val pdfRenderer = renderer ?: return
        val generation = ++renderGeneration
        renderJob?.cancel()
        neighborJob?.cancel()
        spreadCache[spread]?.let { cached ->
            showRendered(spread, cached)
            prefetchNeighbors(pdfRenderer, spread, generation)
            return
        }
        renderJob = lifecycleScope.launch {
            uiState = uiState.copy(
                isLoading = true,
                loadingText = "Rendering ${pageLabel(spread.pages.toList(), uiState.pageCount).lowercase()}…",
                error = null,
            )
            try {
                val notes = uiState.notes
                val rightToLeft = uiState.rightToLeft
                val rendered = withContext(renderDispatcher) { renderSpreadBitmap(pdfRenderer, spread, targetWidth(), notes, rightToLeft) }
                spreadCache[spread] = rendered
                if (generation != renderGeneration) return@launch
                showRendered(spread, rendered)
                prefetchNeighbors(pdfRenderer, spread, generation)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (generation == renderGeneration) {
                    uiState = uiState.copy(isLoading = false, error = "Could not render PDF: ${e.message}")
                }
            }
        }
    }

    private fun showRendered(spread: PdfSpread, rendered: PdfRenderedSpread) {
        val pageCount = uiState.pageCount
        val layout = uiState.layout
        uiState = uiState.copy(
            isLoading = false,
            currentBitmap = rendered.bitmap,
            slots = rendered.slots,
            meanLuminance = rendered.luminance,
            loadingProgress = null,
            previousBitmap = layout.previousSpread(spread, pageCount)?.let { spreadCache[it]?.bitmap },
            nextBitmap = layout.nextSpread(spread, pageCount)?.let { spreadCache[it]?.bitmap },
        )
        if (themeViewModel.themeState.value.einkProfile.active) {
            epdRefreshManager.requestPageTurnRefresh(window.decorView, isFullPageBoundary = true)
        }
    }

    private fun prefetchNeighbors(pdfRenderer: PdfRenderer, spread: PdfSpread, generation: Int) {
        val pageCount = uiState.pageCount
        val layout = uiState.layout
        val neighbors = listOfNotNull(layout.nextSpread(spread, pageCount), layout.previousSpread(spread, pageCount))
        spreadCache.keys.retainAll(neighbors.toSet() + spread)
        val notes = uiState.notes
        val rightToLeft = uiState.rightToLeft
        neighborJob = lifecycleScope.launch {
            try {
                neighbors.filterNot { it in spreadCache }.forEach { neighbor ->
                    spreadCache[neighbor] = withContext(renderDispatcher) { renderSpreadBitmap(pdfRenderer, neighbor, targetWidth(), notes, rightToLeft) }
                    if (generation != renderGeneration) return@launch
                    uiState = uiState.copy(
                        previousBitmap = layout.previousSpread(spread, pageCount)?.let { spreadCache[it]?.bitmap },
                        nextBitmap = layout.nextSpread(spread, pageCount)?.let { spreadCache[it]?.bitmap },
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
            }
        }
    }

    private fun renderSpreadBitmap(
        pdfRenderer: PdfRenderer,
        spread: PdfSpread,
        targetWidth: Int,
        notes: PdfBookNotes,
        rightToLeft: Boolean,
    ): PdfRenderedSpread {
        val pages = spread.pages.toList().let { if (rightToLeft) it.reversed() else it }
        val cleaned = pages.associateWith { index ->
            notes.scanFor(index)?.takeIf { it.deskew || it.trim }?.let { cleanPage(pdfRenderer, index, it.deskew, it.trim, SCAN_RENDER_WIDTH) }
        }
        val pageSizes = pages.map { index ->
            cleaned[index]?.let { it.width to it.height }
                ?: pdfRenderer.openPage(index).use { page -> page.width.coerceAtLeast(1) to page.height.coerceAtLeast(1) }
        }
        val aspectSum = pageSizes.sumOf { (width, height) -> width.toDouble() / height }
        val height = (targetWidth / aspectSum).roundToInt().coerceAtLeast(1)
        val widths = pageSizes.map { (width, pageHeight) -> (height * width.toDouble() / pageHeight).roundToInt().coerceAtLeast(1) }
        val bitmap = createBitmap(widths.sum(), height)
        bitmap.eraseColor(android.graphics.Color.WHITE)
        val canvas = Canvas(bitmap)
        val paint = Paint(Paint.FILTER_BITMAP_FLAG)
        var left = 0
        pages.forEachIndexed { slot, index ->
            val width = widths[slot]
            val clean = cleaned[index]
            if (clean != null) {
                canvas.drawBitmap(clean, null, Rect(left, 0, left + width, height), paint)
                clean.recycle()
            } else {
                pdfRenderer.openPage(index).use { page ->
                    val transform = Matrix().apply {
                        setScale(width / page.width.toFloat(), height / page.height.toFloat())
                        postTranslate(left.toFloat(), 0f)
                    }
                    page.render(bitmap, Rect(left, 0, left + width, height), transform, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                }
            }
            left += width
        }
        return PdfRenderedSpread(bitmap, PdfSpreadGeometry.slots(pages, pageSizes, widths), meanLuminance(bitmap))
    }

    private fun renderPageBitmap(pdfRenderer: PdfRenderer, index: Int, width: Int): Bitmap = pdfRenderer.openPage(index).use { page ->
        val height = (width * page.height.toFloat() / page.width.coerceAtLeast(1)).roundToInt().coerceAtLeast(1)
        val bitmap = createBitmap(width, height)
        bitmap.eraseColor(android.graphics.Color.WHITE)
        page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
        bitmap
    }

    private fun cleanPage(pdfRenderer: PdfRenderer, index: Int, deskew: Boolean, trim: Boolean, width: Int): Bitmap {
        var page = renderPageBitmap(pdfRenderer, index, width)
        if (deskew) {
            val (luminance, sampleWidth, sampleHeight) = luminance(page)
            val degrees = PdfScanCleanup.skewDegrees(luminance, sampleWidth, sampleHeight)
            if (abs(degrees) >= MIN_SKEW_DEGREES) {
                val straightened = createBitmap(page.width, page.height)
                straightened.eraseColor(android.graphics.Color.WHITE)
                Canvas(straightened).apply {
                    rotate(-degrees, page.width / 2f, page.height / 2f)
                    drawBitmap(page, 0f, 0f, Paint(Paint.FILTER_BITMAP_FLAG))
                }
                page.recycle()
                page = straightened
            }
        }
        if (trim) {
            val (luminance, sampleWidth, sampleHeight) = luminance(page)
            PdfScanCleanup.inkBounds(luminance, sampleWidth, sampleHeight)?.let { bounds ->
                val scale = page.width.toFloat() / sampleWidth
                val left = (bounds.left * scale).toInt().coerceIn(0, page.width - 1)
                val top = (bounds.top * scale).toInt().coerceIn(0, page.height - 1)
                val right = ((bounds.right + 1) * scale).roundToInt().coerceIn(left + 1, page.width)
                val bottom = ((bounds.bottom + 1) * scale).roundToInt().coerceIn(top + 1, page.height)
                val cropped = Bitmap.createBitmap(page, left, top, right - left, bottom - top)
                if (cropped !== page) page.recycle()
                page = cropped
            }
        }
        return page
    }

    private fun luminance(bitmap: Bitmap): Triple<IntArray, Int, Int> {
        val scale = (ANALYSIS_WIDTH.toFloat() / bitmap.width).coerceAtMost(1f)
        val width = (bitmap.width * scale).roundToInt().coerceAtLeast(1)
        val height = (bitmap.height * scale).roundToInt().coerceAtLeast(1)
        val small = bitmap.scale(width, height)
        val pixels = IntArray(width * height)
        small.getPixels(pixels, 0, width, 0, 0, width, height)
        if (small !== bitmap) small.recycle()
        return Triple(IntArray(pixels.size) { PdfPaperDepth.luminance(pixels[it]) }, width, height)
    }

    private fun meanLuminance(bitmap: Bitmap): Float {
        val width = LUMINANCE_SAMPLE_WIDTH.coerceAtMost(bitmap.width)
        val height = (bitmap.height * width.toFloat() / bitmap.width).roundToInt().coerceAtLeast(1)
        val small = bitmap.scale(width, height)
        val pixels = IntArray(width * height)
        small.getPixels(pixels, 0, width, 0, 0, width, height)
        if (small !== bitmap) small.recycle()
        return PdfPaperDepth.meanLuminance(pixels)
    }

    private suspend fun thumbnail(page: Int): Bitmap? {
        thumbnails.get(page)?.let { return it }
        val pdfRenderer = renderer ?: return null
        if (page !in 0 until uiState.pageCount) return null
        renderJob?.join()
        val bitmap = withContext(renderDispatcher) { renderPageBitmap(pdfRenderer, page, THUMBNAIL_WIDTH) }
        thumbnails.put(page, bitmap)
        return bitmap
    }

    private fun updateReflow(transform: (PdfReflowUiState) -> PdfReflowUiState) {
        uiState = uiState.copy(reflow = transform(uiState.reflow))
    }

    private fun toggleReflowView() {
        val reflow = uiState.reflow
        when {
            reflow.view == PdfView.REFLOW -> updateReflow { it.copy(view = PdfView.ORIGINAL) }
            reflow.readable -> updateReflow { it.copy(view = PdfView.REFLOW, returnAnchor = null) }
            !reflow.extractionAllowed -> updateReflow { it.copy(failed = EXTRACTION_BLOCKED) }
            reflowJob?.isActive == true || reflow.converting || reflow.sample != null -> Unit
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM -> sampleReflow()
            else -> updateReflow { it.copy(supported = false) }
        }
    }

    @RequiresApi(Build.VERSION_CODES.VANILLA_ICE_CREAM)
    private fun sampleReflow() {
        val pdfRenderer = renderer ?: return
        reflowJob = lifecycleScope.launch {
            try {
                val sample = PdfReflow.samplePages(uiState.pageCount).map { withContext(renderDispatcher) { extractPage(pdfRenderer, it) } }
                updateReflow { it.copy(sample = sample) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                updateReflow { it.copy(failed = "Could not read PDF text: ${e.message}") }
            }
        }
    }

    @RequiresApi(Build.VERSION_CODES.VANILLA_ICE_CREAM)
    private fun convertAll() {
        val pdfRenderer = renderer ?: return
        if (!uiState.reflow.extractionAllowed) {
            updateReflow { it.copy(failed = EXTRACTION_BLOCKED) }
            return
        }
        reflowJob?.cancel()
        updateReflow { it.copy(sample = null, failed = null, converting = true, convertedCount = 0, complete = false, blocks = emptyList()) }
        reflowJob = lifecycleScope.launch {
            try {
                val pages = ArrayList<PdfReflowPage>(uiState.pageCount)
                val blocks = ArrayList<PdfReflowBlock>()
                repeat(uiState.pageCount) { index ->
                    renderJob?.join()
                    val extracted = withContext(renderDispatcher) { extractPage(pdfRenderer, index) }
                    val page = PdfReflow.merge(listOf(extracted), recognizedPages).single()
                    pages.add(page)
                    blocks.addAll(page.blocks)
                    val snapshot = blocks.toList()
                    updateReflow { it.copy(convertedCount = index + 1, blocks = snapshot) }
                }
                val bytes = withContext(Dispatchers.IO) {
                    reflowDir.mkdirs()
                    reflowFile.writeText(PdfReflow.encode(pages))
                    reflowFile.length() + recognizedFile.length()
                }
                reflowPages = pages
                val anchor = blocks.indexOfFirst { it is PdfReflowBlock.Boundary && it.page == uiState.currentPage }
                updateReflow {
                    it.copy(
                        blocks = blocks,
                        converting = false,
                        complete = true,
                        derivedBytes = bytes,
                        view = PdfView.REFLOW,
                        anchor = if (it.view == PdfView.REFLOW) it.anchor else anchor.coerceAtLeast(0),
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                updateReflow { it.copy(converting = false, convertedCount = 0, blocks = emptyList(), view = PdfView.ORIGINAL, failed = "Conversion stopped: ${e.message}") }
            }
        }
    }

    @RequiresApi(Build.VERSION_CODES.VANILLA_ICE_CREAM)
    private fun extractPage(pdfRenderer: PdfRenderer, index: Int): PdfReflowPage = pdfRenderer.openPage(index).use { page ->
        val width = page.width.coerceAtLeast(1).toFloat()
        val height = page.height.coerceAtLeast(1).toFloat()
        var geometric = true
        val lines = page.textContents.flatMap { content ->
            val texts = content.text.split('\n')
            val bounds = content.bounds
            if (bounds.size == texts.size) {
                texts.zip(bounds) { text, box -> PdfTextLine(text, box.left / width, box.top / height, box.right / width, box.bottom / height) }
            } else {
                geometric = false
                texts.map { PdfTextLine(it, 0f, 0f, 1f, 0f) }
            }
        }
        PdfReflow.page(index, lines, geometric, page.imageContents.size)
    }

    private fun cancelConversion() {
        reflowJob?.cancel()
        updateReflow { it.copy(converting = false, convertedCount = 0, blocks = emptyList(), view = PdfView.ORIGINAL) }
    }

    private fun deleteReflow() {
        reflowJob?.cancel()
        reflowPages = emptyList()
        recognizedPages.clear()
        uiState = uiState.copy(reflow = PdfReflowUiState(extractionAllowed = uiState.reflow.extractionAllowed), tool = null)
        lifecycleScope.launch(Dispatchers.IO) {
            reflowFile.delete()
            reflowPositionFile.delete()
            recognizedFile.delete()
        }
    }

    private fun onReflowAnchor(index: Int) {
        updateReflow { it.copy(anchor = index, focus = null) }
        val page = uiState.reflow.blocks.getOrNull(index)?.page ?: return
        if (uiState.reflow.view == PdfView.REFLOW && page != uiState.currentPage) selectPage(page)
    }

    private fun coupleFromOriginal(page: Int, x: Float, y: Float) {
        val reflow = uiState.reflow
        val index = PdfReflow.blockAt(reflow.blocks, page, x, y)
            ?: reflow.blocks.indexOfFirst { it is PdfReflowBlock.Boundary && it.page == page }.takeIf { it >= 0 }
            ?: return
        updateReflow { it.copy(anchor = index, focus = index, focusSerial = it.focusSerial + 1) }
        if (page != uiState.currentPage) selectPage(page)
    }

    private suspend fun loadReflow(pageCount: Int) {
        val stored = withContext(Dispatchers.IO) {
            val recognized = recognizedFile.takeIf { it.exists() }?.let { file ->
                try {
                    PdfReflow.decode(file.readText())
                } catch (e: Exception) {
                    file.delete()
                    null
                }
            }.orEmpty()
            if (!reflowFile.exists()) return@withContext Triple(recognized, null, null)
            val pages = try {
                PdfReflow.decode(reflowFile.readText())
            } catch (e: Exception) {
                reflowFile.delete()
                return@withContext Triple(recognized, null, null)
            }
            val position = reflowPositionFile.takeIf { it.exists() }?.readText()?.split('\t')
            Triple(recognized, pages to reflowFile.length() + recognizedFile.length(), position)
        }
        val (recognized, converted, position) = stored
        recognized.forEach { recognizedPages[it.page] = it }
        val (pages, bytes) = converted ?: return
        if (pages.size != pageCount) return
        reflowPages = pages
        updateReflow {
            it.copy(
                blocks = pages.flatMap { page -> page.blocks },
                convertedCount = pages.size,
                complete = true,
                derivedBytes = bytes,
                view = position?.getOrNull(0)?.let { name -> PdfView.entries.firstOrNull { view -> view.name == name } } ?: PdfView.ORIGINAL,
                anchor = position?.getOrNull(1)?.toIntOrNull() ?: 0,
            )
        }
    }

    private suspend fun renderRegion(region: PdfReflowBlock.Region): Bitmap? {
        val pdfRenderer = renderer ?: return null
        val width = resources.displayMetrics.widthPixels.coerceIn(1, 2048)
        val top = (region.top - 0.01f).coerceAtLeast(0f)
        val bottom = (region.bottom + 0.01f).coerceAtMost(1f)
        return withContext(renderDispatcher) {
            pdfRenderer.openPage(region.page).use { page ->
                val fullHeight = width * page.height.toFloat() / page.width.coerceAtLeast(1)
                val bitmap = createBitmap(width, (fullHeight * (bottom - top)).roundToInt().coerceIn(1, 4096))
                bitmap.eraseColor(android.graphics.Color.WHITE)
                val transform = Matrix().apply {
                    setScale(width / page.width.toFloat(), fullHeight / page.height)
                    postTranslate(0f, -top * fullHeight)
                }
                page.render(bitmap, null, transform, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                bitmap
            }
        }
    }

    private suspend fun loadNotes(): PdfBookNotes = withContext(Dispatchers.IO) {
        val file = notesFile
        if (!file.exists()) return@withContext PdfBookNotes()
        try {
            PdfMarks.decode(file.readText())
        } catch (e: Exception) {
            PdfBookNotes()
        }
    }

    private fun updateNotes(transform: (PdfBookNotes) -> PdfBookNotes) {
        val notes = transform(uiState.notes)
        uiState = uiState.copy(notes = notes)
        latestNotes = notes
        val file = notesFile
        profileBinding.runtime.component.resources().scope.launch(Dispatchers.IO) {
            notesLock.withLock {
                file.parentFile?.mkdirs()
                file.writeText(PdfMarks.encode(latestNotes))
            }
        }
    }

    private fun toggleBookmark() {
        if (uiState.pageCount <= 0) return
        val spreadPages = uiState.spread.pages
        val existing = uiState.notes.marks.filter { it.kind == PdfMarkKind.BOOKMARK && it.page in spreadPages }
        if (existing.isNotEmpty()) {
            val ids = existing.map { it.id }.toSet()
            updateNotes { notes -> notes.copy(marks = notes.marks.filterNot { it.id in ids }) }
            return
        }
        val page = uiState.currentPage
        val excerpt = uiState.reflow.blocks.asSequence().filterIsInstance<PdfReflowBlock.Paragraph>()
            .firstOrNull { it.page == page }?.text?.take(BOOKMARK_EXCERPT_CHARS).orEmpty()
        val mark = PdfMark(UUID.randomUUID().toString(), PdfMarkKind.BOOKMARK, page, excerpt, System.currentTimeMillis())
        updateNotes { notes -> notes.copy(marks = notes.marks + mark) }
    }

    private fun toggleHighlight(index: Int) {
        val blocks = uiState.reflow.blocks
        val paragraph = blocks.getOrNull(index) as? PdfReflowBlock.Paragraph ?: return
        val existing = uiState.notes.marks.filter { it.kind == PdfMarkKind.HIGHLIGHT && PdfMarks.map(it, blocks).block == index }
        if (existing.isNotEmpty()) {
            val ids = existing.map { it.id }.toSet()
            updateNotes { notes -> notes.copy(marks = notes.marks.filterNot { it.id in ids }) }
            return
        }
        val mark = PdfMark(
            id = UUID.randomUUID().toString(),
            kind = PdfMarkKind.HIGHLIGHT,
            page = paragraph.page,
            quote = paragraph.text.take(PdfMarks.QUOTE_LIMIT),
            createdAt = System.currentTimeMillis(),
            band = paragraph.band,
        )
        updateNotes { notes -> notes.copy(marks = notes.marks + mark) }
    }

    private fun reviewMark(mark: PdfMark, placement: PdfMarkPlacement?) {
        updateNotes { notes ->
            notes.copy(marks = notes.marks.map { if (it.id == mark.id) it.copy(placement = placement, kept = placement == null) else it })
        }
    }

    private fun jumpToMark(mapping: PdfMarkMapping) {
        val block = mapping.block
        uiState = uiState.copy(tool = null)
        if (block != null && uiState.reflow.view == PdfView.REFLOW && uiState.reflow.readable) {
            updateReflow { it.copy(anchor = block, focus = block, focusSerial = it.focusSerial + 1) }
            val page = uiState.reflow.blocks[block].page
            if (page != uiState.currentPage) selectPage(page)
        } else {
            landOn(mapping.mark.page)
        }
    }

    private fun changeDirection(choice: PdfDirectionChoice) {
        if (choice == uiState.notes.direction) return
        pageCurl.cancel()
        updateNotes { it.copy(direction = choice) }
        invalidateRenders()
        if (uiState.pageCount > 0) renderSpread(uiState.spread)
    }

    private fun updateScan(transform: (PdfScanState) -> PdfScanState) {
        uiState = uiState.copy(scan = transform(uiState.scan))
    }

    private fun previewScan(range: PdfScanRange) {
        val pdfRenderer = renderer ?: return
        updateScan { it.copy(previewing = true, message = null) }
        lifecycleScope.launch {
            try {
                renderJob?.join()
                val (original, cleaned) = withContext(renderDispatcher) {
                    renderPageBitmap(pdfRenderer, range.first, SCAN_RENDER_WIDTH) to
                        cleanPage(pdfRenderer, range.first, range.deskew, range.trim, SCAN_RENDER_WIDTH)
                }
                updateScan { it.copy(original = original, cleaned = cleaned, previewPage = range.first, previewing = false) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                updateScan { it.copy(previewing = false, message = "Could not prepare a preview: ${e.message}") }
            }
        }
    }

    private fun applyScan(range: PdfScanRange) {
        if (range.deskew || range.trim) {
            updateNotes { notes -> notes.copy(scans = notes.scans.filterNot { it.first >= range.first && it.last <= range.last } + range) }
            invalidateRenders()
            renderSpread(uiState.spread)
        }
        if (range.recognize && uiState.reflow.extractionAllowed) recognize(range)
    }

    private fun clearScans() {
        updateNotes { it.copy(scans = emptyList()) }
        updateScan { PdfScanState() }
        invalidateRenders()
        renderSpread(uiState.spread)
    }

    private fun cancelScan() {
        scanJob?.cancel()
        updateScan { it.copy(recognizing = false, message = "Text recognition cancelled. Pages already recognized are kept.") }
    }

    private fun recognize(range: PdfScanRange) {
        val pdfRenderer = renderer ?: return
        scanJob?.cancel()
        val pages = (range.first..range.last).toList()
        updateScan { it.copy(recognizing = true, recognizedCount = 0, recognizeTotal = pages.size, message = null) }
        scanJob = lifecycleScope.launch {
            try {
                ReadingPacks.recognition(applicationContext)
                TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS).use { recognizer ->
                    pages.forEachIndexed { done, index ->
                        renderJob?.join()
                        val image = withContext(renderDispatcher) { cleanPage(pdfRenderer, index, range.deskew, trim = false, OCR_RENDER_WIDTH) }
                        val width = image.width.toFloat()
                        val height = image.height.toFloat()
                        val lines = try {
                            withContext(Dispatchers.Default) {
                                Tasks.await(recognizer.process(InputImage.fromBitmap(image, 0))).textBlocks.flatMap { it.lines }.mapNotNull { line ->
                                    line.boundingBox?.let { box -> PdfTextLine(line.text, box.left / width, box.top / height, box.right / width, box.bottom / height) }
                                }
                            }
                        } finally {
                            image.recycle()
                        }
                        recognizedPages[index] = PdfReflow.recognized(index, lines)
                        updateScan { it.copy(recognizedCount = done + 1) }
                    }
                }
                storeRecognized()
                updateScan { it.copy(recognizing = false, message = "Recognized text on ${pages.size} ${if (pages.size == 1) "page" else "pages"}.") }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                storeRecognized()
                updateScan { it.copy(recognizing = false, message = "Text recognition stopped: ${e.message}") }
            }
        }
    }

    private suspend fun storeRecognized() {
        val recognized = recognizedPages.values.sortedBy { it.page }
        val merged = if (reflowPages.isEmpty()) emptyList() else PdfReflow.merge(reflowPages, recognizedPages)
        val bytes = withContext(Dispatchers.IO) {
            reflowDir.mkdirs()
            recognizedFile.writeText(PdfReflow.encode(recognized))
            if (merged.isNotEmpty()) reflowFile.writeText(PdfReflow.encode(merged))
            reflowFile.length() + recognizedFile.length()
        }
        if (merged.isEmpty()) return
        reflowPages = merged
        updateReflow { it.copy(blocks = merged.flatMap { page -> page.blocks }, derivedBytes = bytes) }
    }

    private suspend fun checkpointForProfileSwitch() {
        if (uiState.pageCount <= 0 || bookId.isBlank() || !movedSinceOpen) return
        val progress = (uiState.currentPage + 1).toFloat() / uiState.pageCount
        val locator = buildPageLocator(ReaderFormat.PDF, uiState.currentPage, bookSource)
        val now = System.currentTimeMillis()
        bookCacheDao.updateUnifiedProgress(bookId, bookConnectionId, progress, -1L, locator, now)
        if (aggregatorRepository.serverSyncEnabled) profileBinding.runtime.component.database().pendingProgressPushDao().upsert(com.enve.core.data.local.PendingProgressPush(
            bookId = bookId,
            source = bookSource.name,
            connectionKey = bookConnectionId.orEmpty(),
            mediaType = com.enve.core.data.model.AppMediaType.EBOOK.name,
            percentage = progress,
            isFinished = progress >= 1f,
            createdAt = now,
        ))
    }

    private fun syncProgress() {
        if (!::profileBinding.isInitialized || profileBinding.retired || !movedSinceOpen) return
        val totalPages = uiState.pageCount.coerceAtLeast(1)
        val percentage = (uiState.currentPage + 1).toFloat() / totalPages.toFloat()
        val locator = buildPageLocator(ReaderFormat.PDF, uiState.currentPage, bookSource)
        lifecycleScope.launch {
            runCatching {
                if (bookConnectionId == null && bookSource == BookSource.GRIMMORY) {
                    repository.syncEbookProgress(bookId, percentage, locator, uiState.currentPage + 1)
                } else {
                    aggregatorRepository.syncEbookProgress(
                        bookId = bookId,
                        source = bookSource,
                        percentage = percentage,
                        locator = locator,
                        page = uiState.currentPage + 1,
                        pageCount = totalPages,
                        connectionId = bookConnectionId,
                    )
                }
            }
        }
    }

    override fun onPause() {
        super.onPause()
        pageCurl.cancel()
        if (!::profileBinding.isInitialized || profileBinding.retired) return
        val reflow = uiState.reflow
        if (reflow.complete) {
            val positionFile = reflowPositionFile
            profileBinding.runtime.component.resources().scope.launch(Dispatchers.IO) {
                positionFile.writeText("${reflow.view.name}\t${reflow.anchor}")
            }
        }
        if (!movedSinceOpen) return
        if (uiState.pageCount > 0) syncProgress()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        if (uiState.pageCount > 0) outState.putInt(STATE_PAGE, uiState.currentPage)
        outState.putBoolean(STATE_FLAT, uiState.flat)
        uiState.returnPage?.let { outState.putInt(STATE_RETURN_PAGE, it) }
        if (uiState.reflow.complete) {
            outState.putString(STATE_REFLOW_VIEW, uiState.reflow.view.name)
            outState.putInt(STATE_REFLOW_ANCHOR, uiState.reflow.anchor)
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        pageCurl.cancel()
        uiState = uiState.copy(flick = null)
        invalidateRenders()
        if (uiState.pageCount > 0) renderSpread(uiState.spread)
    }

    @SuppressLint("RestrictedApi")
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0 && uiState.pageCount > 0) {
            when {
                event.keyCode == KeyEvent.KEYCODE_MOVE_HOME -> { landOn(0); return true }
                event.keyCode == KeyEvent.KEYCODE_MOVE_END -> { landOn(uiState.pageCount - 1); return true }
                event.keyCode == KeyEvent.KEYCODE_DPAD_LEFT && event.isAltPressed && uiState.returnPage != null -> { returnToPrevious(); return true }
                event.keyCode == KeyEvent.KEYCODE_B && event.isCtrlPressed -> { toggleBookmark(); return true }
            }
        }
        val mirrored = uiState.rightToLeft && (event.keyCode == KeyEvent.KEYCODE_DPAD_LEFT || event.keyCode == KeyEvent.KEYCODE_DPAD_RIGHT)
        val direction = ReaderHardwareKeyPolicy.directionFor(
            keyCode = event.keyCode,
            volumeButtonNavigation = false,
            audioActive = audioPlaybackManager.state.value.isPlaying,
        )
        if (direction != null) {
            if (ReaderHardwareKeyPolicy.shouldTriggerTurn(event.action, event.repeatCount)) {
                val forward = (direction == ReaderPageKeyDirection.FORWARD) != mirrored
                turnSpread(forward = forward)
            }
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    override fun onDestroy() {
        pageCurl.close()
        super.onDestroy()
        renderJob?.cancel()
        neighborJob?.cancel()
        reflowJob?.cancel()
        scanJob?.cancel()
        val pdfRenderer = renderer
        val fileDescriptor = descriptor
        renderer = null
        descriptor = null
        renderDispatcher.executor.execute {
            pdfRenderer?.close()
            fileDescriptor?.close()
        }
        renderDispatcher.close()
        thumbnails.evictAll()
        spreadCache.clear()
    }
}

private const val EXTRACTION_BLOCKED = "This PDF doesn't allow copying its text, so Text view is unavailable."

private fun digest(text: String): String =
    java.security.MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }

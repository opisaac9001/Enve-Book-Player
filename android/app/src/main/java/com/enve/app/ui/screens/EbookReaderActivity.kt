package com.enve.app.ui.screens

import com.enve.app.document.ReaderCachedSource
import kotlinx.coroutines.ensureActive
import android.annotation.SuppressLint
import com.enve.app.ui.screens.reader.canShareReaderPassage
import android.content.Context
import android.content.Intent
import android.graphics.drawable.ColorDrawable
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Bundle
import android.view.GestureDetector
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.webkit.WebSettings
import android.webkit.WebView
import android.widget.FrameLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.speech.tts.TextToSpeech
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.animation.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material.icons.automirrored.filled.*
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.text.font.FontWeight
import kotlin.math.roundToInt
import androidx.core.graphics.Insets
import androidx.core.text.HtmlCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.fragment.app.FragmentActivity
import androidx.fragment.app.commitNow
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.lifecycleScope
import com.enve.app.R
import com.enve.core.data.model.*
import com.enve.core.data.local.ReaderPageTurnStyle
import com.enve.core.data.local.toBook
import com.enve.core.listeningposition.SharedReadingLocation
import com.enve.app.data.reader.*
import com.enve.app.data.repository.CustomFontRepository
import com.enve.app.data.offline.offlineDownloadKey
import com.enve.app.document.EbookNormalizationException
import com.enve.app.document.EbookSourceFormat
import com.enve.app.document.NativeKindleEpubConverter
import com.enve.app.document.OnDeviceEbookNormalizer
import com.enve.app.readium.MediaOverlayEngine
import com.enve.app.readium.MediaOverlayTextProgression
import com.enve.app.readium.SmilClip
import com.enve.app.ui.theme.EnveTheme
import com.enve.app.ui.theme.eink
import com.enve.app.ui.screens.reader.BUNDLED_READER_FONTS
import com.enve.app.ui.screens.reader.FoliateReaderEngine
import com.enve.app.ui.screens.reader.ReaderIllustration
import com.enve.app.ui.screens.reader.ReaderIllustrationHit
import com.enve.app.ui.screens.reader.ReaderIllustrationLoader
import com.enve.app.ui.screens.reader.ReaderIllustrationProbe
import com.enve.app.ui.screens.reader.ReaderIllustrationViewer
import com.enve.app.ui.screens.reader.ReaderPageCurl
import com.enve.app.ui.screens.reader.ReaderPageCurlDrag
import com.enve.app.ui.screens.reader.ReaderPageCurlGeometry
import com.enve.app.ui.screens.reader.ReaderPageCurlPolicy
import com.enve.app.ui.screens.reader.ReaderPageCurlRunner
import com.enve.app.ui.screens.reader.windowBounds
import com.enve.app.ui.screens.reader.ReaderPinchTextScale
import com.enve.app.ui.screens.reader.ReaderPinchTextScaleIndicator
import com.enve.app.ui.screens.reader.ReaderSelectionHandleFix
import com.enve.app.ui.screens.reader.ReaderWideContentFit
import com.enve.app.ui.screens.reader.epubLinkIsNoteRef
import com.enve.app.ui.screens.reader.epubNoteHtml
import com.enve.app.ui.screens.reader.readerChromePalette
import com.enve.app.ui.screens.reader.reflowSignature
import com.enve.app.viewmodel.ReaderViewModel
import com.enve.app.viewmodel.ThemeViewModel
import com.enve.app.viewmodel.CachedReaderProgress
import com.enve.app.viewmodel.EpubOpenPlan
import com.enve.app.viewmodel.OpenProgressAuthority
import com.enve.app.viewmodel.OpenRemoteProgress
import com.enve.core.data.provider.ProviderEbookResource
import com.enve.core.data.sync.AudioLocatorPosition
import com.enve.core.data.sync.ProgressConflictPassage
import com.enve.core.data.sync.SyncSnapshot
import com.enve.core.reader.EpubCfi
import com.enve.core.reader.EpubBridgeCheckpoint
import com.enve.core.reader.EpubBridgeCheckpointCodec
import com.enve.core.reader.ReaderEngineKind
import com.enve.core.reader.ReaderEnginePolicy
import com.enve.core.reader.ReaderEngineRequest
import com.enve.engine.prefs.ReadNextPosition
import com.enve.engine.theme.HearthPaletteStyle
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume
import okhttp3.Request
import androidx.activity.result.contract.ActivityResultContracts
import com.enve.app.data.librarian.LibrarianReadingAnchor
import org.json.JSONObject
import org.readium.r2.navigator.HyperlinkNavigator
import org.readium.r2.navigator.epub.EpubNavigatorFactory
import org.readium.r2.navigator.epub.EpubNavigatorFragment
import org.readium.r2.shared.ExperimentalReadiumApi
import org.readium.r2.shared.publication.Link
import org.readium.r2.shared.publication.Locator
import org.readium.r2.shared.publication.Publication
import org.readium.r2.shared.publication.services.positionsByReadingOrder
import org.readium.r2.shared.util.AbsoluteUrl
import org.readium.r2.shared.util.Error as ReadiumError
import org.readium.r2.shared.util.Url
import org.readium.r2.shared.util.data.CompositeContainer
import org.readium.r2.shared.util.getOrElse
import org.readium.r2.shared.util.mediatype.MediaType
import java.io.File
import java.util.concurrent.TimeUnit
import java.util.Locale
import kotlin.math.roundToLong

private sealed interface RemoteProgressOutcome {
    data class Resolved(val plan: OpenProgressPlan) : RemoteProgressOutcome
    data class NeedsChoice(
        val conflict: com.enve.app.data.sync.SyncCoordinator.OpenSyncResult.Conflict,
        val snapshot: SyncSnapshot?,
        val localLocatorJson: String?,
        val localProgress: Float,
    ) : RemoteProgressOutcome
}

@AndroidEntryPoint
@OptIn(FlowPreview::class, ExperimentalReadiumApi::class)
class EbookReaderActivity : FragmentActivity() {
    @javax.inject.Inject lateinit var profileCoordinator: com.enve.app.profiles.ProfileSwitchCoordinator
    @javax.inject.Inject lateinit var profileLifecycle: com.enve.app.profiles.ProfileLifecycleRegistry
    private val placeCommands = com.enve.app.ui.screens.reader.ReaderPlaceCommands()
    private lateinit var profileBinding: com.enve.app.profiles.ProfileActivityBinding


    private val prefs get() = profileBinding.runtime.component.preferences()
    private val okHttpClient get() = profileBinding.runtime.component.httpClient()
    private val repository get() = profileBinding.runtime.component.grimmoryRepository()
    private val syncCoordinator get() = profileBinding.runtime.component.syncCoordinator()
    private val progressConflictPassages get() = profileBinding.runtime.component.progressConflictPassageService()
    private val epdRefreshManager get() = profileBinding.runtime.component.epdRefreshManager()
    private val einkManager get() = profileBinding.runtime.component.einkManager()
    private val audioPlaybackManager get() = profileBinding.runtime.component.audioPlayback()
    private val comicOfflineStorage get() = profileBinding.runtime.component.comicStorage()
    private val customFontRepository get() = profileBinding.runtime.component.customFontRepository()
    private val hearthPreferences get() = profileBinding.runtime.component.preferencesFacade()
    private val lastOpenedBookStore get() = profileBinding.runtime.component.lastOpenedBookStore()

    private val vm: ReaderViewModel by viewModels { profileBinding.factory }
    private val bilingualSession: com.enve.app.ui.screens.reader.BilingualSession by viewModels { profileBinding.factory }
    private val themeViewModel: ThemeViewModel by viewModels { profileBinding.factory }

    private lateinit var loadingRoot: View
    private lateinit var loadingText: TextView
    private lateinit var loadingBar: ProgressBar
    private lateinit var loadingPct: TextView
    private lateinit var epubContainer: FrameLayout
    private lateinit var composeOverlay: ComposeView
    private var epubContainerSafeInsets: Insets = Insets.NONE
    private var verticalReadingPaddingPx = 0
    private var readiumFootnoteDialog: android.app.AlertDialog? = null
    private var readiumNavigator: EpubNavigatorFragment? = null
    private var readiumFootnoteReturnLocator: Locator? = null
    @Volatile private var readiumLinkActivatedAtMs = 0L

    private var bookId: String = ""
    private var openBook: AutoCloseable? = null
    private var bookSource: BookSource = BookSource.GRIMMORY
    private var bookConnectionId: String? = null
    private var bookTitle: String = ""
    private var bookAuthor: String = ""
    private var bookLastReadTime: Long = 0L
    private var openedEbookIdentity: EpubBridgeCheckpoint? = null
    private var openedEbookChanged = false
    private var requestedReaderEngine by mutableStateOf(ReaderEngineKind.READIUM)
    private var foliateEngine: FoliateReaderEngine? = null
    private var foliateReady = false
    private var foliateFallbackStarted = false
    private var openProgressPlan: OpenProgressPlan? = null
    private var userDecisionStartedAtMs = 0L
    private var userDecisionTotalMs = 0L
    private val librarian = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == RESULT_OK) {
            result.data?.getStringExtra(EbookLibrarianActivity.EXTRA_SOURCE_LOCATOR)
                ?.let { Locator.fromJSON(JSONObject(it)) }
                ?.let(vm::seekToPassage)
        }
    }
    private var reflowableDocument = false
    private var librarianPublication by mutableStateOf<Pair<File, String>?>(null)
    private var readiumPublication: Publication? = null
    private var foliateArchive: File? = null
    private var illustrationRequest = 0L
    private var illustration by mutableStateOf<ReaderIllustration?>(null)
    private var pinchTextScalePreview by mutableStateOf<Float?>(null)
    private var scrollTouchY = 0f
    private var documentScrollActive = false
    private var pinchActive = false
    private var pinchCommitted = false
    private var pinchStartSpan = 0f
    private var pinchStartScale = 1f
    private val readiumReflowRequests = MutableSharedFlow<Unit>(
        extraBufferCapacity = 1,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    private var readiumReflowJob: Job? = null
    private var readiumFirstFit = kotlinx.coroutines.CompletableDeferred<Unit>()

    private var ttsEngine: TextToSpeech? = null

    private var selectionCallback: ReaderSelectionCallback? = null
    private val pageCurl by lazy {
        ReaderPageCurl(this, lifecycleScope, host = { epubContainer }, viewport = { epubContainer.windowBounds() })
    }
    private val pageTurnStore get() = profileBinding.runtime.component.readerPageTurnStore()
    private var pageTurnStyle by mutableStateOf(ReaderPageTurnStyle.STANDARD)
    private var reduceMotion by mutableStateOf(false)
    private var readingRightToLeft by mutableStateOf(false)
    private var curlDrag: ReaderPageCurlDrag? = null
    private var curlDownX = 0f
    private var curlDownY = 0f
    private var curlVelocity: android.view.VelocityTracker? = null
    private var edgeBrightnessGesture = false
    private var edgeBrightnessConsumed = false
    private var edgeBrightnessLevel = 1f
    private var edgeBrightnessLastApplied = 1f
    private var documentGestureSequenceBlocked = false

    private val gestureDetector by lazy {
        GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent): Boolean {
                val prefs = vm.state.value.prefs
                edgeBrightnessGesture = prefs.edgeBrightnessSwipe && e.x <= window.decorView.width * 0.12f
                edgeBrightnessConsumed = false
                edgeBrightnessLevel = prefs.screenBrightness.takeIf { it >= 0f } ?: 1f
                edgeBrightnessLastApplied = edgeBrightnessLevel
                return true
            }

            override fun onScroll(
                e1: MotionEvent?,
                e2: MotionEvent,
                distanceX: Float,
                distanceY: Float,
            ): Boolean {
                if (!edgeBrightnessGesture || e1 == null) return false
                val totalX = e2.x - e1.x
                val totalY = e2.y - e1.y
                if (!edgeBrightnessConsumed) {
                    val threshold = 12f * resources.displayMetrics.density
                    if (kotlin.math.abs(totalY) < threshold || kotlin.math.abs(totalY) <= kotlin.math.abs(totalX)) return false
                    edgeBrightnessConsumed = true
                }
                val height = window.decorView.height.coerceAtLeast(1).toFloat()
                edgeBrightnessLevel = (edgeBrightnessLevel + distanceY / height).coerceIn(0.05f, 1f)
                if (kotlin.math.abs(edgeBrightnessLevel - edgeBrightnessLastApplied) >= 0.025f) {
                    edgeBrightnessLastApplied = edgeBrightnessLevel
                    vm.updatePreferences(vm.state.value.prefs.copy(screenBrightness = edgeBrightnessLevel))
                }
                return true
            }

            override fun onDoubleTap(e: MotionEvent): Boolean {
                if (readerTapBelongsToLinkOrNote()) return false
                val st = vm.state.value
                if (!st.readAlongSupported) return false
                if (st.showAppearanceSheet || st.showTocSheet || st.showAnnotationDialog) return false

                val webView = findWebViewUnderTouch(e.rawX, e.rawY, epubContainer) ?: return false
                val webLocation = IntArray(2)
                webView.getLocationOnScreen(webLocation)
                val density = resources.displayMetrics.density
                val cssX = (e.rawX - webLocation[0]) / density
                val cssY = (e.rawY - webLocation[1]) / density

                vm.handleReadAlongDoubleTap(cssX, cssY)
                return true
            }

            override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                if (readerTapBelongsToLinkOrNote()) return false
                val st = vm.state.value
                if (st.showAppearanceSheet || st.showTocSheet ||
                    st.showAnnotationDialog || st.showMoreMenu || st.showSearchSheet) return false

                val w = window.decorView.width.toFloat()
                val h = window.decorView.height.toFloat()
                if (st.showChrome && (e.y < h * 0.12f || e.y > h * 0.88f)) return false
                when (ReaderTapZones.zoneAt(e.x, w, st.prefs.tapZoneWidth)) {
                    ReaderTapZone.LEFT_EDGE -> turnPage(forward = readingRightToLeft)
                    ReaderTapZone.RIGHT_EDGE -> turnPage(forward = !readingRightToLeft)
                    ReaderTapZone.CENTER -> handleCenterTap(e)
                }
                return true
            }
        })
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        curlDrag?.let { drag ->
            continueCurlDrag(drag, ev)
            return true
        }
        if (pinchActive) {
            continuePinch(ev)
            return true
        }
        if (ev.actionMasked == MotionEvent.ACTION_DOWN) curlVelocity?.clear()
        if (ev.pointerCount == 1) {
            (curlVelocity ?: android.view.VelocityTracker.obtain().also { curlVelocity = it }).addMovement(ev)
        }
        if (ev.actionMasked == MotionEvent.ACTION_MOVE && canStartCurlDrag(ev)) {
            beginCurlDrag(ev)
            return true
        }
        if (ev.actionMasked == MotionEvent.ACTION_POINTER_DOWN && ev.pointerCount == 2 && canStartPinch()) {
            beginPinch(ev)
            return true
        }
        if (ev.actionMasked == MotionEvent.ACTION_DOWN) {
            illustrationRequest++
            scrollTouchY = ev.y
            curlDownX = ev.x
            curlDownY = ev.y
            documentScrollActive = false
            readiumNavigator?.currentLocator?.value?.let {
                readiumFootnoteReturnLocator = it
            }
            val state = vm.state.value
            documentGestureSequenceBlocked = foliateEngine?.footnoteOpen == true ||
                illustration != null ||
                state.showAppearanceSheet || state.showTocSheet ||
                state.showSearchSheet || state.showMoreMenu || state.showAnnotationDialog ||
                state.showReadAloudSheet || state.showTtsSheet || state.showReadAloudLyrics || state.showSelectionPopup || state.showAutoScrollPanel ||
                state.showToolbarCustomizer || state.showAnnotationsSheet ||
                state.activeDecorationAnnotation != null || state.pendingProgressConflict != null
        }
        if (!documentGestureSequenceBlocked) gestureDetector.onTouchEvent(ev)

        if (ev.actionMasked == MotionEvent.ACTION_MOVE && ev.pointerCount == 1 &&
            !documentGestureSequenceBlocked && !edgeBrightnessConsumed && selectionCallback?.isActive != true &&
            kotlin.math.abs(ev.y - scrollTouchY) > android.view.ViewConfiguration.get(this).scaledTouchSlop) {
            documentScrollActive = true
            vm.setReadiumScrollActive(true)
        }
        val sequenceEnded = ev.actionMasked == MotionEvent.ACTION_UP || ev.actionMasked == MotionEvent.ACTION_CANCEL
        if (sequenceEnded) {
            selectionCallback?.notifyFingerUp()
            if (!documentGestureSequenceBlocked && ev.actionMasked == MotionEvent.ACTION_UP) {
                vm.noteReadiumUserInteraction()
            }
            if (documentScrollActive && ev.actionMasked == MotionEvent.ACTION_UP) vm.finishReadiumScroll()
            else vm.setReadiumScrollActive(false)
            documentScrollActive = false
        }
        val consumed = edgeBrightnessConsumed
        if (sequenceEnded) {
            if (consumed && kotlin.math.abs(edgeBrightnessLevel - edgeBrightnessLastApplied) > 0.001f) {
                vm.updatePreferences(vm.state.value.prefs.copy(screenBrightness = edgeBrightnessLevel))
            }
            edgeBrightnessGesture = false
            edgeBrightnessConsumed = false
            documentGestureSequenceBlocked = false
        }
        if (consumed) return true
        return super.dispatchTouchEvent(ev)
    }

    internal fun acceptsClubSharing(
        profiles: com.enve.engine.profiles.ProfilesUiState = profileCoordinator.state.value,
        active: com.enve.app.profiles.ActiveProfileRuntime? = profileCoordinator.activeRuntime.value,
    ): Boolean = !isFinishing && !isDestroyed && ::profileBinding.isInitialized &&
        profiles.canShareReaderPassage(
            profileBinding.runtime.profileId, active === profileBinding.runtime, profileBinding.retired,
        )

    @Composable
    internal fun readerClubAccount(): com.enve.engine.clubs.LibraryClubAccount? {
        if (bookSource != BookSource.ENVE_LIBRARY || bookConnectionId == null) return null
        val profiles by profileCoordinator.state.collectAsStateWithLifecycle()
        val active by profileCoordinator.activeRuntime.collectAsStateWithLifecycle()
        if (!acceptsClubSharing(profiles, active)) return null
        val accounts by vm.clubsFacade.library.accounts.collectAsStateWithLifecycle(initialValue = emptyList())
        return accounts.firstOrNull { it.id == bookConnectionId }
    }

    private fun readerTapBelongsToLinkOrNote(): Boolean =
        readiumFootnoteDialog != null || foliateEngine?.footnoteOpen == true || illustration != null ||
            android.os.SystemClock.uptimeMillis() - readiumLinkActivatedAtMs < LINK_TAP_GRACE_MS

    private fun canStartPinch(): Boolean =
        reflowableDocument &&
            (readiumNavigator != null || foliateReady) &&
            !documentGestureSequenceBlocked &&
            !edgeBrightnessConsumed &&
            illustration == null &&
            selectionCallback?.isActive != true &&
            foliateEngine?.currentSelection == null

    private fun beginPinch(ev: MotionEvent) {
        vm.setReadiumScrollActive(false)
        documentScrollActive = false
        pinchActive = true
        pinchCommitted = false
        pinchStartSpan = spanOf(ev)
        pinchStartScale = vm.state.value.prefs.fontSize
        pinchTextScalePreview = null
        edgeBrightnessGesture = false
        edgeBrightnessConsumed = false
        val cancel = MotionEvent.obtain(ev).apply { action = MotionEvent.ACTION_CANCEL }
        gestureDetector.onTouchEvent(cancel)
        super.dispatchTouchEvent(cancel)
        cancel.recycle()
    }

    private fun continuePinch(ev: MotionEvent) {
        when (ev.actionMasked) {
            MotionEvent.ACTION_MOVE -> if (!pinchCommitted && ev.pointerCount >= 2) {
                pinchTextScalePreview = ReaderPinchTextScale.targetFor(pinchStartScale, pinchStartSpan, spanOf(ev))
            }
            MotionEvent.ACTION_POINTER_UP -> if (!pinchCommitted && ev.pointerCount == 2) {
                pinchCommitted = true
                commitPinchTextScale(ReaderPinchTextScale.targetFor(pinchStartScale, pinchStartSpan, spanOf(ev)))
            }
            MotionEvent.ACTION_UP -> {
                if (!pinchCommitted) commitPinchTextScale(pinchTextScalePreview)
                endPinch()
            }
            MotionEvent.ACTION_CANCEL -> endPinch()
        }
    }

    private fun endPinch() {
        pinchActive = false
        pinchCommitted = false
        pinchTextScalePreview = null
    }

    private fun commitPinchTextScale(scale: Float?) {
        pinchTextScalePreview = null
        val prefs = vm.state.value.prefs
        if (scale == null || scale == prefs.fontSize) return
        vm.updatePreferences(prefs.copy(fontSize = scale))
    }

    private fun spanOf(ev: MotionEvent): Float =
        ReaderPinchTextScale.spanOf(ev.getX(0), ev.getY(0), ev.getX(1), ev.getY(1))

    private fun canStartCurlDrag(ev: MotionEvent): Boolean =
        ev.pointerCount == 1 &&
            !documentGestureSequenceBlocked &&
            !documentScrollActive &&
            !edgeBrightnessConsumed &&
            illustration == null &&
            selectionCallback?.isActive != true &&
            !vm.state.value.showChrome &&
            ev.eventTime - ev.downTime < android.view.ViewConfiguration.getLongPressTimeout() &&
            ReaderPageCurlGeometry.isTurnSwipe(
                ev.x - curlDownX,
                ev.y - curlDownY,
                android.view.ViewConfiguration.get(this).scaledTouchSlop.toFloat(),
            ) &&
            curlTurnsActive()

    private fun beginCurlDrag(ev: MotionEvent) {
        val forward = ReaderPageCurlGeometry.forwardForSwipe(ev.x - curlDownX, readingRightToLeft)
        val drag = pageCurl.beginDrag(
            forward = forward,
            startX = curlDownX,
            startY = curlDownY,
            awaitTurn = ::pageTurnSignal,
            perform = { if (forward) vm.pageForward() else vm.pageBackward() },
            revert = { if (forward) vm.pageBackward() else vm.pageForward() },
        )
        curlDrag = drag
        pageCurl.dragTo(drag, ev.x, ev.y)
        val cancel = MotionEvent.obtain(ev).apply { action = MotionEvent.ACTION_CANCEL }
        gestureDetector.onTouchEvent(cancel)
        super.dispatchTouchEvent(cancel)
        cancel.recycle()
    }

    private fun continueCurlDrag(drag: ReaderPageCurlDrag, ev: MotionEvent) {
        when (ev.actionMasked) {
            MotionEvent.ACTION_MOVE -> {
                curlVelocity?.addMovement(ev)
                pageCurl.dragTo(drag, ev.x, ev.y)
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                val released = ev.actionMasked == MotionEvent.ACTION_UP
                val velocity = curlVelocity?.takeIf { released }?.run {
                    addMovement(ev)
                    computeCurrentVelocity(1_000)
                    xVelocity
                } ?: 0f
                pageCurl.release(drag, velocity)
                curlDrag = null
                documentGestureSequenceBlocked = false
                edgeBrightnessGesture = false
                edgeBrightnessConsumed = false
            }
        }
    }

    private fun handleCenterTap(e: MotionEvent) {
        val webView = findWebViewUnderTouch(e.rawX, e.rawY, epubContainer)
        if (!reflowableDocument || webView == null) {
            vm.toggleChrome()
            return
        }
        val location = IntArray(2)
        webView.getLocationOnScreen(location)
        val density = resources.displayMetrics.density
        val cssX = (e.rawX - location[0]) / density
        val cssY = (e.rawY - location[1]) / density
        val request = illustrationRequest
        val origin = foliateEngine?.currentLocator ?: readiumNavigator?.currentLocator?.value
        lifecycleScope.launch {
            val hit = withTimeoutOrNull(ILLUSTRATION_PROBE_TIMEOUT_MS) { probeIllustration(cssX, cssY) }
            if (request != illustrationRequest || origin != (foliateEngine?.currentLocator ?: readiumNavigator?.currentLocator?.value)) return@launch
            when {
                hit == null -> vm.toggleChrome()
                hit.linked -> Unit
                else -> {
                    val loaded = withContext(Dispatchers.IO) { loadIllustration(hit) }
                    if (request != illustrationRequest || origin != (foliateEngine?.currentLocator ?: readiumNavigator?.currentLocator?.value)) return@launch
                    if (loaded == null) vm.toggleChrome() else {
                        vm.pauseReadingPace()
                        illustration = loaded
                    }
                }
            }
        }
    }

    private suspend fun probeIllustration(cssX: Float, cssY: Float): ReaderIllustrationHit? {
        foliateEngine?.let { engine ->
            return suspendCancellableCoroutine { continuation ->
                engine.illustrationAt(cssX, cssY) { hit ->
                    if (continuation.isActive) continuation.resume(hit)
                }
            }
        }
        val nav = readiumNavigator ?: return null
        return ReaderIllustrationProbe.parse(nav.evaluateQuietly(ReaderIllustrationProbe.readiumScript(cssX, cssY)))
    }

    private suspend fun loadIllustration(hit: ReaderIllustrationHit): ReaderIllustration? {
        val bytes = if (foliateEngine != null) {
            val archive = foliateArchive ?: return null
            val path = hit.resource?.let(ReaderIllustrationLoader::containerPath) ?: return null
            ReaderIllustrationLoader.readZipEntry(archive, path)
        } else {
            readiumIllustrationBytes(hit.src ?: return null)
        } ?: return null
        val bitmap = ReaderIllustrationLoader.decode(bytes) ?: return null
        return ReaderIllustration(bitmap, hit.alt, hit.caption)
    }

    private suspend fun stableLibrarianLocator(): Locator? {
        var previous: Locator? = null
        var settled: Locator? = null
        repeat(10) {
            val foliate = foliateEngine
            val visible = if (foliate != null) foliate.readingAnchor() else vm.readiumReadingAnchor(requireVisibleText = true)
            val page = foliate?.currentLocator ?: readiumNavigator?.currentLocator?.value
            val candidate = visible?.takeIf { it.href == page?.href && !it.text.highlight.isNullOrBlank() }
                ?: page?.copy(text = Locator.Text())
            val prior = previous
            settled = candidate?.takeIf {
                prior != null && it.href == prior.href && it.locations.progression == prior.locations.progression &&
                    it.text.highlight == prior.text.highlight && it.text.before == prior.text.before
            }
            if (!settled?.text?.highlight.isNullOrBlank()) return settled
            previous = candidate
            delay(140)
        }
        return settled
    }

    private fun openLibrarian(selection: Locator? = null) {
        lifecycleScope.launch {
            val publication = librarianPublication
            val anchor = if (publication != null) {
                val locator = selection ?: stableLibrarianLocator()
                if (locator == null) {
                    vm.postTransientMessage("Wait for the page to finish loading.")
                    return@launch
                }
                LibrarianReadingAnchor(
                    href = locator.href.toString(),
                    highlight = locator.text.highlight.orEmpty(),
                    before = locator.text.before.orEmpty(),
                    after = locator.text.after.orEmpty(),
                    selected = selection != null,
                    publicationPath = publication.first.absolutePath,
                    publicationSha256 = publication.second,
                )
            } else null
            if (selection != null) vm.clearSelection()
            vm.hideChrome()
            librarian.launch(EbookLibrarianActivity.createIntent(
                context = this@EbookReaderActivity,
                bookId = bookId,
                bookSource = bookSource,
                connectionId = bookConnectionId,
                title = bookTitle,
                author = bookAuthor,
                bookFormat = intent.getStringExtra(EXTRA_BOOK_FORMAT),
                currentProgress = vm.currentReadingProgress(),
                readingAnchor = anchor,
            ))
        }
    }

    private suspend fun readiumIllustrationBytes(src: String): ByteArray? {
        val publication = readiumPublication ?: return null
        val base = readiumNavigator?.currentLocator?.value?.href ?: return null
        val relative = parsePublicationHref(src) ?: return null
        if (relative is AbsoluteUrl) return null
        val link = publication.linkWithHref(base.resolve(relative)) ?: return null
        val resource = publication.get(link) ?: return null
        return try {
            resource.read(0L..ReaderIllustrationLoader.MAX_SOURCE_BYTES.toLong()).getOrNull()
                ?.takeIf { it.size <= ReaderIllustrationLoader.MAX_SOURCE_BYTES }
        } finally {
            resource.close()
        }
    }

    private suspend fun EpubNavigatorFragment.evaluateQuietly(script: String): String? = try {
        evaluateJavascript(script)
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }

    private fun startReadiumReflowFit(nav: EpubNavigatorFragment) {
        readiumReflowJob?.cancel()
        readiumFirstFit = kotlinx.coroutines.CompletableDeferred()
        readiumReflowJob = lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    nav.currentLocator
                        .map { it.href.toString() }
                        .distinctUntilChanged()
                        .collect { readiumReflowRequests.tryEmit(Unit) }
                }
                launch {
                    vm.state
                        .map { it.prefs.reflowSignature() }
                        .distinctUntilChanged()
                        .drop(1)
                        .collect { readiumReflowRequests.tryEmit(Unit) }
                }
                readiumReflowRequests
                    .debounce(WIDE_CONTENT_FIT_DEBOUNCE_MS)
                    .collect {
                        try {
                            fitReadiumWideContent(nav)
                        } finally {
                            readiumFirstFit.complete(Unit)
                        }
                    }
            }
        }
    }

    private suspend fun fitReadiumWideContent(nav: EpubNavigatorFragment) {
        fun isCurrent(): Boolean = reflowableDocument && readiumNavigator === nav && !isFinishing && !isDestroyed &&
            nav.viewLifecycleOwnerLiveData.value?.lifecycle?.currentState?.isAtLeast(Lifecycle.State.STARTED) == true &&
            !vm.state.value.readAlongActive && !vm.state.value.liveReadAlongActive && !vm.state.value.autoScrollActive
        if (!isCurrent()) return
        val generation = vm.readiumUserNavigationGeneration
        val anchor = vm.readiumReadingAnchor()
        kotlinx.coroutines.currentCoroutineContext().ensureActive()
        if (!isCurrent() || generation != vm.readiumUserNavigationGeneration) return
        val layout = vm.beginReadiumLayout()
        try {
            repeat(WIDE_CONTENT_FIT_ATTEMPTS) {
                val selectionChanged = ReaderSelectionHandleFix.parse(nav.evaluateQuietly(
                    ReaderSelectionHandleFix.readiumScript(paginated = !vm.state.value.prefs.scroll)
                )) == ReaderSelectionHandleFix.Result.CHANGED
                val fit = ReaderWideContentFit.parse(nav.evaluateQuietly(ReaderWideContentFit.readiumScript()))
                kotlinx.coroutines.currentCoroutineContext().ensureActive()
                if (!isCurrent() || generation != vm.readiumUserNavigationGeneration) return
                when (if (selectionChanged && fit == ReaderWideContentFit.Result.STABLE) ReaderWideContentFit.Result.CHANGED else fit) {
                    ReaderWideContentFit.Result.CHANGED -> {
                        if (anchor != null && readiumFootnoteDialog == null &&
                            anchor.href.normalize().removeFragment() == nav.currentLocator.value.href.normalize().removeFragment()) {
                            nav.go(anchor, animated = false)
                        }
                        return
                    }
                    ReaderWideContentFit.Result.STABLE, ReaderWideContentFit.Result.BLOCKED -> return
                    ReaderWideContentFit.Result.FAILED -> delay(WIDE_CONTENT_FIT_RETRY_MS)
                }
            }
        } finally { vm.endReadiumLayout(layout) }
    }

    override fun onActionModeStarted(mode: android.view.ActionMode) {
        super.onActionModeStarted(mode)
        mode.menu.clear()
    }

    @SuppressLint("RestrictedApi")
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (currentFocus?.onCheckIsTextEditor() == true) return super.dispatchKeyEvent(event)
        if (placeCommands.dispatch(event)) return true
        val volumeNav = vm.state.value.prefs.volumeButtonNavigation
        val audioActive = vm.state.value.readAlongPlaying || vm.state.value.ttsPlayback.playing ||
            audioPlaybackManager.state.value.isPlaying
        val direction = ReaderHardwareKeyPolicy.directionFor(
            keyCode = event.keyCode,
            volumeButtonNavigation = volumeNav,
            audioActive = audioActive,
            rightToLeft = readingRightToLeft,
        )

        if (direction != null) {
            if (ReaderHardwareKeyPolicy.shouldTriggerTurn(event.action, event.repeatCount)) {
                when (direction) {
                    ReaderPageKeyDirection.FORWARD -> turnPageForward()
                    ReaderPageKeyDirection.BACKWARD -> turnPageBackward()
                }
            }
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    private fun turnPageForward() = turnPage(forward = true)

    private fun turnPageBackward() = turnPage(forward = false)

    private fun turnPage(forward: Boolean) {
        pageCurl.turn(
            forward = forward,
            curl = curlTurnsActive(),
            awaitTurn = ::pageTurnSignal,
            perform = { if (forward) vm.pageForward() else vm.pageBackward() },
        )
    }

    private fun curlTurnsActive(): Boolean {
        val state = vm.state.value
        return (readiumNavigator != null || foliateReady) && ReaderPageCurlPolicy.shouldCurl(
            style = pageTurnStyle,
            animatedPageTurns = state.prefs.animatedPageTurns,
            scrollMode = state.prefs.scroll || state.autoScrollActive,
            reduceMotion = reduceMotion,
            animatorsEnabled = android.animation.ValueAnimator.areAnimatorsEnabled(),
            einkActive = themeViewModel.themeState.value.einkProfile.active,
        )
    }

    private fun pageTurnSignal(): suspend () -> Unit {
        foliateEngine?.let { engine ->
            val before = engine.currentLocator
            return {
                while (engine.currentLocator == before) delay(FOLIATE_TURN_POLL_MS)
                delay(ReaderPageCurlRunner.PAINT_SETTLE_MS)
            }
        }
        val locators = readiumNavigator?.currentLocator ?: return { kotlinx.coroutines.awaitCancellation() }
        val before = locators.value
        return {
            var latest = locators.first { it != before }
            while (true) {
                latest = withTimeoutOrNull(READIUM_TURN_QUIET_MS) { locators.first { it != latest } } ?: break
            }
            delay(ReaderPageCurlRunner.PAINT_SETTLE_MS)
        }
    }

    private fun savePageTurnStyle(style: ReaderPageTurnStyle) {
        pageTurnStyle = style
        profileBinding.runtime.component.resources().scope.launch { pageTurnStore.save(style) }
    }

    private fun refreshEinkOnChapterBoundary() {
        if (themeViewModel.themeState.value.einkProfile.active) {
            epdRefreshManager.requestPageTurnRefresh(window.decorView, isFullPageBoundary = true)
        }
    }

    private fun applySoftwareLayerToWebViews(root: View) {
        if (root is WebView) {
            root.setLayerType(View.LAYER_TYPE_SOFTWARE, null)
            return
        }
        if (root is android.view.ViewGroup) {
            for (i in 0 until root.childCount) {
                applySoftwareLayerToWebViews(root.getChildAt(i))
            }
        }
    }

    private fun findWebViewUnderTouch(rawX: Float, rawY: Float, root: View): WebView? {
        if (root is WebView && root.isShown) {
            val loc = IntArray(2)
            root.getLocationOnScreen(loc)
            val xi = rawX.toInt()
            val yi = rawY.toInt()
            if (xi in loc[0]..(loc[0] + root.width) && yi in loc[1]..(loc[1] + root.height)) {
                return root
            }
        }
        if (root is android.view.ViewGroup) {
            for (i in 0 until root.childCount) {
                findWebViewUnderTouch(rawX, rawY, root.getChildAt(i))?.let { return it }
            }
        }
        return null
    }

    private fun addReaderAccessibilityActions(view: View) {
        view.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
        view.contentDescription = getString(R.string.reader_page)
        ViewCompat.addAccessibilityAction(view, getString(R.string.reader_previous_page)) { _, _ ->
            vm.pageBackward()
            true
        }
        ViewCompat.addAccessibilityAction(view, getString(R.string.reader_next_page)) { _, _ ->
            vm.pageForward()
            true
        }
        ViewCompat.addAccessibilityAction(view, getString(R.string.reader_show_controls)) { _, _ ->
            vm.revealChrome()
            true
        }
    }

    private fun prepareReadiumWebViews(root: View) {
        if (root is WebView) {
            disableWebViewDarkening(root)
            injectMediaColorReset(root)
            return
        }
        if (root is android.view.ViewGroup) {
            for (i in 0 until root.childCount) {
                prepareReadiumWebViews(root.getChildAt(i))
            }
        }
    }

    private fun applyReadiumMinimumFontSize(root: View, size: Int) {
        if (root is WebView) {
            if (root.settings.minimumFontSize != size) root.settings.minimumFontSize = size
            return
        }
        if (root is android.view.ViewGroup) {
            for (i in 0 until root.childCount) {
                applyReadiumMinimumFontSize(root.getChildAt(i), size)
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun disableWebViewDarkening(webView: WebView) {
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
            webView.settings.isAlgorithmicDarkeningAllowed = false
        } else if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
            webView.settings.forceDark = WebSettings.FORCE_DARK_OFF
        }
    }

    private fun injectMediaColorReset(webView: WebView) {
        webView.evaluateJavascript(
            """
            (function() {
                const id = 'enve-media-color-reset';
                let style = document.getElementById(id);
                if (!style) {
                    style = document.createElement('style');
                    style.id = id;
                    (document.head || document.documentElement).appendChild(style);
                }
                style.textContent = 'img, picture, video, canvas, svg, image { filter: none !important; mix-blend-mode: normal !important; background-blend-mode: normal !important; }';
            })();
            """.trimIndent(),
            null,
        )
    }

    companion object {
        private const val EXTRA_BOOK_ID       = "bookId"
        private const val EXTRA_BOOK_SOURCE   = "bookSource"
        private const val EXTRA_CONNECTION_ID = "connectionId"
        private const val EXTRA_TITLE         = "title"
        private const val EXTRA_AUTHOR        = "author"
        private const val EXTRA_BOOK_FORMAT   = "bookFormat"
        private const val EXTRA_CLUB_PASSAGE = "clubPassage"
        internal const val EXTRA_SEARCH_MATCH = "searchMatch"
        internal const val EXTRA_STORY_CHAPTER = "storyChapter"
        private const val EXTRA_NOTEBOOK = "openNotebook"
        private const val EXTRA_EPUB_LOCATOR  = "epubLocator"
        private const val EXTRA_EPUB_PROGRESS = "epubProgress"
        private const val EXTRA_LAST_READ_TIME = "lastReadTime"
        private const val EXTRA_READER_ENGINE = "readerEngine"
        private const val FOLIATE_STARTUP_ATTEMPTS = 2
        private const val FOLIATE_RETRY_DELAY_MS = 500L
        private const val OPEN_WATCHDOG_MS = 300_000L
        private const val REMOTE_PROGRESS_TIMEOUT_MS = 15_000L
        private const val OFFLINE_REMOTE_PROGRESS_TIMEOUT_MS = 1_000L
        private const val LATE_RESTORE_SETTLE_MS = 10_000L
        private const val READIUM_RESTORE_REVEAL_MS = 4_000L
        private const val READIUM_POSITION_STEADY_MS = 350L
        private const val READER_REVEAL_MS = 220L
        private const val AUDIO_SEEDED_PROGRESS_TOLERANCE = 0.005f
        private const val LINK_TAP_GRACE_MS = 700L
        private const val ILLUSTRATION_PROBE_TIMEOUT_MS = 400L
        private const val WIDE_CONTENT_FIT_DEBOUNCE_MS = 150L
        private const val WIDE_CONTENT_FIT_ATTEMPTS = 3
        private const val WIDE_CONTENT_FIT_RETRY_MS = 250L
        private const val FOLIATE_TURN_POLL_MS = 16L
        private const val READIUM_TURN_QUIET_MS = 120L
        private const val HIGH_TEXT_CONTRAST_SETTING = "high_text_contrast_enabled"

        fun createIntent(
            context: Context,
            bookId: String,
            bookSource: BookSource,
            connectionId: String? = null,
            title: String,
            author: String,
            bookFormat: String?,
            epubLocator: String?,
            epubProgress: Float,
            lastReadTime: Long = 0L,
            readerEngine: ReaderEngineKind? = null,
            searchQuery: String? = null,
            openNotebook: Boolean = false,
        ): Intent = Intent(context, EbookReaderActivity::class.java).apply {
            com.enve.app.profiles.ProfileActivityBinding.capture(context, this)
            putExtra(EXTRA_BOOK_ID, bookId)
            putExtra(EXTRA_BOOK_SOURCE, bookSource.name)
            if (connectionId != null) putExtra(EXTRA_CONNECTION_ID, connectionId)
            putExtra(EXTRA_TITLE, title)
            putExtra(EXTRA_AUTHOR, author)
            if (bookFormat != null) putExtra(EXTRA_BOOK_FORMAT, bookFormat)
            if (!searchQuery.isNullOrBlank()) putExtra(EXTRA_CLUB_PASSAGE, searchQuery.take(200))
            if (epubLocator != null) putExtra(EXTRA_EPUB_LOCATOR, epubLocator)
            if (openNotebook) putExtra(EXTRA_NOTEBOOK, true)
            putExtra(EXTRA_EPUB_PROGRESS, epubProgress)
            if (lastReadTime > 0L) putExtra(EXTRA_LAST_READ_TIME, lastReadTime)
            readerEngine?.let { putExtra(EXTRA_READER_ENGINE, it.name) }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        supportFragmentManager.fragmentFactory = EpubNavigatorFragment.createDummyFactory()
        super.onCreate(null)
        profileBinding = com.enve.app.profiles.ProfileActivityBinding.attach(this, profileCoordinator, profileLifecycle) {
            vm.checkpointForProfileSwitch()
        } ?: run { finish(); return }


        enableEdgeToEdge()
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setContentView(R.layout.activity_ebook_reader)

        loadingRoot    = findViewById(R.id.loading_container)
        loadingText    = findViewById(R.id.loading_text)
        loadingBar     = findViewById(R.id.loading_progress_bar)
        loadingPct     = findViewById(R.id.loading_percent)
        findViewById<View>(R.id.btn_cancel).setOnClickListener { finish() }
        epubContainer  = findViewById(R.id.epub_container)
        addReaderAccessibilityActions(epubContainer)
        composeOverlay = findViewById(R.id.compose_overlay)
        ViewCompat.setOnApplyWindowInsetsListener(epubContainer) { _, insets ->
            epubContainerSafeInsets = insets.getInsetsIgnoringVisibility(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout(),
            )
            applyEpubContainerPadding()
            insets
        }
        ViewCompat.requestApplyInsets(epubContainer)
        epubContainer.addOnLayoutChangeListener { _, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom ->
            if (right - left != oldRight - oldLeft || bottom - top != oldBottom - oldTop) {
                readiumReflowRequests.tryEmit(Unit)
            }
        }

        bookId     = intent.getStringExtra(EXTRA_BOOK_ID)    ?: run { finish(); return }
        bookSource = intent.getStringExtra(EXTRA_BOOK_SOURCE)?.let { runCatching { BookSource.valueOf(it) }.getOrNull() } ?: BookSource.GRIMMORY
        if (bookSource == BookSource.LOCAL) {
            openBook = com.enve.app.data.fileimport.OpenEbookGuard.hold(profileBinding.runtime.component.storageLocations(), bookId)
        }
        val connectionId = intent.getStringExtra(EXTRA_CONNECTION_ID)
        bookConnectionId = connectionId
        bookTitle  = intent.getStringExtra(EXTRA_TITLE)       ?: ""
        bookAuthor = intent.getStringExtra(EXTRA_AUTHOR)      ?: ""
        findViewById<TextView>(R.id.loading_title).text = bookTitle
        showLoadingCover(bookId, connectionId)
        val bookFormat = intent.getStringExtra(EXTRA_BOOK_FORMAT)
        val locatorJson = intent.getStringExtra(EXTRA_EPUB_LOCATOR)
        val epubProgress = intent.getFloatExtra(EXTRA_EPUB_PROGRESS, 0f)
        val lastReadTime = intent.getLongExtra(EXTRA_LAST_READ_TIME, 0L)
        this.bookLastReadTime = lastReadTime
        requestedReaderEngine = ReaderEnginePolicy.select(
            ReaderEngineRequest(
                source = bookSource,
                format = bookFormat?.takeIf(String::isNotBlank) ?: "EPUB",
                readAlong = EbookSourceFormat.fromServerType(bookFormat) == EbookSourceFormat.READALOUD,
                override = intent.getStringExtra(EXTRA_READER_ENGINE)?.let { name ->
                    ReaderEngineKind.entries.find { it.name == name }
                },
            ),
        )

        val playback = profileBinding.runtime.component.playback()
        val readingBook = com.enve.core.data.model.Book(
            id = bookId, title = bookTitle, source = bookSource, connectionId = connectionId,
            mediaType = com.enve.core.data.model.AppMediaType.EBOOK,
        )
        lifecycleScope.launch { pageTurnStore.style.collect { pageTurnStyle = it } }
        lifecycleScope.launch { hearthPreferences.reduceMotion.collect { reduceMotion = it } }

        initTts()

        val storyStore = if (bookSource == BookSource.LOCAL) {
            com.enve.app.data.fileimport.WebStoryFollowStore.of(profileBinding.runtime.component.storageLocations())
        } else null
        composeOverlay.setContent {
            val themeState by themeViewModel.themeState.collectAsStateWithLifecycle()
            val readerState by vm.state.collectAsStateWithLifecycle()
            val peeking by vm.peeking.collectAsStateWithLifecycle()
            val customPage = readerState.prefs.studio.customTheme
            val lightPage = !readerState.prefs.isDarkPage
            val readerBackground = if (customPage != null) {
                customPage.background or 0xFF000000.toInt()
            } else if (requestedReaderEngine == ReaderEngineKind.FOLIATE) {
                when (readerState.prefs.theme) {
                    ReaderTheme.LIGHT -> android.graphics.Color.WHITE
                    ReaderTheme.SEPIA -> 0xFFF4ECD8.toInt()
                    ReaderTheme.DARK -> 0xFF121212.toInt()
                    ReaderTheme.OLED -> android.graphics.Color.BLACK
                }
            } else {
                readerState.prefs.toEpubPreferences().theme!!.backgroundColor
            }
            DisposableEffect(lightPage, readerBackground) {
                window.setBackgroundDrawable(ColorDrawable(readerBackground))
                epubContainer.setBackgroundColor(readerBackground)
                loadingRoot.setBackgroundColor(readerBackground)
                findViewById<TextView>(R.id.loading_title).setTextColor(if (lightPage) 0xFF2B2118.toInt() else 0xFFF2E6D6.toInt())
                val secondary = if (lightPage) 0xFF6E5F49.toInt() else 0xFFB8A894.toInt()
                loadingText.setTextColor(secondary)
                loadingPct.setTextColor(secondary)
                val systemBarStyle = if (lightPage) {
                    SystemBarStyle.light(readerBackground, readerBackground)
                } else {
                    SystemBarStyle.dark(readerBackground)
                }
                enableEdgeToEdge(statusBarStyle = systemBarStyle, navigationBarStyle = systemBarStyle)
                onDispose { }
            }
            val systemBarsController = remember { WindowCompat.getInsetsController(window, window.decorView) }
            val systemBars = WindowInsetsCompat.Type.statusBars() or WindowInsetsCompat.Type.navigationBars()
            LaunchedEffect(readerState.showChrome) {
                if (readerState.showChrome) {
                    systemBarsController.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_DEFAULT
                    systemBarsController.show(systemBars)
                } else {
                    systemBarsController.systemBarsBehavior =
                        WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                    systemBarsController.hide(systemBars)
                }
            }
            DisposableEffect(systemBarsController) {
                onDispose {
                    systemBarsController.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_DEFAULT
                    systemBarsController.show(systemBars)
                }
            }
            val uiTextScale by hearthPreferences.uiTextScale.collectAsStateWithLifecycle(initialValue = 1f)
            val paletteStyle by hearthPreferences.paletteStyle.collectAsStateWithLifecycle(
                initialValue = HearthPaletteStyle.PARCHMENT,
            )
            val readNextEnabled by hearthPreferences.readNextEnabled.collectAsStateWithLifecycle(initialValue = true)
            val readNextPosition by hearthPreferences.readNextPosition.collectAsStateWithLifecycle(
                initialValue = ReadNextPosition.BOTTOM,
            )
            val restReminder = com.enve.app.ui.screens.reader.rememberReaderRestReminderSpec(hearthPreferences)
            val onReadNext: (Book) -> Unit = { next ->
                startActivity(readerIntentForBook(next))
                finish()
            }
            val chromePalette = readerChromePalette(
                readerState.prefs,
                themeState.einkProfile.active,
                com.enve.hearth.design.EmberAccent,
                paletteStyle,
            )
            com.enve.hearth.design.HearthUiTextScale(uiTextScale) {
                if (readerState.isReady) {
                    com.enve.app.ui.screens.reader.ReaderStudioOverlays(
                        state = readerState,
                        einkActive = themeState.einkProfile.active,
                        backgroundFile = vm::studioBackgroundFile,
                    )
                }
                val unread = if (storyStore == null) emptySet() else {
                    val visible = readerState.currentTocEntryId?.takeIf { readerState.isReady }
                    val href = visible?.let { id -> readerState.tocEntries.firstOrNull { it.id == id }?.href }
                    com.enve.app.ui.screens.reader.unreadChapters(storyStore, bookId, href)
                }
                androidx.compose.runtime.CompositionLocalProvider(
                    com.enve.app.ui.screens.reader.LocalUnreadChapters provides unread,
                    com.enve.app.ui.screens.reader.LocalPaperReveal provides { origin ->
                        if (!themeState.einkProfile.active) {
                            com.enve.app.ui.screens.reader.revealPaper(epubContainer, origin, reduceMotion)
                        }
                    },
                    com.enve.hearth.design.LocalHearthReducedMotion provides reduceMotion,
                ) {
                    val component = profileBinding.runtime.component
                    val goalStore = component.readingGoalStore()
                    val bookKey = "${bookConnectionId ?: bookSource.name}:$bookId"
                    val reflection by androidx.compose.runtime.remember(goalStore, bookKey) {
                        goalStore.reflection(bookKey)
                    }.collectAsStateWithLifecycle(initialValue = null)
                    com.enve.app.ui.screens.reader.HearthReaderChrome(
                        placeCommands = placeCommands,
                        openNotebook = intent.getBooleanExtra(EXTRA_NOTEBOOK, false),
                        notebookStore = com.enve.app.ui.screens.reader.ReaderNotebookStore.forProfile(component.storageLocations()),
                        notebookBook = com.enve.app.ui.screens.reader.NotebookBook(bookId, bookConnectionId, bookTitle, bookAuthor),
                        vocab = component.vocabRepository(),
                        playback = component.playback(),
                        dictionaries = component.installedDictionariesStore(),
                        onOpenTrail = { end ->
                            lifecycleScope.launch {
                                val destination = component.library().allBooks.first().singleOrNull {
                                    it.id == end.bookId && it.connectionId == end.connectionId
                                }
                                if (destination == null) {
                                    vm.postTransientMessage("That book is no longer available in this library.")
                                } else {
                                    val target = readerIntentForBook(destination)
                                    end.locatorJson?.let { target.putExtra(EXTRA_EPUB_LOCATOR, it) }
                                    end.position?.let { target.putExtra(EXTRA_EPUB_PROGRESS, it.toFloat()) }
                                    startActivity(target)
                                }
                            }
                        },
                        finishedReflection = reflection,
                        onSaveFinishedReflection = { goalStore.saveReflection(bookKey, it) },
                        vm = vm,
                        bilingualSession = bilingualSession,
                        bookTitle = bookTitle,
                        bookAuthor = bookAuthor,
                        accentColor = com.enve.hearth.design.EmberAccent,
                        paletteStyle = paletteStyle,
                        onBack = { finish() },
                        onTrack = {
                            vm.trackFromHere {
                                playback.setPeekMode(readingBook, false)
                                lastOpenedBookStore.record(readingBook)
                            }
                        },
                        onAskLibrarian = { openLibrarian() },
                        onLookupSelection = if (librarianPublication != null) ::openLibrarian else null,
                        onMarkFinished = ::markBookFinished,
                        onVerticalMarginsChanged = { margin -> applyVerticalReadingPadding(margin) },
                        einkActive = themeState.einkProfile.active,
                        continuation = com.enve.app.ui.screens.reader.rememberSeriesContinuation(
                            component, bookId, bookConnectionId, readNextEnabled && !peeking &&
                                (readerState.progressPct >= 95 || readerState.totalPages > 0 && readerState.currentPage >= readerState.totalPages - 1),
                        ),
                        readNextPosition = readNextPosition,
                        onReadNext = onReadNext,
                        restReminder = restReminder,
                        pageTurnStyle = pageTurnStyle,
                        onPageTurnStyleChange = ::savePageTurnStyle,
                        readingRightToLeft = readingRightToLeft,
                        onTurnPage = ::turnPage,
                        onOpenSearchMatch = { book, match ->
                            startActivity(readerIntentForBook(book).putExtra(EXTRA_SEARCH_MATCH, match.toJSON().toString()))
                            finish()
                        },
                        onSearchBook = { book, query ->
                            startActivity(readerIntentForBook(book).putExtra(EXTRA_CLUB_PASSAGE, query.take(200)))
                            finish()
                        },
                    )
                }
                pinchTextScalePreview?.let { preview ->
                    ReaderPinchTextScaleIndicator(preview, chromePalette, themeState.einkProfile.active)
                }
                illustration?.let { shown ->
                    ReaderIllustrationViewer(
                        illustration = shown,
                        palette = chromePalette,
                        eink = themeState.einkProfile.active,
                        onDismiss = {
                            vm.pauseReadingPace()
                            illustration = null
                        },
                    )
                }
                readerState.pendingProgressConflict?.let { prompt ->
                    EnveTheme(
                        appTheme = themeState.effectiveAppTheme,
                        themeColor = themeState.themeColor,
                        dynamicBackgroundEnabled = themeState.dynamicBackgroundEnabled,
                        einkProfile = themeState.einkProfile,
                    ) {
                        ProgressConflictDialog(
                            prompt = prompt,
                            onChooseLocal = {
                                vm.resolveProgressConflict(com.enve.app.viewmodel.ProgressConflictChoice.LOCAL)
                            },
                            onChooseRemote = {
                                vm.resolveProgressConflict(com.enve.app.viewmodel.ProgressConflictChoice.REMOTE)
                            },
                            onDecideLater = {
                                vm.resolveProgressConflict(com.enve.app.viewmodel.ProgressConflictChoice.LATER)
                            },
                        )
                    }
                }
            }
        }

        lifecycleScope.launch {
            val peeking = playback.observePeekMode(readingBook).first()
            vm.init(bookId, bookSource, connectionId, bookTitle, bookAuthor, peeking)
            if (!peeking && savedInstanceState == null) launch { lastOpenedBookStore.record(readingBook) }
            val load = launch { loadBook(bookId, locatorJson, epubProgress, bookFormat) }
            val completed = awaitWithinActiveBudget(
                budgetMs = OPEN_WATCHDOG_MS,
                pausedMs = ::userDecisionElapsedMs,
                await = { budget -> withTimeoutOrNull(budget) { load.join() } != null },
            )
            if (!completed) {
                load.cancel()
                android.util.Log.w("EbookReader", "loadBook exceeded 5m watchdog")
                showError(
                    "Opening this book is taking longer than expected.\n\n" +
                        "Tap back and try again, or check that the book file is " +
                        "intact.",
                )
            }
        }
    }

    private suspend fun loadBook(bookId: String, locatorJson: String?, epubProgress: Float, bookFormat: String?) {
        val sourceFormat = if (bookFormat.isNullOrBlank()) {
            EbookSourceFormat.EPUB
        } else {
            EbookSourceFormat.fromServerType(bookFormat)
        }
        reflowableDocument = false
        librarianPublication = null
        readiumPublication = null
        foliateArchive = null

        val openStartMs = android.os.SystemClock.elapsedRealtime()
        fun logPhase(phase: String, startMs: Long) {
            android.util.Log.i(
                "EbookReader",
                "phase=$phase ms=${android.os.SystemClock.elapsedRealtime() - startMs} totalMs=${android.os.SystemClock.elapsedRealtime() - openStartMs}",
            )
        }

        val cachedProgress = vm.cachedReaderProgress()
        if (cachedProgress?.separateListeningPosition == true) bookLastReadTime = cachedProgress.updatedAt
        val localCheckpoint = EpubBridgeCheckpointCodec.decode(cachedProgress?.locator ?: locatorJson)
        val cacheRoot = profileBinding.runtime.component.storageLocations().cacheDirectory
        val cachedSource = withContext(Dispatchers.IO) {
            if (bookSource == BookSource.LOCAL && sourceFormat.isEpubPackage) {
                val localFile = comicOfflineStorage.getDownloadedFile(offlineDownloadKey(bookSource, bookConnectionId, bookId))
                if (localFile != null && localFile.isFile && localFile.length() > 0) return@withContext null
            }
            if (!sourceFormat.isEpubPackage && sourceFormat != EbookSourceFormat.AZW3) null
            else ReaderCachedSource.find(
                ReaderCachedSource.directory(cacheRoot, bookSource, bookConnectionId), bookId, sourceFormat,
                localCheckpoint?.providerFileId,
            ) ?: localCheckpoint?.let { checkpoint ->
                    ReaderCachedSource.find(File(cacheRoot, "ebooks"), bookId, sourceFormat, checkpoint.providerFileId)
                        ?.takeIf { ReaderCachedSource.matches(it, checkpoint.publicationSha256) }
                }
        }
        val hasOfflineSource = cachedSource != null || comicOfflineStorage.getDownloadedFile(offlineDownloadKey(bookSource, bookConnectionId, bookId))
            ?.let { it.exists() && it.length() > 0L } == true
        val networkAvailable = hasNetworkConnection()
        val useReaderNetwork = shouldUseReaderNetwork(
            hasOfflineSource = hasOfflineSource,
            networkAvailable = networkAvailable,
        )
        val remoteProgressTimeoutMs = if (hasOfflineSource) OFFLINE_REMOTE_PROGRESS_TIMEOUT_MS else REMOTE_PROGRESS_TIMEOUT_MS
        val directAzw3 = sourceFormat == EbookSourceFormat.AZW3
        val resolveProviderFile = useReaderNetwork || (bookSource.usesLibraryApi && networkAvailable)
        val remoteResource = if ((sourceFormat.isEpubPackage || directAzw3) && resolveProviderFile) {
            try {
                withTimeoutOrNull(REMOTE_PROGRESS_TIMEOUT_MS) { vm.getEbookResource() }
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            }
        } else {
            null
        }
        val downloadStartMs = android.os.SystemClock.elapsedRealtime()
        val matchingCachedSource = if (remoteResource?.providerFileId != null) {
            withContext(Dispatchers.IO) {
                ReaderCachedSource.find(
                    ReaderCachedSource.directory(cacheRoot, bookSource, bookConnectionId),
                    bookId, sourceFormat, remoteResource.providerFileId,
                ) ?: cachedSource?.takeIf {
                    ReaderCachedSource.providerFileId(it, bookId, sourceFormat) == remoteResource.providerFileId
                }
            }
        } else cachedSource
        val sourceFile = try { matchingCachedSource ?: downloadEbookSource(bookId, sourceFormat, remoteResource) }
        catch (e: Exception) { showError("Download failed: ${e.message}"); return }
        if (bookSource == BookSource.STORYTELLER && sourceFormat == EbookSourceFormat.READALOUD && networkAvailable) {
            try {
                withContext(com.enve.core.data.remote.ConnectionScope.asContextElement(bookConnectionId)) {
                    StorytellerReadaloudCache.refresh(sourceFile, vm.getEbookDownloadUrl(readaloud = true), okHttpClient)
                }
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                kotlinx.coroutines.currentCoroutineContext().ensureActive()
            }
        }
        logPhase("downloadOrResolveSource", downloadStartMs)
        val ebookResource = remoteResource ?: if (sourceFormat.isEpubPackage || sourceFormat == EbookSourceFormat.AZW3 ||
            (bookSource == BookSource.STORYTELLER && sourceFormat == EbookSourceFormat.READALOUD)
        ) {
            ProviderEbookResource(url = sourceFile.toURI().toString(), format = sourceFormat.name,
                providerFileId = ReaderCachedSource.providerFileId(sourceFile, bookId, sourceFormat)
                    ?: localCheckpoint?.takeIf { ReaderCachedSource.matches(sourceFile, it.publicationSha256) }?.providerFileId)
        } else null

        val normalizeStartMs = android.os.SystemClock.elapsedRealtime()
        val epubFile = if (directAzw3) sourceFile else try {
            setStatus(if (sourceFormat.isEpubPackage || sourceFormat == EbookSourceFormat.READALOUD) "Opening book…" else "Converting ${sourceFormat.displayName}…")
            OnDeviceEbookNormalizer(
                kindleConverter = NativeKindleEpubConverter(applicationContext),
            ).normalizeToEpub(
                source = sourceFile,
                format = sourceFormat,
                outputDir = File(profileBinding.runtime.component.storageLocations().cacheDirectory, "normalized-ebooks"),
                outputName = bookId.replace(Regex("[^a-zA-Z0-9_-]"), "_"),
            )
        } catch (e: EbookNormalizationException) {
            showError(e.message ?: "Could not prepare this ebook.")
            return
        } catch (e: Exception) {
            showError("Could not prepare this ebook: ${e.message}")
            return
        }
        logPhase(if (directAzw3) "directAzw3" else "normalizeToEpub", normalizeStartMs)

        if (!directAzw3 && !looksLikeZip(epubFile)) {
            showError("This file is not a valid EPUB package. It may be a PDF/CBZ or the server returned an invalid download.")
            return
        }

        setStatus("Opening book\u2026")

        if (!vm.state.value.isReady) {
            vm.state.first { it.isReady }
        }

        val customFonts = runCatching { customFontRepository.listFonts() }.getOrDefault(emptyList())
        vm.setTtsBookFile(epubFile)
        val publicationSha256 = withContext(Dispatchers.IO) { epubFile.sha256() }
        openedEbookIdentity = ebookResource?.let {
            EpubBridgeCheckpoint(publicationSha256 = publicationSha256, providerFileId = it.providerFileId,
                observedAt = 0L, sourceEngine = ReaderEngineKind.READIUM)
        }
        openedEbookChanged = (bookSource.usesLibraryApi || bookSource == BookSource.STORYTELLER) && (
            localCheckpoint?.let { it.publicationSha256 != publicationSha256 || it.providerFileId != ebookResource?.providerFileId }
                ?: cachedSource?.let { ReaderCachedSource.providerFileId(it, bookId, sourceFormat) != ebookResource?.providerFileId }
                ?: false
            )
        val foliateSupported = FoliateReaderEngine.isSupported()
        if (directAzw3 && !foliateSupported) {
            showError("AZW3 reading requires an updated Android System WebView.")
            return
        }
        val layout = if (directAzw3) EpubLayout(true) else withContext(Dispatchers.IO) { epubLayout(epubFile) }
        val reflowable = layout.reflowable
        reflowableDocument = reflowable
        librarianPublication = if (reflowable && !directAzw3) epubFile to publicationSha256 else null
        val mayUseFoliate = directAzw3 || (
            requestedReaderEngine == ReaderEngineKind.FOLIATE &&
                sourceFormat.isEpubPackage &&
                (ebookResource == null || EbookSourceFormat.fromServerType(ebookResource.format).isEpubPackage) &&
                foliateSupported &&
                reflowable &&
                !layout.hasMediaOverlay
            )
        if (mayUseFoliate) {
            requestedReaderEngine = ReaderEngineKind.FOLIATE
            foliateArchive = epubFile.takeIf { !directAzw3 }
            val syncBook = currentSyncBook(locatorJson, epubProgress)
            syncCoordinator.registerBook(syncBook)
            if (networkAvailable) lifecycleScope.launch {
                runCatching { syncCoordinator.pullAnnotations(syncBook) }
                syncCoordinator.flushAnnotations(syncBook)
            }
            val openProgress = resolveOpenProgress(
                locatorJson = locatorJson,
                epubProgress = epubProgress,
                networkAvailable = networkAvailable,
                remoteTimeoutMs = remoteProgressTimeoutMs,
                pullAnnotations = false,
                cached = vm.cachedReaderProgress(),
                epubFile = epubFile,
                publication = null,
            )
            val plan = vm.prepareEpubEngineOpen(
                engine = ReaderEngineKind.FOLIATE,
                resource = ebookResource?.copy(format = sourceFormat.name)
                    ?: ProviderEbookResource(url = sourceFile.toURI().toString(), format = sourceFormat.name),
                publicationSha256 = publicationSha256,
                launcherLocator = openProgress.resolution.locatorJson,
                launcherProgress = openProgress.resolution.progress,
                launcherUpdatedAt = maxOf(bookLastReadTime, openProgress.localUpdatedAt),
                remote = openProgress.remote,
            )
            openFoliate(
                epubFile = epubFile,
                plan = plan,
                customFonts = customFonts,
                locatorJson = locatorJson,
                epubProgress = epubProgress,
                bookFormat = bookFormat,
            )
            return
        }

        requestedReaderEngine = ReaderEngineKind.READIUM
        val readium  = profileBinding.runtime.component.readium()
        val customFontResources = ReadiumCustomFontResources(assets, customFonts)
        val readiumOpenStartMs = android.os.SystemClock.elapsedRealtime()
        val asset    = readium.assetRetriever.retrieve(epubFile).getOrElse {
            discardUnreadableEbookCache(sourceFile, epubFile)
            showError("Cannot read EPUB: ${it.describe()}"); return }
        val publication = readium.publicationOpener.open(
            asset = asset,
            allowUserInteraction = false,
            onCreatePublication = {
                if (!customFontResources.isEmpty) {
                    container = CompositeContainer(customFontResources, container)
                    manifest = manifest.copy(resources = manifest.resources + customFontResources.links)
                }
            },
        ).getOrElse {
            discardUnreadableEbookCache(sourceFile, epubFile)
            showError("Cannot parse EPUB: ${it.describe()}"); return
        }
        logPhase("readiumOpen", readiumOpenStartMs)

        val syncStartMs = android.os.SystemClock.elapsedRealtime()
        val cachedReaderProgress = vm.cachedReaderProgress()
        val openProgress = resolveOpenProgress(
            locatorJson = locatorJson,
            epubProgress = epubProgress,
            networkAvailable = networkAvailable,
            remoteTimeoutMs = remoteProgressTimeoutMs,
            pullAnnotations = true,
            cached = cachedReaderProgress,
            epubFile = epubFile,
            publication = publication,
        )
        val progressResolution = openProgress.resolution
        val readiumBridgePlan = ebookResource?.let { resource ->
            vm.prepareEpubEngineOpen(
                engine = ReaderEngineKind.READIUM,
                resource = resource,
                publicationSha256 = publicationSha256,
                launcherLocator = progressResolution.locatorJson,
                launcherProgress = progressResolution.progress,
                launcherUpdatedAt = maxOf(bookLastReadTime, openProgress.localUpdatedAt),
                remote = openProgress.remote,
                readiumEpubFile = epubFile.takeIf { sourceFormat.isEpubPackage },
            )
        }
        val bridgedCheckpoint = readiumBridgePlan?.initialCheckpoint
        val sharedLocator = progressResolution.locatorJson?.takeIf(SharedReadingLocation::isSharedPosition)
        val localSharedCheckpoint = if (readiumBridgePlan == null && sharedLocator != null &&
            sourceFormat != EbookSourceFormat.READALOUD && !directAzw3) {
            EpubBridgeCheckpointCodec.fromReadiumLocator(sharedLocator, publicationSha256,
                providerFileId = null, writerEpoch = 0, revision = 0, observedAt = openProgress.localUpdatedAt)
                ?.let { checkpoint -> withContext(Dispatchers.IO) { EpubCfi.withReadiumAnchor(checkpoint, epubFile) } }
        } else null
        val resolvedLocatorJson = (bridgedCheckpoint ?: localSharedCheckpoint)
            ?.let(EpubBridgeCheckpointCodec::toReadiumLocatorJson)
            ?: progressResolution.locatorJson
        val resolvedProgress = bridgedCheckpoint
            ?.totalProgression
            ?.toFloat()
            ?: progressResolution.progress
        logPhase("pullRemoteProgress", syncStartMs)

        val positionsStartMs = android.os.SystemClock.elapsedRealtime()
        val positions = withContext(Dispatchers.Default) {
            try {
                publication.positionsByReadingOrder().flatten()
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {
                emptyList()
            }
        }
        logPhase("positionsByReadingOrder", positionsStartMs)

        val progressLocator: Locator? = buildInitialLocator(
            publication = publication,
            positions = positions,
            locatorJson = resolvedLocatorJson,
            progress = resolvedProgress,
            bookSource = bookSource,
        )
        val audioResumeSec = selectAudioResumeSeconds(
            locatorAudioSeconds = audioPositionSecondsFromLocatorJson(resolvedLocatorJson),
            cachedAudioSeconds = cachedReaderProgress?.currentTimeSec,
            mayUseCachedAudioPosition = progressResolution.mayUseCachedAudioPosition && !openedEbookChanged,
        )
        val initialLocator: Locator? = if (
            sourceFormat == EbookSourceFormat.READALOUD &&
            audioResumeSec != null &&
            shouldPreferAudioResumeLocator(
                locatorJson = resolvedLocatorJson,
                resolvedProgress = resolvedProgress,
            )
        ) {
            val readAloudTracks = vm.loadStorytellerReadAloudAudioTracks()
            buildReadAloudInitialLocatorFromAudio(
                publication = publication,
                epubFile = epubFile,
                position = AudioLocatorPosition(timeMs = audioResumeSec * 1000L, progression = 0.0),
                audioTracks = readAloudTracks,
            ) ?: progressLocator
        } else {
            progressLocator
        }

        val einkBoldNow = einkManager.einkActive && einkManager.boldText.value
        val einkActiveNow = einkManager.einkActive
        val initialPrefs = vm.state.value.prefs.toEpubPreferences(einkBoldText = einkBoldNow, einkActive = einkActiveNow)

        val selectionCallback = ReaderSelectionCallback(
            onSelectionStarted = { vm.onTextSelectionStarted() },
            onShowPopup = { vm.showSelectionPopup() },
            onClearSelection = { vm.clearSelection() },
        )
        this.selectionCallback = selectionCallback

        val loadedPages = MutableStateFlow(0)
        val factory = EpubNavigatorFactory(publication)
            .createFragmentFactory(
                initialLocator = initialLocator,
                initialPreferences = initialPrefs,
                listener = object : EpubNavigatorFragment.Listener {
                    override fun shouldFollowInternalLink(
                        link: Link,
                        context: HyperlinkNavigator.LinkContext?,
                    ): Boolean {
                        val returnLocator = readiumFootnoteReturnLocator
                        readiumLinkActivatedAtMs = android.os.SystemClock.uptimeMillis()
                        if (!vm.state.value.prefs.popupFootnotes) {
                            returnLocator?.let(vm::noteInternalLinkJump)
                            return true
                        }
                        val footnote = context as? HyperlinkNavigator.FootnoteContext
                        if (footnote != null) {
                            runOnUiThread { showReadiumFootnote(footnote.noteContent, returnLocator) }
                            return false
                        }
                        lifecycleScope.launch {
                            val note = readiumLinkedNote(publication, link, returnLocator)
                            if (note != null) {
                                showReadiumFootnote(note, returnLocator)
                            } else {
                                (vm.readiumReadingAnchor() ?: returnLocator)?.let(vm::noteInternalLinkJump)
                                readiumNavigator?.go(link)
                            }
                        }
                        return false
                    }

                    override fun onExternalLinkActivated(url: AbsoluteUrl) {
                        runCatching {
                            startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(url.toString())))
                        }
                    }
                },
                paginationListener = object : EpubNavigatorFragment.PaginationListener {
                    override fun onPageLoaded() {
                        loadedPages.value++
                    }
                },
                configuration  = EpubNavigatorFragment.Configuration {
                    disablePageTurnsWhileScrolling = true
                    selectionActionModeCallback = selectionCallback
                    decorationTemplates[com.enve.app.readium.NarrationStyle::class] =
                        com.enve.app.readium.narrationTemplate()
                    decorationTemplates[com.enve.app.readium.StrikethroughStyle::class] =
                        com.enve.app.readium.strikethroughTemplate()
                    decorationTemplates[com.enve.app.readium.SquigglyStyle::class] =
                        com.enve.app.readium.squigglyTemplate()
                    BUNDLED_READER_FONTS
                        .filter { it.declareInReadium }
                        .forEach { font ->
                            addFontFamilyDeclaration(
                                fontFamily = org.readium.r2.navigator.preferences.FontFamily(font.family),
                            ) {
                                font.faces.forEach { face ->
                                    customFontResources.sourceUrl(face)?.let { source ->
                                        addFontFace {
                                            addSource(source)
                                            setFontWeight(
                                                if (face.weight >= 700) {
                                                    org.readium.r2.navigator.epub.css.FontWeight.BOLD
                                                } else {
                                                    org.readium.r2.navigator.epub.css.FontWeight.NORMAL
                                                },
                                            )
                                            setFontStyle(
                                                if (face.italic) {
                                                    org.readium.r2.navigator.epub.css.FontStyle.ITALIC
                                                } else {
                                                    org.readium.r2.navigator.epub.css.FontStyle.NORMAL
                                                },
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    customFonts.forEach { font ->
                        val regular = customFontResources.sourceUrl(font.id, CustomFontRepository.Variant.REGULAR)
                        val bold = customFontResources.sourceUrl(font.id, CustomFontRepository.Variant.BOLD)
                        val italic = customFontResources.sourceUrl(font.id, CustomFontRepository.Variant.ITALIC)
                        val boldItalic = customFontResources.sourceUrl(font.id, CustomFontRepository.Variant.BOLD_ITALIC)
                        if (regular == null && bold == null && italic == null && boldItalic == null) return@forEach
                        addFontFamilyDeclaration(
                            fontFamily = org.readium.r2.navigator.preferences.FontFamily(font.displayName),
                        ) {
                            regular?.let { source ->
                                addFontFace {
                                    addSource(source)
                                    setFontWeight(org.readium.r2.navigator.epub.css.FontWeight.NORMAL)
                                    setFontStyle(org.readium.r2.navigator.epub.css.FontStyle.NORMAL)
                                }
                            }
                            bold?.let { source ->
                                addFontFace {
                                    addSource(source)
                                    setFontWeight(org.readium.r2.navigator.epub.css.FontWeight.BOLD)
                                    setFontStyle(org.readium.r2.navigator.epub.css.FontStyle.NORMAL)
                                }
                            }
                            italic?.let { source ->
                                addFontFace {
                                    addSource(source)
                                    setFontWeight(org.readium.r2.navigator.epub.css.FontWeight.NORMAL)
                                    setFontStyle(org.readium.r2.navigator.epub.css.FontStyle.ITALIC)
                                }
                            }
                            boldItalic?.let { source ->
                                addFontFace {
                                    addSource(source)
                                    setFontWeight(org.readium.r2.navigator.epub.css.FontWeight.BOLD)
                                    setFontStyle(org.readium.r2.navigator.epub.css.FontStyle.ITALIC)
                                }
                            }
                        }
                    }
                },
            )
        supportFragmentManager.fragmentFactory = factory

        if (isFinishing || isDestroyed || supportFragmentManager.isStateSaved) return

        val navCommitStartMs = android.os.SystemClock.elapsedRealtime()
        supportFragmentManager.commitNow {
            replace(R.id.epub_container, EpubNavigatorFragment::class.java, Bundle(), "epub_nav")
        }
        logPhase("navigatorCommitNow", navCommitStartMs)

        val nav = supportFragmentManager.findFragmentByTag("epub_nav") as? EpubNavigatorFragment
            ?: run { showError("Navigator failed to start"); return }

        readiumNavigator = nav
        readiumPublication = publication
        readiumFootnoteReturnLocator = nav.currentLocator.value
        vm.attachNavigator(nav, publication, epubFile = epubFile, markRevision = publicationSha256)
        if (bookSource == BookSource.STORYTELLER) {
            watchStorytellerPosition(nav, publication, epubFile, positions, maxOf(
                cachedReaderProgress?.updatedAt ?: bookLastReadTime, openProgress.remote.snapshot?.updatedAt ?: 0L,
            ))
        }
        nav.viewLifecycleOwner.lifecycleScope.launch {
            nav.settings
                .map { it.readingProgression == org.readium.r2.navigator.preferences.ReadingProgression.RTL }
                .distinctUntilChanged()
                .collect { rightToLeft ->
                    readingRightToLeft = rightToLeft
                    pageCurl.rightToLeft = rightToLeft
                }
        }
        nav.viewLifecycleOwner.lifecycleScope.launch {
            var hasEnabledBionicReading = false
            var hasAppliedStudio = false
            val studioScripts = vm.state.map { it.prefs }.distinctUntilChanged()
                .map { ReaderStudioScript.documentScript(it) to ReaderStudioScript.needsScript(it) }
                .distinctUntilChanged()
            combine(
                vm.state.map { it.prefs.bionicReading }.distinctUntilChanged(),
                studioScripts,
                nav.currentLocator.map { it.href }.distinctUntilChanged(),
                loadedPages,
            ) { enabled, studio, _, _ -> enabled to studio }.collectLatest { (enabled, studio) ->
                if (enabled) hasEnabledBionicReading = true
                if (hasEnabledBionicReading) {
                    nav.evaluateQuietly(ReaderBionicScript.makeScript(enabled))
                }
                val (studioScript, studioNeeded) = studio
                if (studioNeeded) hasAppliedStudio = true
                if (hasAppliedStudio) nav.evaluateQuietly(studioScript)
            }
        }
        nav.viewLifecycleOwner.lifecycleScope.launch {
            combine(
                vm.state.map { it.prefs.studio.webMinimumFontSize }.distinctUntilChanged(),
                loadedPages,
            ) { size, _ -> size }.collect { size -> applyReadiumMinimumFontSize(epubContainer, size) }
        }
        startReadiumReflowFit(nav)
        epubContainer.post { prepareReadiumWebViews(epubContainer) }
        lifecycleScope.launch {
            nav.currentLocator.debounce(250).collect { locator ->
                if (readiumFootnoteDialog == null) {
                    readiumFootnoteReturnLocator = locator
                }
            }
        }

        runCatching {
            (nav as? org.readium.r2.navigator.DecorableNavigator)?.addDecorationListener(
                "annotations",
                object : org.readium.r2.navigator.DecorableNavigator.Listener {
                    override fun onDecorationActivated(
                        event: org.readium.r2.navigator.DecorableNavigator.OnActivatedEvent,
                    ): Boolean {
                        val id = event.decoration.id
                        if (vm.annotationForDecoration(id) != null) {
                            vm.showDecorationPopover(id)
                            return true
                        }
                        return false
                    }
                },
            )
        }

        lifecycleScope.launch {
            nav.currentLocator
                .map { it.href.toString() }
                .distinctUntilChanged()
                .drop(1)
                .debounce(120)
                .collect {
                    prepareReadiumWebViews(epubContainer)
                    refreshEinkOnChapterBoundary()

                }
        }

        logPhase("readyToShowNavigator", openStartMs)
        withTimeoutOrNull(READIUM_RESTORE_REVEAL_MS) {
            while (!vm.openRestoreSettled) delay(32)
            readiumFirstFit.await()
            nav.currentLocator.debounce(READIUM_POSITION_STEADY_MS).first()
        }
        showReaderSurface()

    }

    private fun openFoliate(
        epubFile: File,
        plan: EpubOpenPlan,
        customFonts: List<com.enve.app.data.reader.CustomFont>,
        locatorJson: String?,
        epubProgress: Float,
        bookFormat: String?,
        startupAttempt: Int = 1,
    ) {
        val directAzw3 = bookFormat.equals("AZW3", ignoreCase = true)
        foliateReady = false
        foliateFallbackStarted = false
        epubContainer.visibility = View.VISIBLE
        epubContainer.alpha = 0f
        val startCompatibilityFallback: (String) -> Unit = { status ->
            if (directAzw3) {
                showError(status)
            } else if (!foliateFallbackStarted) {
                foliateFallbackStarted = true
                lifecycleScope.launch {
                    foliateEngine?.close()
                    foliateEngine = null
                    requestedReaderEngine = ReaderEngineKind.READIUM
                    loadingRoot.visibility = View.VISIBLE
                    epubContainer.visibility = View.GONE
                    setStatus(status)
                    loadBook(bookId, locatorJson, epubProgress, bookFormat)
                }
            }
        }
        val engine = runCatching {
            FoliateReaderEngine(
                context = this,
                container = epubContainer,
                bookFile = epubFile,
                customFonts = customFonts,
                initialCheckpoint = plan.initialCheckpoint,
                identity = plan.identity,
                initialPreferences = vm.foliatePreferences(),
                onReady = ready@ { toc, checkpoint, restoreMethod ->
                    if (!vm.onFoliateReady(toc, checkpoint, restoreMethod)) {
                        startCompatibilityFallback(
                            if (directAzw3) "Could not restore the saved position in this AZW3 book."
                            else "Opening with the compatible reader…",
                        )
                        return@ready
                    }
                    foliateReady = true
                    showReaderSurface()
                },
                onLocation = vm::onFoliateLocation,
                onSelectionChanged = vm::onFoliateSelectionChanged,
                onAnnotationActivated = vm::showDecorationPopover,
                onExternalLink = { uri ->
                    runCatching {
                        startActivity(Intent(Intent.ACTION_VIEW, uri))
                    }
                },
                onError = { message ->
                    val requiresCompatibilityFallback = message.startsWith("compatibility:")
                    if (!foliateReady &&
                        startupAttempt < FOLIATE_STARTUP_ATTEMPTS &&
                        !foliateFallbackStarted
                    ) {
                        foliateFallbackStarted = true
                        lifecycleScope.launch {
                            foliateEngine?.close()
                            foliateEngine = null
                            loadingRoot.visibility = View.VISIBLE
                            epubContainer.visibility = View.GONE
                            setStatus("Restarting the book renderer…")
                            delay(FOLIATE_RETRY_DELAY_MS)
                            if (!isFinishing && !isDestroyed) {
                                openFoliate(
                                    epubFile = epubFile,
                                    plan = plan,
                                    customFonts = customFonts,
                                    locatorJson = locatorJson,
                                    epubProgress = epubProgress,
                                    bookFormat = bookFormat,
                                    startupAttempt = startupAttempt + 1,
                                )
                            }
                        }
                    } else if (
                        (!foliateReady || requiresCompatibilityFallback) &&
                        !foliateFallbackStarted
                    ) {
                        startCompatibilityFallback(
                            if (directAzw3) "Could not open AZW3: $message"
                            else "Opening with the compatible reader…",
                        )
                    } else {
                        showError(message)
                    }
                },
            )
        }.getOrElse {
            startCompatibilityFallback(
                if (directAzw3) "Could not open AZW3: ${it.message}"
                else "Opening with the compatible reader…",
            )
            return
        }
        engine.onInternalLinkJump = vm::noteInternalLinkJump
        foliateEngine = engine
        vm.attachEngineNavigator(engine, plan, epubFile.takeUnless { directAzw3 })
    }

    private suspend fun markBookFinished(): Boolean {
        val dao = profileBinding.runtime.component.bookCacheDao()
        val cached = dao.getByIdAndConnection(bookId, bookConnectionId) ?: dao.getById(bookId) ?: return false
        return runCatching { profileBinding.runtime.component.library().setFinished(cached.toBook(), true) }.getOrDefault(false)
    }

    private fun showLoadingCover(bookId: String, connectionId: String?) {
        val cover = findViewById<android.widget.ImageView>(R.id.loading_cover)
        cover.clipToOutline = true
        cover.outlineProvider = object : android.view.ViewOutlineProvider() {
            override fun getOutline(view: View, outline: android.graphics.Outline) {
                outline.setRoundRect(0, 0, view.width, view.height, 10f * view.resources.displayMetrics.density)
            }
        }
        lifecycleScope.launch {
            val dao = profileBinding.runtime.component.bookCacheDao()
            val url = (dao.getByIdAndConnection(bookId, connectionId) ?: dao.getById(bookId))?.coverUrl ?: return@launch
            profileBinding.runtime.component.imageLoader().enqueue(
                coil.request.ImageRequest.Builder(this@EbookReaderActivity)
                    .data(url)
                    .target(onSuccess = { drawable ->
                        if (loadingRoot.visibility == View.VISIBLE) {
                            cover.setImageDrawable(drawable)
                            cover.visibility = View.VISIBLE
                            cover.animate().alpha(1f).setDuration(READER_REVEAL_MS).start()
                        }
                    })
                    .build(),
            )
        }
    }

    private fun showReaderSurface() {
        if (isFinishing || isDestroyed) return
        val animate = !reduceMotion && !themeViewModel.themeState.value.einkProfile.active &&
            android.animation.ValueAnimator.areAnimatorsEnabled()
        val opening = animate && intent.getFloatExtra(EXTRA_EPUB_PROGRESS, 0f) <= 0f &&
            intent.getStringExtra(EXTRA_EPUB_LOCATOR).isNullOrBlank()
        val cover = findViewById<android.widget.ImageView>(R.id.loading_cover)
        if (opening && cover.visibility == View.VISIBLE) {
            cover.animate().cancel()
            cover.pivotX = if (readingRightToLeft) cover.width.toFloat() else 0f
            cover.pivotY = cover.height * 0.5f
            cover.cameraDistance = 1500f * resources.displayMetrics.density
            cover.animate().rotationY(if (readingRightToLeft) 82f else -82f)
                .scaleY(1.05f).setDuration(READER_REVEAL_MS * 2).start()
        }
        epubContainer.visibility = View.VISIBLE
        epubContainer.alpha = 1f
        loadingRoot.animate().alpha(0f).setDuration(if (opening) READER_REVEAL_MS * 2 else 0L).withEndAction {
            loadingRoot.visibility = View.GONE
            loadingRoot.alpha = 1f
            cover.apply { animate().cancel(); rotationY = 0f; scaleY = 1f }
            vm.revealChrome()
            intent.getStringExtra(EXTRA_CLUB_PASSAGE)?.let { query ->
                intent.removeExtra(EXTRA_CLUB_PASSAGE)
                vm.showSearch(true)
                vm.updateSearchQuery(query)
            }
            intent.getStringExtra(EXTRA_SEARCH_MATCH)?.let { match ->
                intent.removeExtra(EXTRA_SEARCH_MATCH)
                runCatching { Locator.fromJSON(JSONObject(match)) }.getOrNull()?.let(vm::seekToPassage)
            }
        }.start()
        composeOverlay.visibility = View.VISIBLE
        composeOverlay.elevation = 16f
        composeOverlay.translationZ = 16f
        (composeOverlay.parent as? FrameLayout)?.let { parent ->
            val layoutParams = composeOverlay.layoutParams
            parent.removeView(composeOverlay)
            parent.addView(composeOverlay, layoutParams)
        }
        composeOverlay.bringToFront()
    }

    private suspend fun buildReadAloudInitialLocatorFromAudio(
        publication: org.readium.r2.shared.publication.Publication,
        epubFile: File,
        position: AudioLocatorPosition,
        audioTracks: List<AudioTrack>,
    ): Locator? {
        val engine = MediaOverlayEngine(applicationContext, publication, lifecycleScope, sourceFile = epubFile)
        return try {
            engine.setAudioTimeline(audioTracks)
            val clip = engine.clipForAudioPosition(position) ?: return null
            readAloudLocatorFromClip(
                publication = publication,
                clip = clip,
                totalProgression = MediaOverlayTextProgression.readingProgression(
                    textProgression = clip.textProgression,
                    narrationCompleted = position.progression >= 1.0,
                ),
            )
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            android.util.Log.w("EbookReader", "Could not map read-aloud audio time to EPUB locator", e)
            null
        } finally {
            engine.release(stopPlayback = false)
        }
    }

    private suspend fun readiumLinkedNote(
        publication: org.readium.r2.shared.publication.Publication,
        link: Link,
        returnLocator: Locator?,
    ): String? {
        val linkUrl = link.url()
        val fragment = linkUrl.fragment ?: return null
        val target = publication.linkWithHref(linkUrl.removeFragment()) ?: return null
        val targetHref = target.url().normalize().toString()
        val source = returnLocator?.href?.let(publication::linkWithHref)
        suspend fun read(resourceLink: Link): String? = withContext(Dispatchers.IO) {
            val resource = publication.get(resourceLink) ?: return@withContext null
            try {
                resource.read().getOrNull()?.decodeToString()
            } finally {
                resource.close()
            }
        }
        val targetHtml = read(target) ?: return null
        val linkedAsNoteRef = source?.let { sourceLink ->
            val sourceHtml = read(sourceLink) ?: return@let false
            val sourceUrl = sourceLink.url()
            withContext(Dispatchers.Default) {
                epubLinkIsNoteRef(sourceHtml) { href ->
                    val resolved = Url(href)?.let(sourceUrl::resolve) ?: return@epubLinkIsNoteRef false
                    resolved.fragment == fragment && resolved.removeFragment().normalize().toString() == targetHref
                }
            }
        } ?: false
        return withContext(Dispatchers.Default) { epubNoteHtml(targetHtml, fragment, linkedAsNoteRef) }
    }

    private fun showReadiumFootnote(content: String, returnLocator: Locator?) {
        readiumFootnoteDialog?.dismiss()
        val message = HtmlCompat.fromHtml(content, HtmlCompat.FROM_HTML_MODE_COMPACT)
        val dialog = android.app.AlertDialog.Builder(this)
            .setTitle(R.string.reader_footnote_title)
            .setMessage(message)
            .setPositiveButton(R.string.reader_footnote_close, null)
            .create()
        dialog.setOnDismissListener {
            if (readiumFootnoteDialog === dialog) {
                readiumFootnoteDialog = null
            }
            if (returnLocator != null) {
                epubContainer.post { restoreReadiumPage(returnLocator) }
            }
        }
        readiumFootnoteDialog = dialog
        dialog.show()
        if (returnLocator != null) {
            epubContainer.postDelayed({
                if (readiumFootnoteDialog === dialog) restoreReadiumPage(returnLocator)
            }, 100)
        }
    }

    private fun restoreReadiumPage(locator: Locator) {
        val navigator = readiumNavigator ?: return
        val current = navigator.currentLocator.value
        if (current.href == locator.href && current.locations.progression == locator.locations.progression) return
        navigator.go(locator, animated = false)
    }

    private fun readAloudLocatorFromClip(
        publication: org.readium.r2.shared.publication.Publication,
        clip: SmilClip,
        totalProgression: Double?,
    ): Locator? {
        val href = parsePublicationHref(clip.textHref) ?: return null
        val manifestLink = publication.linkWithHref(href)
        val baseLocator = manifestLink
            ?.let(publication::locatorFromLink)
            ?: Locator(
                href = href,
                mediaType = manifestLink?.mediaType ?: MediaType.XHTML,
            )

        return baseLocator.copyWithLocations(
            fragments = clip.textFragmentId?.let(::listOf).orEmpty(),
            progression = clip.resourceProgression ?: baseLocator.locations.progression,
            totalProgression = totalProgression ?: baseLocator.locations.totalProgression,
        )
    }

    private fun parsePublicationHref(href: String?): Url? {
        if (href.isNullOrBlank()) return null
        return Url(href) ?: Url.fromDecodedPath(href)
    }

    private fun audioPositionSecondsFromLocatorJson(locatorJson: String?): Long? {
        if (locatorJson.isNullOrBlank() || !locatorJson.trim().startsWith("{")) return null
        return runCatching {
            val locations = JSONObject(locatorJson).optJSONObject("locations") ?: return@runCatching null
            val fragments = locations.optJSONArray("fragments") ?: return@runCatching null
            for (index in 0 until fragments.length()) {
                val fragment = fragments.optString(index)
                if (fragment.startsWith("t=")) {
                    return@runCatching fragment.removePrefix("t=")
                        .toDoubleOrNull()
                        ?.roundToLong()
                        ?.coerceAtLeast(0L)
                }
            }
            null
        }.getOrNull()
    }

    private fun shouldPreferAudioResumeLocator(
        locatorJson: String?,
        resolvedProgress: Float,
    ): Boolean {
        if (!isDirectRestorableLocatorForOpen(locatorJson)) return true
        val locatorProgress = locatorTotalProgression(locatorJson) ?: return false
        return kotlin.math.abs(locatorProgress - resolvedProgress.coerceIn(0f, 1f)) > 0.01f
    }

    private fun locatorTotalProgression(locatorJson: String?): Float? {
        if (locatorJson.isNullOrBlank() || !locatorJson.trim().startsWith("{")) return null
        return runCatching {
            JSONObject(locatorJson)
                .optJSONObject("locations")
                ?.optDouble("totalProgression")
                ?.takeIf { !it.isNaN() }
                ?.toFloat()
                ?.coerceIn(0f, 1f)
        }.getOrNull()
    }

    private fun isDirectRestorableLocatorForOpen(locatorJson: String?): Boolean {
        if (locatorJson.isNullOrBlank() || !locatorJson.trim().startsWith("{")) return false
        return runCatching {
            val parsed = Locator.fromJSON(JSONObject(locatorJson))
            parsed != null &&
                parsed.href.toString().isNotBlank() &&
                (bookSource != BookSource.GRIMMORY || isDirectRestorableReadiumLocator(locatorJson))
        }.getOrDefault(false)
    }

    private fun buildInitialLocator(
        publication: org.readium.r2.shared.publication.Publication,
        positions: List<Locator>,
        locatorJson: String?,
        progress: Float,
        bookSource: BookSource,
    ): Locator? {
        val normalized = progress.coerceIn(0f, 1f)

        if (locatorJson != null && locatorJson.trim().startsWith("{")) {
            try {
                val parsed = Locator.fromJSON(JSONObject(locatorJson))
                val canUseParsedLocator = bookSource != BookSource.GRIMMORY ||
                    SharedReadingLocation.isSharedPosition(openProgressPlan?.resolution?.locatorJson) ||
                    isDirectRestorableReadiumLocator(locatorJson)
                if (parsed != null && canUseParsedLocator && locatorResourceInReadingOrder(
                        parsed.href.toString(), publication.readingOrder.map { it.url().toString() }
                    )) {
                    return parsed
                }
            } catch (_: Exception) {}
        }

        val baseLocator = if (positions.isNotEmpty()) {
            val idx = (normalized * positions.size).toInt().coerceIn(0, positions.size - 1)
            positions[idx]
        } else {
            val firstLink = publication.readingOrder.firstOrNull() ?: return null
            Locator(
                href = firstLink.url().removeFragment(),
                mediaType = firstLink.mediaType ?: org.readium.r2.shared.util.mediatype.MediaType.XHTML,
                locations = Locator.Locations(totalProgression = normalized.toDouble())
            )
        }

        return if (normalized > 0.0001f) {
            baseLocator.copy(
                locations = baseLocator.locations.copy(
                    totalProgression = normalized.toDouble()
                )
            )
        } else {
            baseLocator
        }
    }

    private fun isDirectRestorableReadiumLocator(locatorJson: String): Boolean {
        return try {
            val json = JSONObject(locatorJson)
            val highlight = json.optJSONObject("text")
                ?.optString("highlight")
                ?.trim()
                .orEmpty()
            if (highlight.length >= 8) return true

            val locations = json.optJSONObject("locations") ?: return false
            locations.optString("cssSelector").isNotBlank() ||
                locations.optJSONObject("domRange")?.optJSONObject("start")
                    ?.optString("cssSelector")
                    ?.isNotBlank() == true
        } catch (_: Exception) {
            false
        }
    }

    private suspend fun resolveOpenProgress(
        locatorJson: String?,
        epubProgress: Float,
        networkAvailable: Boolean,
        remoteTimeoutMs: Long,
        pullAnnotations: Boolean,
        cached: CachedReaderProgress?,
        epubFile: File,
        publication: org.readium.r2.shared.publication.Publication?,
    ): OpenProgressPlan {
        openProgressPlan?.let { return it }
        if (bookSource == BookSource.LOCAL) {
            intent.getStringExtra(EXTRA_STORY_CHAPTER)?.let { chapter ->
                intent.removeExtra(EXTRA_STORY_CHAPTER)
                val requested = OpenProgressPlan(
                    resolution = OpenProgressResolution(chapter, 0f, mayUseCachedAudioPosition = false),
                    remote = OpenRemoteProgress(snapshot = null, authority = OpenProgressAuthority.AUTOMATIC),
                    localUpdatedAt = System.currentTimeMillis(),
                )
                openProgressPlan = requested
                return requested
            }
        }
        sharedReadingOpenPlan(cached, bookLastReadTime)?.let {
            openProgressPlan = it
            return it
        }

        val changedStorytellerEdition = openedEbookChanged && bookSource == BookSource.STORYTELLER
        val recovered = if (changedStorytellerEdition && publication != null) {
            EpubBridgeCheckpointCodec.decode(cached?.locator ?: locatorJson)?.textQuote?.let { quote ->
                val text = Locator.Text(before = quote.prefix, highlight = quote.exact, after = quote.suffix)
                withTimeoutOrNull(1_500L) { com.enve.app.viewmodel.ReaderMarkRecovery.findUnique(publication, text) }
            }
        } else null
        val fallbackLocator = if (openedEbookChanged) recovered?.toJSON()?.toString() else cached?.locator ?: locatorJson
        val fallbackProgress = recovered?.locations?.totalProgression?.toFloat() ?: when {
            bookSource == BookSource.STORYTELLER -> cached?.progress ?: epubProgress
            openedEbookChanged -> 0f
            cached?.separateListeningPosition == true -> cached.progress
            else -> cached?.progress?.takeIf { it > epubProgress } ?: epubProgress
        }
        val fallbackUpdatedAt = if (bookSource == BookSource.STORYTELLER) {
            cached?.updatedAt ?: bookLastReadTime
        } else if (openedEbookChanged) 0L else {
            EpubBridgeCheckpointCodec.decode(fallbackLocator)?.observedAt
                ?: cached?.takeIf { it.progress > epubProgress }?.updatedAt ?: bookLastReadTime
        }
        val localPlan = OpenProgressPlan(
            resolution = OpenProgressResolution(fallbackLocator, fallbackProgress, mayUseCachedAudioPosition = !openedEbookChanged),
            remote = OpenRemoteProgress(snapshot = null, authority = OpenProgressAuthority.AUTOMATIC),
        )

        val plan = if (vm.peeking.value || !networkAvailable) {
            localPlan
        } else {
            val startedAt = android.os.SystemClock.elapsedRealtime()
            val pull = lifecycleScope.async {
                pullRemoteProgress(fallbackLocator, fallbackProgress, fallbackUpdatedAt, pullAnnotations, epubFile, publication)
            }
            val outcome = withTimeoutOrNull(remoteTimeoutMs) { pull.await() } ?: run {
                android.util.Log.w(
                    "EbookReader",
                    "pullRemoteProgress timed out after ${android.os.SystemClock.elapsedRealtime() - startedAt}ms; opening with local fallback (intentProgress=$epubProgress, cachedProgress=${cached?.progress}, cachedLocator=${cached?.locator != null})",
                )
                lifecycleScope.launch { applyLateRemoteProgress(pull, epubFile, publication) }
                RemoteProgressOutcome.Resolved(localPlan)
            }
            when (outcome) {
                is RemoteProgressOutcome.Resolved -> outcome.plan
                is RemoteProgressOutcome.NeedsChoice -> awaitProgressChoice(outcome, epubFile, publication)
            }
        }
        openProgressPlan = plan
        return plan
    }

    private fun watchStorytellerPosition(
        nav: EpubNavigatorFragment,
        publication: org.readium.r2.shared.publication.Publication,
        epubFile: File,
        positions: List<Locator>,
        openedAt: Long,
    ) {
        var seen = openedAt
        nav.viewLifecycleOwner.lifecycleScope.launch {
            nav.viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                fun active() = !profileBinding.retired && profileCoordinator.activeRuntime.value === profileBinding.runtime &&
                    readiumNavigator === nav && !vm.peeking.value &&
                    vm.state.value.pendingProgressConflict == null && !vm.state.value.readAlongPreparing
                while (true) {
                    val conflict = withTimeoutOrNull(15_000L) { vm.nextStorytellerConflict() }
                    if (!active()) continue
                    val book = currentSyncBook(null, vm.currentReadingProgress().toFloat())
                    val fetched = conflict?.takeUnless { AudioLocatorPosition.isAudioLocator(it.locatorJson) }
                        ?: vm.fetchStorytellerPosition(book) ?: continue
                    val observed = fetched.updatedAt ?: continue
                    if (observed <= maxOf(seen, vm.storytellerActivityAt) || !active()) continue
                    val snapshot = AudioLocatorPosition.parse(fetched.locatorJson)?.let {
                        readAloudSnapshotFromAudio(fetched, it, epubFile, publication)
                    } ?: fetched
                    if (!active()) continue
                    val here = vm.storytellerLocator() ?: continue
                    val percentage = here.locations.totalProgression?.toFloat() ?: vm.currentReadingProgress().toFloat()
                    val lastObserved = maxOf(seen, vm.storytellerActivityAt)
                    if (!com.enve.app.data.sync.ProgressResolutionPolicy.shouldOfferStorytellerJump(
                            percentage, here.toJSON().toString(), lastObserved, snapshot,
                        )) {
                        seen = observed
                        continue
                    }
                    val target = buildInitialLocator(
                        publication, positions, snapshot.locatorJson, snapshot.percentage, bookSource,
                    ) ?: continue
                    val prompt = com.enve.app.viewmodel.ProgressConflictPrompt(
                        localPercentage = percentage,
                        localUpdatedAt = lastObserved.takeIf { it > 0L },
                        remotePercentage = snapshot.percentage,
                        remoteUpdatedAt = observed,
                        remoteSource = snapshot.source,
                        live = true,
                    )
                    if (vm.chooseStorytellerPosition(prompt, snapshot, target)) seen = observed
                }
            }
        }
    }

    private suspend fun applyLateRemoteProgress(
        pull: kotlinx.coroutines.Deferred<RemoteProgressOutcome>,
        epubFile: File,
        publication: org.readium.r2.shared.publication.Publication?,
    ) {
        val outcome = try {
            pull.await()
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {
            return
        }
        val remote = when (outcome) {
            is RemoteProgressOutcome.Resolved -> outcome.plan.remote
            is RemoteProgressOutcome.NeedsChoice ->
                if (vm.readerMovedSinceOpen) return else awaitProgressChoice(outcome, epubFile, publication).remote
        }
        val snapshot = remote.snapshot?.takeIf { remote.authority == OpenProgressAuthority.REMOTE } ?: return
        withTimeoutOrNull(LATE_RESTORE_SETTLE_MS) { while (!vm.openRestoreSettled) delay(100) } ?: return
        if (vm.readerMovedSinceOpen) return
        val checkpoint = vm.lateRemoteCheckpoint(snapshot) ?: return
        val moved = if (publication == null) {
            vm.goToLateFoliateCheckpoint(checkpoint)
        } else {
            val anchored = withContext(Dispatchers.IO) { EpubCfi.withReadiumAnchor(checkpoint, epubFile) }
            val positions = withContext(Dispatchers.Default) { publication.positionsByReadingOrder().flatten() }
            buildInitialLocator(
                publication = publication,
                positions = positions,
                locatorJson = EpubBridgeCheckpointCodec.toReadiumLocatorJson(anchored),
                progress = snapshot.percentage,
                bookSource = bookSource,
            )?.let { vm.goToLateReadiumLocator(it, anchored) } == true
        }
        android.util.Log.i("EbookReader", "Applied late server position, moved=$moved")
    }

    private suspend fun pullRemoteProgress(
        cachedLocatorJson: String?,
        cachedProgress: Float,
        cachedUpdatedAt: Long,
        pullAnnotations: Boolean,
        epubFile: File,
        publication: org.readium.r2.shared.publication.Publication?,
    ): RemoteProgressOutcome {
        val book = currentSyncBook(cachedLocatorJson, cachedProgress)
        val fetched = try {
            if (pullAnnotations) syncCoordinator.pullOnOpen(book) else syncCoordinator.fetchSnapshot(book)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
        val audioPosition = AudioLocatorPosition.parse(fetched?.locatorJson)
        val snapshot = fetched?.let { remote ->
            if (bookSource == BookSource.STORYTELLER && openedEbookChanged && (remote.updatedAt ?: 0L) <= cachedUpdatedAt) {
                remote.copy(locatorJson = null, positionMs = null, href = null, epubCfi = null)
            } else {
                audioPosition?.let { readAloudSnapshotFromAudio(remote, it, epubFile, publication) } ?: remote
            }
        }
        val seededLocal = snapshot?.takeIf {
            audioPosition != null && it.locatorJson != null &&
                kotlin.math.abs(cachedProgress - fetched.percentage) < AUDIO_SEEDED_PROGRESS_TOLERANCE
        }
        val localLocatorJson = seededLocal?.locatorJson ?: cachedLocatorJson
        val localProgress = seededLocal?.percentage ?: cachedProgress
        val result = syncCoordinator.resolveFetchedSnapshot(
            book = book,
            snapshot = snapshot,
            localPercentage = localProgress,
            localUpdatedAt = cachedUpdatedAt.takeIf { it > 0L },
            localLocatorJson = localLocatorJson,
        )

        return when (result) {
            is com.enve.app.data.sync.SyncCoordinator.OpenSyncResult.Apply -> {
                val authority = if (result.useRemote && result.snapshot != null) {
                    OpenProgressAuthority.REMOTE
                } else if (!result.allowRemoteCheckpoint) {
                    OpenProgressAuthority.LOCAL
                } else {
                    OpenProgressAuthority.AUTOMATIC
                }
                RemoteProgressOutcome.Resolved(
                    OpenProgressPlan(
                        resolution = openProgressResolutionFor(
                            authority = authority,
                            localLocatorJson = localLocatorJson,
                            localProgress = localProgress,
                            remoteLocatorJson = result.snapshot?.locatorJson,
                            remoteProgress = result.snapshot?.percentage ?: localProgress,
                        ),
                        remote = OpenRemoteProgress(result.snapshot, authority),
                    ),
                )
            }
            is com.enve.app.data.sync.SyncCoordinator.OpenSyncResult.Conflict ->
                RemoteProgressOutcome.NeedsChoice(result, snapshot, localLocatorJson, localProgress)
        }
    }

    private suspend fun readAloudSnapshotFromAudio(
        snapshot: SyncSnapshot,
        position: AudioLocatorPosition,
        epubFile: File,
        publication: org.readium.r2.shared.publication.Publication?,
    ): SyncSnapshot {
        val locator = publication?.let {
            buildReadAloudInitialLocatorFromAudio(
                publication = it,
                epubFile = epubFile,
                position = position,
                audioTracks = vm.loadStorytellerReadAloudAudioTracks(),
            )
        } ?: return snapshot.copy(locatorJson = null)
        return snapshot.copy(
            percentage = locator.locations.totalProgression?.toFloat() ?: snapshot.percentage,
            locatorJson = locator.toJSON().toString(),
        )
    }

    private suspend fun awaitProgressChoice(
        pending: RemoteProgressOutcome.NeedsChoice,
        epubFile: File,
        publication: org.readium.r2.shared.publication.Publication?,
    ): OpenProgressPlan {
        val conflict = pending.conflict
        val passages = conflictPassages(conflict, epubFile, publication)

        val choice = awaitingUserDecision {
            vm.awaitProgressConflictChoice(
                com.enve.app.viewmodel.ProgressConflictPrompt(
                    localPercentage = conflict.local.percentage,
                    localUpdatedAt = conflict.local.updatedAt,
                    remotePercentage = conflict.remote.percentage,
                    remoteUpdatedAt = conflict.remote.updatedAt,
                    remoteSource = conflict.remoteSource,
                    localPassage = passages?.first,
                    remotePassage = passages?.second,
                ),
            )
        }
        val acceptedRemote = choice == com.enve.app.viewmodel.ProgressConflictChoice.REMOTE
        if (choice == com.enve.app.viewmodel.ProgressConflictChoice.LATER) {
            vm.holdProgressPushes()
        } else {
            syncCoordinator.recordConflictResolution(
                book = currentSyncBook(pending.localLocatorJson, pending.localProgress),
                remoteSource = conflict.remoteSource,
                acceptedRemote = acceptedRemote,
            )
        }

        val authority = if (acceptedRemote) OpenProgressAuthority.REMOTE else OpenProgressAuthority.LOCAL
        return OpenProgressPlan(
            resolution = openProgressResolutionFor(
                authority = authority,
                localLocatorJson = pending.localLocatorJson,
                localProgress = pending.localProgress,
                remoteLocatorJson = conflict.remote.locatorJson,
                remoteProgress = conflict.remote.percentage,
            ),
            remote = OpenRemoteProgress(pending.snapshot, authority),
        )
    }

    private suspend fun conflictPassages(
        conflict: com.enve.app.data.sync.SyncCoordinator.OpenSyncResult.Conflict,
        epubFile: File,
        publication: org.readium.r2.shared.publication.Publication?,
    ): Pair<ProgressConflictPassage?, ProgressConflictPassage?>? {
        suspend fun passages(
            target: org.readium.r2.shared.publication.Publication,
        ): Pair<ProgressConflictPassage?, ProgressConflictPassage?>? = try {
            progressConflictPassages.passages(
                publication = target,
                localLocatorJson = conflict.local.locatorJson,
                localPercentage = conflict.local.percentage,
                remoteLocatorJson = conflict.remote.locatorJson,
                remotePercentage = conflict.remote.percentage,
            )
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }

        if (publication != null) return passages(publication)
        if (epubFile.extension.equals("azw3", ignoreCase = true)) return null

        val readium = profileBinding.runtime.component.readium()
        val asset = readium.assetRetriever.retrieve(epubFile).getOrElse { return null }
        val preview = readium.publicationOpener.open(asset, allowUserInteraction = false).getOrElse {
            withContext(Dispatchers.IO) { runCatching { asset.close() } }
            return null
        }
        return try {
            passages(preview)
        } finally {
            withContext(Dispatchers.IO) { runCatching { preview.close() } }
        }
    }

    private fun userDecisionElapsedMs(): Long {
        val pending = userDecisionStartedAtMs
            .takeIf { it > 0L }
            ?.let { android.os.SystemClock.elapsedRealtime() - it }
            ?: 0L
        return userDecisionTotalMs + pending
    }

    private suspend fun <T> awaitingUserDecision(block: suspend () -> T): T {
        userDecisionStartedAtMs = android.os.SystemClock.elapsedRealtime()
        return try {
            block()
        } finally {
            userDecisionTotalMs += android.os.SystemClock.elapsedRealtime() - userDecisionStartedAtMs
            userDecisionStartedAtMs = 0L
        }
    }

    private fun currentSyncBook(
        localLocatorJson: String?,
        localProgress: Float,
    ) = com.enve.core.data.model.Book(
            id = bookId,
            title = bookTitle,
            source = bookSource,
            connectionId = bookConnectionId,
            mediaType = com.enve.core.data.model.AppMediaType.EBOOK,
            epubLocator = if (bookSource.usesLibraryApi) {
                openedEbookIdentity?.let { identity ->
                    val checkpoint = EpubBridgeCheckpointCodec.decode(localLocatorJson)
                        ?.forPublication(identity.publicationSha256, identity.providerFileId)
                        ?: localLocatorJson?.let {
                            EpubBridgeCheckpointCodec.fromReadiumLocator(it, identity.publicationSha256,
                                identity.providerFileId, 0L, 0L, bookLastReadTime)
                        } ?: identity
                    EpubBridgeCheckpointCodec.encode(checkpoint)
                } ?: localLocatorJson
            } else localLocatorJson,
            epubProgress = localProgress,

            lastReadTime = bookLastReadTime,
        )

    private suspend fun downloadEbookSource(
        bookId: String,
        format: EbookSourceFormat,
        resource: ProviderEbookResource? = null,
    ): File {

        val offlineFile = comicOfflineStorage.getDownloadedFile(offlineDownloadKey(bookSource, bookConnectionId, bookId))
        if (offlineFile != null && offlineFile.exists() && offlineFile.length() > 0 &&
            (!bookSource.usesLibraryApi || resource?.providerFileId == null)
        ) {
            setStatus("Loading offline ${format.displayName}\u2026")
            validateDownloadedEbookSource(offlineFile, format)
            return offlineFile
        }

        val cacheRoot = profileBinding.runtime.component.storageLocations().cacheDirectory
        val dir = (if (format.isEpubPackage || format == EbookSourceFormat.AZW3)
            ReaderCachedSource.directory(cacheRoot, bookSource, bookConnectionId)
        else File(cacheRoot, "ebooks")).also { it.mkdirs() }
        val cached = ReaderCachedSource.find(dir, bookId, format, resource?.providerFileId)
            ?: File(dir, ReaderCachedSource.filename(bookId, format, resource?.providerFileId))

        if (cached.exists() && cached.length() > 0) {
            if (isZipBackedEbook(format) && !looksLikeZip(cached)) {
                cached.delete()
            } else {
                setStatus("Loading cached ${format.displayName}\u2026")
                return cached
            }
        }

        setStatus("Downloading\u2026")
        withContext(Dispatchers.Main) {
            loadingBar.visibility = View.VISIBLE
            loadingPct.visibility = View.VISIBLE
        }

        val downloadUrl = resource?.url
            ?: vm.getEbookDownloadUrl(readaloud = format == EbookSourceFormat.READALOUD)

        if (downloadUrl.startsWith("content://") || downloadUrl.startsWith("file://")) {
            return withContext(Dispatchers.IO) {
                cached.writePublication(format) { output ->
                    val input = contentResolver.openInputStream(android.net.Uri.parse(downloadUrl))
                        ?: throw Exception("Couldn't open the local file. Was it moved or deleted?")
                    input.use { it.copyTo(output) }
                }
            }
        }

        return withContext(Dispatchers.IO + com.enve.core.data.remote.ConnectionScope.asContextElement(bookConnectionId)) {
            val downloadClient = okHttpClient.newBuilder()
                .callTimeout(0, TimeUnit.MILLISECONDS)
                .readTimeout(5, TimeUnit.MINUTES)
                .writeTimeout(1, TimeUnit.MINUTES)
                .build()
            downloadClient.newCall(Request.Builder().url(downloadUrl).build()).execute().use { response ->
                if (response.code == 403 && bookSource == BookSource.ENVE_LIBRARY) {
                    throw java.io.IOException("Ask your Enve Library administrator for download access to read this book on your device.")
                }
                if (!response.isSuccessful) throw Exception("HTTP ${response.code}")
                val body = response.body ?: throw Exception("Empty body")
                val expected = body.contentLength()
                cached.writePublication(format) { output ->
                    val input = body.byteStream()
                    val buffer = ByteArray(16_384)
                    var total = 0L
                    var lastUpdate = 0L
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        output.write(buffer, 0, count)
                        total += count
                        val now = android.os.SystemClock.elapsedRealtime()
                        if (expected > 0 && now - lastUpdate > 200L) {
                            lastUpdate = now
                            val percent = (total * 100 / expected).toInt()
                            withContext(Dispatchers.Main) {
                                loadingBar.progress = percent
                                loadingPct.text = getString(R.string.loading_percent, percent)
                            }
                        }
                    }
                    if (expected > 0 && total != expected) {
                        throw Exception("The download stopped early — got ${total / 1024} KB of ${expected / 1024} KB.")
                    }
                }
                if (bookSource == BookSource.STORYTELLER && format == EbookSourceFormat.READALOUD) {
                    StorytellerReadaloudCache.recordRevision(cached, response.header("ETag"), response.header("Last-Modified"))
                }
                cached
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun hasNetworkConnection(): Boolean {
        val manager = getSystemService(ConnectivityManager::class.java)
        return manager.allNetworks.any { network ->
            val capabilities = manager.getNetworkCapabilities(network) ?: return@any false
            capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                (
                    capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                        capabilities.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) ||
                        capabilities.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
                    )
        }
    }

    private fun discardUnreadableEbookCache(vararg files: File) {
        val cacheRoot = profileBinding.runtime.component.storageLocations().cacheDirectory.absolutePath
        files.filter { it.absolutePath.startsWith(cacheRoot) }.forEach { it.delete() }
    }

    private fun setStatus(msg: String) {
        lifecycleScope.launch(Dispatchers.Main) {
            if (!isFinishing && !isDestroyed) loadingText.text = msg
        }
    }

    private fun showError(msg: String) {
        lifecycleScope.launch(Dispatchers.Main) {
            if (isFinishing || isDestroyed) return@launch
            loadingText.text = msg
            findViewById<View>(R.id.loading_spinner).visibility = View.GONE
            loadingBar.visibility = View.GONE
            loadingPct.visibility = View.GONE
        }
    }

    override fun onPause() {
        super.onPause()
        curlDrag = null
        pageCurl.cancel()
        if (!::profileBinding.isInitialized || profileBinding.retired) return
        vm.flushPreferences()
        vm.flushProgress()
        vm.pauseReadingSession()
        vm.stopAutoScroll()
        vm.pauseTts()
        vm.onReaderBackgrounded()
    }

    override fun onResume() {
        super.onResume()
        pageCurl.highContrast = android.provider.Settings.Secure.getInt(contentResolver, HIGH_TEXT_CONTRAST_SETTING, 0) == 1
        if (!::profileBinding.isInitialized || profileBinding.retired) return
        vm.resumeReadingSession()
        vm.onReaderForegrounded()
    }

    override fun onDestroy() {
        pageCurl.close()
        curlVelocity?.recycle()
        curlVelocity = null
        if (::profileBinding.isInitialized && !profileBinding.retired) vm.setTtsEngine(null)
        foliateEngine?.close()
        foliateEngine = null
        foliateArchive = null
        illustration = null
        readiumFootnoteDialog?.dismiss()
        readiumFootnoteDialog = null
        readiumNavigator = null
        readiumPublication = null
        readiumFootnoteReturnLocator = null
        super.onDestroy()
        ttsEngine?.stop()
        ttsEngine?.shutdown()
        ttsEngine = null
        selectionCallback = null
        openBook?.close()
        openBook = null
    }

    private fun applyVerticalReadingPadding(margin: Float) {
        val normalized = (margin / 2f).coerceIn(0f, 1f)
        val insetDp = normalized * 48f
        verticalReadingPaddingPx = (insetDp * resources.displayMetrics.density).roundToInt()
        applyEpubContainerPadding()
    }

    private fun applyEpubContainerPadding() {
        val left = epubContainerSafeInsets.left
        val top = epubContainerSafeInsets.top + verticalReadingPaddingPx
        val right = epubContainerSafeInsets.right
        val bottom = epubContainerSafeInsets.bottom + verticalReadingPaddingPx
        if (
            left == epubContainer.paddingLeft && top == epubContainer.paddingTop &&
            right == epubContainer.paddingRight && bottom == epubContainer.paddingBottom
        ) {
            return
        }
        vm.preserveReadiumPositionAcross { epubContainer.setPadding(left, top, right, bottom) }
    }

    private fun initTts() {
        ttsEngine = TextToSpeech(this) { status ->
            lifecycleScope.launch {
                if (status != TextToSpeech.SUCCESS) {
                    vm.setTtsUnavailable("Text-to-speech is unavailable on this device.")
                    return@launch
                }
                val engine = ttsEngine ?: return@launch

                val preferred = Locale.getDefault()
                val languageResult = engine.setLanguage(preferred)
                if (languageResult == TextToSpeech.LANG_MISSING_DATA ||
                    languageResult == TextToSpeech.LANG_NOT_SUPPORTED) {
                    val fallbackResult = engine.setLanguage(Locale.US)
                    if (fallbackResult == TextToSpeech.LANG_MISSING_DATA ||
                        fallbackResult == TextToSpeech.LANG_NOT_SUPPORTED) {
                        vm.setTtsUnavailable(
                            "No text-to-speech voice is installed. Install one from Android settings.",
                        )
                        return@launch
                    } else {
                        vm.postTransientMessage(
                            "${preferred.displayLanguage} voice not installed. Using English.",
                        )
                    }
                }
                vm.setTtsEngine(engine)
            }
        }
    }
}

private fun ReadiumError.describe(): String =
    generateSequence(this) { it.cause }
        .take(MAX_READIUM_ERROR_CAUSES)
        .map(ReadiumError::message)
        .filter { it.isNotBlank() }
        .distinct()
        .joinToString(" ")
        .ifBlank { "the file could not be decoded" }

private const val MAX_READIUM_ERROR_CAUSES = 4

internal fun locatorResourceInReadingOrder(href: String, readingOrder: List<String>): Boolean {
    if (href.isBlank()) return false
    fun normalized(value: String): String? = try {
        java.net.URI(value.substringBefore('#').replace(" ", "%20")).normalize().toASCIIString()
            .replace(Regex("%[0-9a-fA-F]{2}")) { it.value.uppercase(Locale.ROOT) }
            .takeIf(String::isNotBlank)
    } catch (_: java.net.URISyntaxException) { null }
    val resource = normalized(href) ?: return false
    return readingOrder.any { normalized(it) == resource }
}

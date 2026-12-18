package com.enve.app.ui.screens.reader

import android.graphics.Bitmap
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.ChevronLeft
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.outlined.BookmarkBorder
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.enve.app.data.reader.ReaderTheme
import com.enve.app.ui.screens.PdfReaderUiState
import com.enve.app.ui.screens.pageLabel
import com.enve.core.data.local.ReaderPageTurnStyle
import com.enve.core.data.model.Book
import com.enve.core.reader.PdfPageAdjust
import com.enve.core.reader.PdfReadingLayout
import com.enve.engine.prefs.ReadNextPosition
import com.enve.engine.theme.HearthPaletteStyle
import com.enve.hearth.design.EmberAccent
import com.enve.hearth.design.Hearth
import com.enve.hearth.design.HearthChip
import com.enve.hearth.design.HearthText
import com.enve.hearth.design.LocalHearth
import com.enve.hearth.design.LocalHearthEink
import com.enve.hearth.design.Overline
import kotlinx.coroutines.delay

private const val ANNOUNCE_SETTLE_MS = 600L

@Composable
internal fun HearthPdfChrome(
    state: PdfReaderUiState,
    einkActive: Boolean,
    paletteStyle: HearthPaletteStyle,
    onBack: () -> Unit,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
    onSeekPage: (Int) -> Unit,
    onOpenAppearance: () -> Unit,
    onCloseAppearance: () -> Unit,
    onLayoutChange: (PdfReadingLayout) -> Unit,
    pageTurnStyle: ReaderPageTurnStyle,
    onPageTurnStyleChange: (ReaderPageTurnStyle) -> Unit,
    onPageViewportChanged: (Rect) -> Unit,
    readNextEnabled: Boolean,
    readNextPosition: ReadNextPosition,
    onReadNext: (Book) -> Unit,
    restReminder: ReaderRestReminderSpec,
    reflowActions: PdfReflowActions,
    actions: PdfReaderActions,
) {
    val palette = readerChromePalette(ReaderTheme.OLED, einkActive, EmberAccent, paletteStyle)
    val reflow = state.reflow
    val rightToLeft = state.rightToLeft
    val mappings = remember(state.notes.marks, reflow.blocks) { state.notes.marks.map { PdfMarks.map(it, reflow.blocks) } }
    val bookmarkedPages = remember(state.notes.marks) {
        state.notes.marks.filter { it.kind == PdfMarkKind.BOOKMARK }.map { it.page }.toSet()
    }
    val bookmarked = state.spread.pages.any { it in bookmarkedPages }
    CompositionLocalProvider(
        LocalHearth provides palette,
        LocalHearthEink provides hearthEinkFor(palette, einkActive),
        LocalPdfReduceMotion provides (state.motion != PdfMotion.FULL),
    ) {
        BoxWithConstraints(Modifier.fillMaxSize().background(if (einkActive) Color.White else Color(0xFF111111))) {
            val wide = maxWidth >= PDF_WIDE_WORKSPACE_DP.dp
            val tool = state.tool
            Row(Modifier.fillMaxSize()) {
                Box(Modifier.weight(1f).fillMaxHeight()) {
                    Column(Modifier.fillMaxSize()) {
                        PdfTopVeil(state.title, state.author, onBack, onOpenAppearance) {
                            if (state.pageCount > 0) {
                                HearthChip(
                                    if (reflow.view == PdfView.REFLOW) "Original" else "Text",
                                    selected = reflow.view == PdfView.REFLOW,
                                    onClick = reflowActions.onToggleView,
                                )
                                VeilGlyph(
                                    if (bookmarked) Icons.Filled.Bookmark else Icons.Outlined.BookmarkBorder,
                                    if (bookmarked) "Remove bookmark" else "Bookmark page",
                                    if (bookmarked) palette.ember else palette.text,
                                    actions.onToggleBookmark,
                                )
                            }
                        }
                        PdfPageArea(
                            state = state,
                            einkActive = einkActive,
                            pageTurnStyle = pageTurnStyle,
                            mappings = mappings,
                            bookmarkedPages = bookmarkedPages,
                            bookmarked = bookmarked,
                            onPrevious = onPrevious,
                            onNext = onNext,
                            onPageViewportChanged = onPageViewportChanged,
                            reflowActions = reflowActions,
                            actions = actions,
                            modifier = Modifier.weight(1f).fillMaxWidth(),
                        )
                        PdfBottomVeil(state, rightToLeft, onPrevious, onNext, onSeekPage, actions)
                    }
                    val nextBook = state.nextInSeries
                    if (readNextEnabled && nextBook != null && state.pageCount > 0 && state.currentPage >= state.pageCount - 1) {
                        HearthReadNextButton(
                            book = nextBook,
                            onClick = { onReadNext(nextBook) },
                            modifier = Modifier
                                .align(if (readNextPosition == ReadNextPosition.TOP) Alignment.TopCenter else Alignment.BottomCenter)
                                .padding(
                                    top = if (readNextPosition == ReadNextPosition.TOP) 96.dp else 0.dp,
                                    bottom = if (readNextPosition == ReadNextPosition.BOTTOM) 96.dp else 0.dp,
                                    start = Hearth.Spacing.XL,
                                    end = Hearth.Spacing.XL,
                                ),
                        )
                    }
                    ReaderRestReminder(
                        spec = restReminder,
                        modifier = Modifier.align(Alignment.Center).padding(horizontal = Hearth.Spacing.XL),
                    )
                }
                if (wide && tool != null) {
                    PdfToolSurface(wide = true, onDismiss = onCloseAppearance) {
                        PdfToolContent(tool, state, wide, mappings, onLayoutChange, pageTurnStyle, onPageTurnStyleChange, reflowActions, actions)
                    }
                }
            }
            if (!wide && tool != null) {
                PdfToolSurface(wide = false, onDismiss = onCloseAppearance) {
                    PdfToolContent(tool, state, wide, mappings, onLayoutChange, pageTurnStyle, onPageTurnStyleChange, reflowActions, actions)
                }
            }
        }
    }
}

internal class PdfReflowActions(
    val onToggleView: () -> Unit,
    val onConvert: () -> Unit,
    val onCancel: () -> Unit,
    val onDismiss: () -> Unit,
    val onDelete: () -> Unit,
    val onAnchor: (Int) -> Unit,
    val onOpenPage: (Int, Int) -> Unit,
    val onReturnToText: () -> Unit,
    val renderRegion: suspend (PdfReflowBlock.Region) -> Bitmap?,
)

internal class PdfReaderActions(
    val thumbnail: suspend (Int) -> Bitmap?,
    val cachedThumbnail: (Int) -> Bitmap?,
    val onOpenTool: (PdfTool) -> Unit,
    val onFoldTurn: (Boolean) -> Unit,
    val onFlickFinished: () -> Unit,
    val onReturn: () -> Unit,
    val onFirstPage: () -> Unit,
    val onLastPage: () -> Unit,
    val onToggleBookmark: () -> Unit,
    val onHighlight: (Int) -> Unit,
    val onJumpToMark: (PdfMarkMapping) -> Unit,
    val onReviewMark: (PdfMark, PdfMarkPlacement?) -> Unit,
    val onDeleteMark: (PdfMark) -> Unit,
    val onDirectionChange: (PdfDirectionChoice) -> Unit,
    val onFlatChange: (Boolean) -> Unit,
    val onPin: (PdfReflowBlock.Region) -> Unit,
    val onPinPage: () -> Unit,
    val onUnpin: () -> Unit,
    val onPageTap: (Int, Float, Float) -> Unit,
    val onScanPreview: (PdfScanRange) -> Unit,
    val onScanApply: (PdfScanRange) -> Unit,
    val onScanClear: () -> Unit,
    val onScanCancel: () -> Unit,
)

@Composable
private fun PdfPageArea(
    state: PdfReaderUiState,
    einkActive: Boolean,
    pageTurnStyle: ReaderPageTurnStyle,
    mappings: List<PdfMarkMapping>,
    bookmarkedPages: Set<Int>,
    bookmarked: Boolean,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
    onPageViewportChanged: (Rect) -> Unit,
    reflowActions: PdfReflowActions,
    actions: PdfReaderActions,
    modifier: Modifier,
) {
    val reflow = state.reflow
    val pinned = state.pinned
    BoxWithConstraints(
        modifier.padding(horizontal = if (state.flat) 0.dp else Hearth.Spacing.L)
            .onGloballyPositioned { onPageViewportChanged(it.boundsInWindow()) },
    ) {
        val reservePin = pinned != null && maxWidth >= PDF_FACING_PANE_DP.dp
        val compare = reflow.view == PdfView.REFLOW && reflow.readable && maxWidth >= PDF_FACING_PANE_DP.dp && !reservePin
        val textMarks = remember(mappings) {
            mappings.filter { it.mark.kind == PdfMarkKind.HIGHLIGHT }.mapNotNull { mapping -> mapping.block?.let { it to mapping.match } }.toMap()
        }
        val bands = remember(mappings, reflow.blocks, reflow.anchor, reflow.focus, compare, state.notes.scans) {
            val cleaned = { page: Int -> state.notes.scanFor(page)?.let { it.deskew || it.trim } == true }
            val marks = mappings.filter { it.mark.kind == PdfMarkKind.HIGHLIGHT }.mapNotNull { mapping ->
                val block = mapping.block?.let { reflow.blocks.getOrNull(it) as? PdfReflowBlock.Paragraph }
                val page = block?.page ?: mapping.mark.page
                (block?.band ?: mapping.mark.band)?.let { PdfPageBand(page, it, emphasis = false) }
            }
            val focus = if (compare) reflow.blocks.getOrNull(reflow.focus ?: reflow.anchor) as? PdfReflowBlock.Paragraph else null
            val emphasis = focus?.let { paragraph -> paragraph.band?.let { PdfPageBand(paragraph.page, it, emphasis = true) } }
            (marks + listOfNotNull(emphasis)).filterNot { cleaned(it.page) }
        }
        val accessibility = buildList {
            add(CustomAccessibilityAction("Next page") { onNext(); true })
            add(CustomAccessibilityAction("Previous page") { onPrevious(); true })
            add(CustomAccessibilityAction("First page") { actions.onFirstPage(); true })
            add(CustomAccessibilityAction("Last page") { actions.onLastPage(); true })
            add(CustomAccessibilityAction(if (bookmarked) "Remove bookmark" else "Bookmark page") { actions.onToggleBookmark(); true })
            add(CustomAccessibilityAction("Pin this page") { actions.onPinPage(); true })
            state.returnPage?.let { page -> add(CustomAccessibilityAction("Return to page ${page + 1}") { actions.onReturn(); true }) }
        }
        val fold = if (
            state.motion == PdfMotion.FULL && !state.flat && !einkActive &&
            pageTurnStyle == ReaderPageTurnStyle.CURL && reflow.view == PdfView.ORIGINAL
        ) {
            PdfFoldSource(state.previousBitmap, state.nextBitmap, state.rightToLeft, actions.onFoldTurn)
        } else {
            null
        }
        Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(Hearth.Spacing.L)) {
            Box(Modifier.weight(1f).fillMaxHeight(), contentAlignment = Alignment.Center) {
                val original: @Composable (Modifier, Boolean) -> Unit = { originalModifier, coupled ->
                    PdfOriginal(
                        state = state,
                        einkActive = einkActive,
                        bands = bands,
                        bookmarkedPages = bookmarkedPages,
                        fold = fold.takeIf { !coupled },
                        accessibility = accessibility,
                        onPageTap = if (coupled) actions.onPageTap else null,
                        modifier = originalModifier,
                    )
                }
                if (reflow.view == PdfView.REFLOW && reflow.readable) {
                    Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(Hearth.Spacing.L)) {
                        if (compare) original(Modifier.weight(1f).fillMaxHeight(), true)
                        PdfReflowText(
                            state = reflow,
                            currentPage = state.currentPage,
                            renderRegion = reflowActions.renderRegion,
                            onAnchor = reflowActions.onAnchor,
                            onOpenPage = reflowActions.onOpenPage,
                            modifier = Modifier.weight(1f).fillMaxHeight(),
                            marks = textMarks,
                            bookmarkedPages = bookmarkedPages,
                            onHighlight = actions.onHighlight.takeIf { reflow.extractionAllowed },
                            onPin = actions.onPin,
                        )
                    }
                } else {
                    original(Modifier.fillMaxSize(), false)
                }
                state.flick?.let { flick ->
                    PdfLeafFlick(flick, state.rightToLeft, actions.cachedThumbnail, actions.onFlickFinished, Modifier.fillMaxSize())
                }
                val returnAnchor = reflow.returnAnchor
                val returnPage = state.returnPage
                Column(
                    Modifier.align(Alignment.TopCenter).padding(top = Hearth.Spacing.M),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.S),
                ) {
                    if (reflow.view == PdfView.ORIGINAL && returnAnchor != null) {
                        HearthChip("Back to text", selected = true, onClick = reflowActions.onReturnToText)
                    }
                    if (returnPage != null && returnPage !in state.spread.pages) {
                        HearthChip("Back to page ${returnPage + 1}", selected = false, onClick = actions.onReturn)
                    }
                }
                if (!reflow.supported || reflow.converting || reflow.failed != null || reflow.sample != null) {
                    PdfReflowPanel(
                        state = reflow,
                        pageCount = state.pageCount,
                        onConvert = reflowActions.onConvert,
                        onCancel = reflowActions.onCancel,
                        onDismissSample = reflowActions.onDismiss,
                        onDelete = reflowActions.onDelete,
                        modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = Hearth.Spacing.M),
                    )
                }
                if (pinned != null && !reservePin) {
                    PdfPinnedFigure(
                        region = pinned,
                        renderRegion = reflowActions.renderRegion,
                        reserved = false,
                        onUnpin = actions.onUnpin,
                        modifier = Modifier.align(Alignment.TopEnd).padding(top = Hearth.Spacing.S),
                    )
                }
            }
            if (pinned != null && reservePin) {
                PdfPinnedFigure(
                    region = pinned,
                    renderRegion = reflowActions.renderRegion,
                    reserved = true,
                    onUnpin = actions.onUnpin,
                    modifier = Modifier.weight(0.6f).fillMaxHeight().padding(vertical = Hearth.Spacing.S),
                )
            }
        }
    }
}

@Composable
private fun PdfOriginal(
    state: PdfReaderUiState,
    einkActive: Boolean,
    bands: List<PdfPageBand>,
    bookmarkedPages: Set<Int>,
    fold: PdfFoldSource?,
    accessibility: List<CustomAccessibilityAction>,
    onPageTap: ((Int, Float, Float) -> Unit)?,
    modifier: Modifier,
) {
    val palette = Hearth.palette
    val error = state.error
    val bitmap = state.currentBitmap
    Box(modifier, contentAlignment = Alignment.Center) {
        when {
            error != null -> Text(
                error,
                style = HearthText.Body,
                color = palette.text,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(Hearth.Spacing.XXL),
            )
            bitmap != null -> PdfPageViewport(
                bitmap = bitmap,
                spread = state.spread,
                pageAdjust = state.layout.pageAdjust,
                contentDescription = "PDF ${pageLabel(state.spread.pages.toList(), state.pageCount).lowercase()}",
                modifier = Modifier.fillMaxSize(),
                slots = state.slots,
                bands = bands,
                bookmarkedPages = bookmarkedPages,
                depth = PdfDepth(
                    strength = PdfPaperDepth.strength(state.meanLuminance, state.highContrast || einkActive, state.flat),
                    pagesBefore = state.spread.first,
                    pagesAfter = state.pageCount - 1 - state.spread.last,
                    rightToLeft = state.rightToLeft,
                ),
                fold = fold,
                lockZoom = state.flat,
                onPageTap = onPageTap,
                actions = accessibility,
            )
            else -> Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.L),
            ) {
                if (!einkActive) CircularProgressIndicator(color = palette.ember)
                Text(state.loadingText, style = HearthText.Body, color = palette.textSecondary)
            }
        }
    }
}

@Composable
private fun PdfTopVeil(
    title: String,
    author: String,
    onBack: () -> Unit,
    onOpenAppearance: () -> Unit,
    trailing: @Composable () -> Unit,
) {
    val palette = Hearth.palette
    val eink = Hearth.eink
    Column(Modifier.fillMaxWidth().background(palette.bg.copy(alpha = if (eink.active) 1f else 0.94f))) {
        Row(
            Modifier.fillMaxWidth().statusBarsPadding()
                .padding(horizontal = Hearth.Spacing.S, vertical = Hearth.Spacing.S),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            VeilGlyph(Icons.AutoMirrored.Outlined.ArrowBack, "Back", palette.text, onBack)
            Spacer(Modifier.width(Hearth.Spacing.S))
            Column(Modifier.weight(1f)) {
                Overline(title)
                if (author.isNotBlank()) {
                    Text(
                        author,
                        style = HearthText.Caption,
                        color = palette.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            trailing()
            VeilGlyph(Icons.Outlined.Tune, "Reader tools", palette.text, onOpenAppearance)
        }
        if (eink.active) Box(Modifier.fillMaxWidth().height(1.dp).background(palette.hairline))
    }
}

@Composable
private fun PdfBottomVeil(
    state: PdfReaderUiState,
    rightToLeft: Boolean,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
    onSeekPage: (Int) -> Unit,
    actions: PdfReaderActions,
) {
    val palette = Hearth.palette
    val eink = Hearth.eink
    var scrubTarget by remember { mutableStateOf<Int?>(null) }
    val label = if (state.pageCount <= 0) "Preparing…" else pageLabel(state.spread.pages.toList(), state.pageCount)
    var announced by remember { mutableStateOf("") }
    LaunchedEffect(label) {
        delay(ANNOUNCE_SETTLE_MS)
        announced = label
    }
    Column(Modifier.fillMaxWidth().background(palette.bg.copy(alpha = if (eink.active) 1f else 0.94f))) {
        if (eink.active) Box(Modifier.fillMaxWidth().height(1.dp).background(palette.hairline))
        Column(
            Modifier.fillMaxWidth().navigationBarsPadding()
                .padding(horizontal = Hearth.Spacing.XL, vertical = Hearth.Spacing.M),
            verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.S),
        ) {
            val target = scrubTarget
            if (target != null) {
                val extract = if (state.reflow.view == PdfView.REFLOW && state.reflow.readable) {
                    state.reflow.blocks.asSequence().filterIsInstance<PdfReflowBlock.Paragraph>()
                        .firstOrNull { it.page == target }?.text ?: "No text on this page"
                } else {
                    null
                }
                PdfPagePreview(target, state.pageCount, extract, actions.thumbnail, Modifier.align(Alignment.CenterHorizontally))
            }
            if (state.pageCount > 0) {
                Box(Modifier.fillMaxWidth().graphicsLayer { if (rightToLeft) scaleX = -1f }) {
                    PageRibbon(
                        displayPage = target ?: state.currentPage,
                        pageCount = state.pageCount,
                        onScrub = { scrubTarget = it },
                        onCommit = { scrubTarget = null; onSeekPage(it) },
                    )
                }
            }
            val atStart = state.spread.first <= 0
            val atEnd = state.spread.last >= state.pageCount - 1
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                if (rightToLeft) {
                    VeilGlyph(Icons.Filled.ChevronLeft, "Next page", palette.text, onNext, enabled = !atEnd)
                } else {
                    VeilGlyph(Icons.Filled.ChevronLeft, "Previous page", palette.text, onPrevious, enabled = !atStart)
                }
                Text(
                    if (target != null) "Page ${target + 1} of ${state.pageCount}" else label,
                    style = HearthText.Caption,
                    color = palette.textSecondary,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.weight(1f),
                )
                if (rightToLeft) {
                    VeilGlyph(Icons.Filled.ChevronRight, "Previous page", palette.text, onPrevious, enabled = !atStart)
                } else {
                    VeilGlyph(Icons.Filled.ChevronRight, "Next page", palette.text, onNext, enabled = !atEnd)
                }
            }
            if (state.isLoading && state.loadingProgress != null) {
                Text(
                    "${state.loadingProgress}%",
                    style = HearthText.Caption,
                    color = palette.textTertiary,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            Box(
                Modifier.size(1.dp).semantics {
                    liveRegion = LiveRegionMode.Polite
                    contentDescription = announced
                },
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PdfToolContent(
    tool: PdfTool,
    state: PdfReaderUiState,
    wide: Boolean,
    mappings: List<PdfMarkMapping>,
    onLayoutChange: (PdfReadingLayout) -> Unit,
    pageTurnStyle: ReaderPageTurnStyle,
    onPageTurnStyleChange: (ReaderPageTurnStyle) -> Unit,
    reflowActions: PdfReflowActions,
    actions: PdfReaderActions,
) {
    val palette = Hearth.palette
    val layout = state.layout
    val reflow = state.reflow
    val haptics = rememberReaderHaptics()
    when (tool) {
        PdfTool.MARKS -> PdfMarksPanel(
            mappings = mappings,
            blocks = if (reflow.readable) reflow.blocks else emptyList(),
            onJump = actions.onJumpToMark,
            onReview = actions.onReviewMark,
            onDelete = actions.onDeleteMark,
        )
        PdfTool.SCAN -> PdfScanPanel(
            state = state.scan,
            pageCount = state.pageCount,
            currentPage = state.currentPage,
            applied = state.notes.scans,
            extractionAllowed = reflow.extractionAllowed,
            wide = wide,
            onPreview = actions.onScanPreview,
            onApply = actions.onScanApply,
            onClear = actions.onScanClear,
            onCancel = actions.onScanCancel,
        )
        PdfTool.APPEARANCE -> {
            Overline("Tools")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(Hearth.Spacing.S), verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.S)) {
                HearthChip("Marks (${state.notes.marks.size})", selected = false, onClick = { actions.onOpenTool(PdfTool.MARKS) })
                HearthChip("Scan cleanup", selected = false, onClick = { actions.onOpenTool(PdfTool.SCAN) })
                HearthChip(if (state.pinned != null) "Pin this page instead" else "Pin this page", selected = false, onClick = actions.onPinPage)
            }
            Overline("Appearance")
            PdfToggleRow("Two-page view", layout.twoPageView, enabled = true) {
                onLayoutChange(layout.copy(twoPageView = it))
            }
            PdfToggleRow("Show cover separately", layout.showCoverSeparately, enabled = layout.twoPageView) {
                onLayoutChange(layout.copy(showCoverSeparately = it))
            }
            PdfToggleRow("Flat reference mode", state.flat, enabled = true, onCheck = actions.onFlatChange)
            Text(
                "Edge-to-edge pages, instant turns, no paper shading, and zoom stays put on pages of the same size.",
                style = HearthText.Caption,
                color = palette.textSecondary,
            )
            Overline("Reading Direction")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(Hearth.Spacing.S), verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.S)) {
                PdfDirectionChoice.entries.forEach { choice ->
                    val label = if (choice == PdfDirectionChoice.AUTO) {
                        "${choice.label} (${if (state.documentRightToLeft) "right to left" else "left to right"})"
                    } else {
                        choice.label
                    }
                    HearthChip(label, selected = state.notes.direction == choice, onClick = { actions.onDirectionChange(choice) })
                }
            }
            Overline("Page Adjust")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(Hearth.Spacing.S), verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.S)) {
                PdfPageAdjust.entries.forEach { adjust ->
                    HearthChip(
                        adjust.label,
                        selected = layout.pageAdjust == adjust,
                        onClick = { onLayoutChange(layout.copy(pageAdjust = adjust)) },
                    )
                }
            }
            Overline("Page Turns")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(Hearth.Spacing.S), verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.S)) {
                listOf(ReaderPageTurnStyle.STANDARD to "Standard", ReaderPageTurnStyle.CURL to "Page curl").forEach { (style, label) ->
                    HearthChip(
                        label,
                        selected = pageTurnStyle == style,
                        onClick = {
                            if (pageTurnStyle != style) haptics.tick()
                            onPageTurnStyleChange(style)
                        },
                    )
                }
            }
            if (pageTurnStyle == ReaderPageTurnStyle.CURL) {
                Text(
                    "Drag a page corner to turn it, or use the page arrows and keys. Off on e-ink, with reduced motion and in flat reference mode.",
                    style = HearthText.Caption,
                    color = palette.textSecondary,
                )
            }
            if (reflow.complete) PdfReflowPanel(reflow, state.pageCount, reflowActions.onConvert, reflowActions.onCancel, reflowActions.onDismiss, reflowActions.onDelete)
        }
    }
}

@Composable
internal fun PdfToggleRow(label: String, checked: Boolean, enabled: Boolean, onCheck: (Boolean) -> Unit) {
    val palette = Hearth.palette
    Row(
        Modifier.fillMaxWidth().sizeIn(minHeight = 48.dp)
            .toggleable(value = checked, enabled = enabled, role = Role.Switch, onValueChange = onCheck),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            label,
            style = HearthText.Body,
            color = if (enabled) palette.text else palette.textTertiary,
            modifier = Modifier.weight(1f).padding(end = Hearth.Spacing.M),
        )
        Switch(
            checked = checked,
            onCheckedChange = null,
            enabled = enabled,
            colors = SwitchDefaults.colors(checkedTrackColor = palette.ember, checkedThumbColor = palette.readableOnEmber),
        )
    }
}

package com.enve.app.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.slideInVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.toSize
import androidx.core.graphics.drawable.toBitmap
import coil.compose.AsyncImage
import coil.imageLoader
import coil.request.ImageRequest
import coil.request.SuccessResult
import com.enve.core.data.model.Book
import com.enve.app.ui.screens.reader.ReaderPageCurlGeometry
import com.enve.app.ui.theme.EnveTheme
import com.enve.app.ui.theme.einkAwareBackground
import com.enve.app.viewmodel.ComicPageFit
import com.enve.app.viewmodel.ComicReaderSettings
import com.enve.app.viewmodel.ComicReadingDirection
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import java.io.File
import kotlin.math.abs

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun ComicHorizontalPager(
    pages: List<File>,
    entries: List<List<Int>>,
    availablePages: Set<Int>,
    widePages: Set<Int>,
    currentPage: Int,
    spreadActive: Boolean,
    settings: ComicReaderSettings,
    bgColor: Color,
    flatReference: Boolean,
    curlEnabled: Boolean,
    quiet: Boolean,
    highContrast: Boolean,
    onPageChange: (Int) -> Unit,
    onToggleChrome: () -> Unit,
    tapZoneWidth: Float,
    onPagesNeeded: (List<Int>) -> Unit,
    onTurnPastEnd: () -> Unit,
    inspect: ComicInspectState,
    inspectPinned: Boolean,
    onToggleInspect: () -> Unit,
    memoryPressure: Int,
    modifier: Modifier = Modifier,
) {
    val entryIndex = remember(currentPage, entries) {
        entries.indexOfFirst { currentPage in it }.coerceAtLeast(0)
    }

    val ctx = LocalContext.current
    val density = LocalDensity.current.density
    val scope = rememberCoroutineScope()

    PrefetchComicPages(
        pages = pages,
        availablePages = availablePages,
        currentPage = currentPage,
        spreadActive = spreadActive,
        onPagesNeeded = onPagesNeeded,
    )

    val isRtl = settings.readingDirection == ComicReadingDirection.RIGHT_TO_LEFT
    val singleScale = settings.pageFit.toContentScale()
    val depth = if (flatReference) 0f else ReaderPageCurlGeometry.depth(bgColor.toArgb(), highContrast)
    val stack = ComicSpreadNavigation.stackFractions(entryIndex, entries.size, isRtl)
    var viewport by remember { mutableStateOf(IntSize.Zero) }
    var lockedZoom by remember { mutableStateOf<ComicLockedZoom?>(null) }
    val turnImages = remember(pages) { mutableStateMapOf<Int, ImageBitmap>() }

    var liveZoom by remember { mutableStateOf(1f to Offset.Zero) }

    LaunchedEffect(flatReference) { if (!flatReference) lockedZoom = null }
    LaunchedEffect(memoryPressure) { if (memoryPressure > 0) turnImages.clear() }

    val inspectWanted = inspectPinned || inspect.holding
    val inspectFiles = remember(pages, entries, entryIndex, isRtl, availablePages) {
        spreadDisplayOrder(entries.getOrNull(entryIndex).orEmpty(), isRtl)
            .filter { it in pages.indices }
            .map { pages[it] to (it in availablePages) }
    }
    val inspectSizes by produceState(emptyList<File>() to emptyList<IntSize?>(), inspectFiles, inspectWanted) {
        value = if (inspectWanted) {
            inspectFiles.map { it.first } to inspectFiles.map { (file, available) -> if (available) comicImageSize(file) else null }
        } else {
            emptyList<File>() to emptyList()
        }
    }
    LaunchedEffect(inspectSizes, inspectFiles, viewport, singleScale, liveZoom) {
        val (files, sizes) = inspectSizes
        inspect.viewport = viewport.toSize()
        inspect.scale = liveZoom.first
        inspect.offset = liveZoom.second
        inspect.pages = if (files == inspectFiles.map { it.first }) {
            comicInspectPages(files, sizes, viewport.toSize(), singleScale)
        } else {
            emptyList()
        }
    }

    LaunchedEffect(curlEnabled, entryIndex, entries, availablePages, viewport) {
        if (!curlEnabled || viewport == IntSize.Zero) {
            turnImages.clear()
            return@LaunchedEffect
        }
        val wanted = (entryIndex - 1..entryIndex + 1)
            .flatMap { entries.getOrNull(it).orEmpty() }
            .filter { it in availablePages }
        turnImages.keys.filter { it !in wanted }.forEach(turnImages::remove)
        wanted.filter { it !in turnImages }.forEach { index ->
            val result = ctx.imageLoader.execute(
                ImageRequest.Builder(ctx)
                    .data(pages[index])
                    .size(viewport.width, viewport.height)
                    .build(),
            )
            (result as? SuccessResult)?.drawable?.toBitmap()?.asImageBitmap()?.let { turnImages[index] = it }
        }
    }

    Box(modifier.onSizeChanged { viewport = it }) {
        key(entries, isRtl) {
            val pagerState = rememberPagerState(
                initialPage = entryIndex,
                pageCount = { entries.size },
            )
            val turn = remember { ComicTurnState() }
            val latestEntry by rememberUpdatedState(entryIndex)
            val latestCurl by rememberUpdatedState(curlEnabled)
            val latestScale by rememberUpdatedState(singleScale)
            val latestPageChange by rememberUpdatedState(onPageChange)
            val latestPastEnd by rememberUpdatedState(onTurnPastEnd)
            val latestDensity by rememberUpdatedState(density)

            LaunchedEffect(viewport) { turn.cancel() }

            LaunchedEffect(pagerState.settledPage, entries) {
                val visible = entries.getOrNull(pagerState.settledPage) ?: return@LaunchedEffect
                if (currentPage !in visible) {
                    onPageChange(visible.first())
                    (ctx as? ComicReaderActivity)?.refreshEinkAfterPageTurn()
                }
            }

            LaunchedEffect(currentPage, entries) {
                val target = entries.indexOfFirst { currentPage in it }
                if (target < 0 || target == pagerState.currentPage) return@LaunchedEffect
                val inFlight = turn.active || pagerState.isScrollInProgress || abs(pagerState.currentPageOffsetFraction) > 0.001f
                if (ComicSpreadNavigation.shouldAnimate(pagerState.currentPage, target, inFlight, quiet || flatReference)) {
                    pagerState.animateScrollToPage(target)
                } else {
                    pagerState.scrollToPage(target)
                }
            }

            fun frameFor(forward: Boolean, touchY: Float?): ComicTurnFrame? {
                if (!latestCurl) return null
                val from = latestEntry
                val to = from + if (forward) 1 else -1
                val fromEntry = entries.getOrNull(from) ?: return null
                val toEntry = entries.getOrNull(to) ?: return null
                return ComicTurnFrame.build(
                    targetEntry = to,
                    fromDisplay = spreadDisplayOrder(fromEntry, isRtl),
                    toDisplay = spreadDisplayOrder(toEntry, isRtl),
                    fromRight = ReaderPageCurlGeometry.curlsFromRight(forward, isRtl),
                    touchY = touchY,
                    viewport = viewport.toSize(),
                    singleScale = latestScale,
                    image = { turnImages[it] },
                )
            }

            fun commit(frame: ComicTurnFrame) {
                scope.launch {
                    pagerState.scrollToPage(frame.targetEntry)
                    latestPageChange(frame.targetPage)
                }
            }

            val step: (Boolean, Boolean) -> Unit = remember(turn) {
                { forward, curl ->
                    val interrupted = turn.active
                    turn.cancel()
                    val targetIndex = latestEntry + if (forward) 1 else -1
                    val target = entries.getOrNull(targetIndex)
                    if (target == null && forward && !interrupted) {
                        latestPastEnd()
                    } else if (target != null) {
                        val frame = if (curl && !interrupted) frameFor(forward, null) else null
                        if (interrupted) {
                            scope.launch {
                                pagerState.scrollToPage(targetIndex)
                                latestPageChange(target.first())
                            }
                        } else if (frame == null) {
                            latestPageChange(target.first())
                        } else {
                            turn.play(scope, frame)
                            commit(frame)
                        }
                    }
                }
            }

            val gestures = remember(turn) {
                ComicTurnGestures(
                    begin = { forward, start ->
                        turn.cancel()
                        frameFor(forward, start.y)?.let { turn.begin(it, start) } != null
                    },
                    follow = turn::follow,
                    release = { velocityX ->
                        turn.frame?.let { frame ->
                            val toward = ReaderPageCurlGeometry.towardTurn(velocityX, frame.fromRight)
                            if (ReaderPageCurlGeometry.commits(turn.progress, toward / latestDensity)) {
                                turn.settle(scope, commit = true)
                                commit(frame)
                            } else {
                                turn.settle(scope, commit = false)
                            }
                        }
                    },
                    cancel = { turn.settle(scope, commit = false) },
                )
            }

            val spreadWord = if (spreadActive) "spread" else "page"
            HorizontalPager(
                state = pagerState,
                modifier = Modifier
                    .fillMaxSize()
                    .background(bgColor)
                    .semantics {
                        customActions = listOf(
                            CustomAccessibilityAction("Next $spreadWord") { step(true, false); true },
                            CustomAccessibilityAction("Previous $spreadWord") { step(false, false); true },
                            CustomAccessibilityAction(if (inspectPinned) "Stop inspecting" else "Inspect lettering") {
                                onToggleInspect()
                                true
                            },
                        )
                    },
                reverseLayout = isRtl,
                beyondViewportPageCount = 1,
                userScrollEnabled = !turn.active,
                key = { idx -> entries.getOrNull(idx)?.joinToString() ?: idx.toString() },
            ) { pageIdx ->
                val pageIndices = entries.getOrElse(pageIdx) { listOf(pageIdx.coerceIn(pages.indices)) }
                LaunchedEffect(pageIndices) { onPagesNeeded(pageIndices) }
                val displayIndices = spreadDisplayOrder(pageIndices, isRtl)
                val shape = ComicSpreadNavigation.shape(pageIndices, widePages)

                ZoomableComicSpread(
                    pageFiles = displayIndices.map { pages[it] },
                    pageAvailability = displayIndices.map { it in availablePages },
                    pageDescription = pageLabel(pageIndices, pages.size),
                    settings = settings,
                    bgColor = bgColor,
                    flatReference = flatReference,
                    depth = depth,
                    current = pageIdx == pagerState.settledPage,
                    lockedZoom = if (flatReference) ComicSpreadNavigation.lockedZoomFor(lockedZoom, shape) else null,
                    onZoomChange = { scale, offset ->
                        if (flatReference) lockedZoom = if (scale <= 1.02f) null else ComicLockedZoom(shape, scale, offset)
                    },
                    onLiveZoom = { scale, offset -> liveZoom = scale to offset },
                    inspect = inspect,
                    onTurn = step,
                    turnGestures = gestures,
                    isRtl = isRtl,
                    onToggleChrome = onToggleChrome,
                    tapZoneWidth = tapZoneWidth,
                    modifier = Modifier.fillMaxSize(),
                )
            }

            turn.frame?.let { frame ->
                ComicTurnOverlay(
                    frame = frame,
                    finger = turn.finger,
                    background = bgColor,
                    depth = depth,
                    edge = if (bgColor.luminance() < 0.5f) Color.White else Color.Black,
                    stack = stack,
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
    }
}

internal class ComicTurnGestures(
    val begin: (forward: Boolean, start: Offset) -> Boolean,
    val follow: (Offset) -> Unit,
    val release: (velocityX: Float) -> Unit,
    val cancel: () -> Unit,
)

internal fun buildPageEntries(pageCount: Int, spreadActive: Boolean, widePages: Set<Int>): List<List<Int>> {
    if (!spreadActive || pageCount <= 0) return (0 until pageCount).map { listOf(it) }
    val result = mutableListOf(listOf(0))
    var i = 1
    while (i < pageCount) {
        val next = i + 1
        if (i in widePages || next >= pageCount || next in widePages) {
            result.add(listOf(i))
            i++
        } else {
            result.add(listOf(i, next))
            i += 2
        }
    }
    return result
}

internal fun spreadDisplayOrder(pageIndices: List<Int>, isRtl: Boolean): List<Int> =
    if (isRtl) pageIndices.reversed() else pageIndices

@Composable
private fun ZoomableComicSpread(
    pageFiles: List<File>,
    pageAvailability: List<Boolean>,
    pageDescription: String,
    settings: ComicReaderSettings,
    bgColor: Color,
    flatReference: Boolean,
    depth: Float,
    current: Boolean,
    lockedZoom: ComicLockedZoom?,
    onZoomChange: (Float, Offset) -> Unit,
    onLiveZoom: (Float, Offset) -> Unit,
    inspect: ComicInspectState,
    onTurn: (forward: Boolean, curl: Boolean) -> Unit,
    turnGestures: ComicTurnGestures,
    isRtl: Boolean,
    onToggleChrome: () -> Unit,
    tapZoneWidth: Float,
    modifier: Modifier = Modifier,
) {
    var scale by remember(pageFiles) { mutableFloatStateOf(lockedZoom?.scale ?: 1f) }
    var offset by remember(pageFiles) { mutableStateOf(lockedZoom?.offset ?: Offset.Zero) }
    var swipeAccum by remember(pageFiles) { mutableFloatStateOf(0f) }
    var edgePull by remember(pageFiles) { mutableFloatStateOf(0f) }
    var edgePageTurnTriggered by remember(pageFiles) { mutableStateOf(false) }
    val onPrevious = { onTurn(false, scale <= 1.02f) }
    val onNext = { onTurn(true, scale <= 1.02f) }

    LaunchedEffect(flatReference, current, lockedZoom) {
        if (flatReference && !current) {
            scale = lockedZoom?.scale ?: 1f
            offset = lockedZoom?.offset ?: Offset.Zero
        }
    }

    LaunchedEffect(current, scale, offset) {
        if (current) onLiveZoom(scale, offset)
    }

    Box(
        modifier = modifier
            .background(bgColor)
            .comicInspectHold(pageFiles, current, inspect)
            .pointerInput(pageFiles, settings.zoomEnabled, scale, isRtl, tapZoneWidth) {
                detectTapGestures(
                    onDoubleTap = {
                        if (!settings.zoomEnabled) return@detectTapGestures
                        scale = if (scale > 1.05f) 1f else 2.5f
                        offset = Offset.Zero
                        onZoomChange(scale, offset)
                    },
                    onTap = { position ->
                        when (ReaderTapZones.zoneAt(position.x, size.width.toFloat(), tapZoneWidth)) {
                            ReaderTapZone.LEFT_EDGE -> if (isRtl) onNext() else onPrevious()
                            ReaderTapZone.RIGHT_EDGE -> if (isRtl) onPrevious() else onNext()
                            ReaderTapZone.CENTER -> onToggleChrome()
                        }
                    },
                )
            }
            .pointerInput(pageFiles) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    do {
                        val event = awaitPointerEvent()
                    } while (event.changes.any { it.pressed })
                    edgePull = 0f
                    edgePageTurnTriggered = false
                }
            }
            .pointerInput(pageFiles, settings.zoomEnabled, isRtl) {
                if (!settings.zoomEnabled) return@pointerInput
                detectTransformGestures { _, pan, zoom, _ ->
                    val newScale = (scale * zoom).coerceIn(1f, 5f)
                    val maximumOffsetX = size.width * (newScale - 1f) / 2f
                    val maximumOffsetY = size.height * (newScale - 1f) / 2f
                    val proposedOffset = offset + pan
                    val clampedOffset = Offset(
                        x = proposedOffset.x.coerceIn(-maximumOffsetX, maximumOffsetX),
                        y = proposedOffset.y.coerceIn(-maximumOffsetY, maximumOffsetY),
                    )

                    if (newScale <= 1.02f || abs(zoom - 1f) >= 0.01f) {
                        edgePull = 0f
                    } else {
                        val overflow = proposedOffset.x - clampedOffset.x
                        if (abs(pan.x) > abs(pan.y) && abs(overflow) > 0.5f) {
                            if (edgePull != 0f && edgePull * overflow < 0f) edgePull = 0f
                            edgePull += overflow
                            if (!edgePageTurnTriggered && abs(edgePull) >= 56.dp.toPx()) {
                                edgePageTurnTriggered = true
                                when {
                                    edgePull > 0f && isRtl -> onNext()
                                    edgePull > 0f -> onPrevious()
                                    isRtl -> onPrevious()
                                    else -> onNext()
                                }
                            }
                        } else if (abs(overflow) <= 0.5f) {
                            edgePull = 0f
                        }
                    }

                    scale = newScale
                    offset = if (newScale <= 1.02f) Offset.Zero else clampedOffset
                    onZoomChange(scale, offset)
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .matchParentSize()
                .pointerInput(pageFiles, scale, isRtl, turnGestures) {
                    var dragStart = Offset.Zero
                    var curling: Boolean? = null
                    val velocity = VelocityTracker()
                    detectHorizontalDragGestures(
                        onDragStart = { start ->
                            dragStart = start
                            curling = null
                            velocity.resetTracking()
                        },
                        onHorizontalDrag = { change, dragAmount ->
                            if (scale > 1.02f) return@detectHorizontalDragGestures
                            change.consume()
                            if (curling == null && dragAmount != 0f) {
                                curling = turnGestures.begin(ReaderPageCurlGeometry.forwardForSwipe(dragAmount, isRtl), dragStart)
                            }
                            if (curling == true) {
                                velocity.addPosition(change.uptimeMillis, change.position)
                                turnGestures.follow(change.position)
                            } else {
                                swipeAccum += dragAmount
                            }
                        },
                        onDragEnd = {
                            if (curling == true) {
                                curling = null
                                swipeAccum = 0f
                                turnGestures.release(velocity.calculateVelocity().x)
                                return@detectHorizontalDragGestures
                            }
                            if (scale > 1.02f) {
                                swipeAccum = 0f
                                return@detectHorizontalDragGestures
                            }
                            val threshold = 56f
                            val swipedLeft = swipeAccum <= -threshold
                            val swipedRight = swipeAccum >= threshold
                            when {
                                swipedLeft && !isRtl -> onNext()
                                swipedRight && !isRtl -> onPrevious()
                                swipedRight && isRtl -> onNext()
                                swipedLeft && isRtl -> onPrevious()
                            }
                            swipeAccum = 0f
                        },
                        onDragCancel = {
                            if (curling == true) turnGestures.cancel()
                            curling = null
                            swipeAccum = 0f
                        },
                    )
                },
        )

        Row(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    scaleX = scale; scaleY = scale
                    translationX = offset.x; translationY = offset.y
                }
                .drawWithContent {
                    drawContent()
                    if (pageFiles.size == 2) drawSpineCrease(size.width / 2f, 0f, size.height, depth)
                },
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (pageFiles.size == 2) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxSize(),
                    contentAlignment = Alignment.CenterEnd,
                ) {
                    ComicPageImage(
                        file = pageFiles[0],
                        available = pageAvailability[0],
                        description = "$pageDescription img 1",
                        modifier = Modifier.fillMaxSize(),
                        contentScale = ContentScale.Fit,
                        alignment = Alignment.CenterEnd,
                    )
                }

                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxSize(),
                    contentAlignment = Alignment.CenterStart,
                ) {
                    ComicPageImage(
                        file = pageFiles[1],
                        available = pageAvailability[1],
                        description = "$pageDescription img 2",
                        modifier = Modifier.fillMaxSize(),
                        contentScale = ContentScale.Fit,
                        alignment = Alignment.CenterStart,
                    )
                }
            } else {
                pageFiles.forEachIndexed { idx, file ->
                    ComicPageImage(
                        file = file,
                        available = pageAvailability[idx],
                        description = "$pageDescription img ${idx + 1}",
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight(),
                        contentScale = settings.pageFit.toContentScale(),
                    )
                    if (idx < pageFiles.lastIndex) {
                        Spacer(
                            Modifier
                                .width(1.dp)
                                .fillMaxHeight()
                                .background(Color.White.copy(alpha = 0.08f)),
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun ComicVerticalStrip(
    pages: List<File>,
    availablePages: Set<Int>,
    currentPage: Int,
    fit: ComicPageFit,
    bgColor: Color,
    onPageVisible: (Int) -> Unit,
    onToggleChrome: () -> Unit,
    onPagesNeeded: (List<Int>) -> Unit,
    inspect: ComicInspectState,
    inspectPinned: Boolean,
    modifier: Modifier = Modifier,
) {
    val listState = rememberLazyListState(initialFirstVisibleItemIndex = currentPage.coerceIn(0, pages.lastIndex))
    val stripScale = fit.toStripScale()
    var stripSize by remember { mutableStateOf(IntSize.Zero) }
    val inspectWanted = inspectPinned || inspect.holding
    LaunchedEffect(inspectWanted, stripSize, stripScale, availablePages, pages) {
        if (!inspectWanted || stripSize == IntSize.Zero) {
            inspect.clearPages()
            return@LaunchedEffect
        }
        snapshotFlow { listState.layoutInfo.visibleItemsInfo.map { Triple(it.index, it.offset, it.size) } }
            .collectLatest { items ->
                val placed = items.filter { it.first in availablePages && it.first in pages.indices }.flatMap { (index, top, height) ->
                    comicInspectPages(
                        files = listOf(pages[index]),
                        sizes = listOf(comicImageSize(pages[index])),
                        viewport = Size(stripSize.width.toFloat(), height.toFloat()),
                        singleScale = stripScale,
                        origin = Offset(0f, top.toFloat()),
                    )
                }
                inspect.viewport = stripSize.toSize()
                inspect.scale = 1f
                inspect.offset = Offset.Zero
                inspect.pages = placed
            }
    }
    LaunchedEffect(listState) {
        snapshotFlow {
            if (listState.lastScrolledForward && !listState.canScrollForward) pages.lastIndex else listState.firstVisibleItemIndex
        }
            .distinctUntilChanged()
            .collect { onPageVisible(it.coerceIn(0, pages.lastIndex)) }
    }

    LazyColumn(
        state = listState,
        modifier = modifier
            .background(bgColor)
            .onSizeChanged { stripSize = it }
            .comicInspectHold(Unit, true, inspect)
            .pointerInput(Unit) {
                detectTapGestures(onTap = { onToggleChrome() })
            },
        verticalArrangement = Arrangement.spacedBy(2.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        itemsIndexed(pages, key = { i, f -> "$i:${f.absolutePath}" }) { i, file ->
            LaunchedEffect(i) { onPagesNeeded(listOf(i)) }
            ComicPageImage(
                file = file,
                available = i in availablePages,
                description = "Page ${i + 1}",
                modifier = Modifier.fillMaxWidth(),
                contentScale = stripScale,
            )
        }
    }
}

@Composable
private fun PrefetchComicPages(
    pages: List<File>,
    availablePages: Set<Int>,
    currentPage: Int,
    spreadActive: Boolean,
    onPagesNeeded: (List<Int>) -> Unit,
) {
    val context = LocalContext.current
    LaunchedEffect(pages, availablePages, currentPage, spreadActive) {
        if (pages.isEmpty()) return@LaunchedEffect
        val radius = if (spreadActive) 6 else 3
        val nearby = ((currentPage - radius)..(currentPage + radius)).filter { it in pages.indices }
        onPagesNeeded(nearby)
        nearby
            .filter { it in availablePages && it != currentPage }
            .forEach { idx ->
                context.imageLoader.enqueue(
                    ImageRequest.Builder(context)
                        .data(pages[idx])
                        .memoryCacheKey(pages[idx].absolutePath)
                        .diskCacheKey(pages[idx].absolutePath)
                        .build(),
                )
            }
    }
}

@Composable
private fun ComicPageImage(
    file: File,
    available: Boolean,
    description: String,
    modifier: Modifier,
    contentScale: ContentScale,
    alignment: Alignment = Alignment.Center,
) {
    Box(modifier = modifier, contentAlignment = Alignment.Center) {
        if (available) {
            AsyncImage(
                model = file,
                contentDescription = description,
                modifier = Modifier.fillMaxSize(),
                contentScale = contentScale,
                alignment = alignment,
            )
        } else {
            CircularProgressIndicator()
        }
    }
}

private fun ComicPageFit.toStripScale(): ContentScale = when (this) {
    ComicPageFit.FIT_HEIGHT -> ContentScale.Fit
    ComicPageFit.ORIGINAL_SIZE -> ContentScale.None
    else -> ContentScale.FillWidth
}

private fun ComicPageFit.toContentScale(): ContentScale = when (this) {
    ComicPageFit.FIT_SCREEN -> ContentScale.Fit
    ComicPageFit.FIT_WIDTH -> ContentScale.FillWidth
    ComicPageFit.FIT_HEIGHT -> ContentScale.FillHeight
    ComicPageFit.ORIGINAL_SIZE -> ContentScale.None
}

@Composable
internal fun NextInSeriesButton(
    book: Book,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = EnveTheme.colors
    val accent = colors.accent
    val onAccent = colors.onAccent
    val visible = remember { mutableStateOf(false) }
    LaunchedEffect(book.id) { visible.value = true }

    AnimatedVisibility(
        visible = visible.value,
        enter = fadeIn(tween(280)) + slideInVertically(tween(360)) { it },
        modifier = modifier,
    ) {
        Surface(
            onClick = onClick,
            shape = RoundedCornerShape(20.dp),
            color = colors.cardBackground,
            shadowElevation = 12.dp,
            border = BorderStroke(1.5.dp, accent.copy(alpha = 0.6f)),
            modifier = Modifier.widthIn(max = 360.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .einkAwareBackground(
                        brush = Brush.horizontalGradient(
                            listOf(accent.copy(alpha = 0.18f), Color.Transparent),
                        ),
                        einkFill = Color.Transparent,
                    )
                    .padding(10.dp),
            ) {
                AsyncImage(
                    model = book.coverUrl,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .size(width = 52.dp, height = 76.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(colors.secondaryBackground),
                )
                Spacer(Modifier.width(14.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            modifier = Modifier
                                .size(6.dp)
                                .clip(CircleShape)
                                .background(accent),
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = "NEXT IN SERIES",
                            color = accent,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = 1.sp,
                        )
                    }
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = book.title,
                        color = colors.primaryText,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        lineHeight = 18.sp,
                    )
                    book.seriesNumber?.takeIf { it.isNotBlank() }?.let { num ->
                        Text(
                            text = "Volume $num",
                            color = colors.tertiaryText,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Medium,
                        )
                    } ?: book.author?.takeIf { it.isNotBlank() }?.let { author ->
                        Text(
                            text = author,
                            color = colors.tertiaryText,
                            fontSize = 11.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                Spacer(Modifier.width(10.dp))
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Icon(
                        imageVector = Icons.Outlined.Close,
                        contentDescription = "Dismiss Read Next",
                        tint = colors.secondaryText,
                        modifier = Modifier
                            .size(32.dp)
                            .clip(CircleShape)
                            .clickable { visible.value = false }
                            .padding(7.dp),
                    )
                    Box(
                        modifier = Modifier
                            .size(36.dp)
                            .clip(CircleShape)
                            .background(accent),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowForward,
                            contentDescription = null,
                            tint = onAccent,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            }
        }
    }
}

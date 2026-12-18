package com.enve.app.ui.screens.reader

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitTouchSlopOrCancellation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.Bookmark
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MenuDefaults
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.enve.app.data.reader.ReaderPlace
import com.enve.app.ui.screens.printedPageLabel
import com.enve.app.viewmodel.ChapterMark
import com.enve.app.viewmodel.PageMark
import com.enve.core.data.model.ReaderAnnotation
import com.enve.hearth.design.Hearth
import com.enve.hearth.design.HearthText
import kotlinx.coroutines.delay
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.log2
import kotlin.math.roundToInt
import kotlin.math.sign

internal enum class ReaderStripGear(val rate: Float, val label: String) {
    FULL(1f, "Full speed"),
    HALF(0.5f, "Half speed"),
    QUARTER(0.25f, "Quarter speed"),
    FINE(0.1f, "One-tenth speed"),
    ;

    companion object {
        fun forLift(liftPx: Float, stepPx: Float): ReaderStripGear =
            entries[(liftPx / stepPx).toInt().coerceIn(0, entries.lastIndex)]
    }
}

internal data class ReaderStripCluster(val center: Float, val marks: List<ReaderAnnotation>)

internal data class ReaderStripDestination(val title: String?, val detail: String)

internal object ReaderPageStripMath {
    fun fisheye(u: Float, focus: Float, strength: Float): Float {
        if (strength <= 0f) return u
        val span = if (u >= focus) 1f - focus else focus
        if (span <= 0f) return u
        val distance = abs(u - focus) / span
        val warped = (strength + 1f) * distance / (strength * distance + 1f)
        return focus + sign(u - focus) * warped * span
    }

    fun fanStrength(speedDpPerMs: Float, gear: ReaderStripGear): Float =
        FAN_MAX * (1f - (speedDpPerMs / FAN_FAST_DP_PER_MS).coerceIn(0f, 1f)) + (1f - gear.rate) * FAN_PRECISION

    fun leafCount(widthPx: Float, minSpacingPx: Float, totalPages: Int): Int {
        val fit = (widthPx / minSpacingPx).toInt().coerceAtLeast(2)
        return if (totalPages in 2..fit) totalPages else fit
    }

    fun readingFraction(progressPct: Int, currentPage: Int, totalPages: Int, pageMarks: List<PageMark>): Float = when {
        pageMarks.isNotEmpty() && currentPage > 0 -> pageMarks[(currentPage - 1).coerceAtMost(pageMarks.lastIndex)].start
        totalPages > 0 && currentPage > 0 -> (currentPage - 1).toFloat() / totalPages
        else -> progressPct / 100f
    }.coerceIn(0f, 1f)

    fun commitThreshold(totalPages: Int): Float = 0.5f / totalPages.coerceAtLeast(MIN_RESOLUTION)

    fun chapterIndex(fraction: Float, marks: List<ChapterMark>): Int = marks.indexOfLast { it.start <= fraction + EDGE }

    fun chapterPercent(fraction: Float, marks: List<ChapterMark>): Int? {
        val index = chapterIndex(fraction, marks)
        if (index < 0) return null
        val start = marks[index].start
        val end = marks.getOrNull(index + 1)?.start ?: 1f
        if (end <= start) return null
        return ((fraction - start) / (end - start) * 100).roundToInt().coerceIn(0, 100)
    }

    fun previousChapterStart(fraction: Float, marks: List<ChapterMark>): Float? {
        val index = chapterIndex(fraction, marks)
        if (index < 0) return null
        val start = marks[index].start
        return if (fraction - start > CHAPTER_REWIND_SLACK) start else marks.getOrNull(index - 1)?.start
    }

    fun nextChapterStart(fraction: Float, marks: List<ChapterMark>): Float? =
        marks.firstOrNull { it.start > fraction + EDGE }?.start

    fun pageLabelAt(fraction: Float, pageMarks: List<PageMark>): String? =
        (pageMarks.lastOrNull { it.start <= fraction + EDGE } ?: pageMarks.firstOrNull())?.label?.let(::printedPageLabel)

    fun pageTarget(input: String, pageMarks: List<PageMark>, totalPages: Int): Float? {
        val query = input.trim()
        if (query.isEmpty()) return null
        if (query.endsWith('%')) {
            val percent = query.dropLast(1).trim().toFloatOrNull() ?: return null
            return if (percent in 0f..100f) percent / 100f else null
        }
        if (pageMarks.isNotEmpty()) {
            return pageMarks.firstOrNull { printedPageLabel(it.label).equals(query, ignoreCase = true) }?.start
        }
        val location = query.toIntOrNull() ?: return null
        if (totalPages <= 0 || location !in 1..totalPages) return null
        return (location - 0.5f) / totalPages
    }

    fun minutesBetween(from: Float, to: Float, minutesLeft: Int?): Int? {
        if (minutesLeft == null || from >= 1f) return null
        return ((to - from) * minutesLeft / (1f - from)).roundToInt()
    }

    fun clusters(marks: List<ReaderAnnotation>, minGap: Float): List<ReaderStripCluster> {
        val placed = marks
            .mapNotNull { mark -> mark.totalProgression?.let { it.toFloat().coerceIn(0f, 1f) to mark } }
            .sortedBy { it.first }
        val groups = mutableListOf<MutableList<Pair<Float, ReaderAnnotation>>>()
        placed.forEach { entry ->
            val group = groups.lastOrNull()
            if (group != null && entry.first - group.last().first < minGap) group += entry else groups += mutableListOf(entry)
        }
        return groups.map { group -> ReaderStripCluster(group.map { it.first }.average().toFloat(), group.map { it.second }) }
    }

    fun crossesMark(from: Float, to: Float, marks: List<Float>): Boolean {
        val low = minOf(from, to)
        val high = maxOf(from, to)
        return low != high && marks.any { it > low && it <= high }
    }

    fun pageOf(fraction: Double, totalPages: Int, pageMarks: List<PageMark>): Int = when {
        pageMarks.isNotEmpty() -> (pageMarks.indexOfLast { it.start <= fraction + PAGE_EPSILON } + 1).coerceAtLeast(1)
        totalPages > 0 -> (floor(fraction * totalPages + PAGE_EPSILON).toInt() + 1).coerceIn(1, totalPages)
        else -> 0
    }

    fun markOnPage(marks: List<ReaderAnnotation>, currentPage: Int, totalPages: Int, pageMarks: List<PageMark>): ReaderAnnotation? {
        if (currentPage <= 0) return null
        return marks.firstOrNull { mark ->
            mark.totalProgression?.let { pageOf(it, totalPages, pageMarks) == currentPage } == true
        }
    }

    fun destination(
        fraction: Float,
        from: Float,
        marks: List<ChapterMark>,
        pageMarks: List<PageMark>,
        totalPages: Int,
        minutesLeft: Int?,
        spoilerSafe: Boolean,
    ): ReaderStripDestination {
        val index = chapterIndex(fraction, marks)
        val named = marks.getOrNull(index)?.title?.takeIf(String::isNotBlank)
        val title = when {
            index < 0 -> null
            named == null || spoilerSafe && index > chapterIndex(from, marks) -> "Chapter ${index + 1}"
            else -> named
        }
        val position = if (pageMarks.isNotEmpty()) {
            pageLabelAt(fraction, pageMarks)?.let { "Page $it" }
        } else {
            chapterPercent(fraction, marks)?.let { "$it% of chapter" }
                ?: if (totalPages > 0) "Location ${pageOf(fraction.toDouble(), totalPages, pageMarks)} of $totalPages" else null
        }
        val minutes = minutesBetween(from, fraction, minutesLeft)
            ?.takeIf { it != 0 }
            ?.let { if (it > 0) "$it min ahead" else "${-it} min back" }
        return ReaderStripDestination(
            title,
            listOfNotNull(position, "${(fraction * 100).roundToInt()}%", minutes).joinToString(" · "),
        )
    }

    fun pageStep(from: Float, to: Float, totalPages: Int): Int =
        if (totalPages <= 0) 0 else pageOf(to.toDouble(), totalPages, emptyList()) - pageOf(from.toDouble(), totalPages, emptyList())

    fun flickLeaves(step: Int): Int {
        val distance = abs(step)
        return when {
            distance == 0 -> 0
            distance == 1 -> 1
            else -> (log2(distance.toFloat()).toInt() + 1).coerceIn(2, MAX_FLICK_LEAVES)
        }
    }

    fun flightLeaf(from: Float, to: Float, leaf: Int, leaves: Int, progress: Float): Float? {
        val local = (progress - FLIGHT_STAGGER * leaf / leaves.coerceAtLeast(1)) / (1f - FLIGHT_STAGGER)
        if (local < 0f || local >= 1f) return null
        return from + (to - from) * local
    }

    fun visual(fraction: Float, rightToLeft: Boolean): Float = if (rightToLeft) 1f - fraction else fraction

    fun markTitle(mark: ReaderAnnotation): String =
        mark.note.trim().ifBlank { mark.selectedText.trim() }.ifBlank { "Bookmark" }

    fun markLocation(fraction: Float, pageMarks: List<PageMark>): String {
        val page = if (pageMarks.isNotEmpty()) pageLabelAt(fraction, pageMarks)?.let { "Page $it · " }.orEmpty() else ""
        return "$page${(fraction * 100).roundToInt()}%"
    }

    const val LOCATOR_NUDGE = 1e-5f
    private const val EDGE = 0.0005f
    private const val PAGE_EPSILON = 1e-5
    private const val CHAPTER_REWIND_SLACK = 0.002f
    private const val MIN_RESOLUTION = 200
    private const val FAN_MAX = 1.6f
    private const val FAN_FAST_DP_PER_MS = 1.5f
    private const val FAN_PRECISION = 1.2f
    private const val MAX_FLICK_LEAVES = 5
    private const val FLIGHT_STAGGER = 0.4f
}

private data class ReaderStripFlight(val from: Float, val to: Float, val leaves: Int)

@Composable
internal fun ReaderPageStrip(
    progress: Float,
    chapterMarks: List<ChapterMark>,
    pageMarks: List<PageMark>,
    totalPages: Int,
    positionLabel: String,
    minutesLeft: Int?,
    marks: List<ReaderAnnotation>,
    pin: ReaderPlace?,
    expanded: Boolean,
    onExpandedChange: (Boolean) -> Unit,
    spoilerSafe: Boolean,
    onSpoilerSafeChange: (Boolean) -> Unit,
    onSeek: (fraction: Float, animate: Boolean) -> Unit,
    excerptAt: suspend (Float) -> String?,
    onPageBackward: () -> Unit,
    onPageForward: () -> Unit,
    onHoldPlace: () -> Unit,
    onReturnToPin: () -> Unit,
    onOpenMark: (ReaderAnnotation) -> Unit,
    onRemoveMark: (ReaderAnnotation) -> Unit,
    rightToLeft: Boolean = false,
) {
    val palette = Hearth.palette
    val eink = Hearth.eink
    val quiet = eink.suppressAnimations || Hearth.reduceMotion
    var flight by remember { mutableStateOf<ReaderStripFlight?>(null) }
    val flightProgress = remember { Animatable(0f) }
    val haptics = rememberReaderHaptics()
    val current = progress.coerceIn(0f, 1f)
    var scrub by remember { mutableStateOf<Float?>(null) }
    var gear by remember { mutableStateOf(ReaderStripGear.FULL) }
    var cancelling by remember { mutableStateOf(false) }
    var fan by remember { mutableFloatStateOf(0f) }
    var announcement by remember { mutableStateOf<String?>(null) }
    var pageEntry by remember { mutableStateOf(false) }
    val open = expanded || scrub != null
    val markStarts = remember(marks) { marks.mapNotNull { it.totalProgression?.toFloat() } }
    val ticks = remember(chapterMarks) { chapterMarks.map { it.start }.filter { it in 0.005f..0.995f } }
    val previousChapter = ReaderPageStripMath.previousChapterStart(current, chapterMarks)
    val nextChapter = ReaderPageStripMath.nextChapterStart(current, chapterMarks)

    fun describe(target: Float) =
        ReaderPageStripMath.destination(target, current, chapterMarks, pageMarks, totalPages, minutesLeft, spoilerSafe)

    val commit: (Float) -> Unit = { target ->
        if (abs(target - current) >= ReaderPageStripMath.commitThreshold(totalPages)) {
            val step = ReaderPageStripMath.pageStep(current, target, totalPages)
            onSeek((target + ReaderPageStripMath.LOCATOR_NUDGE).coerceAtMost(1f), !quiet)
            val leaves = ReaderPageStripMath.flickLeaves(step)
            flight = if (quiet || leaves == 0) null else ReaderStripFlight(current, target, leaves)
            val destination = describe(target)
            announcement = "Moved to " + listOfNotNull(destination.title, destination.detail).joinToString(", ")
        }
    }
    val latestCurrent by rememberUpdatedState(current)
    val latestExpanded by rememberUpdatedState(expanded)
    val latestQuiet by rememberUpdatedState(quiet)
    val latestCommit by rememberUpdatedState(commit)
    val latestHold by rememberUpdatedState(onHoldPlace)
    val latestExpand by rememberUpdatedState(onExpandedChange)
    val latestMarks by rememberUpdatedState(markStarts)
    val latestChapters by rememberUpdatedState(chapterMarks)
    val latestExcerptAt by rememberUpdatedState(excerptAt)
    var excerpt by remember { mutableStateOf<String?>(null) }
    val excerptHidden = scrub?.let { !ReaderStripExcerptMath.revealable(it, current, totalPages, spoilerSafe) } == true
    val excerptStep = scrub?.takeUnless { excerptHidden }?.let { (it * EXCERPT_STEPS).roundToInt() }

    LaunchedEffect(excerptStep) {
        excerpt = null
        if (excerptStep != null) excerpt = latestExcerptAt(excerptStep / EXCERPT_STEPS.toFloat())
    }
    LaunchedEffect(announcement) {
        if (announcement != null) {
            delay(ANNOUNCEMENT_MS)
            announcement = null
        }
    }
    LaunchedEffect(flight) {
        if (flight == null) return@LaunchedEffect
        flightProgress.snapTo(0f)
        flightProgress.animateTo(1f, tween(FLIGHT_MS))
        flight = null
    }

    val stripHeight by animateDpAsState(
        targetValue = if (open) OPEN_HEIGHT else SLIM_HEIGHT,
        animationSpec = if (quiet) snap() else tween(Hearth.Motion.Snappy),
        label = "pageStripHeight",
    )

    Column(Modifier.fillMaxWidth()) {
        if (marks.isNotEmpty()) {
            ReaderStripFlags(marks, pageMarks, rightToLeft, onOpenMark, onRemoveMark)
        }
        Box(Modifier.fillMaxWidth()) {
            Canvas(
                Modifier
                    .fillMaxWidth()
                    .height(stripHeight)
                    .graphicsLayer { scaleX = if (rightToLeft) -1f else 1f }
                    .semantics {
                        contentDescription = "Reading position"
                        stateDescription = positionLabel
                        progressBarRangeInfo = ProgressBarRangeInfo(current, 0f..1f)
                        setProgress { target ->
                            commit(target.coerceIn(0f, 1f))
                            true
                        }
                        onClick(label = if (expanded) "Collapse page strip" else "Expand page strip") {
                            onExpandedChange(!expanded)
                            true
                        }
                        customActions = buildList {
                            previousChapter?.let { start -> add(CustomAccessibilityAction("Previous chapter") { commit(start); true }) }
                            nextChapter?.let { start -> add(CustomAccessibilityAction("Next chapter") { commit(start); true }) }
                            add(CustomAccessibilityAction("Previous page") { onPageBackward(); true })
                            add(CustomAccessibilityAction("Next page") { onPageForward(); true })
                            add(CustomAccessibilityAction("Go to page") { pageEntry = true; true })
                            if (pin == null) {
                                add(CustomAccessibilityAction("Save place") { onHoldPlace(); true })
                            } else {
                                add(CustomAccessibilityAction("Back to ${pinTitle(pin)}") { onReturnToPin(); true })
                            }
                        }
                    }
                    .onKeyEvent { event ->
                        if (event.type != KeyEventType.KeyDown) return@onKeyEvent false
                        when (event.key) {
                            Key.DirectionLeft, Key.DirectionRight -> {
                                val forward = (event.key == Key.DirectionLeft) == rightToLeft
                                when {
                                    event.isCtrlPressed -> (if (forward) nextChapter else previousChapter)?.let(commit)
                                    forward -> onPageForward()
                                    else -> onPageBackward()
                                }
                                true
                            }
                            Key.PageUp -> {
                                previousChapter?.let(commit)
                                true
                            }
                            Key.PageDown -> {
                                nextChapter?.let(commit)
                                true
                            }
                            Key.Enter, Key.NumPadEnter, Key.Spacebar -> {
                                onExpandedChange(!expanded)
                                true
                            }
                            Key.Escape -> if (expanded) {
                                onExpandedChange(false)
                                true
                            } else {
                                false
                            }
                            else -> false
                        }
                    }
                    .focusable()
                    .pointerInput(Unit) {
                        awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = false)
                            val wasOpen = latestExpanded
                            latestExpand(true)
                            val nearMarker = abs(down.position.x - latestCurrent * size.width) <= MARKER_HIT.toPx()
                            val slop: PointerInputChange? = if (nearMarker) {
                                var moved: PointerInputChange? = null
                                val settled = withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) {
                                    moved = awaitTouchSlopOrCancellation(down.id) { change, _ -> change.consume() }
                                    true
                                } ?: false
                                if (!settled) {
                                    haptics.bookmark()
                                    latestHold()
                                    do {
                                        val event = awaitPointerEvent()
                                        event.changes.forEach { it.consume() }
                                    } while (event.changes.any { it.pressed })
                                    return@awaitEachGesture
                                }
                                moved
                            } else {
                                awaitTouchSlopOrCancellation(down.id) { change, _ -> change.consume() }
                            }
                            if (slop == null) {
                                if (wasOpen) {
                                    haptics.confirm()
                                    latestCommit((down.position.x / size.width).coerceIn(0f, 1f))
                                }
                                return@awaitEachGesture
                            }
                            val width = size.width.toFloat()
                            val step = GEAR_STEP.toPx()
                            val cancelLine = size.height + CANCEL_DISTANCE.toPx()
                            var fraction = (slop.position.x / width).coerceIn(0f, 1f)
                            var activeGear = ReaderStripGear.FULL
                            var lastAt = slop.uptimeMillis
                            var speed = 0f
                            var release = false
                            scrub = fraction
                            gear = activeGear
                            cancelling = false
                            haptics.tick()
                            try {
                                while (true) {
                                    val event = awaitPointerEvent()
                                    val change = event.changes.firstOrNull { it.id == down.id } ?: break
                                    if (!change.pressed) {
                                        release = !cancelling
                                        change.consume()
                                        break
                                    }
                                    val before = fraction
                                    val dx = change.position.x - change.previousPosition.x
                                    val nextGear = ReaderStripGear.forLift(down.position.y - change.position.y, step)
                                    if (nextGear != activeGear) {
                                        activeGear = nextGear
                                        gear = nextGear
                                        haptics.tick()
                                    } else {
                                        fraction = (fraction + dx / width * activeGear.rate).coerceIn(0f, 1f)
                                    }
                                    val elapsed = (change.uptimeMillis - lastAt).coerceAtLeast(1L)
                                    lastAt = change.uptimeMillis
                                    speed = speed * 0.7f + abs(dx) / density / elapsed * 0.3f
                                    fan = if (latestQuiet) 0f else ReaderPageStripMath.fanStrength(speed, activeGear)
                                    cancelling = change.position.y > cancelLine
                                    val chapters = latestChapters
                                    if (ReaderPageStripMath.chapterIndex(fraction, chapters) != ReaderPageStripMath.chapterIndex(before, chapters)) {
                                        haptics.chapter()
                                    } else if (ReaderPageStripMath.crossesMark(before, fraction, latestMarks)) {
                                        haptics.bookmark()
                                    }
                                    scrub = fraction
                                    change.consume()
                                }
                            } finally {
                                scrub = null
                                cancelling = false
                                gear = ReaderStripGear.FULL
                                fan = 0f
                            }
                            if (release) {
                                haptics.confirm()
                                latestCommit(fraction)
                            }
                        }
                    },
            ) {
                val w = size.width
                val fill = if (eink.monochrome) palette.text else palette.ember
                val shown = scrub ?: current
                if (!open) {
                    val h = if (eink.active) 5.dp.toPx() else 3.dp.toPx()
                    val y = size.height / 2f
                    drawLine(palette.hairline, Offset(0f, y), Offset(w, y), h, StrokeCap.Round)
                    drawLine(fill, Offset(0f, y), Offset(w * shown, y), h, StrokeCap.Round)
                    ticks.forEach { tick ->
                        val x = w * tick
                        drawLine(
                            if (tick <= shown) palette.bg.copy(alpha = 0.55f) else palette.textTertiary,
                            Offset(x, y - h * 1.4f),
                            Offset(x, y + h * 1.4f),
                            1.dp.toPx(),
                        )
                    }
                    pin?.let { place ->
                        val x = w * place.progression.toFloat()
                        drawLine(palette.text, Offset(x, y - h * 3f), Offset(x, y + h * 3f), 2.dp.toPx(), StrokeCap.Round)
                    }
                    drawCircle(fill, h * 1.9f, Offset(w * shown, y))
                } else {
                    val strength = if (scrub == null) 0f else fan
                    val baseline = size.height - 4.dp.toPx()
                    val tallest = size.height - 10.dp.toPx()
                    val shortest = tallest * 0.45f
                    val focusX = shown * w
                    val spread = LEAF_SPREAD.toPx()
                    val leaf = 1.dp.toPx()
                    val count = ReaderPageStripMath.leafCount(w, LEAF_SPACING.toPx(), totalPages)
                    for (i in 0 until count) {
                        val u = (i + 0.5f) / count
                        val x = ReaderPageStripMath.fisheye(u, shown, strength) * w
                        val lift = if (scrub == null) 0f else ((x - focusX) / spread).let { exp(-it * it) }
                        val height = shortest + (tallest - shortest) * lift
                        drawLine(
                            if (u <= shown) fill.copy(alpha = 0.8f) else palette.textTertiary.copy(alpha = 0.55f),
                            Offset(x, baseline),
                            Offset(x, baseline - height),
                            leaf,
                        )
                    }
                    ticks.forEach { tick ->
                        val x = ReaderPageStripMath.fisheye(tick, shown, strength) * w
                        drawLine(palette.textSecondary, Offset(x, baseline), Offset(x, 2.dp.toPx()), 1.5.dp.toPx())
                    }
                    drawLine(palette.hairline, Offset(0f, baseline), Offset(w, baseline), leaf)
                    pin?.let { place ->
                        val x = ReaderPageStripMath.fisheye(place.progression.toFloat(), shown, strength) * w
                        val flag = 7.dp.toPx()
                        drawLine(palette.text, Offset(x, baseline), Offset(x, 0f), 1.5.dp.toPx())
                        drawPath(
                            Path().apply {
                                moveTo(x, 0f)
                                lineTo(x + flag, flag / 2f)
                                lineTo(x, flag)
                                close()
                            },
                            palette.text,
                        )
                    }
                    if (scrub != null) {
                        drawCircle(
                            palette.textSecondary,
                            4.dp.toPx(),
                            Offset(ReaderPageStripMath.fisheye(current, shown, strength) * w, baseline),
                            style = Stroke(1.5.dp.toPx()),
                        )
                    }
                    drawLine(fill, Offset(focusX, baseline), Offset(focusX, 0f), 2.dp.toPx(), StrokeCap.Round)
                    drawCircle(fill, 5.dp.toPx(), Offset(focusX, baseline))
                }
                flight?.let { trip ->
                    for (leaf in 0 until trip.leaves) {
                        val at = ReaderPageStripMath.flightLeaf(trip.from, trip.to, leaf, trip.leaves, flightProgress.value) ?: continue
                        drawLine(
                            fill.copy(alpha = FLIGHT_ALPHA),
                            Offset(at * w, size.height * 0.15f),
                            Offset(at * w, size.height * 0.85f),
                            1.5.dp.toPx(),
                            StrokeCap.Round,
                        )
                    }
                }
            }
            scrub?.let { fraction ->
                ReaderStripPreview(
                    destination = describe(fraction),
                    excerpt = excerpt,
                    excerptHidden = excerptHidden,
                    gear = gear,
                    cancelling = cancelling,
                    modifier = Modifier.anchoredAbove(ReaderPageStripMath.visual(fraction, rightToLeft), PREVIEW_GAP),
                )
            }
            Box(
                Modifier.size(1.dp).semantics {
                    liveRegion = LiveRegionMode.Polite
                    announcement?.let { contentDescription = it }
                },
            )
        }
        if (expanded) {
            ReaderStripControls(
                positionLabel = positionLabel,
                pin = pin,
                spoilerSafe = spoilerSafe,
                rightToLeft = rightToLeft,
                onPageBackward = {
                    haptics.tick()
                    onPageBackward()
                },
                onPageForward = {
                    haptics.tick()
                    onPageForward()
                },
                onPageEntry = { pageEntry = true },
                onHoldPlace = {
                    haptics.bookmark()
                    onHoldPlace()
                },
                onSpoilerSafeChange = onSpoilerSafeChange,
                onCollapse = { onExpandedChange(false) },
            )
        }
    }
    if (pageEntry) {
        ReaderPageEntryDialog(
            numbered = pageMarks.isNotEmpty(),
            totalPages = totalPages,
            onGo = { input ->
                val target = ReaderPageStripMath.pageTarget(input, pageMarks, totalPages)
                if (target != null) commit(target)
                target != null
            },
            onDismiss = { pageEntry = false },
        )
    }
}

@Composable
private fun ReaderStripControls(
    positionLabel: String,
    pin: ReaderPlace?,
    spoilerSafe: Boolean,
    rightToLeft: Boolean,
    onPageBackward: () -> Unit,
    onPageForward: () -> Unit,
    onPageEntry: () -> Unit,
    onHoldPlace: () -> Unit,
    onSpoilerSafeChange: (Boolean) -> Unit,
    onCollapse: () -> Unit,
) {
    val palette = Hearth.palette
    val eink = Hearth.eink
    val shape = RoundedCornerShape(if (eink.sharpCorners) 0.dp else Hearth.Radius.Inner)
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        if (rightToLeft) {
            StripIcon(Icons.AutoMirrored.Outlined.KeyboardArrowLeft, "Next page", onPageForward)
        } else {
            StripIcon(Icons.AutoMirrored.Outlined.KeyboardArrowLeft, "Previous page", onPageBackward)
        }
        Box(
            Modifier
                .clip(shape)
                .border(1.dp, palette.hairline, shape)
                .clickable(role = Role.Button, onClickLabel = "Go to page", onClick = onPageEntry)
                .heightIn(min = STRIP_ICON)
                .widthIn(min = 64.dp)
                .padding(horizontal = Hearth.Spacing.S),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                positionLabel,
                style = HearthText.Label.copy(fontFeatureSettings = "tnum"),
                color = palette.text,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.widthIn(max = 120.dp),
            )
        }
        if (rightToLeft) {
            StripIcon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, "Previous page", onPageBackward)
        } else {
            StripIcon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, "Next page", onPageForward)
        }
        Spacer(Modifier.weight(1f))
        if (pin == null) {
            if (readerWindowWidth() >= WIDE_CONTROLS_DP.dp) {
                Row(
                    Modifier
                        .clip(shape)
                        .clickable(role = Role.Button, onClick = onHoldPlace)
                        .heightIn(min = STRIP_ICON)
                        .padding(horizontal = Hearth.Spacing.S),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(Hearth.Spacing.XS),
                ) {
                    Icon(Icons.Outlined.PushPin, null, tint = palette.textSecondary, modifier = Modifier.size(18.dp))
                    Text("Save place", style = HearthText.Label, color = palette.text)
                }
            } else {
                StripIcon(Icons.Outlined.PushPin, "Save place", onHoldPlace)
            }
        }
        StripIcon(
            if (spoilerSafe) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility,
            if (spoilerSafe) "Show upcoming chapter names" else "Hide upcoming chapter names",
        ) { onSpoilerSafeChange(!spoilerSafe) }
        StripIcon(Icons.Outlined.KeyboardArrowDown, "Collapse page strip", onCollapse)
    }
}

@Composable
private fun StripIcon(icon: ImageVector, description: String, onClick: () -> Unit) {
    Box(
        Modifier.size(STRIP_ICON).clip(CircleShape).clickable(role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, description, tint = Hearth.palette.textSecondary, modifier = Modifier.size(22.dp))
    }
}

@Composable
private fun readerWindowWidth(): Dp = with(LocalDensity.current) {
    LocalWindowInfo.current.containerSize.width.toDp()
}

@Composable
private fun ReaderStripPreview(
    destination: ReaderStripDestination,
    excerpt: String?,
    excerptHidden: Boolean,
    gear: ReaderStripGear,
    cancelling: Boolean,
    modifier: Modifier,
) {
    val palette = Hearth.palette
    val eink = Hearth.eink
    val shape = RoundedCornerShape(if (eink.sharpCorners) 0.dp else Hearth.Radius.Inner)
    val wide = readerWindowWidth() >= WIDE_PREVIEW_DP.dp
    Column(
        modifier
            .widthIn(max = if (wide) PREVIEW_WIDE_WIDTH else PREVIEW_MAX_WIDTH)
            .then(if (eink.borderInsteadOfShadow) Modifier else Modifier.shadow(6.dp, shape, clip = false))
            .background(palette.bgElevated, shape)
            .border(1.dp, palette.hairline, shape)
            .padding(horizontal = Hearth.Spacing.M, vertical = Hearth.Spacing.S)
            .clearAndSetSemantics { },
        verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.XXS),
    ) {
        Text(
            if (cancelling) "Release to cancel" else destination.title ?: destination.detail,
            style = HearthText.Label,
            color = palette.text,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (!cancelling && destination.title != null) {
            Text(
                destination.detail,
                style = HearthText.Caption.copy(fontFeatureSettings = "tnum"),
                color = palette.textSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (!cancelling && excerptHidden) {
            Text("Upcoming text hidden", style = HearthText.Caption, color = palette.textTertiary, maxLines = 1)
        } else if (!cancelling && excerpt != null) {
            Text(
                excerpt,
                style = HearthText.Body,
                color = palette.text,
                maxLines = if (wide) EXCERPT_LINES_WIDE else EXCERPT_LINES,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = Hearth.Spacing.XXS),
            )
        }
        if (!cancelling && gear != ReaderStripGear.FULL) {
            Text(gear.label, style = HearthText.Overline, color = if (eink.monochrome) palette.text else palette.ember)
        }
    }
}

@Composable
private fun ReaderStripFlags(
    marks: List<ReaderAnnotation>,
    pageMarks: List<PageMark>,
    rightToLeft: Boolean,
    onOpen: (ReaderAnnotation) -> Unit,
    onRemove: (ReaderAnnotation) -> Unit,
) {
    val tab = with(LocalDensity.current) { FLAG_TAB_WIDTH.toPx() }
    BoxWithConstraints(Modifier.fillMaxWidth().height(FLAG_ROW_HEIGHT)) {
        val width = constraints.maxWidth.toFloat()
        val clusters = remember(marks, width, tab) {
            ReaderPageStripMath.clusters(marks, if (width > 0f) FLAG_MERGE_FACTOR * tab / width else 1f)
        }
        clusters.forEach { cluster ->
            key(cluster.marks.first().id) {
                val x = (ReaderPageStripMath.visual(cluster.center, rightToLeft) * width - tab / 2f).roundToInt().coerceIn(0, (width - tab).roundToInt().coerceAtLeast(0))
                ReaderStripFlag(cluster, pageMarks, Modifier.offset { IntOffset(x, 0) }, onOpen, onRemove)
            }
        }
    }
}

@Composable
private fun ReaderStripFlag(
    cluster: ReaderStripCluster,
    pageMarks: List<PageMark>,
    modifier: Modifier,
    onOpen: (ReaderAnnotation) -> Unit,
    onRemove: (ReaderAnnotation) -> Unit,
) {
    val palette = Hearth.palette
    val eink = Hearth.eink
    var open by remember { mutableStateOf(false) }
    val color = cluster.marks.first().ribbonColor(palette, eink.monochrome)
    val count = cluster.marks.size
    val location = ReaderPageStripMath.markLocation(cluster.center, pageMarks)
    Box(modifier) {
        Box(
            Modifier
                .size(width = FLAG_TAB_WIDTH, height = FLAG_ROW_HEIGHT)
                .clickable(role = Role.Button, onClickLabel = "Show bookmarks") { open = true }
                .semantics { contentDescription = if (count == 1) "Bookmark, $location" else "$count bookmarks near $location" }
                .drawBehind {
                    val ribbon = FLAG_RIBBON_WIDTH.toPx()
                    drawSilkRibbon(color, palette.hairline, (size.width - ribbon) / 2f, ribbon, size.height - 2.dp.toPx())
                },
            contentAlignment = Alignment.TopCenter,
        ) {
            if (count > 1) {
                Text(
                    "$count",
                    style = HearthText.Overline,
                    color = palette.text,
                    modifier = Modifier
                        .background(palette.bgElevated, CircleShape)
                        .padding(horizontal = Hearth.Spacing.XS),
                )
            }
        }
        DropdownMenu(
            expanded = open,
            onDismissRequest = { open = false },
            shape = RoundedCornerShape(if (eink.sharpCorners) 0.dp else Hearth.Radius.Card),
            containerColor = palette.bgElevated,
            border = androidx.compose.foundation.BorderStroke(1.dp, palette.hairline),
            shadowElevation = if (eink.borderInsteadOfShadow) 0.dp else 8.dp,
        ) {
            cluster.marks.forEach { mark ->
                val fraction = mark.totalProgression?.toFloat() ?: cluster.center
                DropdownMenuItem(
                    text = {
                        Column(Modifier.widthIn(max = 240.dp)) {
                            Text(
                                ReaderPageStripMath.markTitle(mark),
                                style = HearthText.Body,
                                color = palette.text,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                ReaderPageStripMath.markLocation(fraction, pageMarks),
                                style = HearthText.Caption.copy(fontFeatureSettings = "tnum"),
                                color = palette.textSecondary,
                            )
                        }
                    },
                    leadingIcon = { Icon(Icons.Outlined.Bookmark, null, tint = mark.ribbonColor(palette, eink.monochrome)) },
                    trailingIcon = {
                        Box(
                            Modifier
                                .size(STRIP_ICON)
                                .clip(CircleShape)
                                .clickable(role = Role.Button) {
                                    open = false
                                    onRemove(mark)
                                },
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(Icons.Outlined.Close, "Remove bookmark", tint = palette.textSecondary, modifier = Modifier.size(20.dp))
                        }
                    },
                    onClick = {
                        open = false
                        onOpen(mark)
                    },
                    colors = MenuDefaults.itemColors(textColor = palette.text),
                )
            }
        }
    }
}

@Composable
private fun ReaderPageEntryDialog(
    numbered: Boolean,
    totalPages: Int,
    onGo: (String) -> Boolean,
    onDismiss: () -> Unit,
) {
    val palette = Hearth.palette
    var text by remember { mutableStateOf("") }
    var invalid by remember { mutableStateOf(false) }
    fun submit() {
        if (onGo(text)) onDismiss() else invalid = true
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = palette.bgElevated,
        title = { Text("Go to page", color = palette.text) },
        text = {
            OutlinedTextField(
                value = text,
                onValueChange = {
                    text = it
                    invalid = false
                },
                singleLine = true,
                isError = invalid,
                label = {
                    Text(if (numbered) "Printed page or percent" else "Location 1–$totalPages or percent")
                },
                supportingText = if (invalid) {
                    { Text("No matching page in this book") }
                } else {
                    null
                },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go),
                keyboardActions = KeyboardActions(onGo = { submit() }),
            )
        },
        confirmButton = { TextButton(onClick = ::submit) { Text("Go") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

private fun Modifier.anchoredAbove(fraction: Float, gap: Dp): Modifier = layout { measurable, constraints ->
    val card = measurable.measure(constraints.copy(minWidth = 0, minHeight = 0))
    layout(0, 0) {
        val x = (fraction * constraints.maxWidth - card.width / 2f).roundToInt()
            .coerceIn(0, (constraints.maxWidth - card.width).coerceAtLeast(0))
        card.place(x, -card.height - gap.roundToPx())
    }
}

private const val ANNOUNCEMENT_MS = 4_000L
private const val FLIGHT_MS = 420
private const val FLIGHT_ALPHA = 0.6f
private const val FLAG_MERGE_FACTOR = 1.2f
private const val WIDE_CONTROLS_DP = 400
private const val WIDE_PREVIEW_DP = 600
private const val EXCERPT_STEPS = 2_000
private const val EXCERPT_LINES = 4
private const val EXCERPT_LINES_WIDE = 6
private val SLIM_HEIGHT = 28.dp
private val OPEN_HEIGHT = 52.dp
private val GEAR_STEP = 44.dp
private val CANCEL_DISTANCE = 40.dp
private val MARKER_HIT = 24.dp
private val LEAF_SPACING = 4.dp
private val LEAF_SPREAD = 32.dp
private val FLAG_ROW_HEIGHT = 24.dp
private val FLAG_TAB_WIDTH = 28.dp
private val FLAG_RIBBON_WIDTH = 12.dp
private val PREVIEW_GAP = 8.dp
private val PREVIEW_MAX_WIDTH = 240.dp
private val PREVIEW_WIDE_WIDTH = 340.dp
private val STRIP_ICON = 44.dp

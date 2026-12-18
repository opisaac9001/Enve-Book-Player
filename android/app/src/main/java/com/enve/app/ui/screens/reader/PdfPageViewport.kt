package com.enve.app.ui.screens.reader

import android.graphics.Bitmap
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.center
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Matrix
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.toSize
import androidx.core.graphics.get
import com.enve.core.reader.PdfPageAdjust
import com.enve.core.reader.PdfSpread
import com.enve.hearth.design.Hearth
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

internal data class PdfPageTransform(
    val scale: Float = PdfPageZoom.MIN_SCALE,
    val offset: Offset = Offset.Zero,
)

internal object PdfPageZoom {
    const val MIN_SCALE = 1f
    const val MAX_SCALE = 6f
    const val DOUBLE_TAP_SCALE = 2.5f
    private const val FIT_TOLERANCE = 0.02f
    private const val OVERFLOW_TOLERANCE = 1f

    fun baseSize(content: Size, viewport: Size, adjust: PdfPageAdjust): Size {
        if (content.width <= 0f || content.height <= 0f || viewport.width <= 0f || viewport.height <= 0f) return Size.Zero
        val widthRatio = viewport.width / content.width
        val heightRatio = viewport.height / content.height
        val ratio = when (adjust) {
            PdfPageAdjust.CROP -> maxOf(widthRatio, heightRatio)
            PdfPageAdjust.FIT -> minOf(widthRatio, heightRatio)
            PdfPageAdjust.FILL_HEIGHT -> heightRatio
            PdfPageAdjust.FILL_WIDTH -> widthRatio
        }
        return content * ratio
    }

    fun atBase(transform: PdfPageTransform): Boolean = transform.scale <= MIN_SCALE + FIT_TOLERANCE

    fun overflows(transform: PdfPageTransform, viewport: Size, base: Size): Boolean =
        base.width * transform.scale > viewport.width + OVERFLOW_TOLERANCE ||
            base.height * transform.scale > viewport.height + OVERFLOW_TOLERANCE

    fun zoomed(
        transform: PdfPageTransform,
        centroid: Offset,
        pan: Offset,
        zoom: Float,
        viewport: Size,
        base: Size,
    ): PdfPageTransform {
        val scale = (transform.scale * zoom).coerceIn(MIN_SCALE, MAX_SCALE)
        val anchor = centroid - viewport.center
        val offset = anchor + pan - (anchor - transform.offset) * (scale / transform.scale)
        val slackX = ((base.width * scale - viewport.width) / 2f).coerceAtLeast(0f)
        val slackY = ((base.height * scale - viewport.height) / 2f).coerceAtLeast(0f)
        return PdfPageTransform(
            scale,
            Offset(
                if (slackX == 0f) 0f else offset.x.coerceIn(-slackX, slackX),
                if (slackY == 0f) 0f else offset.y.coerceIn(-slackY, slackY),
            ),
        )
    }

    fun toggled(transform: PdfPageTransform, point: Offset, viewport: Size, base: Size): PdfPageTransform =
        if (atBase(transform)) {
            zoomed(transform, point, Offset.Zero, DOUBLE_TAP_SCALE / transform.scale, viewport, base)
        } else {
            PdfPageTransform()
        }

    fun destination(transform: PdfPageTransform, viewport: Size, base: Size): Rect {
        val size = base * transform.scale
        return Rect(viewport.center + transform.offset - Offset(size.width / 2f, size.height / 2f), size)
    }

    fun zoomKey(content: Size): Int = (content.width / content.height.coerceAtLeast(1f) * ASPECT_BUCKETS).roundToInt()

    private const val ASPECT_BUCKETS = 40f
}

private class PendingPdfTransform {
    var value: PdfPageTransform? = null
}

internal data class PdfPageBand(val page: Int, val band: PdfBand, val emphasis: Boolean)

internal class PdfFoldSource(
    val previous: Bitmap?,
    val next: Bitmap?,
    val rightToLeft: Boolean,
    val onTurn: (Boolean) -> Unit,
)

private data class PdfFoldDrag(
    val forward: Boolean,
    val front: Bitmap,
    val under: Bitmap,
    val leaf: PdfFoldLeaf,
    val corner: Offset,
    val down: Offset,
    val touch: Offset,
    val twoPage: Boolean,
) {
    fun touchFor(finger: Offset): Offset {
        val raw = if (forward) finger else leaf.turned(corner) + Offset((finger.x - down.x) * 2f, finger.y - down.y)
        return PdfFold.constrain(leaf, corner, raw)
    }
}

private const val FOLD_SETTLE_MS = 240
private const val FOLD_STUCK_MS = 1_200L
private const val SIMILAR_ASPECT = 0.25f
private const val CREASE_FRACTION = 0.035f

@Composable
internal fun PdfPageViewport(
    bitmap: Bitmap,
    spread: PdfSpread,
    pageAdjust: PdfPageAdjust,
    contentDescription: String,
    modifier: Modifier = Modifier,
    slots: List<PdfPageSlot> = emptyList(),
    bands: List<PdfPageBand> = emptyList(),
    bookmarkedPages: Set<Int> = emptySet(),
    depth: PdfDepth? = null,
    fold: PdfFoldSource? = null,
    lockZoom: Boolean = false,
    onPageTap: ((Int, Float, Float) -> Unit)? = null,
    actions: List<CustomAccessibilityAction> = emptyList(),
) {
    val eink = Hearth.eink.active
    val palette = Hearth.palette
    val image = remember(bitmap) { bitmap.asImageBitmap() }
    val paper = remember(bitmap) { Color(bitmap[bitmap.width / 50, bitmap.height / 50]) }
    val content = Size(bitmap.width.toFloat(), bitmap.height.toFloat())
    var viewport by remember { mutableStateOf(Size.Zero) }
    val base = PdfPageZoom.baseSize(content, viewport, pageAdjust)
    val zoomKey: Any = if (lockZoom) PdfPageZoom.zoomKey(content) else Pair(spread, bitmap)
    val transform = remember(zoomKey, pageAdjust, viewport) { mutableStateOf(PdfPageTransform()) }
    val pending = remember(transform) { PendingPdfTransform() }
    val zoomed = remember(transform) { derivedStateOf { !PdfPageZoom.atBase(transform.value) } }.value
    val overflows = remember(transform, viewport, base) {
        derivedStateOf { PdfPageZoom.overflows(transform.value, viewport, base) }
    }.value
    val pageSlots = slots.ifEmpty { listOf(PdfPageSlot(spread.first, 0f, 1f, bitmap.width, bitmap.height)) }
    var drag by remember(bitmap) { mutableStateOf<PdfFoldDrag?>(null) }
    val scope = rememberCoroutineScope()
    val foldSource by rememberUpdatedState(fold)
    val tap by rememberUpdatedState(onPageTap)
    val tapSlots by rememberUpdatedState(pageSlots)
    val shading = depth?.strength ?: 0f

    fun restingDestination(source: Bitmap): Rect =
        PdfPageZoom.destination(PdfPageTransform(), viewport, PdfPageZoom.baseSize(Size(source.width.toFloat(), source.height.toFloat()), viewport, pageAdjust))

    fun similar(other: Bitmap): Boolean {
        val ratio = (other.width.toFloat() / other.height) / (bitmap.width.toFloat() / bitmap.height)
        return abs(ratio - 1f) <= SIMILAR_ASPECT
    }

    fun leafIn(dest: Rect, freeOnRight: Boolean): PdfFoldLeaf {
        if (pageSlots.size != 2) return PdfFoldLeaf(dest, freeOnRight)
        val spine = dest.left + dest.width * pageSlots[1].left
        return PdfFoldLeaf(if (freeOnRight) Rect(spine, dest.top, dest.right, dest.bottom) else Rect(dest.left, dest.top, spine, dest.bottom), freeOnRight)
    }

    fun foldStart(point: Offset): PdfFoldDrag? {
        val source = foldSource ?: return null
        if (!PdfPageZoom.atBase(transform.value) || viewport == Size.Zero) return null
        val freeOnRight = !source.rightToLeft
        val twoPage = pageSlots.size == 2
        val current = restingDestination(bitmap)
        val currentLeaf = leafIn(current, freeOnRight)
        val next = source.next
        val previous = source.previous
        if (next != null && similar(next) && PdfFold.grabsFreeEdge(currentLeaf, point)) {
            val corner = currentLeaf.corner(point.y)
            return PdfFoldDrag(true, bitmap, next, currentLeaf, corner, point, PdfFold.constrain(currentLeaf, corner, point), twoPage)
        }
        val farX = if (freeOnRight) current.left else current.right
        val reach = currentLeaf.bounds.width * PdfFold.EDGE_FRACTION
        if (previous != null && similar(previous) && point.y in current.top..current.bottom && abs(point.x - farX) <= reach) {
            val leaf = leafIn(restingDestination(previous), freeOnRight)
            val corner = leaf.corner(point.y)
            return PdfFoldDrag(false, previous, bitmap, leaf, corner, point, leaf.turned(corner), twoPage)
        }
        return null
    }

    fun settle(start: PdfFoldDrag, velocityX: Float, cancelled: Boolean) {
        val progress = PdfFold.progress(start.leaf, start.corner, start.touch)
        val turned = start.leaf.turned(start.corner)
        val toUnder = if (cancelled) !start.forward else PdfFold.shouldComplete(progress, velocityX, start.leaf.freeOnRight)
        val turns = !cancelled && toUnder == start.forward
        scope.launch {
            val motion = Animatable(start.touch, Offset.VectorConverter)
            motion.animateTo(if (toUnder) turned else start.corner, tween(FOLD_SETTLE_MS)) {
                drag = drag?.copy(touch = value)
            }
            if (turns) {
                foldSource?.onTurn?.invoke(start.forward)
                delay(FOLD_STUCK_MS)
            }
            drag = null
        }
    }

    fun panAction(label: String, dx: Float, dy: Float) = CustomAccessibilityAction(label) {
        val next = PdfPageZoom.zoomed(transform.value, viewport.center, Offset(dx, dy), 1f, viewport, base)
        val moved = next != transform.value
        transform.value = next
        moved
    }

    Canvas(
        modifier
            .clipToBounds()
            .onSizeChanged { viewport = it.toSize() }
            .semantics {
                this.contentDescription = contentDescription
                role = Role.Image
                customActions = buildList {
                    addAll(actions)
                    if (zoomed) {
                        add(
                            CustomAccessibilityAction("Reset zoom") {
                                transform.value = PdfPageTransform()
                                true
                            },
                        )
                    } else {
                        add(
                            CustomAccessibilityAction("Zoom in") {
                                transform.value = PdfPageZoom.toggled(transform.value, viewport.center, viewport, base)
                                true
                            },
                        )
                    }
                    if (overflows) {
                        add(panAction("Pan left", viewport.width / 2f, 0f))
                        add(panAction("Pan right", -viewport.width / 2f, 0f))
                        add(panAction("Pan up", 0f, viewport.height / 2f))
                        add(panAction("Pan down", 0f, -viewport.height / 2f))
                    }
                }
            }
            .pointerInput(bitmap, fold != null, transform, pageAdjust) {
                if (fold == null) return@pointerInput
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                    if (drag != null) return@awaitEachGesture
                    val start = foldStart(down.position) ?: return@awaitEachGesture
                    val tracker = VelocityTracker().apply { addPosition(down.uptimeMillis, down.position) }
                    val towardHinge = if (start.leaf.freeOnRight) -1f else 1f
                    val expected = if (start.forward) towardHinge else -towardHinge
                    var started = false
                    var cancelled = false
                    while (true) {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        if (event.changes.size > 1) {
                            cancelled = started
                            break
                        }
                        val change = event.changes.first()
                        if (!change.pressed) break
                        tracker.addPosition(change.uptimeMillis, change.position)
                        val delta = change.position - down.position
                        if (!started) {
                            val horizontal = abs(delta.x) > viewConfiguration.touchSlop && abs(delta.x) > abs(delta.y)
                            if (horizontal && delta.x * expected > 0f) {
                                started = true
                            } else if (delta.getDistance() > viewConfiguration.touchSlop) {
                                break
                            } else {
                                continue
                            }
                        }
                        change.consume()
                        drag = start.copy(touch = start.touchFor(change.position))
                    }
                    val current = drag
                    if (started && current != null) {
                        val velocity = tracker.calculateVelocity().x * if (start.forward) 1f else 2f
                        settle(current, velocity, cancelled)
                    }
                }
            }
            .pointerInput(transform, base, onPageTap != null) {
                detectTapGestures(
                    onDoubleTap = { point -> transform.value = PdfPageZoom.toggled(transform.value, point, viewport, base) },
                    onTap = onPageTap?.let {
                        { point: Offset ->
                            val target = PdfPageZoom.destination(transform.value, viewport, base)
                            val fraction = Offset((point.x - target.left) / target.width, (point.y - target.top) / target.height)
                            PdfSpreadGeometry.slotAt(tapSlots, fraction)?.let { slot ->
                                tap?.invoke(slot.pageIndex, ((fraction.x - slot.left) / slot.width).coerceIn(0f, 1f), fraction.y)
                            }
                        }
                    },
                )
            }
            .pointerInput(transform, base, eink) {
                detectTransformGestures { centroid, pan, zoom, _ ->
                    if (eink) {
                        pending.value = PdfPageZoom.zoomed(pending.value ?: transform.value, centroid, pan, zoom, viewport, base)
                    } else {
                        transform.value = PdfPageZoom.zoomed(transform.value, centroid, pan, zoom, viewport, base)
                    }
                }
            }
            .pointerInput(transform) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                    do {
                        val event = awaitPointerEvent(PointerEventPass.Final)
                    } while (event.changes.any { it.pressed })
                    pending.value?.let { settled ->
                        pending.value = null
                        transform.value = settled
                    }
                }
            },
    ) {
        val active = drag
        if (active != null) {
            drawFold(active, pageAdjust, shading.coerceAtLeast(0.4f), paper)
            return@Canvas
        }
        val target = PdfPageZoom.destination(transform.value, size, PdfPageZoom.baseSize(content, size, pageAdjust))
        drawImageIn(image, target)
        depth?.takeIf { it.strength > 0f }?.let { drawDepth(it, target, pageSlots, paper) }
        bands.forEach { mark ->
            val slot = pageSlots.firstOrNull { it.pageIndex == mark.page } ?: return@forEach
            val inset = 2.dp.toPx()
            val area = Rect(
                target.left + target.width * (slot.left + mark.band.left * slot.width) - inset,
                target.top + target.height * mark.band.top - inset,
                target.left + target.width * (slot.left + mark.band.right * slot.width) + inset,
                target.top + target.height * mark.band.bottom + inset,
            )
            when {
                mark.emphasis -> drawRect(palette.ember, area.topLeft, area.size, style = Stroke(2.dp.toPx()))
                eink -> drawRect(Color.Black, area.topLeft, area.size, style = Stroke(2.dp.toPx()))
                else -> drawRect(palette.ember.copy(alpha = 0.22f), area.topLeft, area.size)
            }
        }
        pageSlots.filter { it.pageIndex in bookmarkedPages }.forEach { slot ->
            val width = 14.dp.toPx()
            val height = 28.dp.toPx()
            val right = target.left + target.width * (slot.left + slot.width) - 12.dp.toPx()
            val top = target.top
            val ribbon = Path().apply {
                moveTo(right - width, top)
                lineTo(right, top)
                lineTo(right, top + height)
                lineTo(right - width / 2f, top + height * 0.72f)
                lineTo(right - width, top + height)
                close()
            }
            drawPath(ribbon, if (eink) Color.Black else palette.ember)
        }
    }
}

private fun DrawScope.drawImageIn(image: ImageBitmap, target: Rect) {
    drawImage(
        image = image,
        dstOffset = IntOffset(target.left.roundToInt(), target.top.roundToInt()),
        dstSize = IntSize(target.width.roundToInt(), target.height.roundToInt()),
    )
}

private fun DrawScope.drawDepth(depth: PdfDepth, target: Rect, slots: List<PdfPageSlot>, paper: Color) {
    val strength = depth.strength
    if (slots.size == 2) {
        val spine = target.left + target.width * slots[1].left
        val reach = target.width * CREASE_FRACTION
        drawRect(
            Brush.horizontalGradient(
                listOf(Color.Transparent, Color.Black.copy(alpha = 0.14f * strength), Color.Transparent),
                startX = spine - reach,
                endX = spine + reach,
            ),
            topLeft = Offset(spine - reach, target.top),
            size = Size(reach * 2f, target.height),
        )
    }
    val maxStack = 6.dp.toPx()
    val leftPages = if (depth.rightToLeft) depth.pagesAfter else depth.pagesBefore
    val rightPages = if (depth.rightToLeft) depth.pagesBefore else depth.pagesAfter
    listOf(leftPages to true, rightPages to false).forEach { (pages, onLeft) ->
        val width = maxStack * PdfPaperDepth.stackFraction(pages)
        if (width <= 0f) return@forEach
        val edge = if (onLeft) target.left else target.right
        val outer = if (onLeft) edge - width else edge + width
        drawRect(
            Brush.horizontalGradient(
                listOf(paper.copy(alpha = 0.5f * strength), paper.copy(alpha = 0f)),
                startX = edge,
                endX = outer,
            ),
            topLeft = Offset(minOf(edge, outer), target.top + 1.dp.toPx()),
            size = Size(width, target.height - 2.dp.toPx()),
        )
        val lines = (width / 2.dp.toPx()).toInt().coerceAtLeast(1)
        repeat(lines) { index ->
            val x = edge + (outer - edge) * (index + 1) / (lines + 1)
            drawLine(Color.Black.copy(alpha = 0.2f * strength), Offset(x, target.top + 1.dp.toPx()), Offset(x, target.bottom - 1.dp.toPx()), 0.75f)
        }
    }
}

private fun DrawScope.drawFold(drag: PdfFoldDrag, pageAdjust: PdfPageAdjust, strength: Float, paper: Color) {
    fun resting(source: Bitmap) =
        PdfPageZoom.destination(PdfPageTransform(), size, PdfPageZoom.baseSize(Size(source.width.toFloat(), source.height.toFloat()), size, pageAdjust))
    val front = drag.front.asImageBitmap()
    val under = drag.under.asImageBitmap()
    val frontDest = resting(drag.front)
    val underDest = resting(drag.under)
    val frame = PdfFold.frame(drag.leaf, drag.corner, drag.touch)
    if (frame == null) {
        drawImageIn(front, frontDest)
        return
    }
    val reach = 24.dp.toPx()
    val flap = polygon(frame.flap)
    clipPath(flap, ClipOp.Difference) { drawImageIn(front, frontDest) }
    clipPath(flap) {
        drawImageIn(under, underDest)
        drawRect(
            Brush.linearGradient(
                listOf(Color.Black.copy(alpha = 0.3f * strength), Color.Transparent),
                start = frame.origin,
                end = frame.origin + frame.normal * reach,
            ),
        )
    }
    val back = polygon(frame.back)
    clipPath(back) {
        if (drag.twoPage) {
            val affine = PdfFold.backMatrix(drag.leaf.hingeX, frame.origin, frame.normal)
            val matrix = Matrix().apply {
                values[Matrix.ScaleX] = affine[0]
                values[Matrix.SkewX] = affine[1]
                values[Matrix.TranslateX] = affine[2]
                values[Matrix.SkewY] = affine[3]
                values[Matrix.ScaleY] = affine[4]
                values[Matrix.TranslateY] = affine[5]
            }
            withTransform({ transform(matrix) }) { drawImageIn(under, underDest) }
        } else {
            drawRect(paper)
        }
        drawRect(
            Brush.linearGradient(
                listOf(Color.Black.copy(alpha = 0.24f * strength), Color.Transparent),
                start = frame.origin,
                end = frame.origin - frame.normal * reach * 2f,
            ),
        )
    }
    drawPath(back, Color.Black.copy(alpha = 0.2f * strength), style = Stroke(1.dp.toPx()))
}

private fun polygon(points: List<Offset>): Path = Path().apply {
    points.forEachIndexed { index, point -> if (index == 0) moveTo(point.x, point.y) else lineTo(point.x, point.y) }
    close()
}

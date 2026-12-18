package com.enve.app.ui.screens

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.lerp
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Matrix
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.enve.app.ui.screens.reader.ReaderPageCurlGeometry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sin

internal data class ComicFoldShape(
    val front: List<Offset>,
    val revealed: List<Offset>,
    val back: List<Offset>,
    val crease: Offset,
    val normal: Offset,
)

internal data class ComicTurnRoles(
    val spread: Boolean,
    val stationary: List<Int>,
    val front: List<Int>,
    val back: Int?,
    val under: List<Int>,
)

internal object ComicPageFold {
    fun roles(fromDisplay: List<Int>, toDisplay: List<Int>, fromRight: Boolean): ComicTurnRoles {
        if (fromDisplay.size != 2 || toDisplay.size != 2) {
            return ComicTurnRoles(false, emptyList(), fromDisplay, null, toDisplay)
        }
        val leafSlot = if (fromRight) 1 else 0
        val facingSlot = 1 - leafSlot
        return ComicTurnRoles(
            spread = true,
            stationary = listOf(fromDisplay[facingSlot]),
            front = listOf(fromDisplay[leafSlot]),
            back = toDisplay[facingSlot],
            under = listOf(toDisplay[leafSlot]),
        )
    }

    fun fold(leaf: Rect, corner: Offset, finger: Offset): ComicFoldShape? {
        val delta = corner - finger
        val length = delta.getDistance()
        if (length < MIN_FOLD_PX) return null
        val normal = delta / length
        val crease = (corner + finger) / 2f
        val outline = listOf(leaf.topLeft, leaf.topRight, leaf.bottomRight, leaf.bottomLeft)
        val revealed = clip(outline, crease, normal, keepAhead = true)
        return ComicFoldShape(
            front = clip(outline, crease, normal, keepAhead = false),
            revealed = revealed,
            back = revealed.map { reflect(it, crease, normal) },
            crease = crease,
            normal = normal,
        )
    }

    fun clip(polygon: List<Offset>, point: Offset, normal: Offset, keepAhead: Boolean): List<Offset> {
        val sign = if (keepAhead) 1f else -1f
        fun side(p: Offset) = dot(p - point, normal) * sign
        val out = ArrayList<Offset>(polygon.size + 2)
        polygon.indices.forEach { i ->
            val a = polygon[i]
            val b = polygon[(i + 1) % polygon.size]
            val sa = side(a)
            val sb = side(b)
            if (sa >= 0f) out += a
            if ((sa > 0f && sb < 0f) || (sa < 0f && sb > 0f)) out += a + (b - a) * (sa / (sa - sb))
        }
        return out
    }

    fun reflect(p: Offset, point: Offset, normal: Offset): Offset = p - normal * (2f * dot(p - point, normal))

    fun clampFinger(finger: Offset, hinge: Offset, oppositeHinge: Offset, reach: Float, diagonal: Float): Offset =
        limit(limit(finger, oppositeHinge, diagonal), hinge, reach)

    fun progress(finger: Offset, cornerX: Float, leafWidth: Float, fromRight: Boolean): Float {
        if (leafWidth <= 0f) return 0f
        val travel = if (fromRight) cornerX - finger.x else finger.x - cornerX
        return (travel / (2f * leafWidth)).coerceIn(0f, 1f)
    }

    fun backTransform(spineX: Float, crease: Offset, normal: Offset): Matrix {
        val nx = normal.x
        val ny = normal.y
        val d = dot(crease, normal)
        return Matrix().apply {
            this[0, 0] = -(1f - 2f * nx * nx)
            this[1, 0] = -2f * nx * ny
            this[3, 0] = 2f * spineX * (1f - 2f * nx * nx) + 2f * d * nx
            this[0, 1] = 2f * nx * ny
            this[1, 1] = 1f - 2f * ny * ny
            this[3, 1] = -4f * spineX * nx * ny + 2f * d * ny
        }
    }

    private fun limit(p: Offset, center: Offset, radius: Float): Offset {
        val distance = (p - center).getDistance()
        return if (distance <= radius || distance == 0f) p else center + (p - center) * (radius / distance)
    }

    private fun dot(a: Offset, b: Offset) = a.x * b.x + a.y * b.y

    private const val MIN_FOLD_PX = 0.5f
}

internal object ComicTurnLayout {
    fun entryBounds(imageSizes: List<Size>, viewport: Size, singleScale: ContentScale): List<Pair<Rect, Rect>> {
        if (imageSizes.size == 2) {
            val half = viewport.width / 2f
            val left = Rect(0f, 0f, half, viewport.height)
            val right = Rect(half, 0f, viewport.width, viewport.height)
            return listOf(
                left to place(imageSizes[0], left, ContentScale.Fit, Alignment.CenterEnd),
                right to place(imageSizes[1], right, ContentScale.Fit, Alignment.CenterStart),
            )
        }
        val slotWidth = viewport.width / imageSizes.size.coerceAtLeast(1)
        return imageSizes.mapIndexed { i, size ->
            val slot = Rect(slotWidth * i, 0f, slotWidth * (i + 1), viewport.height)
            slot to place(size, slot, singleScale, Alignment.Center)
        }
    }

    private fun place(image: Size, slot: Rect, scale: ContentScale, alignment: Alignment): Rect {
        if (image.width <= 0f || image.height <= 0f) return slot
        val factor = scale.computeScaleFactor(image, slot.size)
        val scaled = IntSize((image.width * factor.scaleX).roundToInt(), (image.height * factor.scaleY).roundToInt())
        val offset = alignment.align(scaled, IntSize(slot.width.roundToInt(), slot.height.roundToInt()), LayoutDirection.Ltr)
        return Rect(Offset(slot.left + offset.x, slot.top + offset.y), Size(scaled.width.toFloat(), scaled.height.toFloat()))
    }
}

internal class ComicTurnPage(val image: ImageBitmap, val slot: Rect, val bounds: Rect)

internal class ComicTurnFrame(
    val targetEntry: Int,
    val targetPage: Int,
    val fromRight: Boolean,
    val spread: Boolean,
    val viewport: Size,
    val spineX: Float,
    val leaf: Rect,
    val corner: Offset,
    val stationary: List<ComicTurnPage>,
    val front: List<ComicTurnPage>,
    val back: ComicTurnPage?,
    val under: List<ComicTurnPage>,
) {
    val end: Offset get() = Offset(2f * spineX - corner.x, corner.y)

    fun clamp(finger: Offset): Offset = ComicPageFold.clampFinger(
        finger = finger,
        hinge = Offset(spineX, corner.y),
        oppositeHinge = Offset(spineX, viewport.height - corner.y),
        reach = leaf.width,
        diagonal = hypot(leaf.width, leaf.height),
    )

    companion object {
        fun build(
            targetEntry: Int,
            fromDisplay: List<Int>,
            toDisplay: List<Int>,
            fromRight: Boolean,
            touchY: Float?,
            viewport: Size,
            singleScale: ContentScale,
            image: (Int) -> ImageBitmap?,
        ): ComicTurnFrame? {
            if (viewport.width <= 0f || viewport.height <= 0f) return null
            val fromImages = fromDisplay.map { image(it) ?: return null }
            val toImages = toDisplay.map { image(it) ?: return null }
            val fromBounds = ComicTurnLayout.entryBounds(fromImages.map { it.size() }, viewport, singleScale)
            val toBounds = ComicTurnLayout.entryBounds(toImages.map { it.size() }, viewport, singleScale)
            fun fromPage(page: Int): ComicTurnPage {
                val i = fromDisplay.indexOf(page)
                return ComicTurnPage(fromImages[i], fromBounds[i].first, fromBounds[i].second)
            }
            fun toPage(page: Int): ComicTurnPage {
                val i = toDisplay.indexOf(page)
                return ComicTurnPage(toImages[i], toBounds[i].first, toBounds[i].second)
            }
            val roles = ComicPageFold.roles(fromDisplay, toDisplay, fromRight)
            val spineX = when {
                roles.spread -> viewport.width / 2f
                fromRight -> 0f
                else -> viewport.width
            }
            val leaf = when {
                !roles.spread -> Rect(Offset.Zero, viewport)
                fromRight -> Rect(spineX, 0f, viewport.width, viewport.height)
                else -> Rect(0f, 0f, spineX, viewport.height)
            }
            val cornerY = if (touchY != null && touchY < viewport.height / 2f) 0f else viewport.height
            return ComicTurnFrame(
                targetEntry = targetEntry,
                targetPage = toDisplay.min(),
                fromRight = fromRight,
                spread = roles.spread,
                viewport = viewport,
                spineX = spineX,
                leaf = leaf,
                corner = Offset(if (fromRight) leaf.right else leaf.left, cornerY),
                stationary = roles.stationary.map(::fromPage),
                front = roles.front.map(::fromPage),
                back = roles.back?.let(::toPage),
                under = roles.under.map(::toPage),
            )
        }

        private fun ImageBitmap.size() = Size(width.toFloat(), height.toFloat())
    }
}

@Stable
internal class ComicTurnState {
    var frame by mutableStateOf<ComicTurnFrame?>(null)
        private set
    var finger by mutableStateOf(Offset.Zero)
        private set
    private var dragStart = Offset.Zero
    private var job: Job? = null

    val active: Boolean get() = frame != null

    val progress: Float
        get() = frame?.let { ComicPageFold.progress(finger, it.corner.x, it.leaf.width, it.fromRight) } ?: 0f

    fun begin(next: ComicTurnFrame, start: Offset) {
        cancel()
        frame = next
        finger = next.corner
        dragStart = start
    }

    fun follow(position: Offset) {
        val current = frame ?: return
        if (job != null) return
        finger = current.clamp(current.corner + (position - dragStart))
    }

    fun settle(scope: CoroutineScope, commit: Boolean) {
        val current = frame ?: return
        val from = finger
        val to = if (commit) current.end else current.corner
        val duration = ReaderPageCurlGeometry.settleDurationMs(progress, if (commit) 1f else 0f).toInt()
        run(scope) {
            animate(0f, 1f, animationSpec = tween(duration, easing = FastOutSlowInEasing)) { t, _ ->
                finger = lerp(from, to, t)
            }
        }
    }

    fun play(scope: CoroutineScope, next: ComicTurnFrame) {
        begin(next, Offset.Zero)
        val lift = if (next.corner.y > 0f) -TAP_ARC else TAP_ARC
        run(scope) {
            animate(0f, 1f, animationSpec = tween(TAP_TURN_MS, easing = FastOutSlowInEasing)) { t, _ ->
                finger = lerp(next.corner, next.end, t) + Offset(0f, lift * next.viewport.height * sin(PI.toFloat() * t))
            }
        }
    }

    fun cancel() {
        job?.cancel()
        job = null
        frame = null
    }

    private fun run(scope: CoroutineScope, block: suspend () -> Unit) {
        job?.cancel()
        val owner = frame
        job = scope.launch {
            block()
            if (frame === owner) {
                frame = null
                job = null
            }
        }
    }

    private companion object {
        const val TAP_TURN_MS = 460
        const val TAP_ARC = 0.12f
    }
}

@Composable
internal fun ComicTurnOverlay(
    frame: ComicTurnFrame,
    finger: Offset,
    background: Color,
    depth: Float,
    edge: Color,
    stack: Pair<Float, Float>,
    modifier: Modifier = Modifier,
) {
    val paper = lerp(PAPER, background, 0.35f)
    Canvas(modifier) {
        drawRect(background)
        frame.stationary.forEach { drawTurnPage(it) }
        val fold = ComicPageFold.fold(frame.leaf, frame.corner, finger)
        if (fold == null) {
            frame.front.forEach { drawTurnPage(it) }
            drawDepth(frame, depth, stack)
            return@Canvas
        }
        if (fold.revealed.size >= 3) {
            clipPath(polygon(fold.revealed)) {
                drawRect(background)
                frame.under.forEach { drawTurnPage(it) }
                if (depth > 0f) {
                    drawRect(
                        Brush.linearGradient(
                            listOf(Color.Black.copy(alpha = CAST_SHADOW * depth), Color.Transparent),
                            start = fold.crease,
                            end = fold.crease + fold.normal * CAST_SHADOW_DP.dp.toPx(),
                        ),
                    )
                }
            }
        }
        if (fold.front.size >= 3) {
            clipPath(polygon(fold.front)) {
                drawRect(background)
                frame.front.forEach { drawTurnPage(it) }
            }
        }
        drawDepth(frame, depth, stack)
        if (fold.back.size >= 3) {
            val backPath = polygon(fold.back)
            clipPath(backPath) {
                val back = frame.back
                if (back == null) {
                    drawRect(paper)
                } else {
                    withTransform({ transform(ComicPageFold.backTransform(frame.spineX, fold.crease, fold.normal)) }) {
                        drawRect(background, back.slot.topLeft, back.slot.size)
                        drawTurnPage(back)
                    }
                }
                if (depth > 0f) {
                    drawRect(
                        Brush.linearGradient(
                            listOf(Color.Black.copy(alpha = BACK_SHADE * depth), Color.Transparent),
                            start = fold.crease,
                            end = fold.crease - fold.normal * BACK_SHADE_DP.dp.toPx(),
                        ),
                    )
                }
            }
            if (depth == 0f) drawPath(backPath, edge, style = Stroke(EDGE_DP.dp.toPx()))
        }
    }
}

internal fun DrawScope.drawSpineCrease(spineX: Float, top: Float, bottom: Float, depth: Float) {
    if (depth <= 0f) return
    val half = CREASE_DP.dp.toPx()
    drawRect(
        Brush.horizontalGradient(
            0f to Color.Transparent,
            0.5f to Color.Black.copy(alpha = CREASE_SHADE * depth),
            1f to Color.Transparent,
            startX = spineX - half,
            endX = spineX + half,
        ),
        topLeft = Offset(spineX - half, top),
        size = Size(half * 2f, bottom - top),
    )
}

private fun DrawScope.drawDepth(frame: ComicTurnFrame, depth: Float, stack: Pair<Float, Float>) {
    if (depth <= 0f) return
    if (frame.spread) drawSpineCrease(frame.spineX, 0f, size.height, depth)
    val pages = frame.stationary + frame.front + frame.under
    val left = pages.minOfOrNull { it.bounds.left } ?: return
    val right = pages.maxOf { it.bounds.right }
    val top = pages.minOf { it.bounds.top }
    val bottom = pages.maxOf { it.bounds.bottom }
    val minimum = STACK_MIN_DP.dp.toPx()
    val extra = STACK_EXTRA_DP.dp.toPx()
    val leftWidth = minimum + extra * stack.first
    val rightWidth = minimum + extra * stack.second
    val shade = Color.Black.copy(alpha = STACK_SHADE * depth)
    drawRect(
        Brush.horizontalGradient(listOf(shade, Color.Transparent), startX = left, endX = left + leftWidth),
        topLeft = Offset(left, top),
        size = Size(leftWidth, bottom - top),
    )
    drawRect(
        Brush.horizontalGradient(listOf(Color.Transparent, shade), startX = right - rightWidth, endX = right),
        topLeft = Offset(right - rightWidth, top),
        size = Size(rightWidth, bottom - top),
    )
}

private fun DrawScope.drawTurnPage(page: ComicTurnPage) {
    clipRect(page.slot.left, page.slot.top, page.slot.right, page.slot.bottom) {
        drawImage(
            image = page.image,
            dstOffset = IntOffset(page.bounds.left.roundToInt(), page.bounds.top.roundToInt()),
            dstSize = IntSize(page.bounds.width.roundToInt(), page.bounds.height.roundToInt()),
        )
    }
}

private fun polygon(points: List<Offset>): Path = Path().apply {
    moveTo(points[0].x, points[0].y)
    for (i in 1 until points.size) lineTo(points[i].x, points[i].y)
    close()
}

private val PAPER = Color(0xFFEDEAE4)
private const val CAST_SHADOW = 0.32f
private const val CAST_SHADOW_DP = 28
private const val BACK_SHADE = 0.22f
private const val BACK_SHADE_DP = 40
private const val CREASE_SHADE = 0.14f
private const val CREASE_DP = 10
private const val STACK_SHADE = 0.12f
private const val STACK_MIN_DP = 2
private const val STACK_EXTRA_DP = 6
private const val EDGE_DP = 1.5f

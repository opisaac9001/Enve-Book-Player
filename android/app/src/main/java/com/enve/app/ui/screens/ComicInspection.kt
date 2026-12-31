package com.enve.app.ui.screens

import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.os.Build
import android.util.LruCache
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.core.graphics.drawable.toBitmap
import coil.imageLoader
import coil.request.ImageRequest
import coil.request.SuccessResult
import com.enve.hearth.design.Hearth
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

enum class ComicInspectPower(val label: String, val factor: Float?) {
    X2("2×", 2f),
    X4("4×", 4f),
    PIXEL("1:1", null);

    companion object {
        fun from(name: String): ComicInspectPower = entries.firstOrNull { it.name == name } ?: X2
    }
}

internal data class ComicInspectPage(val file: File, val imageSize: IntSize, val slot: Rect, val bounds: Rect) {
    val visible: Rect get() = bounds.intersect(slot)
    val pixelsPerUnit: Float get() = if (bounds.width > 0f) imageSize.width / bounds.width else 1f
}

internal data class ComicInspectScene(
    val viewport: Size = Size.Zero,
    val pages: List<ComicInspectPage> = emptyList(),
    val scale: Float = 1f,
    val offset: Offset = Offset.Zero,
) {
    val extent: Rect
        get() = pages.map { it.visible }.reduceOrNull { all, next ->
            Rect(min(all.left, next.left), min(all.top, next.top), max(all.right, next.right), max(all.bottom, next.bottom))
        } ?: Rect.Zero
}

internal data class ComicTile(val file: File, val sample: Int, val column: Int, val row: Int)

internal data class ComicTilePlacement(val tile: ComicTile, val source: IntRect, val target: Rect)

internal object ComicInspectGeometry {
    const val TILE = 256

    fun toLayout(point: Offset, scene: ComicInspectScene): Offset {
        val center = Offset(scene.viewport.width / 2f, scene.viewport.height / 2f)
        return center + (point - center - scene.offset) / scene.scale
    }

    fun toScreen(point: Offset, scene: ComicInspectScene): Offset {
        val center = Offset(scene.viewport.width / 2f, scene.viewport.height / 2f)
        return center + (point - center) * scene.scale + scene.offset
    }

    fun clampToViewport(point: Offset, viewport: Size): Offset =
        Offset(point.x.coerceIn(0f, viewport.width), point.y.coerceIn(0f, viewport.height))

    fun pageAt(scene: ComicInspectScene, point: Offset): ComicInspectPage? = scene.pages.minByOrNull { page ->
        val area = page.visible
        val dx = max(max(area.left - point.x, point.x - area.right), 0f)
        val dy = max(max(area.top - point.y, point.y - area.bottom), 0f)
        dx * dx + dy * dy
    }

    fun density(page: ComicInspectPage, power: ComicInspectPower, scale: Float): Float =
        power.factor?.let { it * scale } ?: page.pixelsPerUnit

    fun region(focus: Offset, lens: Size, density: Float): Rect {
        val halfWidth = lens.width / (2f * density)
        val halfHeight = lens.height / (2f * density)
        return Rect(focus.x - halfWidth, focus.y - halfHeight, focus.x + halfWidth, focus.y + halfHeight)
    }

    fun sample(page: ComicInspectPage, density: Float): Int {
        val ratio = page.pixelsPerUnit / density
        var sample = 1
        while (sample * 2 <= ratio) sample *= 2
        return sample
    }

    fun toLens(rect: Rect, region: Rect, density: Float): Rect = Rect(
        (rect.left - region.left) * density,
        (rect.top - region.top) * density,
        (rect.right - region.left) * density,
        (rect.bottom - region.top) * density,
    )

    fun tiles(page: ComicInspectPage, region: Rect, density: Float): List<ComicTilePlacement> {
        val shown = region.intersect(page.visible)
        val image = page.imageSize
        if (shown.isEmpty || page.bounds.isEmpty || image.width <= 0 || image.height <= 0) return emptyList()
        val sample = sample(page, density)
        val span = TILE * sample
        val perX = image.width / page.bounds.width
        val perY = image.height / page.bounds.height
        val columns = tileRange((shown.left - page.bounds.left) * perX, (shown.right - page.bounds.left) * perX, span, image.width)
        val rows = tileRange((shown.top - page.bounds.top) * perY, (shown.bottom - page.bounds.top) * perY, span, image.height)
        return rows.flatMap { row ->
            columns.map { column ->
                val source = IntRect(
                    left = column * span,
                    top = row * span,
                    right = min((column + 1) * span, image.width),
                    bottom = min((row + 1) * span, image.height),
                )
                val layout = Rect(
                    page.bounds.left + source.left / perX,
                    page.bounds.top + source.top / perY,
                    page.bounds.left + source.right / perX,
                    page.bounds.top + source.bottom / perY,
                )
                ComicTilePlacement(ComicTile(page.file, sample, column, row), source, toLens(layout, region, density))
            }
        }
    }

    fun lensOrigin(focus: Offset, lens: Size, viewport: Size, gap: Float, margin: Float): Offset {
        val x = (focus.x - lens.width / 2f).coerceIn(margin, max(margin, viewport.width - lens.width - margin))
        val above = focus.y - gap - lens.height
        val y = if (above >= margin) above else min(focus.y + gap, viewport.height - lens.height - margin)
        return Offset(x, max(y, margin))
    }

    fun fit(extent: Size, limit: Size): Size {
        if (extent.width <= 0f || extent.height <= 0f) return Size.Zero
        val factor = min(limit.width / extent.width, limit.height / extent.height)
        return Size(extent.width * factor, extent.height * factor)
    }

    fun toMap(rect: Rect, extent: Rect, map: Size): Rect {
        val factor = if (extent.width > 0f) map.width / extent.width else 0f
        return Rect(
            (rect.left - extent.left) * factor,
            (rect.top - extent.top) * factor,
            (rect.right - extent.left) * factor,
            (rect.bottom - extent.top) * factor,
        )
    }

    fun fromMap(point: Offset, extent: Rect, map: Size): Offset {
        if (map.width <= 0f) return extent.center
        val factor = extent.width / map.width
        return Offset(extent.left + point.x * factor, extent.top + point.y * factor)
    }

    fun contrastMatrix(amount: Float): FloatArray {
        val shift = 127.5f * (1f - amount)
        return floatArrayOf(
            amount, 0f, 0f, 0f, shift,
            0f, amount, 0f, 0f, shift,
            0f, 0f, amount, 0f, shift,
            0f, 0f, 0f, 1f, 0f,
        )
    }

    private fun tileRange(start: Float, end: Float, span: Int, limit: Int): IntRange {
        val first = floor(start / span).toInt().coerceAtLeast(0)
        val last = (ceil(end / span).toInt() - 1).coerceAtMost((limit - 1) / span)
        return first..last
    }
}

internal fun comicInspectPages(
    files: List<File>,
    sizes: List<IntSize?>,
    viewport: Size,
    singleScale: ContentScale,
    origin: Offset = Offset.Zero,
): List<ComicInspectPage> {
    val placed = ComicTurnLayout.entryBounds(
        sizes.map { size -> size?.let { Size(it.width.toFloat(), it.height.toFloat()) } ?: Size.Zero },
        viewport,
        singleScale,
    )
    return files.indices.mapNotNull { index ->
        val size = sizes.getOrNull(index) ?: return@mapNotNull null
        ComicInspectPage(files[index], size, placed[index].first.translate(origin), placed[index].second.translate(origin))
    }
}

internal suspend fun comicImageSize(file: File): IntSize? = withContext(Dispatchers.IO) {
    val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(file.absolutePath, options)
    if (options.outWidth > 0 && options.outHeight > 0) IntSize(options.outWidth, options.outHeight) else null
}

internal class ComicPageTiles(maxBytes: Int) {
    private val lock = Any()
    private val decoders = HashMap<String, BitmapRegionDecoder>()
    private val unreadable = HashSet<String>()
    private var generation = 0
    private val cache = object : LruCache<ComicTile, ImageBitmap>(maxBytes) {
        override fun sizeOf(key: ComicTile, value: ImageBitmap): Int = value.width * value.height * 4
    }

    fun cached(tile: ComicTile): ImageBitmap? = cache.get(tile)

    suspend fun load(placement: ComicTilePlacement): ImageBitmap? {
        cached(placement.tile)?.let { return it }
        val started = synchronized(lock) { generation }
        return withContext(Dispatchers.IO) {
            synchronized(lock) {
                if (generation != started) return@synchronized null
                decode(placement)?.also { cache.put(placement.tile, it) }
            }
        }
    }

    fun retain(files: Collection<File>) {
        val keep = files.mapTo(HashSet()) { it.absolutePath }
        synchronized(lock) {
            decoders.keys.filter { it !in keep }.forEach { decoders.remove(it)?.recycle() }
            unreadable.retainAll(keep)
            cache.snapshot().keys.filter { it.file.absolutePath !in keep }.forEach { cache.remove(it) }
        }
    }

    fun release() {
        synchronized(lock) {
            generation++
            decoders.values.forEach { it.recycle() }
            decoders.clear()
            unreadable.clear()
            cache.evictAll()
        }
    }

    private fun decode(placement: ComicTilePlacement): ImageBitmap? {
        val path = placement.tile.file.absolutePath
        if (path in unreadable) return null
        val decoder = decoders[path] ?: runCatching { openDecoder(path) }.getOrNull()?.also { decoders[path] = it }
        if (decoder == null) {
            unreadable += path
            return null
        }
        val options = BitmapFactory.Options().apply { inSampleSize = placement.tile.sample }
        val source = placement.source
        return runCatching {
            decoder.decodeRegion(android.graphics.Rect(source.left, source.top, source.right, source.bottom), options)
        }.getOrNull()?.asImageBitmap()
    }

    @Suppress("DEPRECATION")
    private fun openDecoder(path: String): BitmapRegionDecoder? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            BitmapRegionDecoder.newInstance(path)
        } else {
            BitmapRegionDecoder.newInstance(path, false)
        }
}

@Stable
internal class ComicInspectState {
    var holding by mutableStateOf(false)
        private set
    var focus by mutableStateOf(Offset.Unspecified)
    var pages by mutableStateOf<List<ComicInspectPage>>(emptyList())
    var viewport by mutableStateOf(Size.Zero)
    var scale by mutableFloatStateOf(1f)
    var offset by mutableStateOf(Offset.Zero)
    var mapOffset by mutableStateOf(Offset.Zero)

    val scene: ComicInspectScene get() = ComicInspectScene(viewport, pages, scale, offset)

    fun beginHold(position: Offset) {
        focus = position
        holding = true
    }

    fun moveTo(position: Offset) {
        focus = position
    }

    fun endHold() {
        holding = false
    }

    fun clearPages() {
        pages = emptyList()
    }
}

internal fun Modifier.comicInspectHold(key: Any?, enabled: Boolean, state: ComicInspectState): Modifier =
    pointerInput(key, enabled) {
        if (!enabled) return@pointerInput
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            val interrupted = withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) {
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    val change = event.changes.firstOrNull { it.id == down.id }
                    if (event.changes.size > 1 || change == null || !change.pressed ||
                        (change.position - down.position).getDistance() > viewConfiguration.touchSlop
                    ) {
                        break
                    }
                }
                true
            }
            if (interrupted == true) return@awaitEachGesture
            state.beginHold(down.position)
            try {
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    event.changes.forEach { it.consume() }
                    val change = event.changes.firstOrNull { it.id == down.id }
                    if (change == null || !change.pressed) break
                    state.moveTo(change.position)
                }
            } finally {
                state.endHold()
            }
        }
    }

@Composable
internal fun ComicInspectOverlay(
    state: ComicInspectState,
    pinned: Boolean,
    power: ComicInspectPower,
    contrast: Boolean,
    memoryPressure: Int,
    modifier: Modifier = Modifier,
) {
    val scene = state.scene
    if ((pinned || state.holding) && scene.pages.isNotEmpty() && scene.viewport.width > 0f && scene.viewport.height > 0f) {
        ComicInspectLayer(state, scene, pinned, power, contrast, memoryPressure, modifier)
    }
}

@Composable
private fun ComicInspectLayer(
    state: ComicInspectState,
    scene: ComicInspectScene,
    pinned: Boolean,
    power: ComicInspectPower,
    contrast: Boolean,
    memoryPressure: Int,
    modifier: Modifier,
) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val haptics = LocalHapticFeedback.current
    val palette = Hearth.palette
    val eink = Hearth.eink
    val accent = if (eink.monochrome) palette.text else palette.ember
    val shape = RoundedCornerShape(if (eink.sharpCorners) 0.dp else Hearth.Radius.Inner)
    val latestScene by rememberUpdatedState(scene)

    val tiles = remember { ComicPageTiles((Runtime.getRuntime().maxMemory() / 16).coerceIn(TILE_BYTES_MIN, TILE_BYTES_MAX).toInt()) }
    DisposableEffect(tiles) { onDispose { tiles.release() } }
    LaunchedEffect(state.holding) { if (state.holding) haptics.performHapticFeedback(HapticFeedbackType.LongPress) }

    val files = scene.pages.map { it.file }
    LaunchedEffect(files) { tiles.retain(files) }
    val ready = remember { mutableStateMapOf<ComicTile, ImageBitmap>() }
    LaunchedEffect(memoryPressure) {
        if (memoryPressure > 0) {
            tiles.release()
            ready.clear()
        }
    }

    val requestWidth = scene.viewport.width.roundToInt()
    val requestHeight = scene.viewport.height.roundToInt()
    val base by produceState(emptyMap<File, ImageBitmap>(), files, requestWidth, requestHeight, memoryPressure) {
        value = files.mapNotNull { file ->
            val result = context.imageLoader.execute(
                ImageRequest.Builder(context).data(file).size(requestWidth, requestHeight).build(),
            )
            (result as? SuccessResult)?.drawable?.toBitmap()?.asImageBitmap()?.let { file to it }
        }.toMap()
    }

    val margin = with(density) { Hearth.Spacing.M.toPx() }
    val center = Offset(scene.viewport.width / 2f, scene.viewport.height / 2f)
    val focusScreen = ComicInspectGeometry.clampToViewport(if (state.focus.isSpecified) state.focus else center, scene.viewport)
    val focusLayout = ComicInspectGeometry.toLayout(focusScreen, scene)
    val focusPage = ComicInspectGeometry.pageAt(scene, focusLayout) ?: scene.pages.first()
    val lens = with(density) {
        Size(
            min(scene.viewport.width - margin * 2f, LENS_WIDTH.dp.toPx()),
            min(scene.viewport.height * 0.4f, LENS_HEIGHT.dp.toPx()),
        )
    }
    val unitDensity = ComicInspectGeometry.density(focusPage, power, scene.scale)
    val region = ComicInspectGeometry.region(focusLayout, lens, unitDensity)
    val placements = remember(scene.pages, region, unitDensity) {
        scene.pages.map { page -> page to ComicInspectGeometry.tiles(page, region, unitDensity) }
    }
    val wanted = placements.flatMap { (_, pageTiles) -> pageTiles.map { it.tile } }
    LaunchedEffect(wanted, memoryPressure) {
        ready.keys.retainAll(wanted.toSet())
        placements.forEach { (_, pageTiles) ->
            pageTiles.forEach { placement ->
                if (placement.tile !in ready) tiles.load(placement)?.let { ready[placement.tile] = it }
            }
        }
    }

    val filter = remember(contrast) {
        if (contrast) ColorFilter.colorMatrix(ColorMatrix(ComicInspectGeometry.contrastMatrix(CONTRAST_BOOST))) else null
    }
    val lensOrigin = ComicInspectGeometry.lensOrigin(focusScreen, lens, scene.viewport, with(density) { LENS_GAP.dp.toPx() }, margin)
    val stepPx = with(density) { LENS_STEP.dp.toPx() }
    fun nudge(dx: Float, dy: Float): Boolean {
        val current = latestScene
        val from = if (state.focus.isSpecified) state.focus else Offset(current.viewport.width / 2f, current.viewport.height / 2f)
        state.focus = ComicInspectGeometry.clampToViewport(from + Offset(dx, dy), current.viewport)
        return true
    }

    Box(modifier.fillMaxSize()) {
        Canvas(
            Modifier
                .fillMaxSize()
                .then(
                    if (pinned) {
                        Modifier
                            .pointerInput(Unit) {
                                detectDragGestures { change, drag ->
                                    change.consume()
                                    nudge(drag.x, drag.y)
                                }
                            }
                            .pointerInput(Unit) {
                                detectTapGestures { position ->
                                    state.focus = ComicInspectGeometry.clampToViewport(position, latestScene.viewport)
                                }
                            }
                            .semantics {
                                contentDescription = "Inspection lens. Drag to move it across the page."
                                customActions = listOf(
                                    CustomAccessibilityAction("Move lens left") { nudge(-stepPx, 0f) },
                                    CustomAccessibilityAction("Move lens right") { nudge(stepPx, 0f) },
                                    CustomAccessibilityAction("Move lens up") { nudge(0f, -stepPx) },
                                    CustomAccessibilityAction("Move lens down") { nudge(0f, stepPx) },
                                )
                            }
                    } else {
                        Modifier
                    },
                ),
        ) {
            val outline = Rect(
                ComicInspectGeometry.toScreen(region.topLeft, scene),
                ComicInspectGeometry.toScreen(region.bottomRight, scene),
            ).intersect(Rect(Offset.Zero, size))
            if (!outline.isEmpty) drawRect(accent, outline.topLeft, outline.size, style = Stroke(1.5.dp.toPx()))
        }

        Canvas(
            Modifier
                .offset { IntOffset(lensOrigin.x.roundToInt(), lensOrigin.y.roundToInt()) }
                .size(with(density) { lens.width.toDp() }, with(density) { lens.height.toDp() })
                .clip(shape)
                .background(palette.bg)
                .border(if (eink.active) 2.dp else 1.dp, accent, shape),
        ) {
            val quality = if (power == ComicInspectPower.PIXEL) FilterQuality.None else FilterQuality.Medium
            placements.forEach { (page, pageTiles) ->
                val window = ComicInspectGeometry.toLens(page.visible, region, unitDensity)
                clipRect(window.left, window.top, window.right, window.bottom) {
                    base[page.file]?.let { image ->
                        drawInto(image, ComicInspectGeometry.toLens(page.bounds, region, unitDensity), filter, FilterQuality.Medium)
                    }
                    pageTiles.forEach { placement ->
                        ready[placement.tile]?.let { drawInto(it, placement.target, filter, quality) }
                    }
                }
            }
        }

        ComicOverviewMap(
            state = state,
            scene = scene,
            region = region,
            base = base,
            margin = margin,
        )
    }
}

@Composable
private fun ComicOverviewMap(
    state: ComicInspectState,
    scene: ComicInspectScene,
    region: Rect,
    base: Map<File, ImageBitmap>,
    margin: Float,
) {
    val density = LocalDensity.current
    val palette = Hearth.palette
    val eink = Hearth.eink
    val accent = if (eink.monochrome) palette.text else palette.ember
    val shape = RoundedCornerShape(if (eink.sharpCorners) 0.dp else Hearth.Radius.Inner)
    val extent = scene.extent
    val map = with(density) {
        ComicInspectGeometry.fit(
            extent.size,
            Size((if (scene.pages.size > 1) MAP_SPREAD_WIDTH else MAP_PAGE_WIDTH).dp.toPx(), MAP_HEIGHT.dp.toPx()),
        )
    }
    if (map.width <= 0f || map.height <= 0f) return
    val maxX = max(margin, scene.viewport.width - map.width - margin)
    val maxY = max(margin, scene.viewport.height - map.height - margin)
    val home = Offset(maxX, with(density) { MAP_TOP.dp.toPx() }.coerceAtMost(maxY))
    val origin = Offset(
        (home.x + state.mapOffset.x).coerceIn(margin, maxX),
        (home.y + state.mapOffset.y).coerceIn(margin, maxY),
    )
    val latestOrigin by rememberUpdatedState(origin)
    val latestHome by rememberUpdatedState(home)
    val latestScene by rememberUpdatedState(scene)
    val latestMap by rememberUpdatedState(map)
    val corners = listOf(Offset(maxX, margin), Offset(margin, margin), Offset(margin, maxY), Offset(maxX, maxY))

    Canvas(
        Modifier
            .offset { IntOffset(origin.x.roundToInt(), origin.y.roundToInt()) }
            .size(with(density) { map.width.toDp() }, with(density) { map.height.toDp() })
            .clip(shape)
            .background(palette.bgElevated)
            .border(1.dp, if (eink.active) palette.text else palette.hairline, shape)
            .pointerInput(Unit) {
                detectDragGestures { change, drag ->
                    change.consume()
                    state.mapOffset = latestOrigin + drag - latestHome
                }
            }
            .pointerInput(Unit) {
                detectTapGestures { position ->
                    val current = latestScene
                    val target = ComicInspectGeometry.fromMap(position, current.extent, latestMap)
                    state.focus = ComicInspectGeometry.clampToViewport(
                        ComicInspectGeometry.toScreen(target, current),
                        current.viewport,
                    )
                }
            }
            .semantics {
                contentDescription = "Page overview. Drag to move it, tap a spot to inspect it."
                customActions = listOf(
                    CustomAccessibilityAction("Move overview to the next corner") {
                        val nearest = corners.indices.minBy { (corners[it] - latestOrigin).getDistanceSquared() }
                        state.mapOffset = corners[(nearest + 1) % corners.size] - latestHome
                        true
                    },
                )
            },
    ) {
        scene.pages.forEach { page ->
            val window = ComicInspectGeometry.toMap(page.visible, extent, map)
            clipRect(window.left, window.top, window.right, window.bottom) {
                base[page.file]?.let { image ->
                    drawInto(image, ComicInspectGeometry.toMap(page.bounds, extent, map), null, FilterQuality.Low)
                }
            }
        }
        val frame = Rect(Offset.Zero, size)
        if (scene.scale > 1.01f) {
            val shown = ComicInspectGeometry.toMap(
                Rect(
                    ComicInspectGeometry.toLayout(Offset.Zero, scene),
                    ComicInspectGeometry.toLayout(Offset(scene.viewport.width, scene.viewport.height), scene),
                ),
                extent,
                map,
            ).intersect(frame)
            if (!shown.isEmpty) drawRect(palette.textSecondary, shown.topLeft, shown.size, style = Stroke(1.dp.toPx()))
        }
        val lensArea = ComicInspectGeometry.toMap(region, extent, map).intersect(frame)
        if (!lensArea.isEmpty) drawRect(accent, lensArea.topLeft, lensArea.size, style = Stroke(2.dp.toPx()))
    }
}

private fun DrawScope.drawInto(image: ImageBitmap, target: Rect, filter: ColorFilter?, quality: FilterQuality) {
    val left = target.left.roundToInt()
    val top = target.top.roundToInt()
    val width = target.right.roundToInt() - left
    val height = target.bottom.roundToInt() - top
    if (width <= 0 || height <= 0) return
    drawImage(
        image = image,
        dstOffset = IntOffset(left, top),
        dstSize = IntSize(width, height),
        colorFilter = filter,
        filterQuality = quality,
    )
}

private const val TILE_BYTES_MIN = 8L * 1024 * 1024
private const val TILE_BYTES_MAX = 32L * 1024 * 1024
private const val CONTRAST_BOOST = 1.6f
private const val LENS_WIDTH = 300
private const val LENS_HEIGHT = 168
private const val LENS_GAP = 56
private const val LENS_STEP = 48
private const val MAP_PAGE_WIDTH = 96
private const val MAP_SPREAD_WIDTH = 160
private const val MAP_HEIGHT = 150
private const val MAP_TOP = 96

package com.enve.app.ui.screens.reader

import android.graphics.Bitmap
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.CloseFullscreen
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.enve.hearth.design.EmberButton
import com.enve.hearth.design.Hearth
import com.enve.hearth.design.HearthChip
import com.enve.hearth.design.HearthText
import com.enve.hearth.design.Overline
import kotlinx.coroutines.delay

internal enum class PdfTool { APPEARANCE, MARKS, SCAN }

internal data class PdfFlick(val id: Long, val forward: Boolean, val leaves: List<Int>)

internal data class PdfScanState(
    val original: Bitmap? = null,
    val cleaned: Bitmap? = null,
    val previewPage: Int? = null,
    val previewing: Boolean = false,
    val recognizing: Boolean = false,
    val recognizedCount: Int = 0,
    val recognizeTotal: Int = 0,
    val message: String? = null,
)

internal val LocalPdfReduceMotion = staticCompositionLocalOf { false }

internal const val PDF_WIDE_WORKSPACE_DP = 840
internal const val PDF_FACING_PANE_DP = 720
private const val LEAF_FLIP_MS = 200
private const val LEAF_STAGGER_MS = 70
private const val PREVIEW_DEBOUNCE_MS = 60L

@Composable
internal fun PdfLeafFlick(
    flick: PdfFlick,
    rightToLeft: Boolean,
    thumbnail: (Int) -> Bitmap?,
    onFinished: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val progress = remember(flick.id) { Animatable(0f) }
    val finished by rememberUpdatedState(onFinished)
    val total = LEAF_STAGGER_MS * (flick.leaves.size - 1).coerceAtLeast(0) + LEAF_FLIP_MS
    val images = remember(flick.id) { flick.leaves.map { thumbnail(it)?.asImageBitmap() } }
    val camera = 12f * LocalDensity.current.density
    LaunchedEffect(flick.id) {
        progress.animateTo(1f, tween(total, easing = LinearEasing))
        finished()
    }
    val freeOnRight = flick.forward != rightToLeft
    BoxWithConstraints(modifier.clearAndSetSemantics { }) {
        val leafWidth = maxWidth / 2
        images.forEachIndexed { index, image ->
            val local = ((progress.value * total - index * LEAF_STAGGER_MS) / LEAF_FLIP_MS).coerceIn(0f, 1f)
            if (local <= 0f || local >= 1f) return@forEachIndexed
            Box(
                Modifier.align(if (freeOnRight) Alignment.CenterEnd else Alignment.CenterStart)
                    .width(leafWidth).fillMaxHeight(0.92f)
                    .graphicsLayer {
                        transformOrigin = TransformOrigin(if (freeOnRight) 0f else 1f, 0.5f)
                        rotationY = (if (freeOnRight) -180f else 180f) * local
                        cameraDistance = camera
                    }
                    .background(Color.White),
            ) {
                if (local < 0.5f && image != null) {
                    Image(image, null, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize())
                }
            }
        }
    }
}

@Composable
internal fun PdfPagePreview(
    page: Int,
    pageCount: Int,
    extract: String?,
    thumbnail: suspend (Int) -> Bitmap?,
    modifier: Modifier = Modifier,
) {
    val palette = Hearth.palette
    val shape = if (Hearth.eink.sharpCorners) RectangleShape else RoundedCornerShape(Hearth.Radius.Inner)
    val preview by produceState<Bitmap?>(null, page, extract == null) {
        if (extract != null) return@produceState
        delay(PREVIEW_DEBOUNCE_MS)
        value = thumbnail(page)
    }
    Column(
        modifier.width(if (extract == null) 132.dp else 260.dp)
            .background(palette.bgElevated, shape).border(1.dp, palette.hairline, shape).padding(Hearth.Spacing.S)
            .clearAndSetSemantics { },
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.XS),
    ) {
        if (extract != null) {
            Text(extract, style = HearthText.Caption, color = palette.text, maxLines = 5, overflow = TextOverflow.Ellipsis)
        } else {
            val bitmap = preview
            Box(Modifier.fillMaxWidth().height(168.dp).background(Color.White), contentAlignment = Alignment.Center) {
                if (bitmap != null) {
                    Image(bitmap.asImageBitmap(), null, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize())
                }
            }
        }
        Text("Page ${page + 1} of $pageCount", style = HearthText.Caption, color = palette.textSecondary)
    }
}

@Composable
internal fun PdfPinnedFigure(
    region: PdfReflowBlock.Region,
    renderRegion: suspend (PdfReflowBlock.Region) -> Bitmap?,
    reserved: Boolean,
    onUnpin: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = Hearth.palette
    val shape = if (Hearth.eink.sharpCorners) RectangleShape else RoundedCornerShape(Hearth.Radius.Inner)
    val bitmap by produceState<Bitmap?>(null, region) { value = renderRegion(region) }
    val label = region.caption.ifEmpty { "Pinned from page ${region.page + 1}" }
    var expanded by remember(region) { mutableStateOf(reserved) }
    var dragHeight by remember(region) { mutableFloatStateOf(0f) }
    val density = LocalDensity.current
    if (!expanded) {
        Box(
            modifier.size(96.dp, 128.dp).background(Color.White, shape).border(1.dp, palette.hairline, shape)
                .clickable(onClickLabel = "Expand pinned figure") { expanded = true }
                .semantics { contentDescription = "Pinned figure. $label" },
        ) {
            bitmap?.let { Image(it.asImageBitmap(), null, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize()) }
        }
        return
    }
    BoxWithConstraints(modifier) {
        val limit = constraints.maxHeight.toFloat()
        val minimum = with(density) { 140.dp.toPx() }
        fun resolved(value: Float) = (if (value == 0f) limit * 0.4f else value).coerceIn(minimum, maxOf(minimum, limit * 0.7f))
        val panelHeight = if (reserved) null else with(density) { resolved(dragHeight).toDp() }
        Column(
            Modifier.fillMaxWidth().let { if (panelHeight == null) it.fillMaxHeight() else it.height(panelHeight) }
                .background(palette.bgElevated, shape).border(1.dp, palette.hairline, shape).padding(Hearth.Spacing.S),
            verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.XS),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    label,
                    style = HearthText.Caption,
                    color = palette.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f).semantics { heading() },
                )
                if (!reserved) VeilGlyph(Icons.Outlined.CloseFullscreen, "Collapse pinned figure", palette.text, { expanded = false })
                VeilGlyph(Icons.Outlined.Close, "Unpin figure", palette.text, onUnpin)
            }
            PdfZoomableImage(bitmap, label, Modifier.weight(1f).fillMaxWidth())
            if (!reserved) {
                Box(
                    Modifier.fillMaxWidth().height(24.dp)
                        .draggable(
                            rememberDraggableState { delta -> dragHeight = resolved(resolved(dragHeight) + delta) },
                            Orientation.Vertical,
                        )
                        .clearAndSetSemantics { },
                    contentAlignment = Alignment.Center,
                ) {
                    Box(Modifier.size(40.dp, 4.dp).background(palette.hairline, RoundedCornerShape(2.dp)))
                }
            }
        }
    }
}

@Composable
private fun PdfZoomableImage(bitmap: Bitmap?, description: String, modifier: Modifier) {
    var scale by remember(bitmap) { mutableFloatStateOf(1f) }
    val zoom = rememberTransformableState { change, _, _ -> scale = (scale * change).coerceIn(1f, 5f) }
    Box(modifier.clipToBounds().background(Color.White), contentAlignment = Alignment.Center) {
        bitmap?.let {
            Image(
                it.asImageBitmap(),
                contentDescription = description,
                contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxSize().graphicsLayer { scaleX = scale; scaleY = scale }.transformable(zoom),
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PdfToolSurface(wide: Boolean, onDismiss: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    val palette = Hearth.palette
    val body: @Composable ColumnScope.() -> Unit = {
        Column(
            Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.M),
            content = content,
        )
        EmberButton("Done", onDismiss, Modifier.fillMaxWidth())
    }
    if (wide) {
        Column(
            Modifier.width(360.dp).fillMaxHeight().background(palette.bgElevated)
                .statusBarsPadding().navigationBarsPadding().padding(Hearth.Spacing.XL),
            verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.M),
            content = body,
        )
    } else {
        ModalBottomSheet(
            onDismissRequest = onDismiss,
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            shape = if (Hearth.eink.sharpCorners) RectangleShape else BottomSheetDefaults.ExpandedShape,
            containerColor = palette.bgElevated,
        ) {
            Column(
                Modifier.fillMaxWidth().padding(horizontal = Hearth.Spacing.XL).padding(bottom = Hearth.Spacing.XXL),
                verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.M),
                content = body,
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PdfMarksPanel(
    mappings: List<PdfMarkMapping>,
    blocks: List<PdfReflowBlock>,
    onJump: (PdfMarkMapping) -> Unit,
    onReview: (PdfMark, PdfMarkPlacement?) -> Unit,
    onDelete: (PdfMark) -> Unit,
) {
    val palette = Hearth.palette
    Overline("Marks")
    if (mappings.isEmpty()) {
        Text(
            "Bookmark a page from the top bar, or tap a paragraph in Text view to highlight it.",
            style = HearthText.Caption,
            color = palette.textSecondary,
        )
        return
    }
    if (blocks.isNotEmpty()) {
        val matched = mappings.count { it.match == PdfMarkMatch.MATCHED }
        val ambiguous = mappings.count { it.match == PdfMarkMatch.AMBIGUOUS }
        val unmatched = mappings.count { it.match == PdfMarkMatch.UNMATCHED }
        Text("$matched matched · $ambiguous ambiguous · $unmatched unmatched", style = HearthText.Caption, color = palette.textSecondary)
    }
    mappings.sortedBy { it.mark.page }.forEach { mapping ->
        val mark = mapping.mark
        Column(verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.XS)) {
            Text(
                (if (mark.kind == PdfMarkKind.BOOKMARK) "Bookmark · page " else "Highlight · page ") + (mark.page + 1),
                style = HearthText.Caption,
                color = if (mapping.needsReview && blocks.isNotEmpty()) palette.ember else palette.textSecondary,
            )
            if (mark.quote.isNotEmpty()) Text(mark.quote, style = HearthText.Body, color = palette.text, maxLines = 3, overflow = TextOverflow.Ellipsis)
            if (blocks.isNotEmpty() && mark.kind == PdfMarkKind.HIGHLIGHT) {
                Text(
                    when {
                        mark.kept -> "Kept on its original page"
                        mark.placement != null && mapping.match == PdfMarkMatch.MATCHED -> "Placement reviewed"
                        else -> mapping.match.label
                    },
                    style = HearthText.Caption,
                    color = palette.textTertiary,
                )
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(Hearth.Spacing.S), verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.S)) {
                HearthChip("Go to page ${mark.page + 1}", selected = false, onClick = { onJump(mapping) })
                if (mapping.needsReview && mark.kind == PdfMarkKind.HIGHLIGHT && blocks.isNotEmpty()) {
                    mapping.candidates.take(3).forEach { index ->
                        HearthChip("Use match on page ${blocks[index].page + 1}", selected = false, onClick = {
                            onReview(mark, PdfMarks.placement(blocks, index))
                        })
                    }
                    HearthChip("Keep on page ${mark.page + 1}", selected = false, onClick = { onReview(mark, null) })
                }
                HearthChip("Remove", selected = false, onClick = { onDelete(mark) })
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PdfScanPanel(
    state: PdfScanState,
    pageCount: Int,
    currentPage: Int,
    applied: List<PdfScanRange>,
    extractionAllowed: Boolean,
    wide: Boolean,
    onPreview: (PdfScanRange) -> Unit,
    onApply: (PdfScanRange) -> Unit,
    onClear: () -> Unit,
    onCancel: () -> Unit,
) {
    val palette = Hearth.palette
    val last = (pageCount - 1).coerceAtLeast(0)
    var draft by remember { mutableStateOf(PdfScanRange(currentPage, currentPage, deskew = true, trim = true, recognize = false)) }
    Overline("Scan cleanup")
    Text(
        "Straighten pages, trim margins and recognize text for a page range. The original PDF stays unchanged.",
        style = HearthText.Caption,
        color = palette.textSecondary,
    )
    PdfPageStepper("From page", draft.first, 0, last) { draft = draft.copy(first = it, last = maxOf(it, draft.last)) }
    PdfPageStepper("To page", draft.last, draft.first, last) { draft = draft.copy(last = it) }
    PdfToggleRow("Straighten (deskew)", draft.deskew, enabled = true) { draft = draft.copy(deskew = it) }
    PdfToggleRow("Trim margins", draft.trim, enabled = true) { draft = draft.copy(trim = it) }
    PdfToggleRow("Recognize text", draft.recognize && extractionAllowed, enabled = extractionAllowed) { draft = draft.copy(recognize = it) }
    if (!extractionAllowed) {
        Text("This PDF doesn't allow copying its text, so text recognition is off.", style = HearthText.Caption, color = palette.textSecondary)
    }
    val original = state.original
    val cleaned = state.cleaned
    if (state.previewing) Text("Preparing preview…", style = HearthText.Caption, color = palette.textSecondary)
    if (original != null && cleaned != null && state.previewPage != null) {
        val previewModifier = if (wide) Modifier.fillMaxWidth().height(220.dp) else Modifier.fillMaxWidth().height(260.dp)
        Row(previewModifier, horizontalArrangement = Arrangement.spacedBy(Hearth.Spacing.S)) {
            Column(Modifier.weight(1f).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.XS)) {
                Text("Scan", style = HearthText.Caption, color = palette.textSecondary)
                PdfZoomableImage(original, "Original scan of page ${state.previewPage + 1}", Modifier.weight(1f).fillMaxWidth())
            }
            Column(Modifier.weight(1f).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.XS)) {
                Text("Cleaned", style = HearthText.Caption, color = palette.textSecondary)
                PdfZoomableImage(cleaned, "Cleaned page ${state.previewPage + 1}", Modifier.weight(1f).fillMaxWidth())
            }
        }
    }
    if (state.recognizing) {
        Text("Recognizing text · ${state.recognizedCount} of ${state.recognizeTotal} pages", style = HearthText.Caption, color = palette.text)
        HearthChip("Cancel", selected = false, onClick = onCancel)
    }
    state.message?.let { Text(it, style = HearthText.Caption, color = palette.text) }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(Hearth.Spacing.S), verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.S)) {
        HearthChip("Preview page ${draft.first + 1}", selected = false, onClick = { onPreview(draft) })
        HearthChip(
            "Apply to pages ${draft.first + 1}–${draft.last + 1}",
            selected = true,
            onClick = { onApply(draft.copy(recognize = draft.recognize && extractionAllowed)) },
        )
    }
    if (applied.isNotEmpty()) {
        Text(
            "Cleaned: " + applied.joinToString { if (it.first == it.last) "page ${it.first + 1}" else "pages ${it.first + 1}–${it.last + 1}" },
            style = HearthText.Caption,
            color = palette.textSecondary,
        )
        HearthChip("Show original scans", selected = false, onClick = onClear)
    }
}

@Composable
private fun PdfPageStepper(label: String, value: Int, min: Int, max: Int, onChange: (Int) -> Unit) {
    val palette = Hearth.palette
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("$label ${value + 1}", style = HearthText.Body, color = palette.text, modifier = Modifier.weight(1f))
        HearthChip("−", selected = false, onClick = { if (value > min) onChange(value - 1) }, modifier = Modifier.semantics { contentDescription = "Earlier $label" })
        HearthChip("+", selected = false, onClick = { if (value < max) onChange(value + 1) }, modifier = Modifier.padding(start = Hearth.Spacing.S).semantics { contentDescription = "Later $label" })
    }
}

package com.enve.app.ui.screens.reader

import android.graphics.Bitmap
import android.text.format.Formatter
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import com.enve.hearth.design.EmberButton
import com.enve.hearth.design.Hearth
import com.enve.hearth.design.HearthChip
import com.enve.hearth.design.HearthText
import com.enve.hearth.design.Overline

@Composable
internal fun PdfReflowText(
    state: PdfReflowUiState,
    currentPage: Int,
    renderRegion: suspend (PdfReflowBlock.Region) -> Bitmap?,
    onAnchor: (Int) -> Unit,
    onOpenPage: (Int, Int) -> Unit,
    modifier: Modifier = Modifier,
    marks: Map<Int, PdfMarkMatch> = emptyMap(),
    bookmarkedPages: Set<Int> = emptySet(),
    onHighlight: ((Int) -> Unit)? = null,
    onPin: ((PdfReflowBlock.Region) -> Unit)? = null,
) {
    val palette = Hearth.palette
    val blocks = state.blocks
    val listState = rememberLazyListState(initialFirstVisibleItemIndex = state.anchor.coerceIn(0, (blocks.size - 1).coerceAtLeast(0)))
    val instant = Hearth.eink.suppressAnimations || LocalPdfReduceMotion.current
    var selected by remember { mutableStateOf<Int?>(null) }
    LaunchedEffect(listState, blocks) {
        snapshotFlow { if (listState.isScrollInProgress) listState.firstVisibleItemIndex else null }
            .collect { index -> if (index != null) onAnchor(index) }
    }
    LaunchedEffect(state.focusSerial) {
        val focus = state.focus ?: return@LaunchedEffect
        if (focus !in blocks.indices) return@LaunchedEffect
        selected = focus
        if (instant) listState.scrollToItem(focus) else listState.animateScrollToItem(focus)
    }
    var seenPage by remember { mutableIntStateOf(currentPage) }
    LaunchedEffect(currentPage) {
        if (currentPage == seenPage) return@LaunchedEffect
        seenPage = currentPage
        if (blocks.getOrNull(listState.firstVisibleItemIndex)?.page == currentPage) return@LaunchedEffect
        val boundary = blocks.indexOfFirst { it is PdfReflowBlock.Boundary && it.page == currentPage }
        if (boundary >= 0) listState.scrollToItem(boundary)
    }
    LazyColumn(
        modifier,
        state = listState,
        contentPadding = PaddingValues(Hearth.Spacing.XL),
        verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.M),
    ) {
        itemsIndexed(blocks) { index, block ->
            when (block) {
                is PdfReflowBlock.Boundary -> Row(
                    Modifier.fillMaxWidth().heightIn(min = 48.dp)
                        .clickable(onClickLabel = "Open original page ${block.page + 1}", role = Role.Button) { onOpenPage(block.page, index) }
                        .semantics { heading() },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(Modifier.weight(1f).height(1.dp).background(palette.hairline))
                    Text(
                        "  Page ${block.page + 1}${if (block.page in bookmarkedPages) " · Bookmarked" else ""}  ",
                        style = HearthText.Caption,
                        color = if (block.page in bookmarkedPages) palette.ember else palette.textSecondary,
                    )
                    Box(Modifier.weight(1f).height(1.dp).background(palette.hairline))
                }
                is PdfReflowBlock.Paragraph -> PdfReflowParagraph(
                    block = block,
                    mark = marks[index],
                    selected = selected == index,
                    onSelect = { selected = if (selected == index) null else index },
                    onHighlight = onHighlight?.let { highlight -> { highlight(index) } },
                    onShowOnPage = { onOpenPage(block.page, index) },
                )
                is PdfReflowBlock.Region -> Column(verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.S)) {
                    PdfRegionCrop(block, renderRegion) { onOpenPage(block.page, index) }
                    if (onPin != null) HearthChip("Pin figure", selected = false, onClick = { onPin(block) })
                }
            }
        }
        item { Box(Modifier.fillParentMaxHeight(0.8f)) }
    }
}

@Composable
private fun PdfReflowParagraph(
    block: PdfReflowBlock.Paragraph,
    mark: PdfMarkMatch?,
    selected: Boolean,
    onSelect: () -> Unit,
    onHighlight: (() -> Unit)?,
    onShowOnPage: () -> Unit,
) {
    val palette = Hearth.palette
    val barColor = if (Hearth.eink.monochrome) palette.text else palette.ember
    val barWidth = with(LocalDensity.current) { 3.dp.toPx() }
    Column(verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.XS)) {
        Text(
            block.text,
            style = HearthText.Body,
            color = palette.text,
            modifier = Modifier.fillMaxWidth()
                .clickable(onClickLabel = if (selected) "Hide paragraph actions" else "Show paragraph actions", onClick = onSelect)
                .drawBehind {
                    if (mark != null) drawRect(barColor, topLeft = Offset(-barWidth * 3f, 0f), size = Size(barWidth, size.height))
                }
                .semantics { if (mark != null) stateDescription = if (mark == PdfMarkMatch.MATCHED) "Highlighted" else "Highlighted, needs review" },
        )
        if (mark != null && mark != PdfMarkMatch.MATCHED) {
            Text(mark.label, style = HearthText.Caption, color = palette.ember)
        }
        if (selected) {
            Row(horizontalArrangement = Arrangement.spacedBy(Hearth.Spacing.S)) {
                if (onHighlight != null) HearthChip(if (mark != null) "Remove highlight" else "Highlight", selected = mark != null, onClick = onHighlight)
                HearthChip("Show on page ${block.page + 1}", selected = false, onClick = onShowOnPage)
            }
        }
    }
}

@Composable
private fun PdfRegionCrop(region: PdfReflowBlock.Region, renderRegion: suspend (PdfReflowBlock.Region) -> Bitmap?, onOpen: () -> Unit) {
    val palette = Hearth.palette
    val shape = if (Hearth.eink.sharpCorners) RectangleShape else RoundedCornerShape(Hearth.Radius.Inner)
    val bitmap by produceState<Bitmap?>(null, region) { value = renderRegion(region) }
    var scale by remember(region) { mutableFloatStateOf(1f) }
    val zoom = rememberTransformableState { change, _, _ -> scale = (scale * change).coerceIn(1f, 4f) }
    Column(verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.S)) {
        Box(Modifier.fillMaxWidth().border(1.dp, palette.hairline, shape).clipToBounds()) {
            bitmap?.let {
                Image(
                    it.asImageBitmap(),
                    contentDescription = region.caption.ifEmpty { "Original region from page ${region.page + 1}" },
                    contentScale = ContentScale.FillWidth,
                    modifier = Modifier.fillMaxWidth().aspectRatio(it.width.toFloat() / it.height.coerceAtLeast(1))
                        .graphicsLayer { scaleX = scale; scaleY = scale }
                        .transformable(zoom, canPan = { scale > 1f })
                        .clickable(onClickLabel = "Open original page", onClick = onOpen),
                )
            } ?: Box(Modifier.fillMaxWidth().height(96.dp))
        }
        if (region.caption.isNotEmpty()) Text(region.caption, style = HearthText.Caption, color = palette.textSecondary)
    }
}

@Composable
internal fun PdfReflowPanel(
    state: PdfReflowUiState,
    pageCount: Int,
    onConvert: () -> Unit,
    onCancel: () -> Unit,
    onDismissSample: () -> Unit,
    onDelete: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = Hearth.palette
    val shape = if (Hearth.eink.sharpCorners) RectangleShape else RoundedCornerShape(Hearth.Radius.Card)
    val sample = state.sample
    Column(
        modifier.fillMaxWidth().background(palette.bgElevated, shape).border(1.dp, palette.hairline, shape).padding(Hearth.Spacing.L),
        verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.S),
    ) {
        when {
            !state.supported -> {
                Text("Text view needs Android 15 or later to read PDF text.", style = HearthText.Body, color = palette.text)
                HearthChip("Close", selected = false, onClick = onDismissSample)
            }
            state.converting -> {
                Overline("Converting · ${state.convertedCount} of $pageCount pages")
                Text(
                    "The original stays readable. Converted pages are already open in Text view, and it opens fully when conversion finishes.",
                    style = HearthText.Caption,
                    color = palette.textSecondary,
                )
                HearthChip("Cancel", selected = false, onClick = onCancel)
            }
            state.failed != null -> {
                Text(state.failed, style = HearthText.Body, color = palette.text)
                Row(horizontalArrangement = Arrangement.spacedBy(Hearth.Spacing.S)) {
                    HearthChip("Retry", selected = false, onClick = onConvert)
                    HearthChip("Close", selected = false, onClick = onDismissSample)
                }
            }
            sample != null -> {
                Overline("Sample conversion")
                Column(
                    Modifier.weight(1f, fill = false).heightIn(max = 280.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.S),
                ) {
                    sample.forEach { page ->
                        Text(
                            "Page ${page.page + 1}" + page.flags.joinToString("") { " · ${it.label}" },
                            style = HearthText.Caption,
                            color = if (page.flags.isEmpty()) palette.textSecondary else palette.ember,
                        )
                        page.blocks.filterIsInstance<PdfReflowBlock.Paragraph>().take(3).forEach {
                            Text(it.text, style = HearthText.Caption, color = palette.text, maxLines = 4)
                        }
                    }
                }
                EmberButton("Convert all $pageCount pages", onConvert, Modifier.fillMaxWidth())
                HearthChip("Keep original", selected = false, onClick = onDismissSample)
            }
            state.complete -> {
                Text(
                    "Converted text uses ${Formatter.formatShortFileSize(LocalContext.current, state.derivedBytes)}",
                    style = HearthText.Caption,
                    color = palette.textSecondary,
                )
                HearthChip("Delete converted text", selected = false, onClick = onDelete)
            }
        }
    }
}

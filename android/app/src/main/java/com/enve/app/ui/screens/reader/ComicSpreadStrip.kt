package com.enve.app.ui.screens.reader

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.enve.app.ui.screens.ComicSpreadNavigation
import com.enve.app.ui.screens.pageLabel
import com.enve.app.ui.screens.spreadDisplayOrder
import com.enve.hearth.design.Hearth
import com.enve.hearth.design.HearthChip
import com.enve.hearth.design.HearthText
import kotlinx.coroutines.delay
import java.io.File

@Composable
internal fun ComicSpreadStrip(
    pages: List<File>,
    entries: List<List<Int>>,
    currentEntryIndex: Int,
    availablePages: Set<Int>,
    widePages: Set<Int>,
    bookmarks: Set<Int>,
    furthestPage: Int,
    showUpcoming: Boolean,
    isRtl: Boolean,
    heldPage: Int?,
    onJump: (Int) -> Unit,
    onStep: (Int) -> Unit,
    onHold: () -> Unit,
    onReturn: () -> Unit,
    onClearHold: () -> Unit,
) {
    val palette = Hearth.palette
    val quiet = Hearth.eink.suppressAnimations || Hearth.reduceMotion
    val listState = rememberLazyListState(initialFirstVisibleItemIndex = (currentEntryIndex - 2).coerceAtLeast(0))
    var announcement by remember { mutableStateOf<String?>(null) }
    val unit = if (entries.any { it.size > 1 }) "spread" else "page"

    fun announce(entry: List<Int>?) {
        if (entry != null) announcement = "Showing " + pageLabel(entry, pages.size).replaceFirstChar { it.lowercase() }
    }

    LaunchedEffect(currentEntryIndex, entries) {
        val visible = listState.layoutInfo.visibleItemsInfo
        val inner = visible.drop(1).dropLast(1)
        if (inner.any { it.index == currentEntryIndex }) return@LaunchedEffect
        val target = (currentEntryIndex - 2).coerceAtLeast(0)
        if (quiet) listState.scrollToItem(target) else listState.animateScrollToItem(target)
    }

    LaunchedEffect(announcement) {
        if (announcement != null) {
            delay(ANNOUNCEMENT_MS)
            announcement = null
        }
    }

    val step: (Int) -> Unit = { delta ->
        onStep(delta)
        announce(entries.getOrNull(currentEntryIndex + delta))
    }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.S)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            val previous = @Composable {
                VeilGlyph(
                    if (isRtl) Icons.AutoMirrored.Outlined.KeyboardArrowRight else Icons.AutoMirrored.Outlined.KeyboardArrowLeft,
                    "Previous $unit",
                    palette.text,
                    { step(-1) },
                    enabled = currentEntryIndex > 0,
                )
            }
            val next = @Composable {
                VeilGlyph(
                    if (isRtl) Icons.AutoMirrored.Outlined.KeyboardArrowLeft else Icons.AutoMirrored.Outlined.KeyboardArrowRight,
                    "Next $unit",
                    palette.text,
                    { step(1) },
                    enabled = currentEntryIndex < entries.lastIndex,
                )
            }
            if (isRtl) next() else previous()
            LazyRow(
                state = listState,
                modifier = Modifier.weight(1f).height(THUMB_HEIGHT + LABEL_HEIGHT),
                reverseLayout = isRtl,
                horizontalArrangement = Arrangement.spacedBy(Hearth.Spacing.S),
                verticalAlignment = Alignment.Top,
            ) {
                itemsIndexed(entries, key = { _, entry -> entry.joinToString() }) { index, entry ->
                    val revealed = ComicSpreadNavigation.isRevealed(entry, furthestPage, showUpcoming)
                    SpreadThumbnail(
                        files = spreadDisplayOrder(entry, isRtl).map { pages[it] to (it in availablePages) },
                        wide = entry.size == 1 && entry.first() in widePages,
                        label = entry.joinToString("–") { "${it + 1}" },
                        description = pageLabel(entry, pages.size),
                        revealed = revealed,
                        current = index == currentEntryIndex,
                        bookmarked = entry.any { it in bookmarks },
                        onSelect = {
                            if (index != currentEntryIndex) {
                                onJump(entry.first())
                                announce(entry)
                            }
                        },
                    )
                }
            }
            if (isRtl) previous() else next()
        }
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (heldPage == null) {
                HearthChip("Hold place", selected = false, onClick = {
                    onHold()
                })
            } else {
                HearthChip("Back to page ${heldPage + 1}", selected = true, onClick = {
                    onReturn()
                    announce(entries.firstOrNull { heldPage in it })
                })
                VeilGlyph(Icons.Outlined.Close, "Stay here and forget page ${heldPage + 1}", palette.textSecondary, {
                    onClearHold()
                })
            }
        }
        Box(
            Modifier.size(1.dp).semantics {
                liveRegion = LiveRegionMode.Polite
                announcement?.let { contentDescription = it }
            },
        )
    }
}

@Composable
private fun SpreadThumbnail(
    files: List<Pair<File, Boolean>>,
    wide: Boolean,
    label: String,
    description: String,
    revealed: Boolean,
    current: Boolean,
    bookmarked: Boolean,
    onSelect: () -> Unit,
) {
    val palette = Hearth.palette
    val eink = Hearth.eink
    val context = LocalContext.current
    val shape = RoundedCornerShape(if (eink.sharpCorners) 0.dp else Hearth.Radius.Inner)
    val pageWidth = if (wide) THUMB_PAGE_WIDTH * 2 else THUMB_PAGE_WIDTH
    val thumbPx = with(LocalDensity.current) { THUMB_HEIGHT.roundToPx() }
    val highlight = if (eink.monochrome) palette.text else palette.ember
    val spoken = buildString {
        append(description)
        if (!revealed) append(", preview hidden")
        if (bookmarked) append(", bookmarked")
    }
    Column(
        Modifier
            .clip(shape)
            .clearAndSetSemantics {
                contentDescription = spoken
                role = Role.Button
                selected = current
                onClick(label = "Go to") {
                    onSelect()
                    true
                }
            }
            .clickable(role = Role.Button, onClick = onSelect),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            Modifier
                .height(THUMB_HEIGHT)
                .width(pageWidth * files.size)
                .clip(shape)
                .background(palette.bgElevated)
                .border(
                    width = if (current) (if (eink.active) 3.dp else 2.dp) else 1.dp,
                    color = if (current) highlight else palette.hairline,
                    shape = shape,
                ),
        ) {
            Row(Modifier.fillMaxHeight()) {
                files.forEachIndexed { i, (file, available) ->
                    Box(Modifier.width(pageWidth).fillMaxHeight(), contentAlignment = Alignment.Center) {
                        if (revealed && available) {
                            AsyncImage(
                                model = ImageRequest.Builder(context)
                                    .data(file)
                                    .size(thumbPx * (if (wide) 2 else 1), thumbPx)
                                    .memoryCacheKey("comic-thumb:${file.absolutePath}")
                                    .build(),
                                contentDescription = null,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxHeight().width(pageWidth),
                            )
                        }
                    }
                    if (i < files.lastIndex) Box(Modifier.width(1.dp).fillMaxHeight().background(palette.hairline))
                }
            }
            if (bookmarked) {
                Icon(
                    Icons.Filled.Bookmark,
                    null,
                    tint = highlight,
                    modifier = Modifier.align(Alignment.TopEnd).padding(2.dp).size(14.dp),
                )
            }
        }
        Text(
            label,
            style = HearthText.Caption,
            color = if (current) palette.text else palette.textSecondary,
            modifier = Modifier.height(LABEL_HEIGHT).padding(top = 2.dp),
        )
    }
}

private val THUMB_HEIGHT = 64.dp
private val THUMB_PAGE_WIDTH = 44.dp
private val LABEL_HEIGHT = 18.dp
private const val ANNOUNCEMENT_MS = 4_000L

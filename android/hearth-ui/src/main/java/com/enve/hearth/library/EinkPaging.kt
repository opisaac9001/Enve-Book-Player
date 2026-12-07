package com.enve.hearth.library

import androidx.compose.foundation.gestures.ScrollableState
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.enve.hearth.design.Hearth
import com.enve.hearth.design.HearthText

internal data class EinkPageItem(val index: Int, val start: Int, val end: Int)

internal data class EinkViewport(val items: List<EinkPageItem>, val usableEnd: Int, val total: Int)

internal fun einkNextPageIndex(viewport: EinkViewport): Int? {
    val last = viewport.items.lastOrNull() ?: return null
    val clipped = viewport.items.firstOrNull { it.end > viewport.usableEnd }
    return if (clipped != null) {
        clipped.index.takeIf { clipped.start > 0 }
    } else {
        (last.index + 1).takeIf { it < viewport.total }
    }
}

internal fun einkPreviousAlignIndex(viewport: EinkViewport, startIndex: Int): Int? {
    val first = viewport.items.firstOrNull() ?: return null
    if (first.start >= 0) return null
    return viewport.items.firstOrNull { it.start >= 0 }?.index?.takeIf { it < startIndex }
}

internal class EinkPageTarget(
    private val scrollable: ScrollableState,
    private val viewport: () -> EinkViewport,
    private val scrollToItem: suspend (Int) -> Unit,
) {
    val canPageForward: Boolean get() = scrollable.canScrollForward
    val canPageBackward: Boolean get() = scrollable.canScrollBackward

    suspend fun page(forward: Boolean) {
        val before = viewport()
        val pageHeight = before.usableEnd.toFloat()
        if (pageHeight <= 0f) return
        if (forward) {
            val index = einkNextPageIndex(before)
            if (index != null) scrollToItem(index) else scrollable.scrollBy(pageHeight)
        } else {
            val startIndex = before.items.firstOrNull()?.index ?: return
            scrollable.scrollBy(-pageHeight)
            einkPreviousAlignIndex(viewport(), startIndex)?.let { scrollToItem(it) }
        }
    }
}

internal class EinkListPager {
    var target: EinkPageTarget? by mutableStateOf(null)
}

internal val LocalEinkListPager = compositionLocalOf<EinkListPager?> { null }

private fun LazyGridState.einkViewport(): EinkViewport {
    val info = layoutInfo
    return EinkViewport(
        items = info.visibleItemsInfo.map { EinkPageItem(it.index, it.offset.y, it.offset.y + it.size.height) },
        usableEnd = info.viewportEndOffset - info.afterContentPadding,
        total = info.totalItemsCount,
    )
}

private fun LazyListState.einkViewport(): EinkViewport {
    val info = layoutInfo
    return EinkViewport(
        items = info.visibleItemsInfo.map { EinkPageItem(it.index, it.offset, it.offset + it.size) },
        usableEnd = info.viewportEndOffset - info.afterContentPadding,
        total = info.totalItemsCount,
    )
}

@Composable
internal fun EinkPaged(state: LazyGridState) {
    val pager = LocalEinkListPager.current ?: return
    DisposableEffect(pager, state) {
        val target = EinkPageTarget(state, { state.einkViewport() }, { state.scrollToItem(it) })
        pager.target = target
        onDispose { if (pager.target === target) pager.target = null }
    }
}

@Composable
internal fun EinkPaged(state: LazyListState) {
    val pager = LocalEinkListPager.current ?: return
    DisposableEffect(pager, state) {
        val target = EinkPageTarget(state, { state.einkViewport() }, { state.scrollToItem(it) })
        pager.target = target
        onDispose { if (pager.target === target) pager.target = null }
    }
}

@Composable
internal fun EinkPageControls(target: EinkPageTarget, onPage: (forward: Boolean) -> Unit, modifier: Modifier = Modifier) {
    val palette = Hearth.palette
    Row(
        modifier.fillMaxWidth().padding(horizontal = Hearth.Spacing.L).testTag("library-eink-pages"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        TextButton(
            onClick = { onPage(false) },
            enabled = target.canPageBackward,
            modifier = Modifier.heightIn(min = 48.dp).semantics { contentDescription = "Previous page" },
        ) {
            Text("‹ Previous", style = HearthText.Label, color = if (target.canPageBackward) palette.text else palette.textTertiary)
        }
        Spacer(Modifier.weight(1f))
        TextButton(
            onClick = { onPage(true) },
            enabled = target.canPageForward,
            modifier = Modifier.heightIn(min = 48.dp).semantics { contentDescription = "Next page" },
        ) {
            Text("Next ›", style = HearthText.Label, color = if (target.canPageForward) palette.text else palette.textTertiary)
        }
    }
}

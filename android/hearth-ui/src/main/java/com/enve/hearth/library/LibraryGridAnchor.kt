package com.enve.hearth.library

import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import com.enve.core.data.model.Book
import kotlinx.coroutines.flow.first

internal fun bookGridKey(book: Book): String = book.id + (book.connectionId ?: "")

internal sealed interface GridAnchorMove {
    data class Hold(val index: Int, val offsetPx: Int) : GridAnchorMove
    data class Reveal(val index: Int) : GridAnchorMove
}

internal fun gridAnchorMove(
    keys: List<String>,
    anchorKey: String?,
    previousOffsetPx: Int?,
    currentOffsetPx: Int?,
    reveal: Boolean,
): GridAnchorMove? {
    val index = anchorKey?.let(keys::indexOf)?.takeIf { it >= 0 } ?: return null
    return when {
        previousOffsetPx != null ->
            if (currentOffsetPx == previousOffsetPx) null else GridAnchorMove.Hold(index, previousOffsetPx)
        reveal && currentOffsetPx == null -> GridAnchorMove.Reveal(index)
        else -> null
    }
}

private class GridAnchorMemo {
    var offsetPx: Int? = null
}

@Composable
internal fun AnchorGridItem(state: LazyGridState, keys: List<String>, anchorKey: String?, reveal: Boolean) {
    val memo = remember(state) { GridAnchorMemo() }
    LaunchedEffect(state, anchorKey) {
        snapshotFlow { state.layoutInfo.visibleItemsInfo.firstOrNull { it.key == anchorKey }?.offset?.y }
            .collect { memo.offsetPx = it }
    }
    val previousOffsetPx = remember(keys) { memo.offsetPx }
    val anchorNow by rememberUpdatedState(anchorKey)
    val revealNow by rememberUpdatedState(reveal)
    LaunchedEffect(state, keys) {
        val layout = snapshotFlow { state.layoutInfo }.first { it.totalItemsCount == keys.size }
        if (state.isScrollInProgress) return@LaunchedEffect
        val currentOffsetPx = layout.visibleItemsInfo.firstOrNull { it.key == anchorNow }?.offset?.y
        when (val move = gridAnchorMove(keys, anchorNow, previousOffsetPx, currentOffsetPx, revealNow)) {
            is GridAnchorMove.Hold -> {
                state.scrollToItem(move.index)
                state.scrollBy(-move.offsetPx.toFloat())
            }
            is GridAnchorMove.Reveal -> state.scrollToItem(move.index)
            null -> Unit
        }
    }
}

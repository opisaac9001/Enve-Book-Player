package com.enve.hearth.home

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items as gridItems
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.ChevronRight
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.enve.core.data.model.Book
import com.enve.engine.library.KavitaReadingList
import com.enve.engine.library.KavitaWantToReadSeries
import com.enve.hearth.design.CoverTile
import com.enve.hearth.design.Hearth
import com.enve.hearth.design.HearthText
import com.enve.hearth.design.LocalMantelInset
import com.enve.hearth.design.ShelfHeader
import com.enve.hearth.design.hearthDisplay
import com.enve.hearth.design.hearthUI
import com.enve.hearth.library.BrowseEmptyState
import com.enve.hearth.library.BrowseLoadingState

private val KavitaCoverWidth = 96.dp

private fun kavitaCount(count: Int, noun: String): String = if (count == 1) "1 $noun" else "$count ${noun}s"

@Composable
internal fun KavitaWantToReadShelf(
    state: KavitaShelfState<KavitaWantToReadSeries>,
    onOpen: (KavitaWantToReadSeries) -> Unit,
    onSeeAll: () -> Unit,
    onRetry: () -> Unit,
) {
    Column(
        Modifier.fillMaxWidth().testTag("home-kavita-want-to-read"),
        verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.M),
    ) {
        ShelfHeader(
            "Want to Read",
            modifier = Modifier.fillMaxWidth().padding(horizontal = Hearth.Spacing.XL),
            actionLabel = "See all".takeIf { state.items.isNotEmpty() },
            onAction = onSeeAll,
        )
        if (state.items.isEmpty()) {
            state.error?.let { KavitaError(it, onRetry, Modifier.padding(horizontal = Hearth.Spacing.XL)) }
        } else {
            LazyRow(
                contentPadding = PaddingValues(horizontal = Hearth.Spacing.XL),
                horizontalArrangement = Arrangement.spacedBy(Hearth.Spacing.M),
            ) {
                items(state.items, key = { "${it.connectionId}:${it.seriesId}" }) { series ->
                    KavitaSeriesCard(series, Modifier.width(KavitaCoverWidth), onOpen)
                }
            }
        }
    }
}

@Composable
private fun KavitaSeriesCard(series: KavitaWantToReadSeries, modifier: Modifier, onOpen: (KavitaWantToReadSeries) -> Unit) {
    val palette = Hearth.palette
    Column(
        modifier.clickable(role = Role.Button) { onOpen(series) },
        verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.XS),
    ) {
        Box(Modifier.fillMaxWidth().aspectRatio(2f / 3f), contentAlignment = Alignment.BottomCenter) {
            CoverTile(model = series.coverUrl, modifier = Modifier.fillMaxWidth())
        }
        Text(series.name, style = hearthDisplay(13.sp, FontWeight.Medium), color = palette.text, maxLines = 2, overflow = TextOverflow.Ellipsis)
        if (series.books.size > 1) {
            Text(kavitaCount(series.books.size, "issue"), style = hearthUI(11.sp), color = palette.textSecondary, maxLines = 1)
        }
    }
}

@Composable
internal fun KavitaReadingListsCard(
    state: KavitaShelfState<KavitaReadingList>,
    onOpen: (KavitaReadingList) -> Unit,
    onSeeAll: () -> Unit,
    onRetry: () -> Unit,
) {
    val palette = Hearth.palette
    val shape = RoundedCornerShape(Hearth.Radius.Card)
    Column(
        Modifier.fillMaxWidth().padding(horizontal = Hearth.Spacing.XL).testTag("home-kavita-reading-lists"),
        verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.M),
    ) {
        ShelfHeader(
            "Reading Lists",
            modifier = Modifier.fillMaxWidth(),
            actionLabel = "See all".takeIf { state.items.size > KAVITA_READING_LIST_PREVIEW || state.hasMore },
            onAction = onSeeAll,
        )
        if (state.items.isEmpty()) {
            state.error?.let { KavitaError(it, onRetry) }
        } else {
            Column(Modifier.fillMaxWidth().clip(shape).background(palette.bgElevated).border(1.dp, palette.hairline, shape)) {
                state.items.take(KAVITA_READING_LIST_PREVIEW).forEach { list -> KavitaReadingListRow(list, onOpen) }
            }
        }
    }
}

@Composable
private fun KavitaReadingListRow(list: KavitaReadingList, onOpen: (KavitaReadingList) -> Unit) {
    val palette = Hearth.palette
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clickable(role = Role.Button) { onOpen(list) }
            .padding(horizontal = Hearth.Spacing.L, vertical = Hearth.Spacing.M),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Hearth.Spacing.M),
    ) {
        Column(Modifier.weight(1f)) {
            Text(list.title, style = hearthUI(15.sp, FontWeight.SemiBold), color = palette.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(kavitaCount(list.itemCount, "item"), style = HearthText.Caption, color = palette.textSecondary)
        }
        Icon(Icons.Outlined.ChevronRight, contentDescription = null, tint = palette.textTertiary)
    }
}

@Composable
internal fun KavitaWantToReadScreen(
    state: KavitaShelfState<KavitaWantToReadSeries>,
    onBack: () -> Unit,
    onOpen: (KavitaWantToReadSeries) -> Unit,
    onLoadMore: () -> Unit,
    onRetry: () -> Unit,
) {
    KavitaScreen("Want to Read", onBack) {
        when {
            state.items.isEmpty() && state.loading -> BrowseLoadingState()
            state.items.isEmpty() && state.error != null -> KavitaError(state.error, onRetry, Modifier.padding(Hearth.Spacing.XL))
            state.items.isEmpty() && !state.hasMore -> BrowseEmptyState(
                "Nothing in Want to Read",
                "Series you mark as Want to Read in Kavita appear here after a refresh.",
            )
            else -> LazyVerticalGrid(
                columns = GridCells.Fixed(3),
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(
                    start = Hearth.Spacing.XL,
                    end = Hearth.Spacing.XL,
                    bottom = LocalMantelInset.current + Hearth.Spacing.L,
                ),
                horizontalArrangement = Arrangement.spacedBy(Hearth.Spacing.M),
                verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.L),
            ) {
                gridItems(state.items, key = { "${it.connectionId}:${it.seriesId}" }) { series ->
                    KavitaSeriesCard(series, Modifier.fillMaxWidth(), onOpen)
                }
                item(key = "footer", span = { GridItemSpan(maxLineSpan) }) {
                    KavitaFooter(state.hasMore, state.loadingMore || state.loading, state.error, onLoadMore, onRetry)
                }
            }
        }
    }
}

@Composable
internal fun KavitaReadingListsScreen(
    state: KavitaShelfState<KavitaReadingList>,
    onBack: () -> Unit,
    onOpen: (KavitaReadingList) -> Unit,
    onLoadMore: () -> Unit,
    onRetry: () -> Unit,
) {
    KavitaScreen("Reading Lists", onBack) {
        when {
            state.items.isEmpty() && state.loading -> BrowseLoadingState()
            state.items.isEmpty() && state.error != null -> KavitaError(state.error, onRetry, Modifier.padding(Hearth.Spacing.XL))
            state.items.isEmpty() && !state.hasMore -> BrowseEmptyState(
                "No reading lists",
                "Reading lists you can see in Kavita appear here after a refresh.",
            )
            else -> LazyColumn(
                Modifier.fillMaxSize(),
                contentPadding = PaddingValues(bottom = LocalMantelInset.current + Hearth.Spacing.L),
            ) {
                items(state.items, key = { "${it.connectionId}:${it.id}" }) { list -> KavitaReadingListRow(list, onOpen) }
                item(key = "footer") {
                    KavitaFooter(state.hasMore, state.loadingMore || state.loading, state.error, onLoadMore, onRetry)
                }
            }
        }
    }
}

@Composable
internal fun KavitaEntriesScreen(
    title: String,
    state: KavitaEntriesState,
    onBack: () -> Unit,
    onRead: (Book) -> Unit,
    onDetails: (Book) -> Unit,
    onRetry: () -> Unit,
) {
    val palette = Hearth.palette
    KavitaScreen(title, onBack) {
        when {
            state.loading -> BrowseLoadingState()
            state.error != null -> KavitaError(state.error, onRetry, Modifier.padding(Hearth.Spacing.XL))
            state.entries.isEmpty() -> BrowseEmptyState("Nothing here yet", "This list has no items from your visible Kavita libraries.")
            else -> LazyColumn(
                Modifier.fillMaxSize().testTag("home-kavita-entries"),
                contentPadding = PaddingValues(
                    start = Hearth.Spacing.XL,
                    end = Hearth.Spacing.XL,
                    bottom = LocalMantelInset.current + Hearth.Spacing.L,
                ),
            ) {
                itemsIndexed(state.entries, key = { _, entry -> entry.id }) { index, entry ->
                    val book = entry.book
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .then(if (book == null) Modifier else Modifier.clickable(role = Role.Button, onClickLabel = "Read") { onRead(book) })
                            .padding(vertical = Hearth.Spacing.S),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            "${index + 1}",
                            style = HearthText.Caption,
                            color = palette.textTertiary,
                            textAlign = TextAlign.End,
                            modifier = Modifier.width(28.dp),
                        )
                        Spacer(Modifier.width(Hearth.Spacing.M))
                        CoverTile(model = book?.coverUrl, modifier = Modifier.width(44.dp))
                        Spacer(Modifier.width(Hearth.Spacing.M))
                        Column(Modifier.weight(1f)) {
                            Text(
                                entry.title,
                                style = hearthDisplay(15.sp, FontWeight.SemiBold),
                                color = if (book == null) palette.textTertiary else palette.text,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                when {
                                    book == null -> "Not in your library yet"
                                    book.isFinished -> "Read"
                                    book.readProgress > 0f -> "${(book.readProgress * 100).toInt()}% read"
                                    else -> "Unread"
                                },
                                style = HearthText.Caption,
                                color = palette.textSecondary,
                            )
                        }
                        if (book != null) {
                            TextButton(onClick = { onDetails(book) }, modifier = Modifier.heightIn(min = 48.dp)) {
                                Text("Details", style = HearthText.Label, color = palette.ember)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun KavitaScreen(title: String, onBack: () -> Unit, content: @Composable () -> Unit) {
    val palette = Hearth.palette
    Column(Modifier.fillMaxSize().background(palette.bg).statusBarsPadding()) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = Hearth.Spacing.XL, vertical = Hearth.Spacing.L),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                Modifier.size(48.dp).clip(CircleShape).clickable(role = Role.Button, onClick = onBack),
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.AutoMirrored.Outlined.ArrowBack, "Back", tint = palette.text)
            }
            Text(
                title,
                style = hearthDisplay(28.sp, FontWeight.SemiBold),
                color = palette.text,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(start = Hearth.Spacing.S),
            )
        }
        content()
    }
}

@Composable
private fun KavitaError(message: String, onRetry: () -> Unit, modifier: Modifier = Modifier) {
    val palette = Hearth.palette
    Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(message, style = HearthText.Caption, color = palette.statusError, modifier = Modifier.weight(1f))
        TextButton(onClick = onRetry, modifier = Modifier.heightIn(min = 48.dp)) {
            Text("Retry", style = HearthText.Label, color = palette.ember)
        }
    }
}

@Composable
private fun KavitaFooter(hasMore: Boolean, loading: Boolean, error: String?, onLoadMore: () -> Unit, onRetry: () -> Unit) {
    val palette = Hearth.palette
    when {
        loading -> Box(Modifier.fillMaxWidth().heightIn(min = 48.dp), contentAlignment = Alignment.Center) {
            CircularProgressIndicator(color = palette.ember, strokeWidth = 2.dp, modifier = Modifier.size(20.dp))
        }
        error != null -> KavitaError(error, onRetry, Modifier.padding(horizontal = Hearth.Spacing.XL))
        hasMore -> Box(Modifier.fillMaxWidth().heightIn(min = 48.dp), contentAlignment = Alignment.Center) {
            TextButton(onClick = onLoadMore, modifier = Modifier.heightIn(min = 48.dp)) {
                Text("Load more", style = HearthText.Label, color = palette.ember)
            }
        }
    }
}

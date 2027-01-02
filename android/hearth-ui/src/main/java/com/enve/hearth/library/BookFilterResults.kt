package com.enve.hearth.library

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.key
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.enve.core.data.model.Book
import com.enve.hearth.design.CoverTile
import com.enve.hearth.design.Hearth
import com.enve.hearth.design.HearthDismissStyle
import com.enve.hearth.design.HearthFormat
import com.enve.hearth.design.HearthText
import com.enve.hearth.design.LocalMantelInset
import com.enve.hearth.design.Overline
import com.enve.hearth.design.hearthDisplay
import com.enve.hearth.design.hearthDismissGesture
import com.enve.hearth.design.hearthUI
import com.enve.hearth.design.rememberHearthDismissState
import com.enve.hearth.shell.profileViewModel

@Composable
fun BookFilterResultsScreen(
    filter: BookFilter,
    onBack: () -> Unit,
    onPlaybackStarted: () -> Unit = {},
    onOpenBook: (Book) -> Unit,
) {
    val vm: BookFilterResultsViewModel = profileViewModel()
    var nestedSeries by rememberSaveable(filter.kind.name, filter.value) { mutableStateOf<String?>(null) }
    val active = nestedSeries?.let { BookFilter(BookFilterKind.SERIES, it) } ?: filter
    LaunchedEffect(active) { vm.show(active) }
    val results by vm.results.collectAsStateWithLifecycle()
    val palette = Hearth.palette
    val handleBack: () -> Unit = { if (nestedSeries != null) nestedSeries = null else onBack() }
    BackHandler(enabled = nestedSeries != null, onBack = handleBack)
    val dismissState = key(active) { rememberHearthDismissState(HearthDismissStyle.Page, handleBack) }
    val authorGrid = rememberLazyGridState()
    val seriesGrid = rememberSaveable(nestedSeries, saver = LazyGridState.Saver) { LazyGridState() }
    val saved by vm.folderSettings.values.collectAsStateWithLifecycle()
    var sorting by rememberSaveable(active.kind.name) { mutableStateOf(false) }
    if (sorting) FolderSortSheet(active.kind, vm.folderSettings) { sorting = false }
    val current = results?.takeIf { it.filter == active }
    val canPlayAll = current != null && current.playableCount > 0
    Column(Modifier.fillMaxSize().hearthDismissGesture(dismissState).background(palette.bg).statusBarsPadding()) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = Hearth.Spacing.S, vertical = Hearth.Spacing.S),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                Modifier.size(48.dp).clip(CircleShape).clickable(role = Role.Button, onClick = handleBack),
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "Back", tint = palette.text, modifier = Modifier.size(26.dp))
            }
            Column(Modifier.weight(1f).padding(start = Hearth.Spacing.S)) {
                Overline(active.kind.label, color = palette.textTertiary)
                Text(
                    active.value,
                    style = hearthDisplay(22.sp, FontWeight.SemiBold),
                    color = palette.text,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            TextButton(
                onClick = { if (vm.playAll(active)) onPlaybackStarted() },
                enabled = canPlayAll,
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .padding(start = Hearth.Spacing.S)
                    .semantics { contentDescription = "Play all ${active.value}" },
            ) {
                val tint = if (canPlayAll) palette.ember else palette.textTertiary
                Icon(Icons.Filled.PlayArrow, contentDescription = null, tint = tint, modifier = Modifier.size(20.dp))
                Text("Play all", style = HearthText.Label, color = tint, modifier = Modifier.padding(start = Hearth.Spacing.XS))
            }
        }
        Row(Modifier.fillMaxWidth().padding(end = Hearth.Spacing.M), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f)) { ActiveFilterChip(active, current?.count, onClear = handleBack) }
            FilterSortButton(saved[active.kind]?.activeCount ?: 0) { sorting = true }
        }
        if (current != null) {
            RelatedBooksStatus(
                loading = current.loading,
                failed = current.failed,
                onRetry = vm::retry,
                modifier = Modifier.padding(horizontal = Hearth.Spacing.XL).padding(top = Hearth.Spacing.S),
            )
        }
        when {
            current == null -> Unit
            current.sections.isEmpty() -> if (!current.loading && !current.failed) {
                Text(
                    "No books in your library match this ${active.kind.label.lowercase()}.",
                    style = HearthText.Body,
                    color = palette.textSecondary,
                    modifier = Modifier.padding(Hearth.Spacing.XL),
                )
            }
            else -> LazyVerticalGrid(
                columns = GridCells.Adaptive(112.dp),
                state = if (nestedSeries == null) authorGrid else seriesGrid,
                contentPadding = PaddingValues(
                    start = Hearth.Spacing.XL,
                    end = Hearth.Spacing.XL,
                    top = Hearth.Spacing.M,
                    bottom = LocalMantelInset.current + Hearth.Spacing.L,
                ),
                horizontalArrangement = Arrangement.spacedBy(Hearth.Spacing.M),
                verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.L),
                modifier = Modifier.fillMaxSize(),
            ) {
                val headed = current.sections.any { it.series != null }
                current.sections.forEachIndexed { index, section ->
                    if (headed) {
                        item(key = "section-header-$index", span = { GridItemSpan(maxLineSpan) }, contentType = "section-header") {
                            SectionHeader(
                                section,
                                first = index == 0,
                                onOpenSeries = section.series?.let { series -> { nestedSeries = series } },
                            )
                        }
                    }
                    items(section.groups, key = { it.key }) { group ->
                        TitleGroupCell(
                            group,
                            showPosition = active.kind == BookFilterKind.SERIES || section.series != null,
                            onOpen = { onOpenBook(group.primary) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SectionHeader(section: TitleSection, first: Boolean, onOpenSeries: (() -> Unit)?) {
    val palette = Hearth.palette
    val count = section.groups.size
    Row(
        Modifier
            .fillMaxWidth()
            .padding(top = if (first) 0.dp else Hearth.Spacing.M)
            .then(
                if (onOpenSeries != null) {
                    Modifier
                        .heightIn(min = 48.dp)
                        .clickable(role = Role.Button, onClickLabel = "Show series", onClick = onOpenSeries)
                } else {
                    Modifier
                },
            )
            .semantics(mergeDescendants = true) { heading() },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                section.series ?: "Standalone",
                style = hearthDisplay(18.sp, FontWeight.SemiBold),
                color = palette.text,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Text(if (count == 1) "1 title" else "$count titles", style = HearthText.Caption, color = palette.textTertiary)
        }
        if (onOpenSeries != null) {
            Icon(
                Icons.AutoMirrored.Outlined.KeyboardArrowRight,
                contentDescription = null,
                tint = palette.textTertiary,
                modifier = Modifier.size(24.dp),
            )
        }
    }
}

@Composable
internal fun RelatedBooksStatus(loading: Boolean, failed: Boolean, onRetry: () -> Unit, modifier: Modifier = Modifier) {
    if (!loading && !failed) return
    val palette = Hearth.palette
    Row(
        modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            if (loading) "Checking your servers for more books…" else "Some servers couldn't be reached. Showing the books that loaded.",
            style = HearthText.Caption,
            color = if (loading) palette.textSecondary else palette.statusError,
            modifier = Modifier.weight(1f),
        )
        if (!loading) {
            TextButton(
                onClick = onRetry,
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .padding(start = Hearth.Spacing.S)
                    .semantics { contentDescription = "Retry loading books from your servers" },
            ) {
                Text("Retry", style = HearthText.Label, color = palette.ember)
            }
        }
    }
}

@Composable
private fun ActiveFilterChip(filter: BookFilter, count: Int?, onClear: () -> Unit) {
    val palette = Hearth.palette
    val eink = Hearth.eink
    val shape = if (eink.sharpCorners) RoundedCornerShape(4.dp) else RoundedCornerShape(50)
    Row(
        Modifier.fillMaxWidth().padding(horizontal = Hearth.Spacing.XL),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Hearth.Spacing.S),
    ) {
        Row(
            Modifier
                .clip(shape)
                .background(if (eink.active) palette.bg else palette.ember)
                .then(if (eink.active) Modifier.border(2.dp, palette.ember, shape) else Modifier)
                .clickable(role = Role.Button, onClickLabel = "Clear filter", onClick = onClear)
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                "${filter.kind.label}: ${filter.value}  ✕",
                style = HearthText.Caption.copy(fontWeight = FontWeight.Medium),
                color = if (eink.active) palette.ember else palette.readableOnEmber,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        count?.let {
            Text(if (it == 1) "1 title" else "$it titles", style = HearthText.Caption, color = palette.textSecondary)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TitleGroupCell(group: TitleGroup, showPosition: Boolean, onOpen: () -> Unit) {
    val palette = Hearth.palette
    val book = group.primary
    val formats = group.formats
    Column(
        Modifier
            .fillMaxWidth()
            .clickable(role = Role.Button, onClickLabel = "Open book", onClick = onOpen)
            .semantics(mergeDescendants = true) {
                contentDescription = listOfNotNull(
                    group.seriesPosition?.takeIf { showPosition }?.let { "Book ${seriesPositionLabel(it)}" },
                    book.title,
                    book.author,
                    formats.joinToString(", ") { it.label }.takeIf { it.isNotEmpty() },
                ).joinToString(", ")
            },
        verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.XS),
    ) {
        CoverTile(
            model = book.coverUrl,
            mediaType = book.mediaType,
            progress = group.editions.maxOf { HearthFormat.progress(it) },
            isFinished = group.editions.any { it.isFinished },
            title = book.title,
            author = book.author,
            modifier = Modifier.fillMaxWidth(),
        )
        if (showPosition) {
            group.seriesPosition?.let {
                Text("#${seriesPositionLabel(it)}", style = hearthUI(11.sp, FontWeight.SemiBold), color = palette.textSecondary, maxLines = 1)
            }
        }
        Text(book.title, style = HearthText.Caption, color = palette.text, maxLines = 2, overflow = TextOverflow.Ellipsis)
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(Hearth.Spacing.XS),
            verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.XS),
        ) {
            formats.forEach { FormatBadge(it) }
        }
    }
}

@Composable
internal fun FormatBadge(format: EditionFormat) {
    val palette = Hearth.palette
    val eink = Hearth.eink
    val shape = RoundedCornerShape(if (eink.sharpCorners) 2.dp else 6.dp)
    Text(
        format.label,
        style = hearthUI(10.sp, FontWeight.SemiBold),
        color = palette.textSecondary,
        maxLines = 1,
        modifier = Modifier
            .clip(shape)
            .border(1.dp, if (eink.active) palette.text else palette.hairline, shape)
            .padding(horizontal = 6.dp, vertical = 2.dp),
    )
}

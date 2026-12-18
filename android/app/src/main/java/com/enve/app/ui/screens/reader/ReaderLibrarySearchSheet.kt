package com.enve.app.ui.screens.reader

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.enve.app.data.reader.search.EbookSavedPlace
import com.enve.app.data.reader.search.EbookSearchPositionRelation
import com.enve.app.data.reader.search.LibrarySearchGroupPresentation
import com.enve.app.data.reader.search.LibrarySearchMatch
import com.enve.app.data.reader.search.LibrarySearchPresentation
import com.enve.app.data.reader.search.PersonalMatch
import com.enve.app.data.reader.search.PersonalMatchKind
import com.enve.app.data.reader.search.PersonalSearchGroup
import com.enve.app.data.reader.search.buildLibrarySearchPresentation
import com.enve.app.data.reader.search.hiddenLibraryMatchesSummary
import com.enve.app.viewmodel.LIBRARY_SEARCH_MATCHES_PER_BOOK
import com.enve.app.viewmodel.ReaderLibrarySearchState
import com.enve.app.viewmodel.ReaderViewModel
import com.enve.core.data.model.Book
import com.enve.hearth.design.Hearth
import com.enve.hearth.design.HearthChip
import com.enve.hearth.design.HearthText
import com.enve.hearth.design.Overline
import com.enve.hearth.design.hearthDisplay
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.distinctUntilChanged
import org.json.JSONObject
import org.readium.r2.shared.publication.Locator

private val WHITESPACE = Regex("\\s+")

private val PersonalMatchKind.label: String get() = when (this) {
    PersonalMatchKind.TITLE -> "Title"
    PersonalMatchKind.NOTE -> "Note"
    PersonalMatchKind.HIGHLIGHT -> "Highlight"
    PersonalMatchKind.SAVED_WORD -> "Saved word"
}

private fun Book.searchKey() = "${source}|${connectionId}|${id}"

private val EbookSearchPositionRelation.label: String get() = when (this) {
    EbookSearchPositionRelation.BEFORE_OR_AT -> "Before your place"
    EbookSearchPositionRelation.AHEAD -> "Ahead"
    EbookSearchPositionRelation.UNKNOWN -> "Position unknown"
}

private val EbookSearchPositionRelation.openActionLabel: String get() = when (this) {
    EbookSearchPositionRelation.BEFORE_OR_AT -> "Open this match before your place"
    EbookSearchPositionRelation.AHEAD -> "Open this match ahead of your place"
    EbookSearchPositionRelation.UNKNOWN -> "Open this match"
}

private fun savedPlaceDetail(place: EbookSavedPlace?): String? {
    if (place == null) return null
    val section = place.sectionTitle?.trim()?.takeIf { it.isNotEmpty() }
    val percent = place.totalProgression
        ?.takeIf { it.isFinite() && it in 0.0..1.0 }
        ?.let { "${(it * 100.0).roundToInt()}%" }
    return listOfNotNull(section, percent).joinToString(" · ").takeIf { it.isNotEmpty() }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ReaderLibrarySearchSheet(
    vm: ReaderViewModel,
    onOpenMatch: (Book, Locator) -> Unit,
    onSearchBook: (Book, String) -> Unit,
) {
    val state by vm.librarySearchState.collectAsStateWithLifecycle()
    if (!state.showSheet) return
    val palette = Hearth.palette
    val keyboard = LocalSoftwareKeyboardController.current
    val shape = RoundedCornerShape(if (Hearth.eink.sharpCorners) 0.dp else Hearth.Radius.Inner)
    val listState = rememberLazyListState(
        initialFirstVisibleItemIndex = state.scrollIndex,
        initialFirstVisibleItemScrollOffset = state.scrollOffset,
    )
    val handledReset = remember { mutableLongStateOf(state.scrollResetGeneration) }
    LaunchedEffect(state.scrollResetGeneration) {
        if (state.scrollResetGeneration != handledReset.longValue) {
            handledReset.longValue = state.scrollResetGeneration
            listState.scrollToItem(0, 0)
        }
    }
    LaunchedEffect(listState) {
        snapshotFlow { listState.firstVisibleItemIndex to listState.firstVisibleItemScrollOffset }
            .distinctUntilChanged()
            .collect { (index, offset) -> vm.rememberLibrarySearchScroll(index, offset) }
    }
    val saveScroll = {
        vm.rememberLibrarySearchScroll(listState.firstVisibleItemIndex, listState.firstVisibleItemScrollOffset)
    }
    val closeSheet = {
        saveScroll()
        vm.closeLibrarySearch()
    }
    val search = {
        if (!state.personalSearched) vm.runLibrarySearch()
        keyboard?.hide()
    }
    val openLocator: (Book, Locator, String) -> Unit = { book, locator, hitKey ->
        saveScroll()
        vm.rememberLibrarySearchHit(hitKey, book)
        vm.closeLibrarySearch()
        if (vm.isCurrentBook(book)) vm.seekToPassage(locator) else onOpenMatch(book, locator)
    }
    val presentation = remember(state.groups, state.hideUnread) {
        buildLibrarySearchPresentation(state.groups, state.hideUnread, LIBRARY_SEARCH_MATCHES_PER_BOOK)
    }
    ModalBottomSheet(
        onDismissRequest = closeSheet,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        shape = if (Hearth.eink.sharpCorners) RectangleShape else BottomSheetDefaults.ExpandedShape,
        containerColor = palette.bgElevated,
    ) {
        Column(
            Modifier.fillMaxWidth().imePadding().padding(horizontal = Hearth.Spacing.XL).padding(bottom = Hearth.Spacing.XXL),
            verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.M),
        ) {
            Row(Modifier.fillMaxWidth()) {
                Overline("Search your library", modifier = Modifier.weight(1f).padding(top = Hearth.Spacing.M))
                IconButton(onClick = { if (state.searching) vm.cancelLibrarySearch() else search() }) {
                    Icon(
                        if (state.searching) Icons.Outlined.Close else Icons.Outlined.Search,
                        contentDescription = if (state.searching) "Stop searching" else "Search your library",
                        tint = palette.ember,
                    )
                }
                IconButton(onClick = closeSheet) {
                    Icon(Icons.Outlined.Close, contentDescription = "Close", tint = palette.textSecondary)
                }
            }
            Box(Modifier.fillMaxWidth().background(palette.bg, shape).border(1.dp, palette.hairline, shape).padding(Hearth.Spacing.M)) {
                if (state.query.isEmpty()) {
                    Text("Titles, notes, highlights, saved words…", style = hearthDisplay(16.sp, FontWeight.Normal), color = palette.textTertiary)
                }
                BasicTextField(
                    value = state.query,
                    onValueChange = vm::updateLibrarySearchQuery,
                    singleLine = true,
                    textStyle = hearthDisplay(16.sp, FontWeight.Normal).copy(color = palette.text),
                    cursorBrush = SolidColor(palette.ember),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { search() }),
                    modifier = Modifier.fillMaxWidth().semantics { contentDescription = "Words to find in your library" },
                )
            }
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(Hearth.Spacing.S),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                HearthChip(
                    "Hide unread",
                    selected = state.hideUnread,
                    onClick = { vm.updateLibrarySearchHideUnread(!state.hideUnread) },
                )
                if (state.hideUnread) {
                    Text(
                        "Hides ahead & unknown-position snippets",
                        style = HearthText.Caption,
                        color = palette.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Text(
                personalSearchStatus(state),
                style = HearthText.Caption,
                color = palette.textSecondary,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            )
            state.error?.let { Text(it, style = HearthText.Caption, color = palette.statusError) }
            LazyColumn(
                state = listState,
                modifier = Modifier.heightIn(max = 480.dp).weight(1f, fill = false),
            ) {
                items(state.personal, key = { "personal|${it.book.searchKey()}" }) { group ->
                    PersonalSearchBookGroup(
                        group = group,
                        current = vm.isCurrentBook(group.book),
                        openedHitKey = state.openedHitKey,
                        onOpen = { match, hitKey ->
                            val locator = match.locatorJson?.let { json -> runCatching { Locator.fromJSON(JSONObject(json)) }.getOrNull() }
                            when {
                                locator != null -> openLocator(group.book, locator, hitKey)
                                vm.isCurrentBook(group.book) -> {
                                    saveScroll()
                                    vm.rememberLibrarySearchHit(hitKey, group.book)
                                    vm.closeLibrarySearch()
                                }
                                else -> {
                                    saveScroll()
                                    vm.rememberLibrarySearchHit(hitKey, group.book)
                                    vm.closeLibrarySearch()
                                    onSearchBook(group.book, state.query.trim())
                                }
                            }
                        },
                    )
                }
                if (state.personalSearched) {
                    item(key = "full-text") {
                        FullTextScope(state, presentation, onSearch = vm::runLibrarySearch)
                    }
                }
                items(presentation.groups, key = { "text|${it.group.book.searchKey()}" }) { presented ->
                    LibrarySearchBookGroup(
                        presented = presented,
                        current = vm.isCurrentBook(presented.group.book),
                        openedHitKey = state.openedHitKey,
                        onOpen = { match, hitKey -> openLocator(presented.group.book, match.locator, hitKey) },
                        onMore = {
                            saveScroll()
                            vm.closeLibrarySearch()
                            onSearchBook(presented.group.book, state.query.trim())
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun PersonalSearchBookGroup(
    group: PersonalSearchGroup,
    current: Boolean,
    openedHitKey: String?,
    onOpen: (PersonalMatch, String) -> Unit,
) {
    val palette = Hearth.palette
    val shape = RoundedCornerShape(if (Hearth.eink.sharpCorners) 0.dp else Hearth.Radius.Inner)
    val accent = if (Hearth.eink.monochrome) palette.text else palette.ember
    Column(Modifier.fillMaxWidth().padding(vertical = Hearth.Spacing.M), verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.XS)) {
        BookGroupHeading(group.book, current, placeDetail = null)
        group.matches.forEachIndexed { index, match ->
            val hitKey = "personal|${group.book.searchKey()}|${match.kind.name}|$index"
            val opened = hitKey == openedHitKey
            Column(
                Modifier.fillMaxWidth().heightIn(min = 48.dp)
                    .then(
                        if (opened) {
                            Modifier.background(palette.bg, shape).border(1.dp, accent, shape).padding(horizontal = Hearth.Spacing.S)
                        } else {
                            Modifier
                        },
                    )
                    .clickable(
                        role = Role.Button,
                        onClickLabel = if (match.kind == PersonalMatchKind.TITLE) "Open this book" else "Open this ${match.kind.label.lowercase()}",
                        onClick = { onOpen(match, hitKey) },
                    )
                    .padding(vertical = Hearth.Spacing.S),
            ) {
                Overline(listOfNotNull("Last opened".takeIf { opened }, match.kind.label).joinToString(" · "))
                Text(match.text, style = HearthText.Body, color = palette.text, maxLines = 3, overflow = TextOverflow.Ellipsis)
                match.context?.let {
                    Text(it, style = HearthText.Caption, color = palette.textSecondary, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        if (group.hiddenMatches > 0) {
            Text(
                if (group.hiddenMatches == 1) "1 more match in this book" else "${group.hiddenMatches} more matches in this book",
                style = HearthText.Caption,
                color = palette.textTertiary,
            )
        }
    }
}

@Composable
private fun FullTextScope(
    state: ReaderLibrarySearchState,
    presentation: LibrarySearchPresentation,
    onSearch: () -> Unit,
) {
    val palette = Hearth.palette
    val coverage = state.fullTextCoverage
    Column(Modifier.fillMaxWidth().padding(vertical = Hearth.Spacing.M), verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.S)) {
        Text("Inside downloaded books", style = hearthDisplay(18.sp), color = palette.text, modifier = Modifier.semantics { heading() })
        Text(
            fullTextStatus(state, presentation),
            style = HearthText.Caption,
            color = palette.textSecondary,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        )
        val done = state.fullTextRequested && state.finished
        if (!state.searching && !done && coverage != 0) {
            HearthChip(
                when (coverage) {
                    null -> "Search inside downloaded books"
                    1 -> "Search inside 1 downloaded book"
                    else -> "Search inside $coverage downloaded books"
                },
                selected = false,
                onClick = onSearch,
            )
        }
    }
}

@Composable
private fun BookGroupHeading(book: Book, current: Boolean, placeDetail: String?) {
    val palette = Hearth.palette
    Text(
        book.title,
        style = hearthDisplay(18.sp),
        color = palette.text,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier.semantics { heading() },
    )
    val byline = listOfNotNull(
        book.author?.takeIf(String::isNotBlank),
        "This book".takeIf { current },
        placeDetail?.let { "Your place · $it" },
    ).joinToString(" · ")
    if (byline.isNotEmpty()) Text(byline, style = HearthText.Caption, color = palette.textSecondary)
}

@Composable
private fun SavedPlaceDivider(detail: String?) {
    val palette = Hearth.palette
    val label = if (detail != null) "Your place · $detail" else "Your place"
    Row(
        Modifier.fillMaxWidth().padding(vertical = Hearth.Spacing.XS),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Hearth.Spacing.S),
    ) {
        Box(Modifier.weight(1f).height(1.dp).background(palette.hairline))
        Overline(label)
        Box(Modifier.weight(1f).height(1.dp).background(palette.hairline))
    }
}

@Composable
private fun LibrarySearchBookGroup(
    presented: LibrarySearchGroupPresentation,
    current: Boolean,
    openedHitKey: String?,
    onOpen: (LibrarySearchMatch, String) -> Unit,
    onMore: () -> Unit,
) {
    val group = presented.group
    val placeDetail = savedPlaceDetail(group.savedPlace)
    Column(Modifier.fillMaxWidth().padding(vertical = Hearth.Spacing.M), verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.XS)) {
        BookGroupHeading(group.book, current, placeDetail)
        var shownBefore = false
        var shownDivider = false
        presented.visibleMatches.forEach { match ->
            if (match.relation == EbookSearchPositionRelation.BEFORE_OR_AT) {
                shownBefore = true
            } else if (match.relation == EbookSearchPositionRelation.AHEAD && shownBefore && !shownDivider) {
                SavedPlaceDivider(placeDetail)
                shownDivider = true
            }
            val hitKey = "text|${group.book.searchKey()}|${match.key}"
            LibrarySearchMatchRow(
                match = match,
                opened = hitKey == openedHitKey,
                onOpen = { onOpen(match, hitKey) },
            )
        }
        if (presented.hasMore) HearthChip("More matches in this book", selected = false, onClick = onMore)
    }
}

@Composable
private fun LibrarySearchMatchRow(match: LibrarySearchMatch, opened: Boolean, onOpen: () -> Unit) {
    val palette = Hearth.palette
    val shape = RoundedCornerShape(if (Hearth.eink.sharpCorners) 0.dp else Hearth.Radius.Inner)
    val accent = if (Hearth.eink.monochrome) palette.text else palette.ember
    val locator = match.locator
    val text = locator.text
    val snippet = buildAnnotatedString {
        append(text.before.orEmpty().replace(WHITESPACE, " ").takeLast(70))
        withStyle(SpanStyle(color = accent, fontWeight = FontWeight.SemiBold)) {
            append(text.highlight.orEmpty().replace(WHITESPACE, " "))
        }
        append(text.after.orEmpty().replace(WHITESPACE, " ").take(90))
    }
    val position = locator.locations.totalProgression?.let { "${(it * 100).roundToInt()}%" }
    val overline = listOfNotNull(
        "Last opened".takeIf { opened },
        match.relation.label,
        locator.title?.takeIf(String::isNotBlank),
        position,
    ).joinToString(" · ")
    Column(
        Modifier.fillMaxWidth().heightIn(min = 48.dp)
            .then(
                if (opened) {
                    Modifier.background(palette.bg, shape).border(1.dp, accent, shape).padding(horizontal = Hearth.Spacing.S)
                } else {
                    Modifier
                },
            )
            .clickable(role = Role.Button, onClickLabel = match.relation.openActionLabel, onClick = onOpen)
            .padding(vertical = Hearth.Spacing.S),
    ) {
        Overline(overline)
        Text(snippet, style = HearthText.Body, color = palette.text, maxLines = 3, overflow = TextOverflow.Ellipsis)
    }
}

private fun personalSearchStatus(state: ReaderLibrarySearchState): String {
    val matches = state.personal.sumOf { it.matches.size + it.hiddenMatches }
    val books = state.personal.size
    return when {
        state.searching && !state.personalSearched -> "Searching your library…"
        !state.personalSearched -> "Finds titles, notes, highlights and saved words on this device. Works offline."
        books == 0 -> "No titles, notes, highlights or saved words match “${state.query.trim()}”."
        else -> "$matches ${if (matches == 1) "match" else "matches"} in $books ${if (books == 1) "book" else "books"}."
    }
}

private fun fullTextStatus(state: ReaderLibrarySearchState, presentation: LibrarySearchPresentation): String {
    val matches = presentation.visibleMatchCount
    val books = presentation.groups.size
    val skipped = if (state.unreadableBooks > 0) " ${state.unreadableBooks} couldn't be searched." else ""
    val hidden = hiddenLibraryMatchesSummary(presentation)?.let { " $it" }.orEmpty()
    val coverage = state.fullTextCoverage
    return when {
        state.searching && state.totalBooks > 0 -> "Searching ${state.searchedBooks} of ${state.totalBooks} downloaded books…"
        state.searching -> "Searching downloaded books…"
        coverage == 0 -> "No downloaded EPUBs to search. Download a book to search its text offline."
        !state.fullTextRequested || !state.finished -> when (coverage) {
            null -> "Optional. Searches the full text of EPUBs downloaded to this device."
            1 -> "Optional. Covers the 1 EPUB downloaded to this device."
            else -> "Optional. Covers the $coverage EPUBs downloaded to this device."
        }
        books == 0 && presentation.hiddenMatchCount > 0 ->
            "No read matches in ${state.totalBooks} downloaded ${if (state.totalBooks == 1) "book" else "books"}.$hidden$skipped"
        books == 0 -> "No text matches in ${state.totalBooks} downloaded ${if (state.totalBooks == 1) "book" else "books"}.$skipped"
        else -> "$matches ${if (matches == 1) "match" else "matches"} in $books of ${state.totalBooks} downloaded books.$hidden$skipped"
    }
}

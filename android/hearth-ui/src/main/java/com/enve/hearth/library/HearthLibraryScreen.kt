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
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ViewList
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.BorderColor
import androidx.compose.material.icons.outlined.Dns
import androidx.compose.material.icons.outlined.FilterList
import androidx.compose.material.icons.outlined.Inbox
import androidx.compose.material.icons.outlined.UploadFile
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.GridView
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.People
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.QrCodeScanner
import com.enve.hearth.listeningposition.ListeningPositionScanScreen
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MenuDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.enve.hearth.shell.LocalEinkPageTurnRefresh
import com.enve.hearth.shell.LocalHearthPageKeys
import com.enve.hearth.shell.profileViewModel
import kotlinx.coroutines.launch
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.enve.core.data.model.AppMediaType
import com.enve.core.data.model.Book
import com.enve.core.data.model.BookSource
import com.enve.core.data.model.BrowseGroup
import com.enve.engine.library.LibraryConnectionOption
import com.enve.engine.library.SavedBookList
import com.enve.hearth.bookorbit.BookOrbitTool
import com.enve.hearth.collections.CollectionsScreen
import com.enve.hearth.design.Hearth
import com.enve.hearth.design.HearthText
import com.enve.hearth.design.LocalMantelInset
import com.enve.hearth.design.Overline
import com.enve.hearth.design.ScreenHeader
import com.enve.hearth.design.hearthDisplay
import com.enve.hearth.hasPlayableAudio
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun HearthLibraryScreen(
    covered: Boolean,
    onSelectBook: (Book) -> Unit,
    onPlayBook: (Book) -> Unit = {},
    onListenBook: (Book) -> Unit = onPlayBook,
    onPlaybackStarted: () -> Unit = {},
    onAddSource: () -> Unit = {},
    onOpenSettings: () -> Unit = {},
    onOpenClubs: (() -> Unit)? = null,
    onOpenBookOrbitTool: (BookOrbitTool) -> Unit = {},
    listVisible: Boolean = !covered,
) {
    var showPositionScanner by rememberSaveable { mutableStateOf(false) }
    if (showPositionScanner) {
        ListeningPositionScanScreen { showPositionScanner = false }
        return
    }
    var showPersonalCollections by rememberSaveable { mutableStateOf(false) }
    if (showPersonalCollections) {
        CollectionsScreen(onBack = { showPersonalCollections = false }, onOpenBook = onSelectBook)
        return
    }
    val vm: HearthLibraryViewModel = profileViewModel()
    val facet by vm.facet.collectAsStateWithLifecycle()
    val query by vm.query.collectAsStateWithLifecycle()
    val status by vm.effectiveStatus.collectAsStateWithLifecycle()
    val advancedFilters by vm.advancedFilters.collectAsStateWithLifecycle()
    val mediaFilter by vm.effectiveMedia.collectAsStateWithLifecycle()
    val readingEnabled by vm.readingEnabled.collectAsStateWithLifecycle()
    val comicBrowse by vm.comicBrowse.collectAsStateWithLifecycle()
    val comicSeries by vm.comicSeries.collectAsStateWithLifecycle()
    val comicView by vm.comicSeriesView.collectAsStateWithLifecycle()
    val play: (Book) -> Unit = { book ->
        if (!readingEnabled && book.mediaType == AppMediaType.EBOOK) onListenBook(book) else onPlayBook(book)
    }
    val librarySelection by vm.librarySelection.collectAsStateWithLifecycle()
    var showFilterSort by remember { mutableStateOf(false) }
    val books by vm.books.collectAsStateWithLifecycle()
    val savedBooks by vm.savedBooks.collectAsStateWithLifecycle()
    var savedList by remember { mutableStateOf<SavedBookList?>(null) }
    val series by vm.series.collectAsStateWithLifecycle()
    val authors by vm.authors.collectAsStateWithLifecycle()
    val narrators by vm.narrators.collectAsStateWithLifecycle()
    val shelves by vm.shelves.collectAsStateWithLifecycle()
    val shelvesLoading by vm.shelvesLoading.collectAsStateWithLifecycle()
    val bookOrbitCollectionConnections by vm.bookOrbitCollectionConnections.collectAsStateWithLifecycle()
    val hasGrimmoryConnection by vm.hasGrimmoryConnection.collectAsStateWithLifecycle()
    val drill by vm.drill.collectAsStateWithLifecycle()
    val total by vm.totalCount.collectAsStateWithLifecycle()
    val refreshing by vm.isRefreshing.collectAsStateWithLifecycle()
    val refreshError by vm.refreshError.collectAsStateWithLifecycle()
    val importIssues by vm.importIssues.collectAsStateWithLifecycle()
    var dismissedRefreshError by rememberSaveable { mutableStateOf<Int?>(null) }
    val refreshFailureKey = refreshError?.hashCode()
    val showRefreshNotice = importIssues.isNotEmpty() || (refreshFailureKey != null && refreshFailureKey != dismissedRefreshError)
    LaunchedEffect(refreshing) {
        if (refreshing) dismissedRefreshError = null
    }
    val columns by vm.displayColumns.collectAsStateWithLifecycle()
    val cardStyle by vm.cardStyle.collectAsStateWithLifecycle()
    val selectionMode by vm.selectionMode.collectAsStateWithLifecycle()
    val selection by vm.selection.collectAsStateWithLifecycle()
    val batchCollectionPicker by vm.batchCollectionPicker.collectAsStateWithLifecycle()
    var searchExpanded by remember { mutableStateOf(false) }
    var collectionEditor by remember { mutableStateOf<BrowseGroup?>(null) }
    var creatingCollection by remember { mutableStateOf(false) }
    var pendingBookRemoval by remember { mutableStateOf<Book?>(null) }
    var pendingBulkAction by remember { mutableStateOf<BulkAction?>(null) }
    var batchCollectionCreateConnection by remember { mutableStateOf<LibraryConnectionOption?>(null) }
    var moreMenuOpen by remember { mutableStateOf(false) }
    var addMenuOpen by remember { mutableStateOf(false) }
    val connectedSources by vm.sources.collectAsStateWithLifecycle()
    val bookOrbitConnected = BookSource.BOOKORBIT in connectedSources
    val palette = Hearth.palette
    val comicSeriesListState = rememberLazyGridState()
    val comicMode = mediaFilter == MediaFilter.COMICS && facet != LibraryFacet.SHELVES && savedList == null
    val openComic = comicView?.takeIf { comicMode && drill == null }
    val keyboard = LocalSoftwareKeyboardController.current
    val closeSearch = {
        keyboard?.hide()
        searchExpanded = false
        vm.setQuery("")
    }
    BackHandler(enabled = !covered && (drill != null || savedList != null || selectionMode || searchExpanded || openComic != null)) {
        when {
            searchExpanded -> closeSearch()
            selectionMode -> vm.endSelection()
            savedList != null -> savedList = null
            drill != null -> vm.clearDrill()
            else -> vm.closeComicSeries()
        }
    }
    LaunchedEffect(covered) { if (covered) keyboard?.hide() }
    val catalogStatus by vm.catalogStatus.collectAsStateWithLifecycle()
    val nameDirectory by vm.nameDirectory.collectAsStateWithLifecycle()
    val directory = nameDirectory?.takeIf { savedList == null && drill == null }
    val filteredSeries by vm.filteredSeries.collectAsStateWithLifecycle()
    val einkPager = remember { EinkListPager() }.takeIf { Hearth.eink.active }
    val pageTarget = einkPager?.target
    val pageScope = rememberCoroutineScope()
    val pageTurnRefresh = LocalEinkPageTurnRefresh.current
    val turnPage: (Boolean) -> Unit = { forward ->
        if (pageTarget != null) {
            pageScope.launch {
                pageTarget.page(forward)
                pageTurnRefresh()
            }
        }
    }
    val pageKeys = LocalHearthPageKeys.current
    DisposableEffect(pageKeys, pageTarget, listVisible, searchExpanded) {
        val detach = if (pageKeys != null && pageTarget != null && listVisible && !searchExpanded) pageKeys.attach(turnPage) else null
        onDispose { detach?.invoke() }
    }

    val activeFilterCount = remember(status, mediaFilter, advancedFilters) {
        libraryActiveFilterCount(status, mediaFilter, advancedFilters)
    }
    val showsBookGrid = if (comicMode) openComic == null && comicBrowse.facet == LibraryFacet.BOOKS else facet == LibraryFacet.BOOKS
    val selectableBooks = savedList?.let { savedBooks[it].orEmpty() }
        ?: drill?.books
        ?: if (showsBookGrid) books else emptyList()
    val resultCount = if (drill != null) {
        null
    } else {
        savedList?.let { savedBooks[it].orEmpty().size } ?: books.size.takeIf { showsBookGrid }
    }
    var headerOffsetPx by remember { mutableFloatStateOf(0f) }
    var headerHeightPx by remember { mutableFloatStateOf(0f) }
    val headerScroll = remember {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (available.y >= 0f) return Offset.Zero
                val target = (headerOffsetPx + available.y).coerceAtLeast(-headerHeightPx)
                val consumed = target - headerOffsetPx
                headerOffsetPx = target
                return Offset(0f, consumed)
            }

            override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                if (available.y <= 0f) return Offset.Zero
                val target = (headerOffsetPx + available.y).coerceAtMost(0f)
                val used = target - headerOffsetPx
                headerOffsetPx = target
                return Offset(0f, used)
            }
        }
    }
    CompositionLocalProvider(LocalEinkListPager provides einkPager) {
    PullToRefreshBox(
        isRefreshing = refreshing,
        onRefresh = vm::refresh,
        modifier = Modifier.fillMaxSize(),
    ) {
        Box(Modifier.fillMaxSize().background(palette.bg)) {
        Column(Modifier.fillMaxSize().statusBarsPadding().nestedScroll(headerScroll)) {
        Column(
            Modifier
                .clipToBounds()
                .layout { measurable, constraints ->
                    val placeable = measurable.measure(constraints)
                    headerHeightPx = placeable.height.toFloat()
                    val visible = (placeable.height + headerOffsetPx).roundToInt().coerceIn(0, placeable.height)
                    layout(placeable.width, visible) { placeable.placeRelative(0, headerOffsetPx.roundToInt()) }
                },
        ) {
        ScreenHeader("Library", overline = "The Reading Room") {
            if (selectionMode) {
                TextButton(onClick = vm::endSelection) {
                    Text("Done", style = HearthText.Label, color = palette.ember)
                }
            } else {
                Box {
                    IconButton(
                        onClick = { if (bookOrbitConnected) addMenuOpen = true else onAddSource() },
                        modifier = Modifier.size(48.dp).testTag("library-add"),
                    ) {
                        Icon(Icons.Outlined.Add, contentDescription = "Add a source", tint = palette.textSecondary)
                    }
                    LibraryMenu(expanded = addMenuOpen, onDismissRequest = { addMenuOpen = false }) {
                        MoreMenuItem(Icons.Outlined.Dns, "Add a source") {
                            addMenuOpen = false
                            onAddSource()
                        }
                        MoreMenuItem(
                            Icons.Outlined.UploadFile,
                            "Add books to BookOrbit",
                            tag = "library-add-bookorbit-book-drop",
                        ) {
                            addMenuOpen = false
                            onOpenBookOrbitTool(BookOrbitTool.BOOK_DROP)
                        }
                    }
                }
                Box {
                    IconButton(onClick = { moreMenuOpen = true }, modifier = Modifier.size(48.dp)) {
                        Icon(Icons.Outlined.MoreVert, contentDescription = "More library options", tint = palette.textSecondary)
                    }
                    LibraryMenu(expanded = moreMenuOpen, onDismissRequest = { moreMenuOpen = false }) {
                        if (onOpenClubs != null) {
                            MoreMenuItem(Icons.Outlined.People, "Book Clubs") {
                                moreMenuOpen = false
                                onOpenClubs()
                            }
                        }
                        MoreMenuItem(Icons.Outlined.QrCodeScanner, "Scan book position") {
                            moreMenuOpen = false
                            showPositionScanner = true
                        }
                        MoreMenuItem(Icons.Outlined.Refresh, "Refresh sources", enabled = !refreshing) {
                            moreMenuOpen = false
                            vm.refresh()
                        }
                        if (selectableBooks.isNotEmpty() && savedList == null) {
                            MoreMenuItem(Icons.Outlined.CheckCircle, "Choose books") {
                                moreMenuOpen = false
                                vm.beginSelection()
                            }
                        }
                        MoreMenuItem(
                            if (columns == 1) Icons.Outlined.GridView else Icons.AutoMirrored.Outlined.ViewList,
                            when (columns) {
                                1 -> "Show grid"
                                4 -> "Show list"
                                else -> "Increase grid columns"
                            },
                        ) {
                            moreMenuOpen = false
                            vm.cycleColumns()
                        }
                        if (bookOrbitConnected) {
                            MoreMenuItem(
                                Icons.Outlined.FilterList,
                                "BookOrbit smart scopes",
                                tag = "library-bookorbit-smart-scopes",
                            ) {
                                moreMenuOpen = false
                                onOpenBookOrbitTool(BookOrbitTool.SMART_SCOPES)
                            }
                            MoreMenuItem(
                                Icons.Outlined.Inbox,
                                "BookOrbit Book Drop",
                                tag = "library-bookorbit-book-drop",
                            ) {
                                moreMenuOpen = false
                                onOpenBookOrbitTool(BookOrbitTool.BOOK_DROP)
                            }
                            MoreMenuItem(
                                Icons.Outlined.BorderColor,
                                "BookOrbit highlights",
                                tag = "library-bookorbit-highlights",
                            ) {
                                moreMenuOpen = false
                                onOpenBookOrbitTool(BookOrbitTool.HIGHLIGHTS)
                            }
                        }
                        MoreMenuItem(Icons.Outlined.Settings, "Settings") {
                            moreMenuOpen = false
                            onOpenSettings()
                        }
                    }
                }
            }
        }
        val sources by vm.sources.collectAsStateWithLifecycle()
        val libraries by vm.libraries.collectAsStateWithLifecycle()
        val libraryConnectionLabels by vm.libraryConnectionLabels.collectAsStateWithLifecycle()
        SourceLibraryControls(
            sources = sources,
            libraries = libraries,
            libraryConnectionLabels = libraryConnectionLabels,
            sourceFilter = librarySelection.source,
            libraryFilter = librarySelection.libraryId,
            onSource = vm::setSourceFilter,
            onLibrary = vm::setLibraryFilter,
            modifier = Modifier.padding(horizontal = Hearth.Spacing.L),
        )
        if (showRefreshNotice) {
            val details = importIssues.map { issue ->
                val match = libraries.firstOrNull {
                    com.enve.core.data.provider.catalogImportScopeKey(it.connectionId, it.id) == issue.scopeKey
                }
                val label = listOfNotNull(issue.report.source.displayName, match?.name).joinToString(" · ")
                label to libraryImportIssueMessage(issue.report)
            }.ifEmpty { listOf("Library refresh" to libraryRefreshErrorMessage(refreshError.orEmpty())) }
            LibraryImportNotice(details, refreshing, onRetry = {
                dismissedRefreshError = null
                vm.refresh()
            }, onDismiss = {
                dismissedRefreshError = refreshFailureKey
                vm.dismissImportIssues(importIssues)
            })
        }
        FlowRow(
            Modifier.fillMaxWidth().padding(horizontal = Hearth.Spacing.XL),
            horizontalArrangement = Arrangement.spacedBy(Hearth.Spacing.S),
        ) {
            ShelvesMenu(
                facet = facet,
                status = status,
                savedList = savedList,
                savedCounts = savedBooks.mapValues { it.value.size },
                onStatus = { selected ->
                    savedList = null
                    vm.setFacet(LibraryFacet.BOOKS)
                    vm.setStatus(selected)
                },
                onSavedList = { list ->
                    vm.clearDrill()
                    savedList = list
                },
                onCollections = {
                    savedList = null
                    vm.setFacet(LibraryFacet.SHELVES)
                },
            )
            if (savedList == null && facet != LibraryFacet.SHELVES) {
                FilterSortButton(activeFilterCount) { showFilterSort = true }
            }
            resultCount?.let { count ->
                val more = if (savedList == null && catalogStatus.hasMore) "+" else ""
                Text(
                    if (count == 1 && more.isEmpty()) "1 book" else "$count$more books",
                    style = HearthText.Caption,
                    color = palette.textTertiary,
                    textAlign = TextAlign.End,
                    modifier = Modifier.weight(1f).align(Alignment.CenterVertically),
                )
            }
        }
        }
        if (mediaFilter == MediaFilter.COMICS) {
            ComicFacetRow(selected = comicBrowse.facet.takeIf { comicMode }) { selected ->
                savedList = null
                if (facet == LibraryFacet.SHELVES) vm.setFacet(LibraryFacet.BOOKS)
                vm.setComicFacet(selected)
            }
        } else {
            FacetRow(selected = facet.takeIf { savedList == null }) { selected -> savedList = null; vm.setFacet(selected) }
        }
        Spacer(Modifier.size(Hearth.Spacing.XS))
        if (pageTarget != null) EinkPageControls(pageTarget, turnPage)
        if (savedList == null && drill == null && facet != LibraryFacet.SHELVES) {
            NameFilterChips(advancedFilters, onRemove = vm::removeNameFilter)
            LibraryCatalogNotices(catalogStatus, onRetry = vm::retryCatalog)
        }

        val drillNow = drill
        when {
            savedList != null -> Column(Modifier.fillMaxSize()) {
                val list = savedList!!
                Row(Modifier.fillMaxWidth().padding(horizontal = Hearth.Spacing.XL, vertical = Hearth.Spacing.S)) {
                    Text("‹ Back", style = HearthText.Label, color = palette.ember, modifier = Modifier.clickable { savedList = null })
                    Spacer(Modifier.width(Hearth.Spacing.M))
                    Text(list.title, style = hearthDisplay(20.sp, FontWeight.SemiBold), color = palette.text)
                }
                val items = savedBooks[list].orEmpty()
                if (items.isEmpty()) BrowseEmptyState("Nothing saved yet", "Save a book from its details to find it here.")
                else BookGrid(items, columns, vm, selectionMode, selection, onSelectBook, play, cardStyle = cardStyle)
            }
            drillNow != null -> Column(Modifier.fillMaxSize()) {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = Hearth.Spacing.XL, vertical = Hearth.Spacing.S),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("‹ Back", style = HearthText.Label, color = palette.ember, modifier = Modifier.clickable { vm.clearDrill() })
                    Spacer(Modifier.width(Hearth.Spacing.M))
                    Text(drillNow.title, style = hearthDisplay(20.sp, FontWeight.SemiBold), color = palette.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Spacer(Modifier.weight(1f))
                    if (drillNow.kind != DrillKind.SHELF && drillNow.books.any { it.hasPlayableAudio }) {
                        TextButton(onClick = {
                            if (vm.playAllDrill()) onPlaybackStarted()
                        }) { Text("Play All", color = palette.ember) }
                    }
                    if (drillNow.shelf?.isEditable == true) {
                        Text("Edit", style = HearthText.Label, color = palette.ember, modifier = Modifier.clickable { collectionEditor = drillNow.shelf })
                    }
                }
                if (drillNow.kind == DrillKind.SERIES) {
                    SeriesDownloadRow(
                        vm,
                        remember(drillNow.title, drillNow.books) { SeriesDownloadScope(drillNow.title, drillNow.books) },
                        Modifier.padding(horizontal = Hearth.Spacing.XL),
                    )
                }
                BookGrid(
                    drillNow.books,
                    columns,
                    vm,
                    selectionMode,
                    selection,
                    onSelectBook,
                    play,
                    cardStyle = cardStyle,
                    onRemove =if (drillNow.shelf?.isEditable == true) ({ pendingBookRemoval = it }) else null,
                )
                if (drillNow.hasMore) {
                    TextButton(
                        onClick = vm::loadMoreShelf,
                        enabled = !drillNow.loadingMore,
                        modifier = Modifier.align(Alignment.CenterHorizontally),
                    ) { Text(if (drillNow.loadingMore) "Loading…" else "Load more") }
                }
            }

            showRefreshNotice && total == 0 && !catalogStatus.live && directory == null -> Box(Modifier.fillMaxSize())

            openComic != null -> ComicSeriesContent(
                view = openComic,
                columns = columns,
                onBack = vm::closeComicSeries,
                onSelectSection = vm::selectComicSection,
                onToggleVolume = vm::toggleComicVolume,
                onRead = play,
                onDetails = onSelectBook,
                seriesActions = if (openComic.isStandalone) null else ({
                    SeriesDownloadRow(
                        vm,
                        remember(openComic) { SeriesDownloadScope(openComic.name, openComic.grouping.orderedBooks) },
                    )
                }),
            )

            showsBookGrid && catalogStatus.live && catalogStatus.loading && books.isEmpty() -> BrowseLoadingState()

            showsBookGrid && catalogStatus.error != null && books.isEmpty() -> Spacer(Modifier.fillMaxSize())

            showsBookGrid -> Column(Modifier.fillMaxSize()) {
                val footer = catalogStatus.live && (catalogStatus.loading || catalogStatus.hasMore)
                filteredSeries?.let { SeriesDownloadRow(vm, it, Modifier.padding(horizontal = Hearth.Spacing.XL)) }
                Box(Modifier.weight(1f)) {
                    CompositionLocalProvider(LocalMantelInset provides if (footer) 0.dp else LocalMantelInset.current) {
                        BookGrid(
                            books, columns, vm, selectionMode, selection, onSelectBook, play,
                            cardStyle = cardStyle,
                            hasLibraryBooks = total > 0 || catalogStatus.live,
                            onAddSource = onAddSource,
                        )
                    }
                }
                if (footer) LibraryCatalogFooter(catalogStatus, onLoadMore = vm::loadMoreCatalog)
            }

            comicMode && comicSeries.isEmpty() -> BrowseEmptyState(
                "No comic series here",
                if (total > 0) "A filter or search may be hiding them." else "Comics from your servers will be grouped by series here.",
            )
            comicMode -> ComicSeriesList(comicSeries, columns, comicSeriesListState, onOpen = vm::openComicSeries, onContinue = play)

            directory != null -> NameDirectoryList(
                state = directory,
                onOpen = { name ->
                    vm.selectDirectoryName(name)
                    closeSearch()
                },
                onRetry = vm::retryNameDirectory,
                onLoadMore = vm::loadMoreNames,
            )

            facet == LibraryFacet.SERIES && series.isEmpty() -> BrowseEmptyState(
                "No series yet",
                "Books with series details from your servers will be grouped here.",
            )
            facet == LibraryFacet.SERIES -> BrowseLayout(series, columns) { vm.openSeries(it.name) }
            facet == LibraryFacet.AUTHORS && authors.isEmpty() -> BrowseEmptyState(
                "No authors yet",
                "Books with author details from your servers will be grouped here.",
            )
            facet == LibraryFacet.AUTHORS -> BrowseLayout(authors, columns) { vm.openAuthor(it.name) }
            facet == LibraryFacet.NARRATORS && narrators.isEmpty() -> BrowseEmptyState(
                "No narrators yet",
                "Audiobooks with narrator details from your servers will be grouped here.",
            )
            facet == LibraryFacet.NARRATORS -> BrowseLayout(narrators, columns) { vm.openNarrator(it.name) }
            facet == LibraryFacet.SHELVES -> Column(Modifier.fillMaxSize()) {
                Row(
                    Modifier.fillMaxWidth().clickable { showPersonalCollections = true }
                        .padding(horizontal = Hearth.Spacing.XXL, vertical = Hearth.Spacing.M),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Icons.Outlined.Folder, null, tint = palette.ember, modifier = Modifier.size(28.dp))
                    Text("Personal collections", style = HearthText.Label, color = palette.text,
                        modifier = Modifier.weight(1f).padding(start = Hearth.Spacing.M))
                    Text("Open", style = HearthText.Caption, color = palette.textSecondary)
                }
                Overline("SAVED BOOKS", modifier = Modifier.padding(horizontal = Hearth.Spacing.XXL, vertical = Hearth.Spacing.S))
                SavedBookList.entries.forEach { list ->
                    Row(
                        Modifier.fillMaxWidth().clickable { savedList = list }
                            .padding(horizontal = Hearth.Spacing.XXL, vertical = Hearth.Spacing.M),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(list.title, style = HearthText.Label, color = palette.text, modifier = Modifier.weight(1f))
                        Text("${savedBooks[list].orEmpty().size}", style = HearthText.Caption, color = palette.textSecondary)
                    }
                }
                when {
                shelvesLoading -> BrowseLoadingState()
                shelves.isEmpty() && bookOrbitCollectionConnections.isEmpty() -> if (hasGrimmoryConnection) {
                    BrowseEmptyState("No shelves found", "Create a shelf in Grimmory, then refresh.")
                } else {
                    BrowseEmptyState("No server collections found", "BookOrbit collections and Grimmory shelves will appear here.")
                }
                else -> ShelvesList(
                    groups = shelves,
                    canCreate = bookOrbitCollectionConnections.isNotEmpty(),
                    onCreate = { creatingCollection = true },
                    onOpen = vm::openShelf,
                    onEdit = { collectionEditor = it },
                    onMove = vm::moveBookOrbitCollection,
                )
                }
            }
        }
    }

    if (showFilterSort) {
        FilterSortSheet(vm = vm, onDismiss = { showFilterSort = false })
    }

    if (selectionMode) {
        BulkActionBar(
            count = selection.size,
            canDownload = (drill?.books ?: books).any { it.uniqueKey in selection && it.source != BookSource.LOCAL },
            onSelectAll = vm::selectAllVisible,
            onPlay = {
                if (vm.playSelected()) onPlaybackStarted()
            },
            onDownload = vm::bulkDownload,
            onCollections = vm::openBatchCollectionPicker,
            onQueue = vm::bulkAddToUpNext,
            onFinished = { pendingBulkAction = BulkAction.MARK_READ },
            onHide = { pendingBulkAction = BulkAction.HIDE },
            onCancel = vm::endSelection,
            modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = LocalMantelInset.current + Hearth.Spacing.M),
        )
    }

    val notice by vm.notice.collectAsStateWithLifecycle()
    notice?.let { msg ->
        LaunchedEffect(msg) {
            kotlinx.coroutines.delay(4000)
            vm.dismissNotice()
        }
        Box(
            Modifier.align(Alignment.BottomCenter).padding(bottom = LocalMantelInset.current)
                .padding(horizontal = Hearth.Spacing.XL)
                .clip(RoundedCornerShape(999.dp))
                .background(Hearth.palette.bgElevated)
                .border(1.dp, Hearth.palette.hairline, RoundedCornerShape(999.dp))
                .padding(horizontal = Hearth.Spacing.L, vertical = Hearth.Spacing.S),
        ) {
            Text(msg, style = HearthText.Caption, color = Hearth.palette.text)
        }
    }

    if (!selectionMode) {
        FloatingSearch(
            query = query,
            onQuery = vm::setQuery,
            placeholder = directory?.facet?.searchPrompt ?: "Find a story…",
            expanded = searchExpanded,
            onExpandedChange = { open ->
                if (open) {
                    searchExpanded = true
                } else {
                    closeSearch()
                }
            },
            modifier = Modifier.align(Alignment.BottomCenter),
        )
    }

    if (creatingCollection) {
        BookOrbitCollectionDialog(
            collection = null,
            connections = bookOrbitCollectionConnections,
            onDismiss = { creatingCollection = false },
            onSave = { connectionId, edit ->
                vm.createBookOrbitCollection(connectionId, edit)
                creatingCollection = false
            },
        )
    }
    if (batchCollectionPicker.isVisible) {
        BatchCollectionPickerDialog(
            state = batchCollectionPicker,
            onDismiss = vm::closeBatchCollectionPicker,
            onSelect = vm::addSelectedToBookOrbitCollection,
            onCreate = {
                batchCollectionCreateConnection = batchCollectionPicker.connection
                vm.closeBatchCollectionPicker()
            },
        )
    }
    batchCollectionCreateConnection?.let { connection ->
        BookOrbitCollectionDialog(
            collection = null,
            connections = listOf(connection),
            onDismiss = { batchCollectionCreateConnection = null },
            onSave = { connectionId, edit ->
                vm.createBookOrbitCollectionFromSelection(connectionId, edit)
                batchCollectionCreateConnection = null
            },
        )
    }
    collectionEditor?.let { collection ->
        BookOrbitCollectionDialog(
            collection = collection,
            connections = bookOrbitCollectionConnections,
            onDismiss = { collectionEditor = null },
            onSave = { _, edit ->
                vm.updateBookOrbitCollection(collection, edit)
                collectionEditor = null
            },
            onDelete = {
                vm.deleteBookOrbitCollection(collection)
                collectionEditor = null
            },
        )
    }
    pendingBookRemoval?.let { book ->
        AlertDialog(
            onDismissRequest = { pendingBookRemoval = null },
            title = { Text("Remove from collection?") },
            text = { Text("Remove \"${book.title}\" from \"${drill?.title.orEmpty()}\" on BookOrbit?") },
            confirmButton = {
                TextButton(onClick = { vm.removeBookFromShelf(book); pendingBookRemoval = null }) {
                    Text("Remove", color = palette.statusError)
                }
            },
            dismissButton = { TextButton(onClick = { pendingBookRemoval = null }) { Text("Cancel") } },
        )
    }
    pendingBulkAction?.let { action ->
        AlertDialog(
            onDismissRequest = { pendingBulkAction = null },
            title = { Text(action.title) },
            text = { Text(action.message(selection.size)) },
            confirmButton = {
                TextButton(onClick = {
                    when (action) {
                        BulkAction.MARK_READ -> vm.bulkFinished(true)
                        BulkAction.HIDE -> vm.bulkHide()
                    }
                    pendingBulkAction = null
                }) {
                    Text(action.confirmLabel, color = if (action == BulkAction.HIDE) palette.statusError else palette.ember)
                }
            },
            dismissButton = { TextButton(onClick = { pendingBulkAction = null }) { Text("Cancel") } },
        )
        }
    }
}
}
}

@Composable
private fun MoreMenuItem(
    icon: ImageVector,
    label: String,
    enabled: Boolean = true,
    tag: String? = null,
    onClick: () -> Unit,
) {
    val palette = Hearth.palette
    DropdownMenuItem(
        text = { Text(label, style = HearthText.Label) },
        onClick = onClick,
        modifier = if (tag == null) Modifier else Modifier.testTag(tag),
        leadingIcon = { Icon(icon, contentDescription = null) },
        enabled = enabled,
        colors = MenuDefaults.itemColors(
            textColor = palette.text,
            leadingIconColor = palette.textSecondary,
            disabledTextColor = palette.textTertiary,
            disabledLeadingIconColor = palette.textTertiary,
        ),
    )
}

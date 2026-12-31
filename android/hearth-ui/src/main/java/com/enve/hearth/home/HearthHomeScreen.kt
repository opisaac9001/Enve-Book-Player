package com.enve.hearth.home

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.MenuBook
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.LibraryBooks
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.ArrowCircleDown
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.AutoStories
import androidx.compose.material.icons.outlined.ChevronRight
import androidx.compose.material.icons.outlined.Explore
import androidx.compose.material.icons.outlined.LocalFireDepartment
import androidx.compose.material.icons.outlined.Podcasts
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.AccountCircle
import androidx.compose.material.icons.outlined.Weekend
import androidx.compose.material.icons.outlined.WifiOff
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import com.enve.hearth.R
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.enve.hearth.shell.profileViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.enve.core.data.model.AppMediaType
import com.enve.core.data.model.Book
import com.enve.core.data.model.ReaderAnnotation
import com.enve.engine.clubs.LibraryClubAccount
import com.enve.engine.clubs.LibraryClubsFacade
import com.enve.hearth.clubs.ClubThreadTarget
import com.enve.hearth.clubs.LibraryClubShelf
import com.enve.hearth.clubs.rememberClubReads
import com.enve.engine.library.KavitaWantToReadSeries
import com.enve.engine.library.LibrarySyncOutcome
import com.enve.engine.prefs.HearthHomeSection
import com.enve.engine.room.RoomLighting
import com.enve.engine.room.RoomObject
import com.enve.engine.room.RoomRow
import com.enve.hearth.design.CoverTile
import com.enve.hearth.design.coverAspectRatio
import com.enve.hearth.design.EmberButton
import com.enve.hearth.design.Hearth
import com.enve.hearth.design.HearthFormat
import com.enve.hearth.shell.LocalStoryCompanion
import com.enve.hearth.shell.StoryRequest
import com.enve.hearth.shell.needsStoryReminder
import com.enve.hearth.design.HearthText
import com.enve.hearth.design.LocalMantelInset
import com.enve.hearth.design.Overline
import com.enve.hearth.design.QuietButton
import com.enve.hearth.design.ScreenHeader
import com.enve.hearth.design.ShelfLedge
import com.enve.hearth.design.ShelfHeader
import com.enve.hearth.design.hearthDisplay
import com.enve.hearth.design.hearthUI
import com.enve.hearth.design.rememberAmbientTint
import com.enve.hearth.MarkUnreadDialog
import com.enve.hearth.detail.detailListenTarget
import com.enve.hearth.library.SourceAction
import com.enve.hearth.library.SourceAttention
import com.enve.hearth.library.homeSyncStatus
import com.enve.hearth.needsUnreadConfirmation
import kotlin.math.abs

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HearthHomeScreen(
    isPlaying: Boolean,
    onSelectBook: (Book) -> Unit,
    onPlayBook: (Book) -> Unit,
    onListenBook: (Book) -> Unit,
    onReadBook: (Book) -> Unit,
    onOpenSettings: () -> Unit,
    onAddSource: () -> Unit,
    onOpenPodcasts: () -> Unit,
    onOpenHardcover: () -> Unit,
    onOpenDownloads: () -> Unit,
    onOpenSource: (String?) -> Unit,
    onOpenProfiles: (() -> Unit)? = null,
    profileName: String? = null,
    onImportFile: (() -> Unit)? = null,
    onTrySampleBook: (() -> Unit)? = null,
    clubLibrary: LibraryClubsFacade? = null,
    clubAccounts: List<LibraryClubAccount> = emptyList(),
    onOpenClub: (ClubThreadTarget?) -> Unit = {},
    storyUpdates: (@Composable () -> Unit)? = null,
    onOpenAppearance: () -> Unit = {},
    onOpenJournal: () -> Unit = {},
    onOpenAnnotation: (Book, ReaderAnnotation) -> Unit = { book, _ -> onSelectBook(book) },
) {
    val vm: HearthHomeViewModel = profileViewModel()
    val roomVm: HearthRoomViewModel = profileViewModel()
    val roomSettings by roomVm.settings.collectAsStateWithLifecycle()
    val roomDraft by roomVm.draft.collectAsStateWithLifecycle()
    var roomObject by rememberSaveable { mutableStateOf<RoomObject?>(null) }
    val continueBooks by vm.continueBooks.collectAsStateWithLifecycle()
    val lastOpenedBook by vm.lastOpenedBook.collectAsStateWithLifecycle()
    val editionLinks by vm.editionLinks.collectAsStateWithLifecycle()
    val recent by vm.recentlyAdded.collectAsStateWithLifecycle()
    val downloaded by vm.downloaded.collectAsStateWithLifecycle()
    val allBooks by vm.allBooks.collectAsStateWithLifecycle()
    val refreshing by vm.isRefreshing.collectAsStateWithLifecycle()
    val lastSyncMillis by vm.lastSyncMillis.collectAsStateWithLifecycle()
    val homeSectionOrder by vm.homeSectionOrder.collectAsStateWithLifecycle()
    val hiddenHomeSections by vm.hiddenHomeSections.collectAsStateWithLifecycle()
    val showTodayStack by vm.showTodayStack.collectAsStateWithLifecycle()
    val narrationSpeed by vm.narrationSpeed.collectAsStateWithLifecycle()
    val liveNarrationSpeeds by vm.liveNarrationSpeeds.collectAsStateWithLifecycle()
    val readingPaces by vm.readingPaces.collectAsStateWithLifecycle()
    val networkAvailable by vm.networkAvailable.collectAsStateWithLifecycle()
    val dismissedKeys by vm.dismissedShelfKeys.collectAsStateWithLifecycle()
    val readingEnabled by vm.readingEnabled.collectAsStateWithLifecycle()
    val sourceAttention by vm.sourceAttention.collectAsStateWithLifecycle()
    val dismissableImportIssues by vm.hasDismissableImportIssues.collectAsStateWithLifecycle()
    val syncOutcome by vm.syncOutcome.collectAsStateWithLifecycle()
    var showingDiscover by rememberSaveable { mutableStateOf(false) }
    var seeAllSection by rememberSaveable { mutableStateOf<HearthHomeSection?>(null) }
    var contextBook by remember { mutableStateOf<Book?>(null) }
    var contextDismissable by rememberSaveable { mutableStateOf(false) }
    var confirmUnreadBook by remember { mutableStateOf<Book?>(null) }
    val palette = Hearth.palette

    if (showingDiscover) {
        DiscoverScreen(onBack = { showingDiscover = false }, onOpenBook = onSelectBook, onPlayBook = onPlayBook)
        return
    }

    val visibleContinue = continueBooks.filterNot { it.uniqueKey in dismissedKeys }
    val (allListening, allReading) = splitContinueShelves(visibleContinue, editionLinks, readingEnabled)
    val companions = linkedCompanions(visibleContinue, editionLinks)
    val offlineItems = remember(downloaded, allBooks, editionLinks, readingEnabled) {
        offlineShelf(downloaded, allBooks, editionLinks, readingEnabled)
    }
    val finishedBooks = remember(allBooks) {
        allBooks.filter { it.isFinished }.sortedByDescending { it.lastReadTime }.take(RoomFinishedLimit)
    }
    val room = roomSettings
    var inboxConnection by rememberSaveable { mutableStateOf<String?>(null) }
    val inboxBooks = remember(allBooks, room?.enabled) {
        if (room?.enabled == true) allBooks.filter {
            it.source == com.enve.core.data.model.BookSource.ENVE_LIBRARY && !it.connectionId.isNullOrBlank() && (it.id.toIntOrNull() ?: 0) > 0
        }.distinctBy { it.connectionId } else emptyList()
    }
    inboxBooks.firstOrNull { it.connectionId == inboxConnection }?.let { representative ->
        com.enve.hearth.detail.RoomDeliverySheet(listOf(representative), roomVm.deliveries, inboxOnly = true) {
            inboxConnection = null
        }
    }
    val draft = roomDraft
    val roomFacts = room?.takeIf { it.enabled || draft != null }?.let { rememberRoomFacts(roomVm, it) }
    if (draft != null && roomFacts != null) {
        val roomSync by roomVm.sync.collectAsStateWithLifecycle()
        val roomAccounts by roomVm.accounts.collectAsStateWithLifecycle()
        HearthRoomCustomizer(
            draft = draft,
            sync = roomSync,
            accounts = roomAccounts,
            books = RoomShelfBooks(
                desk = (allReading + allListening).sortedByDescending { it.lastReadTime },
                arrivals = recent,
                finished = finishedBooks,
            ),
            facts = roomFacts,
            readingEnabled = readingEnabled,
            onEdit = roomVm::editDraft,
            onApply = roomVm::applyDraft,
            onCancel = roomVm::cancelCustomizing,
            onReset = roomVm::resetDraft,
            onClear = roomVm::clearDecorations,
            onSelectAccount = roomVm::selectAccount,
            onKeepAccountCopy = roomVm::keepAccountCopy,
            onKeepDeviceCopy = roomVm::keepDeviceCopy,
        )
        return
    }

    val selectedSection = seeAllSection
    if (selectedSection != null) {
        val books = when (selectedSection) {
            HearthHomeSection.CONTINUE_READING -> allReading
            HearthHomeSection.CONTINUE_LISTENING -> allListening
            HearthHomeSection.RECENTLY_ADDED -> recent
            HearthHomeSection.DOWNLOADED -> offlineItems.map { it.book }
            else -> emptyList()
        }
        BackHandler { seeAllSection = null }
        HomeSeeAll(selectedSection.label, books, onBack = { seeAllSection = null }, onOpen = onSelectBook)
        return
    }

    val kavitaWantToRead by vm.kavitaWantToRead.collectAsStateWithLifecycle()
    val kavitaReadingLists by vm.kavitaReadingLists.collectAsStateWithLifecycle()
    val kavitaDestination by vm.kavitaDestination.collectAsStateWithLifecycle()
    val openKavitaSeries: (KavitaWantToReadSeries) -> Unit = { series ->
        val only = series.books.singleOrNull()
        if (only != null) onSelectBook(only) else vm.openKavitaSeries(series)
    }
    val kavitaScreen = kavitaDestination.takeIf { readingEnabled }
    if (kavitaScreen != null) {
        BackHandler { vm.closeKavita() }
        when (kavitaScreen) {
            KavitaDestination.WantToRead -> KavitaWantToReadScreen(
                state = kavitaWantToRead,
                onBack = vm::closeKavita,
                onOpen = openKavitaSeries,
                onLoadMore = vm::loadMoreKavitaWantToRead,
                onRetry = vm::retryKavitaWantToRead,
            )
            KavitaDestination.ReadingLists -> KavitaReadingListsScreen(
                state = kavitaReadingLists,
                onBack = vm::closeKavita,
                onOpen = vm::openKavitaReadingList,
                onLoadMore = vm::loadMoreKavitaReadingLists,
                onRetry = vm::retryKavitaReadingLists,
            )
            is KavitaDestination.Entries -> {
                val kavitaEntries by vm.kavitaEntries.collectAsStateWithLifecycle()
                KavitaEntriesScreen(
                    title = kavitaScreen.title,
                    state = kavitaEntries,
                    onBack = vm::closeKavita,
                    onRead = onReadBook,
                    onDetails = onSelectBook,
                    onRetry = vm::retryKavitaEntries,
                )
            }
        }
        return
    }

    contextBook?.let { book ->
        val bookServerActions = serverActions(book, networkAvailable, sourceAttention)
        HomeQuickActions(
            book = book,
            readingEnabled = readingEnabled,
            dismissable = contextDismissable,
            serverActions = bookServerActions,
            download = downloadAction(book, vm.supportsDownload(book), bookServerActions),
            onDownload = { vm.download(book); contextBook = null },
            onPlay = { onPlayBook(book); contextBook = null },
            onHide = { vm.dismissFromShelf(book); contextBook = null },
            onToggleFinished = { vm.setFinished(book, !book.isFinished); contextBook = null },
            onResetProgress = { vm.resetProgress(book); contextBook = null },
            onMarkUnread = {
                if (book.needsUnreadConfirmation()) confirmUnreadBook = book else vm.markUnread(book)
                contextBook = null
            },
            onDismiss = { contextBook = null },
        )
    }

    if (room != null) {
        HearthRoomSheets(
            active = roomObject.takeIf { room.enabled },
            vm = roomVm,
            settings = room,
            books = allBooks,
            onDismiss = { roomObject = null },
            onOpenJournal = onOpenJournal,
            onOpenAnnotation = onOpenAnnotation,
        )
    }

    confirmUnreadBook?.let { book ->
        MarkUnreadDialog(
            book = book,
            onConfirm = { vm.markUnread(book); confirmUnreadBook = null },
            onDismiss = { confirmUnreadBook = null },
        )
    }

    val clubReads = rememberClubReads(clubLibrary, clubAccounts, networkAvailable && !refreshing)
    PullToRefreshBox(
        isRefreshing = refreshing,
        onRefresh = vm::refresh,
        modifier = Modifier.fillMaxSize().background(palette.bg).statusBarsPadding(),
    ) {
        val hero = lastOpenedBook?.takeUnless { it.uniqueKey in dismissedKeys }
            ?: visibleContinue.firstOrNull() ?: recent.firstOrNull { it.uniqueKey !in dismissedKeys }
        val companion = LocalStoryCompanion.current
        var reminder by remember(hero?.uniqueKey) { mutableStateOf<StoryRequest?>(null) }
        reminder?.let { companion?.invoke(it) { reminder = null } }
        val heroLinks by produceState<Pair<Book?, Book?>>(null to null, hero?.uniqueKey) {
            value = hero?.let { vm.linkedAudiobook(it) to vm.linkedEbook(it) } ?: (null to null)
        }

        val heroCounterpart = hero?.let { h ->
            editionLinks.firstNotNullOfOrNull { l ->
                when (h.uniqueKey) {
                    l.ebookKey -> l.audiobookKey
                    l.audiobookKey -> l.ebookKey
                    else -> null
                }
            }
        }
        val excluded = setOfNotNull(hero?.uniqueKey, heroCounterpart)
        val listening = allListening.filter { it.uniqueKey !in excluded }
        val reading = allReading.filter { it.uniqueKey !in excluded }
        val hasNoMedia = hero == null &&
            visibleContinue.isEmpty() &&
            recent.isEmpty() &&
            downloaded.isEmpty() &&
            allBooks.isEmpty()

        LazyColumn(
            Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                top = 0.dp, bottom = LocalMantelInset.current + Hearth.Spacing.L,
            ),
            verticalArrangement = Arrangement.spacedBy(if (Hearth.typeCompact) Hearth.Spacing.L else Hearth.Spacing.XXL),
        ) {
            item { HomeHeader(lastSyncMillis, syncOutcome, onOpenSettings, onOpenProfiles, profileName, roomVm::beginCustomizing) }
            if (!networkAvailable) item {
                OfflineBanner(
                    readyCount = offlineItems.count { it.missing == null },
                    hasDownloads = offlineItems.isNotEmpty(),
                    onOpenDownloaded = { seeAllSection = HearthHomeSection.DOWNLOADED },
                    onOpenDownloads = onOpenDownloads,
                )
            }
            if (networkAvailable && sourceAttention.isNotEmpty()) item {
                SourceAttentionCard(
                    items = sourceAttention,
                    refreshing = refreshing,
                    dismissable = dismissableImportIssues,
                    onRetry = vm::refresh,
                    onSignIn = onAddSource,
                    onOpenSource = onOpenSource,
                    onDismiss = vm::dismissImportIssues,
                )
            }
            item { QuoteBlock() }
            if (readingEnabled && storyUpdates != null) item(key = "story-updates") { storyUpdates() }
            if (hasNoMedia && clubReads.isEmpty()) {
                item { EmptyHearth(onAddSource, onImportFile, onTrySampleBook) }
            } else {
                hero?.let { book ->
                    item {
                        BookCard(
                            book,
                            onOpen = { onSelectBook(book) },
                            onPlay = { onPlayBook(book) },
                            modifier = Modifier.padding(horizontal = Hearth.Spacing.XL),
                            prominent = true,
                            isPlaying = isPlaying,
                            readingEnabled = readingEnabled,
                            listenTarget = detailListenTarget(book, heroLinks.first),
                            readTarget = when {
                                !readingEnabled -> null
                                book.mediaType == AppMediaType.EBOOK || book.hasEbook -> book
                                else -> heroLinks.second
                            },
                            onListen = onListenBook,
                            onRead = onReadBook,
                            companion = companions[book.uniqueKey],
                            onLongClick = { contextBook = book; contextDismissable = true },
                        )
                    }
                    if (!isPlaying && companion != null && book.mediaType != AppMediaType.PODCAST &&
                        book.needsStoryReminder(System.currentTimeMillis())
                    ) item {
                        androidx.compose.material3.TextButton(
                            onClick = { reminder = StoryRequest(book, book.currentTime.takeIf { book.mediaType == AppMediaType.AUDIOBOOK }?.times(1000)) },
                            modifier = Modifier.fillMaxWidth(),
                        ) { Text("Where was I? · Review before continuing", color = Hearth.palette.ember) }
                    }
                    if (showTodayStack) item {
                        LibraryOverview(
                            inProgressCount = visibleContinue.distinctBy { it.uniqueKey }.size,
                            downloadedCount = allBooks.count { it.isDownloaded },
                            recentlyAddedCount = recent.size,
                            tint = rememberAmbientTint(book),
                        )
                    }
                }
                val paces = if (readingEnabled) readingPaces else emptyMap()
                val timedBooks = timedCandidates(if (networkAvailable) visibleContinue else visibleContinue.filter { it.isDownloaded }, paces)
                if (showTodayStack && timedBooks.isNotEmpty()) item(key = "time-budget") {
                    TimeBudgetCard(timedBooks, narrationSpeed, liveNarrationSpeeds, onListen = onPlayBook, paces = paces)
                }
                if (clubReads.isNotEmpty()) item(key = "library-clubs") {
                    LibraryClubShelf(clubReads, allBooks, onOpenClub)
                }
                val roomOn = room?.enabled == true && roomFacts != null
                var roomPlaced = false
                homeSectionOrder.forEach { section ->
                    if (roomOn && section in RoomHomeSections) {
                        if (!roomPlaced) {
                            roomPlaced = true
                            item(key = "reading-room") {
                                val shown = checkNotNull(room)
                                HearthRoom(
                                    design = shown.design,
                                    device = shown.device,
                                    books = RoomShelfBooks(
                                        desk = (
                                            reading.takeUnless { HearthHomeSection.CONTINUE_READING in hiddenHomeSections }.orEmpty() +
                                                listening.takeUnless { HearthHomeSection.CONTINUE_LISTENING in hiddenHomeSections }.orEmpty()
                                            ).sortedByDescending { it.lastReadTime },
                                        arrivals = recent.filter {
                                            it.uniqueKey != hero?.uniqueKey && HearthHomeSection.RECENTLY_ADDED !in hiddenHomeSections
                                        },
                                        finished = finishedBooks,
                                    ),
                                    facts = checkNotNull(roomFacts),
                                    menu = roomMenu(
                                        lighting = shown.device.lighting,
                                        readingEnabled = readingEnabled,
                                        onCycleLighting = roomVm::cycleLighting,
                                        onOpenAppearance = onOpenAppearance,
                                        onOpenObject = { roomObject = it },
                                        inboxes = inboxBooks.map { book ->
                                            val suffix = if (inboxBooks.size > 1) " · ${book.libraryName}" else ""
                                            RoomMenuAction("Reader deliveries$suffix") { inboxConnection = book.connectionId }
                                        },
                                        onCustomize = roomVm::beginCustomizing,
                                    ),
                                    onObject = { target ->
                                        if (target == RoomObject.LAMP) roomVm.cycleLighting() else roomObject = target
                                    },
                                    onOpenBook = onSelectBook,
                                    readingEnabled = readingEnabled,
                                    onObjectSecondary = { if (it == RoomObject.LAMP) onOpenAppearance() },
                                    onContextBook = { book, row ->
                                        contextBook = book
                                        contextDismissable = row == RoomRow.DESK
                                    },
                                    onSeeAllArrivals = { seeAllSection = HearthHomeSection.RECENTLY_ADDED },
                                )
                            }
                        }
                        return@forEach
                    }
                    if (section in hiddenHomeSections) return@forEach
                    when (section) {
                        HearthHomeSection.DOORWAYS -> if (hero != null) item {
                            Doorways(
                                onDiscover = { showingDiscover = true },
                                onPodcasts = onOpenPodcasts,
                                onHardcover = onOpenHardcover,
                            )
                        }
                        HearthHomeSection.CONTINUE_READING -> if (reading.isNotEmpty()) {
                            item {
                                ContinueCarousel(
                                    "Continue reading", reading,
                                    readingEnabled = readingEnabled,
                                    onOpen = onSelectBook,
                                    onPlay = onPlayBook,
                                    onSeeAll = { seeAllSection = section },
                                    onContextBook = { contextBook = it; contextDismissable = true },
                                    companions = companions,
                                )
                            }
                        }
                        HearthHomeSection.CONTINUE_LISTENING -> if (listening.isNotEmpty()) {
                            item {
                                ContinueCarousel(
                                    "Continue listening", listening,
                                    readingEnabled = readingEnabled,
                                    onOpen = onSelectBook,
                                    onPlay = onPlayBook,
                                    onSeeAll = { seeAllSection = section },
                                    onContextBook = { contextBook = it; contextDismissable = true },
                                    companions = companions,
                                )
                            }
                        }
                        HearthHomeSection.RECENTLY_ADDED -> if (recent.any { it.uniqueKey != hero?.uniqueKey }) {
                            item {
                                BookShelf(
                                    "Recently Added", recent.filter { it.uniqueKey != hero?.uniqueKey },
                                    onOpen = onSelectBook,
                                    onSeeAll = { seeAllSection = section },
                                    onContextBook = { contextBook = it; contextDismissable = false },
                                )
                            }
                        }
                        HearthHomeSection.DOWNLOADED -> if (offlineItems.isNotEmpty()) {
                            item {
                                BookShelf(
                                    "On this device", offlineItems.take(16).map { it.book },
                                    onOpen = onSelectBook,
                                    onSeeAll = { seeAllSection = section },
                                    onContextBook = { contextBook = it; contextDismissable = false },
                                    notes = offlineItems.take(16).mapNotNull { item -> item.missing?.let { item.book.uniqueKey to it } }.toMap(),
                                )
                            }
                        }
                    }
                }
                if (readingEnabled && kavitaWantToRead.showsOnHome) {
                    item {
                        KavitaWantToReadShelf(
                            state = kavitaWantToRead,
                            onOpen = openKavitaSeries,
                            onSeeAll = { vm.openKavita(KavitaDestination.WantToRead) },
                            onRetry = vm::retryKavitaWantToRead,
                        )
                    }
                }
                if (readingEnabled && kavitaReadingLists.showsOnHome) {
                    item {
                        KavitaReadingListsCard(
                            state = kavitaReadingLists,
                            onOpen = vm::openKavitaReadingList,
                            onSeeAll = { vm.openKavita(KavitaDestination.ReadingLists) },
                            onRetry = vm::retryKavitaReadingLists,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun HomeHeader(
    lastSyncMillis: Long,
    syncOutcome: LibrarySyncOutcome?,
    onOpenSettings: () -> Unit,
    onOpenProfiles: (() -> Unit)?,
    profileName: String?,
    onOpenRoom: () -> Unit,
) {
    val palette = Hearth.palette
    ScreenHeader(
        title = "Hearth",
        overline = HearthFormat.greeting(),
        subtitle = homeSyncStatus(syncOutcome, HearthFormat.relativeAgo(lastSyncMillis))?.let { sync ->
            {
                Text(
                    sync.text,
                    style = hearthUI(11.sp),
                    color = if (sync.failed) palette.statusWarn else palette.textTertiary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = if (sync.failed) {
                        Modifier.clickable(role = Role.Button, onClickLabel = "Open settings", onClick = onOpenSettings)
                    } else Modifier,
                )
            }
        },
    ) {
        Box(
            Modifier.size(48.dp).clip(CircleShape)
                .clickable(role = Role.Button, onClickLabel = "Customize reading room", onClick = onOpenRoom)
                .testTag("home-reading-room"),
            contentAlignment = Alignment.Center,
        ) {
            Icon(Icons.Outlined.Weekend, contentDescription = "Reading room", tint = palette.textSecondary, modifier = Modifier.size(22.dp))
        }
        if (onOpenProfiles != null) {
            Box(
                Modifier.size(48.dp).clip(CircleShape).clickable(onClick = onOpenProfiles),
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Outlined.AccountCircle, contentDescription = profileName?.let { "Profiles, $it" } ?: "Profiles", tint = palette.ember, modifier = Modifier.size(26.dp))
            }
        }
        Box(
            Modifier
                .size(48.dp)
                .clip(CircleShape)
                .clickable(role = Role.Button, onClickLabel = "Open settings", onClick = onOpenSettings),
            contentAlignment = Alignment.Center,
        ) {
            Box(
                Modifier
                    .size(40.dp)
                    .clip(CircleShape)
                    .background(palette.bgElevated)
                    .border(1.dp, palette.hairline, CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Outlined.Settings, contentDescription = "Settings", tint = palette.textSecondary, modifier = Modifier.size(18.dp))
            }
        }
    }
}

@Composable
private fun QuoteBlock() {
    val palette = Hearth.palette
    val compact = Hearth.typeCompact
    val quote = HearthQuotes.daily
    Column(
        Modifier.fillMaxWidth().padding(horizontal = Hearth.Spacing.XL),
        verticalArrangement = Arrangement.spacedBy(if (compact) Hearth.Spacing.XS else Hearth.Spacing.S),
    ) {
        Text(
            "“${quote.text}”",
            style = hearthDisplay(if (compact) 14.sp else 16.sp, FontWeight.Normal).copy(fontStyle = FontStyle.Italic),
            color = palette.textSecondary,
            maxLines = if (compact) 2 else 3,
            overflow = TextOverflow.Ellipsis,
        )
        Overline(quote.author, color = palette.textTertiary)
    }
}

@Composable
private fun LibraryOverview(inProgressCount: Int, downloadedCount: Int, recentlyAddedCount: Int, tint: Color) {
    val palette = Hearth.palette
    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = Hearth.Spacing.XL)
            .clip(RoundedCornerShape(Hearth.Radius.Card))
            .background(palette.bgElevated.copy(alpha = 0.82f))
            .border(1.dp, palette.hairline, RoundedCornerShape(Hearth.Radius.Card))
            .padding(15.dp),
        verticalArrangement = Arrangement.spacedBy(13.dp),
    ) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Hearth.Spacing.S), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.AutoMirrored.Outlined.LibraryBooks, contentDescription = null, tint = tint, modifier = Modifier.size(14.dp))
            Overline("Library overview", color = palette.textTertiary)
            Spacer(Modifier.weight(1f))
            com.enve.hearth.journal.HearthGoalRing(size = 62.dp)
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Hearth.Spacing.S)) {
            StackTile(Icons.Outlined.LocalFireDepartment, inProgressCount, "In progress", tint, Modifier.weight(1f))
            StackTile(Icons.Outlined.ArrowCircleDown, downloadedCount, "Downloaded", palette.statusOK, Modifier.weight(1f))
            StackTile(Icons.Outlined.AutoAwesome, recentlyAddedCount, "Recently added", palette.ember, Modifier.weight(1f))
        }
    }
}

@Composable
private fun StackTile(icon: ImageVector, count: Int, label: String, tint: Color, modifier: Modifier = Modifier) {
    val palette = Hearth.palette
    val shape = RoundedCornerShape(8.dp)
    Column(
        modifier
            .semantics(mergeDescendants = true) {}
            .heightIn(min = 82.dp)
            .clip(shape)
            .background(palette.bg.copy(alpha = 0.42f))
            .border(1.dp, palette.hairline.copy(alpha = 0.75f), shape)
            .padding(vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(7.dp, Alignment.CenterVertically),
    ) {
        Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(14.dp))
        Text(count.toString(), style = hearthDisplay(19.sp, FontWeight.SemiBold), color = palette.text, maxLines = 1)
        Text(label, style = hearthUI(10.sp, FontWeight.Medium), color = palette.textTertiary, maxLines = 2, textAlign = TextAlign.Center, overflow = TextOverflow.Ellipsis)
    }
}

private val ShelfCoverWidth = 96.dp

private const val RoomFinishedLimit = 24

private val RoomHomeSections = setOf(
    HearthHomeSection.CONTINUE_READING,
    HearthHomeSection.CONTINUE_LISTENING,
    HearthHomeSection.RECENTLY_ADDED,
)

private fun roomMenu(
    lighting: RoomLighting,
    readingEnabled: Boolean,
    onCycleLighting: () -> Unit,
    onOpenAppearance: () -> Unit,
    onOpenObject: (RoomObject) -> Unit,
    inboxes: List<RoomMenuAction>,
    onCustomize: () -> Unit,
): List<RoomMenuAction> = listOfNotNull(
    RoomMenuAction("Lighting: ${lighting.label} · Change", onCycleLighting),
    RoomMenuAction("Appearance settings", onOpenAppearance),
    RoomMenuAction("Up next", { onOpenObject(RoomObject.STACK) }),
    RoomMenuAction("Focus timer", { onOpenObject(RoomObject.HOURGLASS) }),
    RoomMenuAction("Journal day", { onOpenObject(RoomObject.CALENDAR) }),
    RoomMenuAction("Reading goal", { onOpenObject(RoomObject.PLANT) }),
    RoomMenuAction("Milestones", { onOpenObject(RoomObject.TROPHY) }),
    RoomMenuAction("Framed passage", { onOpenObject(RoomObject.QUOTE) }).takeIf { readingEnabled },
    RoomMenuAction("Customize room", onCustomize),
) + inboxes

@Composable
private fun BookShelf(
    title: String,
    books: List<Book>,
    onOpen: (Book) -> Unit,
    onSeeAll: () -> Unit,
    onContextBook: (Book) -> Unit,
    notes: Map<String, String> = emptyMap(),
) {
    val coverHeight = ShelfCoverWidth / books.minOf { coverAspectRatio(it.mediaType) }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.M)) {
        ShelfHeader(title, modifier = Modifier.fillMaxWidth().padding(horizontal = Hearth.Spacing.XL), actionLabel = "See all", onAction = onSeeAll)
        Box {
            LazyRow(
                contentPadding = PaddingValues(horizontal = Hearth.Spacing.XL),
                horizontalArrangement = Arrangement.spacedBy(Hearth.Spacing.M),
            ) {
                items(books, key = { it.id + (it.connectionId ?: "") }) { book ->
                    ShelfCard(book, coverHeight, onOpen, onContextBook, notes[book.uniqueKey])
                }
            }
            ShelfLedge(Modifier.padding(top = coverHeight - 1.dp).padding(horizontal = Hearth.Spacing.XL - 10.dp))
        }
    }
}

@Composable
private fun ShelfCard(book: Book, coverHeight: Dp, onOpen: (Book) -> Unit, onLongClick: (Book) -> Unit, note: String?) {
    val palette = Hearth.palette
    val interaction = remember { MutableInteractionSource() }
    Column(
        Modifier.width(ShelfCoverWidth).combinedClickable(
            interactionSource = interaction,
            indication = LocalIndication.current,
            onClick = { onOpen(book) },
            onLongClick = { onLongClick(book) },
        ),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.XS),
    ) {
        Box(
            Modifier.padding(bottom = Hearth.Spacing.M).size(ShelfCoverWidth, coverHeight),
            contentAlignment = Alignment.BottomCenter,
        ) {
            CoverTile(
                model = book.coverUrl,
                mediaType = book.mediaType,
                title = book.title,
                author = book.author,
                pressInteraction = interaction,
                modifier = Modifier.width(ShelfCoverWidth),
            )
        }
        Text(
            book.title,
            style = hearthDisplay(13.sp, FontWeight.Medium),
            color = palette.text,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
        )
        val byline = if (book.mediaType == AppMediaType.PODCAST) book.podcastName ?: book.author else book.author
        if (!byline.isNullOrBlank()) {
            Text(byline, style = hearthUI(11.sp), color = palette.textSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        note?.let {
            Text(
                it,
                style = hearthUI(11.sp, FontWeight.Medium),
                color = if (Hearth.eink.monochrome) palette.text else palette.statusWarn,
                maxLines = 2,
                textAlign = TextAlign.Center,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Text(
            book.source.displayName,
            style = HearthText.Overline,
            color = palette.textTertiary,
            maxLines = 1,
            modifier = Modifier
                .clip(RoundedCornerShape(Hearth.Radius.Inner))
                .border(1.dp, palette.hairline, RoundedCornerShape(Hearth.Radius.Inner))
                .padding(horizontal = Hearth.Spacing.S, vertical = Hearth.Spacing.XS),
        )
    }
}

internal fun splitContinueShelves(
    books: List<Book>,
    links: List<com.enve.engine.library.LibraryEditionLink>,
    readingEnabled: Boolean = true,
): Pair<List<Book>, List<Book>> {
    val presentKeys = books.mapTo(HashSet()) { it.uniqueKey }
    if (!readingEnabled) {
        val linkedEbookToAudio = links.associate { it.ebookKey to it.audiobookKey }
        return books.filterNot { linkedEbookToAudio[it.uniqueKey] in presentKeys } to emptyList()
    }
    val linkedAudioToEbook = links.associate { it.audiobookKey to it.ebookKey }
    val listening = ArrayList<Book>()
    val reading = ArrayList<Book>()
    for (b in books) {
        val forcedReading = b.readAlongAvailable || b.uniqueKey in linkedAudioToEbook
        if (b.mediaType == AppMediaType.AUDIOBOOK && !forcedReading) {
            listening.add(b)
        } else {
            val pairedEbook = linkedAudioToEbook[b.uniqueKey]
            if (pairedEbook != null && pairedEbook in presentKeys) continue
            reading.add(b)
        }
    }
    return listening to reading
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun EmptyHearth(onConnectServer: () -> Unit, onImportFile: (() -> Unit)?, onTrySampleBook: (() -> Unit)?) {
    val palette = Hearth.palette
    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = Hearth.Spacing.XL, vertical = Hearth.Spacing.S),
        verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.L),
    ) {
        Box(Modifier.fillMaxWidth().height(180.dp), contentAlignment = Alignment.Center) {
            if (Hearth.eink.active) {
                Icon(Icons.AutoMirrored.Outlined.MenuBook, contentDescription = null, tint = palette.text, modifier = Modifier.size(72.dp))
            } else {
                Image(painterResource(R.drawable.enve_book_mark), contentDescription = null, modifier = Modifier.size(156.dp))
            }
        }
        Text("Light the fire.", style = hearthDisplay(26.sp), color = palette.text)
        Text(
            "Connect a server or import your books, and your reading life gathers here.",
            style = HearthText.Body,
            color = palette.textSecondary,
        )
        EmberButton("Connect a server", onClick = onConnectServer, leadingIcon = Icons.Outlined.Add)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(Hearth.Spacing.S)) {
            onImportFile?.let { QuietButton("Import a file", it) }
            onTrySampleBook?.let { QuietButton("Try a sample book", it) }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun OfflineBanner(readyCount: Int, hasDownloads: Boolean, onOpenDownloaded: () -> Unit, onOpenDownloads: () -> Unit) {
    val palette = Hearth.palette
    val eink = Hearth.eink
    val shape = RoundedCornerShape(Hearth.Radius.Inner)
    Column(
        Modifier.fillMaxWidth().padding(horizontal = Hearth.Spacing.XL)
            .clip(shape)
            .then(
                if (eink.active) Modifier.border(1.5.dp, palette.text, shape)
                else Modifier.background(palette.statusWarn.copy(alpha = 0.12f)),
            )
            .padding(Hearth.Spacing.M),
        verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.S),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Hearth.Spacing.S)) {
            Icon(Icons.Outlined.WifiOff, null, tint = if (eink.monochrome) palette.text else palette.statusWarn, modifier = Modifier.size(18.dp))
            Text(
                when {
                    !hasDownloads -> "Offline · Nothing is downloaded on this device yet"
                    readyCount == 1 -> "Offline · 1 title downloaded with all linked editions"
                    readyCount > 1 -> "Offline · $readyCount titles downloaded with all linked editions"
                    else -> "Offline · Your downloads are missing linked editions"
                },
                style = HearthText.Caption,
                color = palette.text,
            )
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(Hearth.Spacing.S)) {
            if (hasDownloads) QuietButton("Open downloaded books", onOpenDownloaded)
            QuietButton("Downloads", onOpenDownloads)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SourceAttentionCard(
    items: List<SourceAttention>,
    refreshing: Boolean,
    dismissable: Boolean,
    onRetry: () -> Unit,
    onSignIn: () -> Unit,
    onOpenSource: (String?) -> Unit,
    onDismiss: () -> Unit,
) {
    val palette = Hearth.palette
    val shape = RoundedCornerShape(Hearth.Radius.Inner)
    val sources = items.count { it.connectionId != null }
    Column(
        Modifier.fillMaxWidth().padding(horizontal = Hearth.Spacing.XL)
            .clip(shape)
            .background(palette.bgElevated)
            .border(if (Hearth.eink.active) 1.5.dp else 1.dp, if (Hearth.eink.active) palette.text else palette.hairline, shape)
            .padding(Hearth.Spacing.M)
            .testTag("home-source-attention"),
        verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.S),
    ) {
        Text(
            when (sources) {
                0 -> "Library needs attention"
                1 -> "1 source needs attention"
                else -> "$sources sources need attention"
            },
            style = HearthText.Label,
            color = palette.text,
        )
        items.forEach { item ->
            Column(
                Modifier.fillMaxWidth().clip(shape)
                    .clickable(role = Role.Button, onClickLabel = "Open source settings") { onOpenSource(item.connectionId) }
                    .heightIn(min = 48.dp)
                    .padding(vertical = Hearth.Spacing.XS),
                verticalArrangement = Arrangement.Center,
            ) {
                Text(item.name, style = hearthUI(13.sp, FontWeight.SemiBold), color = palette.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(item.message, style = HearthText.Caption, color = palette.textSecondary, maxLines = 4, overflow = TextOverflow.Ellipsis)
            }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(Hearth.Spacing.S)) {
            if (items.any { it.action == SourceAction.SIGN_IN }) QuietButton("Sign in again", onSignIn)
            if (items.any { it.action == SourceAction.RETRY }) {
                if (refreshing) Text("Retrying…", style = HearthText.Caption, color = palette.textSecondary)
                else QuietButton("Retry", onRetry)
            }
            if (dismissable) QuietButton("Dismiss", onDismiss)
        }
    }
}

@Composable
private fun Doorways(onDiscover: () -> Unit, onPodcasts: () -> Unit, onHardcover: () -> Unit) {
    val palette = Hearth.palette
    Column(Modifier.fillMaxWidth().padding(horizontal = Hearth.Spacing.XL), verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.M)) {
        Overline("DOORWAYS")
        Column(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(Hearth.Radius.Card))
                .background(palette.bgElevated).border(1.dp, palette.hairline, RoundedCornerShape(Hearth.Radius.Card))
                .horizontalDragCancelsTaps(),
        ) {
            DoorwayRow("Discover", "Find your next read", Icons.Outlined.Explore, onDiscover)
            DoorwayRow("Podcasts", "Browse shows and episodes", Icons.Outlined.Podcasts, onPodcasts)
            DoorwayRow("Hardcover", "Explore your reading life", Icons.Outlined.AutoStories, onHardcover)
        }
    }
}

private fun Modifier.horizontalDragCancelsTaps(): Modifier = pointerInput(Unit) {
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        while (true) {
            val change = awaitPointerEvent(PointerEventPass.Initial).changes.firstOrNull { it.id == down.id } ?: return@awaitEachGesture
            val drift = change.position - down.position
            if (abs(drift.x) > viewConfiguration.touchSlop && abs(drift.x) > abs(drift.y)) {
                change.consume()
                return@awaitEachGesture
            }
            if (!change.pressed) return@awaitEachGesture
            if (awaitPointerEvent(PointerEventPass.Final).changes.any { it.id == down.id && it.isConsumed }) return@awaitEachGesture
        }
    }
}

@Composable
private fun DoorwayRow(title: String, subtitle: String, icon: ImageVector, onClick: () -> Unit) {
    val palette = Hearth.palette
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = Hearth.Spacing.L, vertical = Hearth.Spacing.M),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Hearth.Spacing.M),
    ) {
        Icon(icon, null, tint = palette.ember, modifier = Modifier.size(23.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = hearthUI(15.sp, FontWeight.SemiBold), color = palette.text)
            Text(subtitle, style = HearthText.Caption, color = palette.textSecondary)
        }
        Icon(Icons.Outlined.ChevronRight, null, tint = palette.textTertiary)
    }
}

@Composable
private fun HomeSeeAll(title: String, books: List<Book>, onBack: () -> Unit, onOpen: (Book) -> Unit) {
    val palette = Hearth.palette
    Column(Modifier.fillMaxSize().background(palette.bg).statusBarsPadding()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = Hearth.Spacing.XL, vertical = Hearth.Spacing.L), verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier.size(48.dp).clip(CircleShape).clickable(role = Role.Button, onClick = onBack),
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.AutoMirrored.Outlined.ArrowBack, "Back", tint = palette.text)
            }
            Text(title, style = hearthDisplay(28.sp, FontWeight.SemiBold), color = palette.text, modifier = Modifier.padding(start = Hearth.Spacing.S))
        }
        LazyVerticalGrid(
            columns = GridCells.Adaptive(minSize = 104.dp),
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = Hearth.Spacing.XL, end = Hearth.Spacing.XL, bottom = LocalMantelInset.current + Hearth.Spacing.L),
            horizontalArrangement = Arrangement.spacedBy(Hearth.Spacing.M),
            verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.L),
        ) {
            items(books.size, key = { books[it].uniqueKey }) { index ->
                val book = books[index]
                Column(Modifier.clickable { onOpen(book) }, verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.XS)) {
                    Box(Modifier.fillMaxWidth().aspectRatio(1f), contentAlignment = Alignment.BottomCenter) {
                        CoverTile(book.coverUrl, mediaType = book.mediaType, modifier = Modifier.fillMaxWidth(coverAspectRatio(book.mediaType)))
                    }
                    Text(book.title, style = hearthDisplay(13.sp, FontWeight.Medium), color = palette.text, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    book.author?.let { Text(it, style = hearthUI(11.sp), color = palette.textSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                }
            }
        }
    }
}

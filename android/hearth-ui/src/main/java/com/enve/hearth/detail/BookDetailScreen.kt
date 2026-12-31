package com.enve.hearth.detail

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.produceState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.enve.hearth.design.CoverFlightTarget
import com.enve.hearth.design.bookCoverFlightKey
import com.enve.hearth.shell.LocalStoryCompanion
import com.enve.hearth.shell.StoryRequest
import com.enve.hearth.shell.needsStoryReminder
import com.enve.hearth.shell.CalmEntrance
import com.enve.hearth.shell.profileViewModel
import com.enve.hearth.shell.rememberHearthMotion
import com.enve.hearth.listeningposition.ListeningPositionShareSheet
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.enve.core.data.local.PendingBookMutationKind
import com.enve.core.data.model.AppMediaType
import com.enve.core.data.model.Book
import com.enve.core.data.model.BookSource
import com.enve.core.data.model.ReaderAnnotation
import com.enve.engine.clubs.ClubsFacade
import com.enve.engine.library.AudiobookshelfHistoryCandidate
import com.enve.hearth.clubs.ClubBookSection
import com.enve.hearth.clubs.ClubThreadTarget
import com.enve.hearth.design.Hearth
import com.enve.hearth.design.HearthDismissStyle
import com.enve.hearth.design.HearthText
import com.enve.hearth.design.LocalMantelInset
import com.enve.hearth.design.hearthDismissGesture
import com.enve.hearth.design.rememberHearthDismissState
import com.enve.hearth.includesLibraryBook
import com.enve.hearth.library.BookFilter
import com.enve.hearth.opensInPlayer
import com.enve.engine.library.SavedBookList
import kotlin.math.roundToInt

@Composable
fun BookDetailScreen(
    initial: Book,
    onBack: () -> Unit,
    onListen: (Book) -> Unit,
    onListenAt: (Book, Long) -> Unit = { book, _ -> onListen(book) },
    onRead: (Book) -> Unit,
    onOpenBook: (Book) -> Unit,
    onAskLibrarian: (Book) -> Unit = {},
    onOpenNotebook: ((Book) -> Unit)? = null,
    onOpenAnnotation: (Book, ReaderAnnotation) -> Unit = { _, _ -> },
    onStartClub: ((Book) -> Unit)? = null,
    clubs: ClubsFacade? = null,
    onOpenClubThread: (ClubThreadTarget) -> Unit = {},
    onOpenFilter: (BookFilter) -> Unit = {},
    onReadAlong: (Book) -> Unit = onListen,
) {
    val vm: HearthDetailViewModel = profileViewModel()
    LaunchedEffect(initial.uniqueKey) { vm.load(initial) }
    val book by vm.book.collectAsStateWithLifecycle()
    val linkedAudiobook by vm.linkedAudiobook.collectAsStateWithLifecycle()
    val linkedEbook by vm.linkedEbook.collectAsStateWithLifecycle()
    val inSeries by vm.inSeries.collectAsStateWithLifecycle()
    val chapters by vm.chapters.collectAsStateWithLifecycle()
    val chaptersLoading by vm.chaptersLoading.collectAsStateWithLifecycle()
    val chaptersFailed by vm.chaptersFailed.collectAsStateWithLifecycle()
    val notice by vm.notice.collectAsStateWithLifecycle()
    val metadataEditSupported by vm.metadataEditSupported.collectAsStateWithLifecycle()
    val personalRatingSupported by vm.personalRatingSupported.collectAsStateWithLifecycle()
    val personalRatingUpdating by vm.personalRatingUpdating.collectAsStateWithLifecycle()
    val readStatusOptions by vm.readStatusOptions.collectAsStateWithLifecycle()
    val readStatusUpdating by vm.readStatusUpdating.collectAsStateWithLifecycle()
    val pendingEdits by vm.pendingEdits.collectAsStateWithLifecycle()
    val metadataQuery by vm.metadataQuery.collectAsStateWithLifecycle()
    val metadataMatches by vm.metadataMatches.collectAsStateWithLifecycle()
    val metadataSearching by vm.metadataSearching.collectAsStateWithLifecycle()
    val linkCandidateQuery by vm.linkCandidateQuery.collectAsStateWithLifecycle()
    val linkCandidates by vm.linkCandidates.collectAsStateWithLifecycle()
    val linkCandidatesLoading by vm.linkCandidatesLoading.collectAsStateWithLifecycle()
    val historyTarget by vm.historyTarget.collectAsStateWithLifecycle()
    val historyQuery by vm.historyQuery.collectAsStateWithLifecycle()
    val historyCandidates by vm.historyCandidates.collectAsStateWithLifecycle()
    val historyCandidatesLoading by vm.historyCandidatesLoading.collectAsStateWithLifecycle()
    val downloadState by vm.downloadState.collectAsStateWithLifecycle()
    val counterpartDownloadState by vm.counterpartDownloadState.collectAsStateWithLifecycle()
    val editionDownloadStates by vm.editionDownloadStates.collectAsStateWithLifecycle()
    val annotations by vm.annotations.collectAsStateWithLifecycle()
    val knownTags by vm.knownTags.collectAsStateWithLifecycle()
    val bookOrbitCollections by vm.bookOrbitCollections.collectAsStateWithLifecycle()
    val bookOrbitRelated by vm.bookOrbitRelated.collectAsStateWithLifecycle()
    val saved by vm.saved.collectAsStateWithLifecycle()
    val savedSyncErrors by vm.savedSyncErrors.collectAsStateWithLifecycle()
    val relatedBooks by vm.relatedBooks.collectAsStateWithLifecycle()
    val readingEnabled by vm.readingEnabled.collectAsStateWithLifecycle()
    val offlineReadiness by vm.offlineReadiness.collectAsStateWithLifecycle()
    val seriesShelf = remember(inSeries, readingEnabled) { inSeries.books.filter { includesLibraryBook(it, readingEnabled) } }
    val relatedShelf = remember(relatedBooks, readingEnabled) { relatedBooks.filter { includesLibraryBook(it, readingEnabled) } }
    val canJumpTo: (ReaderAnnotation) -> Boolean = { readingEnabled || it.opensInPlayer }
    val palette = Hearth.palette
    val b = book ?: initial
    val copyDestinations by remember(b, vm) { vm.storytellerCopy.destinations(b) }.collectAsStateWithLifecycle(emptyList())
    var copyShown by rememberSaveable(b.uniqueKey) { mutableStateOf(false) }
    if (copyShown) {
        StorytellerCopyDialog(b, copyDestinations, vm.storytellerCopy) { copyShown = false }
    }
    val uploadServers = key(b.uniqueKey) {
        remember(b, vm) { vm.grimmoryUpload.servers(b) }.collectAsStateWithLifecycle(emptyList()).value
    }
    val transfer by vm.grimmoryTransfer.collectAsStateWithLifecycle()
    var uploadShown by rememberSaveable(b.uniqueKey) { mutableStateOf(false) }
    if (uploadShown && b.uniqueKey == initial.uniqueKey) {
        key(b.uniqueKey) {
            GrimmoryUploadSheet(
                book = b,
                servers = uploadServers,
                facade = vm.grimmoryUpload,
                transfer = transfer?.takeIf { it.bookKey == b.uniqueKey },
                onUpload = { server, library, path -> vm.uploadToGrimmory(b, server, library, path) },
                onDismiss = { uploadShown = false },
            )
        }
    }
    val roomDeliveryOffered by produceState(false, b.uniqueKey) {
        value = false
        value = b.source == BookSource.ENVE_LIBRARY && vm.offersRoomDelivery(b)
    }
    var roomDeliveryShown by rememberSaveable(b.uniqueKey) { mutableStateOf(false) }
    if (roomDeliveryShown) {
        val volumes = remember(b, inSeries) { roomDeliveryBooks(b, inSeries.books) }
        RoomDeliverySheet(volumes, vm.roomDelivery) { roomDeliveryShown = false }
    }
    val favorite = remember(saved, b) { vm.isSaved(b, SavedBookList.FAVORITES) }
    val forLater = remember(saved, b) { vm.isSaved(b, SavedBookList.LATER) }
    var sharePositionShown by remember { mutableStateOf(false) }
    if (sharePositionShown) ListeningPositionShareSheet(b) { sharePositionShown = false }
    var showEditMetadata by remember { mutableStateOf(false) }
    var showMetadataMatches by remember { mutableStateOf(false) }
    var showLinkDialog by remember { mutableStateOf(false) }
    var showHistoryDialog by remember { mutableStateOf(false) }
    var selectedHistoryTarget by remember { mutableStateOf<AudiobookshelfHistoryCandidate?>(null) }
    var showDeleteConfirm by remember { mutableStateOf(false) }
    var showBookOrbitCollections by remember { mutableStateOf(false) }
    var annotationFilter by remember(initial.id) { mutableStateOf(AnnotationFilter.ALL) }
    var annotationQuery by remember(initial.id) { mutableStateOf("") }
    var editingAnnotation by remember { mutableStateOf<ReaderAnnotation?>(null) }
    val insights = com.enve.hearth.shell.LocalBookInsights.current
    var showInsights by remember(b.id) { mutableStateOf(false) }
    val analysisBook = linkedEbook ?: b
    if (showInsights && insights != null) insights(analysisBook) { showInsights = false }
    val companion = LocalStoryCompanion.current
    var story by remember(b.uniqueKey) { mutableStateOf<StoryRequest?>(null) }
    story?.let { companion?.invoke(it) { story = null } }
    val ambientColor = rememberDetailAmbientColor(b.coverUrl, palette.ember)
    val dismissState = rememberHearthDismissState(HearthDismissStyle.Page, onBack)
    val motion = rememberHearthMotion()

    Box(Modifier.fillMaxSize().hearthDismissGesture(dismissState).background(palette.bg)) {
        DetailAmbientWash(ambientColor)
        LazyColumn(
            Modifier.fillMaxSize(),
            contentPadding = androidx.compose.foundation.layout.PaddingValues(bottom = LocalMantelInset.current + Hearth.Spacing.L),
        ) {
            item {
                AnimatedContent(
                    targetState = b,
                    contentKey = { it.uniqueKey },
                    transitionSpec = { motion.fadeEnter() togetherWith motion.fadeExit() using null },
                    label = "detailHeader",
                ) { shown ->
                    CoverFlightTarget(bookCoverFlightKey(shown.uniqueKey), shown.coverUrl, shown.title) {
                        DetailHeader(shown, ambientColor, onBack, onOpenFilter)
                    }
                }
            }
            item {
                DetailActions(
                    b, chapters, linkedAudiobook, linkedEbook, readingEnabled, offlineReadiness,
                    onListen, onRead, onReadAlong, vm::mediumUnavailable,
                    downloadStates = editionDownloadStates,
                    onToggleDownload = vm::toggleDownload,
                    onRemoveDownload = vm::removeDownload,
                )
            }
            if (companion != null && b.mediaType != AppMediaType.PODCAST &&
                (b.mediaType == AppMediaType.EBOOK || b.readAlongAvailable || b.hasEbook || linkedEbook != null || b.chapters.isNotEmpty() || chapters.isNotEmpty())
            ) {
                item {
                    TextButton(onClick = {
                        story = if (b.mediaType == AppMediaType.EBOOK) StoryRequest(b)
                            else StoryRequest(b.copy(chapters = chapters.ifEmpty { b.chapters }), b.currentTime * 1000)
                    }, modifier = Modifier.fillMaxWidth()) {
                        Text(if (b.needsStoryReminder(System.currentTimeMillis())) "Where was I? · Review before continuing" else "Story Guide", color = palette.ember)
                    }
                }
            }
            if (readingEnabled && b.mediaType == AppMediaType.EBOOK &&
                b.primaryFileType?.lowercase()?.removePrefix(".") in setOf(null, "epub") &&
                !b.readAlongAvailable && b.source != BookSource.STORYTELLER
            ) {
                item { PeekModePicker(b, vm.playback) }
            }
            if (b.mediaType == AppMediaType.AUDIOBOOK &&
                (b.isDownloaded || downloadState.status == com.enve.engine.library.LibraryDownloadStatus.COMPLETED)
            ) {
                item { AudioPeekButton(b, vm.playback, onListenAt) }
            }
            if (readingEnabled && insights != null &&
                (analysisBook.mediaType == AppMediaType.EBOOK || analysisBook.hasEbook) &&
                analysisBook.primaryFileType?.lowercase()?.removePrefix(".") !in setOf("pdf", "cbz", "cbr", "mobi", "azw3", "fb2")
            ) {
                item {
                    androidx.compose.material3.TextButton(
                        onClick = { showInsights = true },
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text("Book insights", color = palette.ember) }
                }
            }
            if (onStartClub != null && b.mediaType in setOf(AppMediaType.AUDIOBOOK, AppMediaType.EBOOK)) {
                item {
                    ClubBookSection(
                        clubs = clubs,
                        book = b,
                        onStartClub = { onStartClub(b.copy(chapters = chapters)) },
                        onOpenThread = onOpenClubThread,
                    )
                }
            }
            item {
                DetailSecondaryActions(
                    b = b,
                    vm = vm,
                    downloadState = downloadState,
                    counterpart = if (b.source == BookSource.GRIMMORY) {
                        if (b.mediaType == AppMediaType.EBOOK) linkedAudiobook else linkedEbook
                    } else null,
                    counterpartDownloadState = counterpartDownloadState,
                    readiness = offlineReadiness,
                    metadataEditSupported = metadataEditSupported,
                    onHidden = onBack,
                    onAskLibrarian = onAskLibrarian,
                    onEditMetadata = { showEditMetadata = true },
                    onFindBetterMatch = {
                        showMetadataMatches = true
                        vm.startMetadataMatch()
                    },
                    onAudiobookshelfHistory = {
                        showHistoryDialog = true
                        vm.prepareAudiobookshelfHistory()
                    },
                    onLinkEditions = {
                        if (supportsEditionLinking(b)) {
                            showLinkDialog = true
                        }
                        vm.prepareEditionLinking()
                    },
                    canManageBookOrbitCollections = bookOrbitCollections.isNotEmpty(),
                    onBookOrbitCollections = { showBookOrbitCollections = true },
                    isFavorite = favorite,
                    isForLater = forLater,
                    onToggleFavorite = { vm.toggleSaved(b, SavedBookList.FAVORITES) },
                    onToggleForLater = { vm.toggleSaved(b, SavedBookList.LATER) },
                    onCopy = if (copyDestinations.isEmpty()) null else ({ copyShown = true }),
                    onGrimmoryUpload = if (uploadServers.isNotEmpty() && transfer?.active != true && b.uniqueKey == initial.uniqueKey) {
                        { vm.clearGrimmoryResult(); uploadShown = true }
                    } else null,
                    onSendToReader = if (roomDeliveryOffered) ({ roomDeliveryShown = true }) else null,
                    onDelete = { showDeleteConfirm = true },
                    onSharePosition = { sharePositionShown = true },
                )
            }
            (savedSyncErrors[b.uniqueKey] ?: b.connectionId?.let { savedSyncErrors[it] })?.let { message ->
                item {
                    Text(
                        message,
                        style = HearthText.Caption,
                        color = palette.statusError,
                        modifier = Modifier.padding(horizontal = Hearth.Spacing.XXL, vertical = Hearth.Spacing.S),
                    )
                }
            }
            if (personalRatingSupported) {
                item {
                    val pendingRating = pendingEdits.firstOrNull { it.kind == PendingBookMutationKind.RATING }
                    PersonalRatingSection(
                        rating = pendingRating?.value?.toIntOrNull() ?: b.personalRating?.roundToInt(),
                        sourceName = b.source.displayName,
                        updating = personalRatingUpdating,
                        sync = pendingRating?.let { bookEditSyncStatus(it, b.source.displayName) },
                        onRate = vm::setPersonalRating,
                        onRetry = { vm.retryEdit(PendingBookMutationKind.RATING) },
                        onDiscard = { vm.discardEdit(PendingBookMutationKind.RATING) },
                    )
                }
            }
            val pendingStatus = pendingEdits.firstOrNull { it.kind == PendingBookMutationKind.READ_STATUS }
            if (readStatusOptions.isNotEmpty() || pendingStatus != null) {
                item {
                    ReadingStatusSection(
                        options = readStatusOptions,
                        current = displayedReadStatus(pendingStatus, b.serverReadStatus, b.isFinished),
                        sourceName = b.source.displayName,
                        updating = readStatusUpdating,
                        sync = pendingStatus?.let { bookEditSyncStatus(it, b.source.displayName) },
                        onSelect = vm::setReadStatus,
                        onRetry = { vm.retryEdit(PendingBookMutationKind.READ_STATUS) },
                        onDiscard = { vm.discardEdit(PendingBookMutationKind.READ_STATUS) },
                    )
                }
            }
            b.description?.let { stripHtml(it) }?.takeIf { it.isNotBlank() }?.let { item { DetailDescription(it) } }
            item { AboutGrid(b, onOpenFilter) }
            if (b.mediaType == AppMediaType.AUDIOBOOK || b.hasAudio) {
                item {
                    ChaptersSection(
                        b = b,
                        chapters = chapters,
                        loading = chaptersLoading,
                        failed = chaptersFailed,
                        onRetry = vm::retryChapters,
                        onListenAt = onListenAt,
                        canSeparate = vm::canSeparateChapter,
                        onSeparate = { chapter -> vm.separateChapter(chapter, onBack) },
                    )
                }
            }
            val notebookBook = b.takeIf { it.mediaType == AppMediaType.EBOOK } ?: linkedEbook
            if (readingEnabled && onOpenNotebook != null && notebookBook != null && notebookBook.primaryFileType.equals("EPUB", ignoreCase = true)) {
                item {
                    com.enve.hearth.design.QuietButton(
                        "Open notebook",
                        onClick = { onOpenNotebook(notebookBook) },
                        modifier = Modifier.padding(horizontal = Hearth.Spacing.XL),
                    )
                }
            }
            item {
                AnnotationsSection(
                    annotations = annotations,
                    filter = annotationFilter,
                    query = annotationQuery,
                    tagsFor = vm::tagsFor,
                    onFilterChange = { annotationFilter = it },
                    onQueryChange = { annotationQuery = it },
                    canJump = canJumpTo,
                    onJump = { onOpenAnnotation(b, it) },
                    onEdit = { editingAnnotation = it },
                )
            }
            if (inSeries.filter != null && (seriesShelf.isNotEmpty() || inSeries.loading || inSeries.failed)) {
                item {
                    DetailSeriesShelf(
                        current = b,
                        books = seriesShelf,
                        unavailableKeys = inSeries.unavailableKeys,
                        loading = inSeries.loading,
                        failed = inSeries.failed,
                        onRetry = vm::retrySeries,
                        onOpen = onOpenBook,
                    )
                }
            }
            if (relatedShelf.isNotEmpty()) {
                item { BookShelfRow(relatedShelfTitle(b.source), relatedShelf, onOpenBook) }
            }
            bookOrbitRelated?.let { related ->
                val openFromBookOrbit: (Int) -> Unit = { id -> vm.openBookOrbitBook(id, onOpenBook) }
                if (related.seriesBooks.isNotEmpty()) {
                    item { RelatedShelf("More in this series", related.seriesBooks, openFromBookOrbit) }
                }
                if (related.authorBooks.isNotEmpty()) {
                    item { RelatedShelf("More by this author", related.authorBooks, openFromBookOrbit) }
                }
                if (related.recommendations.isNotEmpty()) {
                    item { RelatedShelf("${b.source.displayName} recommends", related.recommendations, openFromBookOrbit) }
                }
            }
        }
        LaunchedEffect(notice) {
            if (notice != null) {
                kotlinx.coroutines.delay(4000)
                vm.dismissNotice()
            }
        }
        CalmEntrance(notice, Modifier.align(Alignment.BottomCenter).padding(bottom = LocalMantelInset.current)) { msg ->
            Box(
                Modifier
                    .semantics { liveRegion = LiveRegionMode.Polite }
                    .padding(horizontal = Hearth.Spacing.XL)
                    .clip(RoundedCornerShape(999.dp))
                    .background(palette.bgElevated)
                    .border(1.dp, palette.hairline, RoundedCornerShape(999.dp))
                    .padding(horizontal = Hearth.Spacing.L, vertical = Hearth.Spacing.S),
            ) {
                Text(msg, style = HearthText.Caption, color = palette.text)
            }
        }
        if (showEditMetadata) {
            MetadataEditDialog(
                book = b,
                onDismiss = { showEditMetadata = false },
                onSave = { edit ->
                    showEditMetadata = false
                    vm.saveMetadata(edit)
                },
            )
        }
        if (showMetadataMatches) {
            MetadataMatchDialog(
                query = metadataQuery,
                matches = metadataMatches,
                searching = metadataSearching,
                onQueryChange = vm::searchMetadata,
                onApply = { match ->
                    showMetadataMatches = false
                    vm.applyMetadataMatch(match)
                },
                onDismiss = { showMetadataMatches = false },
            )
        }
        if (showHistoryDialog) {
            AudiobookshelfHistoryDialog(
                currentTarget = historyTarget,
                query = historyQuery,
                candidates = historyCandidates,
                loading = historyCandidatesLoading,
                onQueryChange = vm::updateAudiobookshelfHistoryQuery,
                onLink = { target ->
                    showHistoryDialog = false
                    selectedHistoryTarget = target
                },
                onUnlink = {
                    showHistoryDialog = false
                    vm.unlinkAudiobookshelfHistory()
                },
                onDismiss = { showHistoryDialog = false },
            )
        }
        selectedHistoryTarget?.let { selected ->
            AlertDialog(
                onDismissRequest = { selectedHistoryTarget = null },
                title = { Text("Confirm listening history") },
                text = { Text("Share local Grimmory listening for this book with Audiobookshelf account ${selected.accountName} and item ${selected.book.title}? Older sessions on this connection may belong to a previous account.") },
                confirmButton = {
                    TextButton(onClick = {
                        vm.linkAudiobookshelfHistory(selected.book, includePast = false)
                        selectedHistoryTarget = null
                    }) { Text("Start now") }
                },
                dismissButton = {
                    Row {
                        TextButton(onClick = {
                            vm.linkAudiobookshelfHistory(selected.book, includePast = true)
                            selectedHistoryTarget = null
                        }) { Text("Include past sessions") }
                        TextButton(onClick = { selectedHistoryTarget = null }) { Text("Cancel") }
                    }
                },
            )
        }
        if (showLinkDialog) {
            EditionLinkDialog(
                book = b,
                currentLinked = when (b.mediaType) {
                    AppMediaType.EBOOK -> linkedAudiobook
                    AppMediaType.AUDIOBOOK -> linkedEbook
                    else -> null
                },
                query = linkCandidateQuery,
                candidates = linkCandidates,
                loading = linkCandidatesLoading,
                onQueryChange = vm::updateLinkCandidateQuery,
                onLink = { candidate ->
                    showLinkDialog = false
                    vm.linkEditionTo(candidate)
                },
                onUnlink = {
                    showLinkDialog = false
                    vm.unlinkEdition()
                },
                onDismiss = { showLinkDialog = false },
            )
        }
        if (showDeleteConfirm) {
            AlertDialog(
                onDismissRequest = { showDeleteConfirm = false },
                title = { Text("Delete from library") },
                text = { Text("This can permanently remove local files from Enve's library. Server books will not be deleted.") },
                confirmButton = {
                    TextButton(onClick = {
                        showDeleteConfirm = false
                        vm.deleteFromLibrary(onBack)
                    }) { Text("Delete") }
                },
                dismissButton = {
                    TextButton(onClick = { showDeleteConfirm = false }) { Text("Cancel") }
                },
            )
        }
        if (showBookOrbitCollections) {
            BookOrbitMembershipDialog(
                book = b,
                memberships = bookOrbitCollections,
                onDismiss = { showBookOrbitCollections = false },
                onChange = vm::setBookOrbitCollectionMembership,
            )
        }
        editingAnnotation?.let { annotation ->
            AnnotationEditDialog(
                annotation = annotation,
                currentTags = vm.tagsFor(annotation),
                knownTags = knownTags,
                onDismiss = { editingAnnotation = null },
                onJump = {
                    editingAnnotation = null
                    onOpenAnnotation(b, annotation)
                }.takeIf { canJumpTo(annotation) },
                onSave = { style, colorHex, note, tags ->
                    editingAnnotation = null
                    vm.saveAnnotation(annotation, style, colorHex, note, tags)
                },
                onDelete = {
                    editingAnnotation = null
                    vm.deleteAnnotation(annotation)
                },
            )
        }
    }
}

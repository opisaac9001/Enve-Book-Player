package com.enve.hearth.detail

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.enve.core.data.local.PendingBookMutation
import com.enve.core.data.local.PendingBookMutationKind
import com.enve.core.data.model.AnnotationStyle
import com.enve.core.data.model.AppMediaType
import com.enve.core.data.model.Book
import com.enve.core.data.model.BookSource
import com.enve.core.data.model.Chapter
import com.enve.core.data.model.ReaderAnnotation
import com.enve.engine.annotations.AnnotationsFacade
import com.enve.engine.bookorbit.BookOrbitFacade
import com.enve.engine.bookorbit.BookOrbitRelated
import com.enve.engine.library.GrimmoryUploadException
import com.enve.engine.library.GrimmoryUploadFacade
import com.enve.engine.library.BookEditOutcome
import com.enve.engine.library.LibraryFacade
import com.enve.hearth.library.RelatedBooks
import com.enve.hearth.library.matches
import com.enve.hearth.library.relatedBookState
import com.enve.hearth.library.seriesFilter
import com.enve.hearth.library.seriesPlaybackOrder
import com.enve.engine.library.PendingBookMutationsFacade
import com.enve.engine.library.SavedBookList
import com.enve.engine.library.SavedBooksFacade
import com.enve.engine.servertools.ServerToolsFacade
import com.enve.engine.library.LibraryDownloadState
import com.enve.engine.library.LibraryDownloadStatus
import com.enve.engine.library.LibraryLinkCandidate
import com.enve.engine.library.LibraryOfflineReadiness
import com.enve.engine.library.AudiobookshelfHistoryCandidate
import com.enve.engine.library.LibraryMetadataEdit
import com.enve.engine.library.LibraryMetadataMatch
import com.enve.engine.library.BookOrbitCollectionMembership
import com.enve.engine.prefs.PreferencesFacade
import com.enve.hearth.MarkUnreadAction
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class HearthDetailViewModel @Inject constructor(
    private val library: LibraryFacade,
    private val savedBooks: SavedBooksFacade,
    private val annotationsFacade: AnnotationsFacade,
    private val bookOrbit: BookOrbitFacade,
    private val serverTools: ServerToolsFacade,
    private val markUnreadAction: MarkUnreadAction,
    private val bookEdits: PendingBookMutationsFacade,
    preferences: PreferencesFacade,
    internal val storytellerCopy: com.enve.engine.library.StorytellerBookCopy,
    val grimmoryUpload: GrimmoryUploadFacade,
    internal val playback: com.enve.engine.playback.PlaybackFacade,
    private val roomDeliveryFacade: com.enve.engine.delivery.RoomDeliveryFacade,
) : ViewModel() {
    internal val roomDelivery = RoomDelivery(roomDeliveryFacade, viewModelScope)

    internal suspend fun offersRoomDelivery(book: Book): Boolean = roomDeliveryFacade.isAvailable(listOf(book))

    val readingEnabled: StateFlow<Boolean> =
        preferences.readingEnabled.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), true)
    val saved = savedBooks.saved
    val savedSyncErrors = savedBooks.syncErrors

    fun isSaved(book: Book, list: SavedBookList): Boolean = savedBooks.contains(book, list)

    fun toggleSaved(book: Book, list: SavedBookList) {
        viewModelScope.launch { savedBooks.toggle(book, list) }
    }
    private val _book = MutableStateFlow<Book?>(null)
    val book: StateFlow<Book?> = _book

    private val _detail = MutableStateFlow<Book?>(null)
    private val _linkedAudiobook = MutableStateFlow<Book?>(null)
    val linkedAudiobook: StateFlow<Book?> = _linkedAudiobook
    private val _linkedEbook = MutableStateFlow<Book?>(null)
    val linkedEbook: StateFlow<Book?> = _linkedEbook
    private val _counterpartDownloadState = MutableStateFlow(LibraryDownloadState())
    val counterpartDownloadState: StateFlow<LibraryDownloadState> = _counterpartDownloadState
    private val _downloadState = MutableStateFlow(LibraryDownloadState())
    val downloadState: StateFlow<LibraryDownloadState> = _downloadState
    val editionDownloadStates: StateFlow<Map<String, LibraryDownloadState>> = combine(
        _book,
        _downloadState,
        _linkedAudiobook,
        _linkedEbook,
        _counterpartDownloadState,
    ) { book, state, audiobook, ebook, counterpartState ->
        buildMap {
            (audiobook ?: ebook)?.let { put(it.uniqueKey, counterpartState) }
            book?.let { put(it.uniqueKey, state) }
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyMap())
    private var detailJob: Job? = null
    private val seriesRetries = MutableStateFlow(0)
    @OptIn(ExperimentalCoroutinesApi::class)
    internal val inSeries: StateFlow<RelatedBooks> = combine(
        _book,
        library.relatedBookState(_book.seriesFilter(), preferences, includeLinkedEditions = false, retries = seriesRetries),
    ) { current, related ->
        val filter = related.filter
        if (current == null || filter == null || !filter.matches(current)) RelatedBooks(null, emptyList())
        else related.copy(books = seriesPlaybackOrder(related.books.filter { it.uniqueKey != current.uniqueKey && filter.matches(it) }))
    }.distinctUntilChanged().flatMapLatest { related ->
        if (related.books.isEmpty()) return@flatMapLatest flowOf(related)
        library.offlineReadiness(related.books).map { readiness ->
            val unavailable = related.books.filter { book ->
                val state = readiness[book.uniqueKey]
                state == null || (!state.canRead && !state.canListen)
            }.mapTo(mutableSetOf(), Book::uniqueKey)
            related.copy(unavailableKeys = unavailable)
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), RelatedBooks(null, emptyList()))

    fun retrySeries() {
        seriesRetries.update { it + 1 }
    }
    private val _chapters = MutableStateFlow<List<Chapter>>(emptyList())
    val chapters: StateFlow<List<Chapter>> = _chapters
    private val _chaptersLoading = MutableStateFlow(false)
    val chaptersLoading: StateFlow<Boolean> = _chaptersLoading
    private val _chaptersFailed = MutableStateFlow(false)
    val chaptersFailed: StateFlow<Boolean> = _chaptersFailed
    private val _notice = MutableStateFlow<String?>(null)
    val notice: StateFlow<String?> = _notice
    private val _metadataEditSupported = MutableStateFlow(false)
    val metadataEditSupported: StateFlow<Boolean> = _metadataEditSupported
    private val _personalRatingSupported = MutableStateFlow(false)
    val personalRatingSupported: StateFlow<Boolean> = _personalRatingSupported
    private val _personalRatingUpdating = MutableStateFlow(false)
    val personalRatingUpdating: StateFlow<Boolean> = _personalRatingUpdating
    private val _readStatusOptions = MutableStateFlow<List<String>>(emptyList())
    val readStatusOptions: StateFlow<List<String>> = _readStatusOptions
    private val _readStatusUpdating = MutableStateFlow(false)
    val readStatusUpdating: StateFlow<Boolean> = _readStatusUpdating
    val pendingEdits: StateFlow<List<PendingBookMutation>> = combine(_book, bookEdits.pending) { current, pending ->
        if (current == null) emptyList() else pending.filter { it.targets(current) }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    private val _metadataQuery = MutableStateFlow("")
    val metadataQuery: StateFlow<String> = _metadataQuery
    private val _metadataMatches = MutableStateFlow<List<LibraryMetadataMatch>>(emptyList())
    val metadataMatches: StateFlow<List<LibraryMetadataMatch>> = _metadataMatches
    private val _metadataSearching = MutableStateFlow(false)
    val metadataSearching: StateFlow<Boolean> = _metadataSearching
    private val _linkCandidateQuery = MutableStateFlow("")
    val linkCandidateQuery: StateFlow<String> = _linkCandidateQuery
    private val _linkCandidates = MutableStateFlow<List<LibraryLinkCandidate>>(emptyList())
    val linkCandidates: StateFlow<List<LibraryLinkCandidate>> = _linkCandidates
    private val _linkCandidatesLoading = MutableStateFlow(false)
    val linkCandidatesLoading: StateFlow<Boolean> = _linkCandidatesLoading
    private val _annotations = MutableStateFlow<List<ReaderAnnotation>>(emptyList())
    val annotations: StateFlow<List<ReaderAnnotation>> = _annotations
    private val _knownTags = MutableStateFlow<List<String>>(emptyList())
    val knownTags: StateFlow<List<String>> = _knownTags
    private val _bookOrbitCollections = MutableStateFlow<List<BookOrbitCollectionMembership>>(emptyList())
    val bookOrbitCollections: StateFlow<List<BookOrbitCollectionMembership>> = _bookOrbitCollections
    private val _bookOrbitRelated = MutableStateFlow<BookOrbitRelated?>(null)
    val bookOrbitRelated: StateFlow<BookOrbitRelated?> = _bookOrbitRelated
    private val _relatedBooks = MutableStateFlow<List<Book>>(emptyList())
    val relatedBooks: StateFlow<List<Book>> = _relatedBooks

    @OptIn(ExperimentalCoroutinesApi::class)
    val offlineReadiness: StateFlow<Map<String, LibraryOfflineReadiness>> =
        combine(_book, _linkedAudiobook, _linkedEbook) { book, audiobook, ebook -> listOfNotNull(book, audiobook, ebook) }
            .distinctUntilChanged()
            .flatMapLatest(library::offlineReadiness)
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyMap())

    private var loadedKey: String? = null
    private var watchJob: Job? = null
    private var downloadJob: Job? = null
    private var counterpartDownloadJob: Job? = null
    private var chaptersJob: Job? = null
    private var annotationsJob: Job? = null
    private var tagsJob: Job? = null
    private var linkCandidatesJob: Job? = null
    private var historyCandidatesJob: Job? = null
    private val _historyTarget = MutableStateFlow<Book?>(null)
    val historyTarget: StateFlow<Book?> = _historyTarget
    private val _historyQuery = MutableStateFlow("")
    val historyQuery: StateFlow<String> = _historyQuery
    private val _historyCandidates = MutableStateFlow<List<AudiobookshelfHistoryCandidate>>(emptyList())
    val historyCandidates: StateFlow<List<AudiobookshelfHistoryCandidate>> = _historyCandidates
    private val _historyCandidatesLoading = MutableStateFlow(false)
    val historyCandidatesLoading: StateFlow<Boolean> = _historyCandidatesLoading

    fun load(initial: Book) {
        viewModelScope.launch { savedBooks.refresh() }
        if (loadedKey == initial.uniqueKey) return
        loadedKey = initial.uniqueKey
        _book.value = initial
        _linkedAudiobook.value = null
        _linkedEbook.value = null
        counterpartDownloadJob?.cancel()
        _counterpartDownloadState.value = LibraryDownloadState()
        _linkCandidateQuery.value = ""
        _linkCandidates.value = emptyList()
        _linkCandidatesLoading.value = false
        historyCandidatesJob?.cancel()
        _historyTarget.value = null
        _historyQuery.value = ""
        _historyCandidates.value = emptyList()
        _historyCandidatesLoading.value = false
        chaptersJob?.cancel()
        linkCandidatesJob?.cancel()
        _chapters.value = emptyList()
        _chaptersFailed.value = false
        _chaptersLoading.value = false
        _metadataEditSupported.value = false
        _personalRatingSupported.value = library.supportsPersonalRating(initial)
        _personalRatingUpdating.value = false
        _readStatusOptions.value = bookEdits.readStatusOptions(initial)
        _readStatusUpdating.value = false
        _metadataQuery.value = ""
        _metadataMatches.value = emptyList()
        _metadataSearching.value = false
        _downloadState.value = LibraryDownloadState()
        _annotations.value = emptyList()
        _detail.value = null
        _bookOrbitCollections.value = emptyList()
        _bookOrbitRelated.value = null
        _relatedBooks.value = emptyList()

        watchJob?.cancel()
        watchJob = viewModelScope.launch {
            library.bookByKeyFlow(initial.uniqueKey).filterNotNull().collect { cached ->
                _book.value = mergeBookDetail(cached, _detail.value ?: initial)
            }
        }

        detailJob?.cancel()
        detailJob = viewModelScope.launch {
            try {
                library.displayBookDetails(initial).collect { detail ->
                    if (loadedKey != initial.uniqueKey) return@collect
                    _detail.value = detail
                    _book.value = _book.value?.let { mergeBookDetail(it, detail) }
                }
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                if (loadedKey == initial.uniqueKey) _notice.value = "Couldn’t load book details."
            }
        }
        refreshLinkedEditions(initial)
        downloadJob?.cancel()
        downloadJob = viewModelScope.launch {
            library.downloadState(initial).collect { _downloadState.value = it }
        }
        annotationsJob?.cancel()
        annotationsJob = viewModelScope.launch {
            annotationsFacade.annotationsForBook(initial).collect { _annotations.value = it }
        }
        if (tagsJob == null) {
            tagsJob = viewModelScope.launch {
                annotationsFacade.knownTags.collect { _knownTags.value = it }
            }
        }
        viewModelScope.launch {
            annotationsFacade.refresh(initial)
        }
        if (initial.mediaType == AppMediaType.AUDIOBOOK || initial.hasAudio) {
            fetchChapters(initial)
        }
        viewModelScope.launch {
            _metadataEditSupported.value = library.supportsMetadataEdit(initial)
        }
        if (initial.source.usesLibraryApi) {
            viewModelScope.launch {
                _bookOrbitCollections.value = library.bookOrbitCollectionsForBook(initial)
            }
            viewModelScope.launch {
                val related = try {
                    bookOrbit.related(initial)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    null
                }
                if (loadedKey == initial.uniqueKey) {
                    _bookOrbitRelated.value = related?.takeUnless(BookOrbitRelated::isEmpty)
                }
            }
        }
        if (initial.source == BookSource.GRIMMORY || initial.source == BookSource.SILO) {
            viewModelScope.launch {
                val related = try {
                    serverTools.relatedBooks(initial, RELATED_BOOK_LIMIT)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    emptyList()
                }
                if (loadedKey == initial.uniqueKey) {
                    _relatedBooks.value = related
                }
            }
        }
    }

    fun openBookOrbitBook(bookId: Int, onOpened: (Book) -> Unit) {
        val connectionId = _book.value?.connectionId ?: return
        viewModelScope.launch {
            val book = try {
                bookOrbit.openBook(connectionId, bookId)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
            if (book == null) {
                _notice.value = "Couldn't open that book from your server."
            } else {
                onOpened(book)
            }
        }
    }

    fun setBookOrbitCollectionMembership(collectionKey: String, containsBook: Boolean) {
        val book = _book.value ?: return
        val membership = _bookOrbitCollections.value.firstOrNull { it.collection.key == collectionKey } ?: return
        if (offlineReadiness.value[book.uniqueKey]?.serverWrites == false) return
        viewModelScope.launch {
            val success = if (containsBook) {
                library.addBookToBookOrbitCollection(membership.collection, book)
            } else {
                library.removeBookFromBookOrbitCollection(membership.collection, book)
            }
            if (success) {
                _bookOrbitCollections.value = _bookOrbitCollections.value.map {
                    if (it.collection.key == collectionKey) it.copy(containsBook = containsBook) else it
                }
            } else {
                _notice.value = "Couldn't update the collection. Check your account permissions."
            }
        }
    }

    fun retryChapters() {
        _book.value?.let(::fetchChapters)
    }

    fun canSeparateChapter(chapter: Chapter): Boolean {
        val book = _book.value ?: return false
        return chapter in _chapters.value &&
            _chapters.value.size > 1 &&
            (book.source == BookSource.LOCAL || book.source == BookSource.SMB)
    }

    fun separateChapter(chapter: Chapter, onSeparated: () -> Unit) {
        val book = _book.value ?: return
        if (!canSeparateChapter(chapter)) return
        viewModelScope.launch {
            if (library.separateAudiobookChapter(book, chapter)) {
                onSeparated()
            } else {
                _notice.value = "Couldn't separate \"${chapter.title}\" into its own book."
            }
        }
    }

    fun fetchChaptersFromMenu() {
        val b = _book.value ?: return
        fetchChapters(b, forceEmbedded = true)
        _notice.value = "Fetching chapters for \"${b.title}\"."
    }

    private fun fetchChapters(book: Book, forceEmbedded: Boolean = false) {
        chaptersJob?.cancel()
        chaptersJob = viewModelScope.launch {
            _chaptersLoading.value = true
            val result = library.chapters(book, forceEmbedded = forceEmbedded)

            if (loadedKey != book.uniqueKey) return@launch
            _chapters.value = result.orEmpty()
            _chaptersFailed.value = result == null
            _chaptersLoading.value = false
        }
    }

    fun toggleFinished() {
        val b = _book.value ?: return
        val target = !b.isFinished
        _book.value = b.copy(isFinished = target)
        viewModelScope.launch {
            if (!library.setFinished(b, target)) {

                if (loadedKey == b.uniqueKey) {
                    _book.value = library.book(b.id) ?: b
                    _notice.value = "Couldn't update \"${b.title}\" on the server."
                }
            }
        }
    }

    fun setPersonalRating(rating: Int) {
        val current = _book.value ?: return
        if (!_personalRatingSupported.value) return
        val normalized = rating.coerceIn(1, 5)
        val previous = current.personalRating
        _book.value = current.copy(personalRating = normalized.toFloat())
        _personalRatingUpdating.value = true
        viewModelScope.launch {
            try {
                val outcome = bookEdits.setPersonalRating(current, normalized)
                if (loadedKey == current.uniqueKey) {
                    if (outcome == BookEditOutcome.NOT_SAVED) _book.value = _book.value?.copy(personalRating = previous)
                    _notice.value = bookEditNotice("Rating", current.source.displayName, outcome)
                }
            } finally {
                _personalRatingUpdating.value = false
            }
        }
    }

    fun setReadStatus(status: String) {
        val current = _book.value ?: return
        if (status !in _readStatusOptions.value) return
        val previous = current
        _book.value = current.copy(serverReadStatus = status, isFinished = status in FINISHED_READ_STATUSES)
        _readStatusUpdating.value = true
        viewModelScope.launch {
            try {
                val outcome = bookEdits.setReadStatus(current, status)
                if (loadedKey == current.uniqueKey) {
                    if (outcome == BookEditOutcome.NOT_SAVED) {
                        _book.value = _book.value?.copy(
                            serverReadStatus = previous.serverReadStatus,
                            isFinished = previous.isFinished,
                        )
                    }
                    _notice.value = bookEditNotice("Reading status", current.source.displayName, outcome)
                }
            } finally {
                _readStatusUpdating.value = false
            }
        }
    }

    fun retryEdit(kind: PendingBookMutationKind) {
        val current = _book.value ?: return
        val mutation = pendingEdits.value.firstOrNull { it.kind == kind } ?: return
        viewModelScope.launch {
            val outcome = bookEdits.retry(mutation)
            if (loadedKey == current.uniqueKey) {
                _notice.value = bookEditNotice(kind.subject(), current.source.displayName, outcome)
            }
        }
    }

    fun discardEdit(kind: PendingBookMutationKind) {
        val current = _book.value ?: return
        val mutation = pendingEdits.value.firstOrNull { it.kind == kind } ?: return
        viewModelScope.launch {
            bookEdits.discard(mutation)
            if (loadedKey == current.uniqueKey) {
                _notice.value = "Unsynced change discarded. ${current.source.displayName}'s value returns on the next refresh."
            }
        }
    }

    private fun PendingBookMutationKind.subject(): String = when (this) {
        PendingBookMutationKind.RATING -> "Rating"
        PendingBookMutationKind.READ_STATUS -> "Reading status"
    }

    private val _grimmoryTransfer = MutableStateFlow<GrimmoryTransfer?>(null)
    internal val grimmoryTransfer: StateFlow<GrimmoryTransfer?> = _grimmoryTransfer

    internal fun clearGrimmoryResult() {
        if (_grimmoryTransfer.value?.active != true) _grimmoryTransfer.value = null
    }

    internal fun uploadToGrimmory(book: Book, server: String, library: String, path: String) {
        val previous = _grimmoryTransfer.value
        if (previous?.active == true || (previous?.bookKey == book.uniqueKey && previous.accepted)) return
        val transfer = GrimmoryTransfer(book.uniqueKey)
        _grimmoryTransfer.value = transfer
        viewModelScope.launch {
            try {
                grimmoryUpload.upload(book, server, library, path) { fraction ->
                    _grimmoryTransfer.value = transfer.copy(percent = (fraction * 100).toInt().coerceIn(0, 100))
                }
                _grimmoryTransfer.value = transfer.copy(accepted = true)
            } catch (error: CancellationException) {
                throw error
            } catch (error: GrimmoryUploadException) {
                _grimmoryTransfer.value = transfer.copy(error = error.message ?: "Grimmory could not accept this EPUB.")
            } catch (_: Exception) {
                _grimmoryTransfer.value = transfer.copy(error = "Couldn’t confirm the upload. Check the Grimmory library before retrying.")
            }
        }
    }

    fun dismissNotice() {
        _notice.value = null
    }

    fun mediumUnavailable(book: Book, listen: Boolean) {
        _notice.value = mediumUnavailableMessage(book, listen)
    }

    fun toggleDownload() {
        val b = _book.value ?: return
        val state = _downloadState.value
        toggleDownload(b, state)
    }

    fun toggleCounterpartDownload() {
        val counterpart = _linkedAudiobook.value ?: _linkedEbook.value ?: return
        toggleDownload(counterpart, _counterpartDownloadState.value)
    }

    fun toggleDownload(edition: Book) {
        toggleDownload(edition, editionDownloadStates.value[edition.uniqueKey] ?: LibraryDownloadState())
    }

    private fun toggleDownload(b: Book, state: LibraryDownloadState) {
        if (b.isDownloaded || state.status == LibraryDownloadStatus.COMPLETED) return
        if (!state.isActive && offlineReadiness.value[b.uniqueKey]?.server == false) {
            _notice.value = "\"${b.title}\" can't download while its source is disabled or removed."
            return
        }
        viewModelScope.launch {
            try {
                if (state.isActive) {
                    library.removeDownload(b)
                    _notice.value = "Cancelled download for \"${b.title}\"."
                } else {
                    library.download(b)
                    _notice.value = "Download started for \"${b.title}\"."
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                _notice.value = "Couldn't update the download for \"${b.title}\"."
            }
        }
    }

    fun removeDownload() {
        val b = _book.value ?: return
        removeDownload(b)
    }

    fun removeCounterpartDownload() {
        val counterpart = _linkedAudiobook.value ?: _linkedEbook.value ?: return
        removeDownload(counterpart)
    }

    fun removeDownload(b: Book) {
        viewModelScope.launch {
            try {
                library.removeDownload(b)
                _notice.value = "Removed download for \"${b.title}\"."
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                _notice.value = "Couldn't remove the download for \"${b.title}\"."
            }
        }
    }

    fun hide() {
        val b = _book.value ?: return
        viewModelScope.launch { library.setHidden(b.id, true) }
    }

    fun resetProgress() {
        val b = _book.value ?: return
        _book.value = b.copy(currentTime = 0, readProgress = 0f, epubProgress = 0f)
        viewModelScope.launch { library.resetProgress(b) }
    }

    fun markUnread() {
        val b = _book.value ?: return
        _book.value = b.copy(currentTime = 0, readProgress = 0f, epubProgress = 0f, isFinished = false)
        viewModelScope.launch { markUnreadAction(b) }
    }

    fun saveMetadata(edit: LibraryMetadataEdit) {
        val b = _book.value ?: return
        if (edit.title.isBlank()) {
            _notice.value = "Title can't be empty."
            return
        }
        viewModelScope.launch {
            val updated = library.updateMetadata(b, edit)
            if (updated != null) {
                if (loadedKey == b.uniqueKey) _book.value = updated
                _notice.value = "Updated metadata for \"${updated.title}\"."
            } else {
                _notice.value = "Metadata editing isn't available for \"${b.title}\"."
            }
        }
    }

    fun metadataEditUnavailable() {
        val b = _book.value ?: return
        _notice.value = "Metadata editing isn't available for ${b.source.displayName} books."
    }

    fun startMetadataMatch() {
        val b = _book.value ?: return
        val query = library.defaultMetadataMatchQuery(b)
        _metadataQuery.value = query
        searchMetadata(query)
    }

    fun searchMetadata(query: String) {
        val b = _book.value ?: return
        _metadataQuery.value = query
        viewModelScope.launch {
            _metadataSearching.value = true
            runCatching { library.searchMetadataMatches(b, query) }
                .onSuccess { matches ->
                    _metadataMatches.value = matches
                    if (matches.isEmpty()) _notice.value = "No metadata matches found."
                }
                .onFailure {
                    _metadataMatches.value = emptyList()
                    _notice.value = "Couldn't search metadata matches."
                }
            _metadataSearching.value = false
        }
    }

    fun applyMetadataMatch(match: LibraryMetadataMatch) {
        val b = _book.value ?: return
        viewModelScope.launch {
            val updated = library.applyMetadataMatch(b, match)
            if (updated != null) {
                if (loadedKey == b.uniqueKey) _book.value = updated
                _notice.value = "Applied metadata match for \"${updated.title}\"."
            } else {
                _notice.value = "Couldn't apply that metadata match."
            }
        }
    }

    fun prepareAudiobookshelfHistory() {
        val source = _book.value ?: return
        if (source.source != BookSource.GRIMMORY || source.mediaType != AppMediaType.AUDIOBOOK) return
        _historyQuery.value = ""
        viewModelScope.launch {
            _historyTarget.value = library.linkedAudiobookshelfHistoryTarget(source)
        }
        loadHistoryCandidates(source, "")
    }

    fun updateAudiobookshelfHistoryQuery(query: String) {
        val source = _book.value ?: return
        _historyQuery.value = query
        loadHistoryCandidates(source, query)
    }

    fun linkAudiobookshelfHistory(target: Book, includePast: Boolean) {
        val source = _book.value ?: return
        viewModelScope.launch {
            try {
                val linked = library.linkAudiobookshelfHistory(source, target, includePast)
                if (loadedKey == source.uniqueKey) {
                    _historyTarget.value = if (linked) target else _historyTarget.value
                    _notice.value = if (linked) "Listening history linked to ${target.title}." else "Couldn't verify the Audiobookshelf account and book."
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                _notice.value = "Couldn't link listening history right now."
            }
        }
    }

    fun unlinkAudiobookshelfHistory() {
        val source = _book.value ?: return
        viewModelScope.launch {
            if (library.unlinkAudiobookshelfHistory(source)) {
                _historyTarget.value = null
                _notice.value = "Stopped sharing this book's listening history."
            }
        }
    }

    private fun loadHistoryCandidates(source: Book, query: String) {
        historyCandidatesJob?.cancel()
        historyCandidatesJob = viewModelScope.launch {
            _historyCandidatesLoading.value = true
            try {
                val matches = library.audiobookshelfHistoryCandidates(source, query)
                if (loadedKey == source.uniqueKey) _historyCandidates.value = matches
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                if (loadedKey == source.uniqueKey) _notice.value = "Couldn't load Audiobookshelf books."
            } finally {
                if (loadedKey == source.uniqueKey) _historyCandidatesLoading.value = false
            }
        }
    }

    fun prepareEditionLinking() {
        val b = _book.value ?: return
        if (!supportsEditionLinking(b)) {
            _notice.value = "Linking is only available for ebooks and audiobooks."
            return
        }
        _linkCandidateQuery.value = ""
        refreshLinkedEditions(b)
        loadLinkCandidates(b, query = "")
    }

    fun updateLinkCandidateQuery(query: String) {
        val b = _book.value ?: return
        _linkCandidateQuery.value = query
        if (!supportsEditionLinking(b)) return
        loadLinkCandidates(b, query)
    }

    fun linkEditionTo(candidate: LibraryLinkCandidate) {
        val b = _book.value ?: return
        viewModelScope.launch {
            if (library.linkEditions(b, candidate.book)) {
                refreshLinkedEditions(b)
                loadLinkCandidates(b, _linkCandidateQuery.value)
                _notice.value = "Linked \"${b.title}\" with \"${candidate.book.title}\"."
            } else {
                _notice.value = "Couldn't link those editions."
            }
        }
    }

    fun unlinkEdition() {
        val b = _book.value ?: return
        viewModelScope.launch {
            if (library.unlinkEditions(b)) {
                refreshLinkedEditions(b)
                loadLinkCandidates(b, _linkCandidateQuery.value)
                _notice.value = "Removed the linked edition for \"${b.title}\"."
            } else {
                _notice.value = "Couldn't remove that edition link."
            }
        }
    }

    fun deleteFromLibrary(onDeleted: () -> Unit) {
        val b = _book.value ?: return
        viewModelScope.launch {
            if (library.deleteFromLibrary(b)) {
                _notice.value = "Deleted \"${b.title}\" from the library."
                onDeleted()
            } else {
                _notice.value = "Delete is only available for local files. Use Hide from library for server books."
            }
        }
    }

    fun tagsFor(annotation: ReaderAnnotation): List<String> =
        annotationsFacade.tagsFor(annotation)

    fun saveAnnotation(
        annotation: ReaderAnnotation,
        style: AnnotationStyle?,
        colorHex: String?,
        note: String,
        tags: List<String>,
    ) {
        val b = _book.value ?: return
        viewModelScope.launch {
            try {
                annotationsFacade.update(
                    book = b,
                    annotation = annotation,
                    style = style,
                    colorHex = colorHex,
                    note = note,
                    tags = tags,
                )
                _notice.value = "Saved annotation."
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                _notice.value = "Couldn't save that annotation."
            }
        }
    }

    fun deleteAnnotation(annotation: ReaderAnnotation) {
        val b = _book.value ?: return
        viewModelScope.launch {
            try {
                annotationsFacade.delete(b, annotation)
                _notice.value = "Deleted annotation."
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                _notice.value = "Couldn't delete that annotation."
            }
        }
    }

    private fun refreshLinkedEditions(book: Book) {
        viewModelScope.launch {
            val linkedAudiobook = library.linkedAudiobook(book)
            val linkedEbook = library.linkedEbook(book)
            if (loadedKey == book.uniqueKey) {
                _linkedAudiobook.value = linkedAudiobook
                _linkedEbook.value = linkedEbook
                counterpartDownloadJob?.cancel()
                val counterpart = linkedAudiobook ?: linkedEbook
                _counterpartDownloadState.value = LibraryDownloadState()
                if (counterpart != null) {
                    counterpartDownloadJob = viewModelScope.launch {
                        library.downloadState(counterpart).collect { _counterpartDownloadState.value = it }
                    }
                }
            }
        }
    }

    private fun loadLinkCandidates(book: Book, query: String) {
        linkCandidatesJob?.cancel()
        linkCandidatesJob = viewModelScope.launch {
            _linkCandidatesLoading.value = true
            try {
                val candidates = library.linkCandidates(book, query)
                if (loadedKey == book.uniqueKey) _linkCandidates.value = candidates
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                if (loadedKey == book.uniqueKey) {
                    _linkCandidates.value = emptyList()
                    _notice.value = "Couldn't load edition link candidates."
                }
            } finally {
                if (loadedKey == book.uniqueKey) _linkCandidatesLoading.value = false
            }
        }
    }

    private fun supportsEditionLinking(book: Book): Boolean =
        book.mediaType == AppMediaType.EBOOK || book.mediaType == AppMediaType.AUDIOBOOK

    private companion object {
        const val RELATED_BOOK_LIMIT = 12
    }
}

internal fun mergeBookDetail(base: Book, detail: Book?): Book {
    if (detail == null) return base
    val fileTitle = base.source == BookSource.WEBDAV && base.uniqueKey == detail.uniqueKey &&
        base.title == base.id.substringAfterLast('/').substringBeforeLast('.').replace('_', ' ')
    return base.copy(
        title = if (fileTitle && detail.title.isNotBlank()) detail.title else base.title,
        coverUrl = base.coverUrl?.takeIf { it.isNotBlank() } ?: detail.coverUrl?.takeIf { base.uniqueKey == detail.uniqueKey },
        author = base.author?.takeUnless {
            it.isBlank() || it.trim().equals("Unknown Author", true) || it.trim().equals("Unknown", true)
        } ?: detail.author?.takeIf { it.isNotBlank() } ?: base.author,
        description = base.description?.takeIf { stripHtml(it).isNotBlank() } ?: detail.description,
        categories = base.categories.ifEmpty { detail.categories },
        publisher = base.publisher ?: detail.publisher,
        publishedDate = base.publishedDate ?: detail.publishedDate,
        narrator = base.narrator?.takeIf { it.isNotBlank() } ?: detail.narrator,
        seriesName = base.seriesName ?: detail.seriesName,
        seriesNumber = base.seriesNumber ?: detail.seriesNumber,
        pageCount = base.pageCount ?: detail.pageCount,
        language = base.language ?: detail.language,
        personalRating = base.personalRating ?: detail.personalRating,
        hasAudio = base.hasAudio || detail.hasAudio,
        hasEbook = base.hasEbook || detail.hasEbook,
        readAlongAvailable = base.readAlongAvailable || detail.readAlongAvailable,
    )
}

package com.enve.hearth.quiet

import android.view.View
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.enve.core.data.local.LastOpenedBookStore
import com.enve.core.data.model.Book
import com.enve.core.data.model.HistorySession
import com.enve.engine.annotations.AnnotationsFacade
import com.enve.engine.eink.EinkFacade
import com.enve.engine.eink.EinkState
import com.enve.engine.eink.QuietDisplayPreferences
import com.enve.engine.eink.QuietIdleContent
import com.enve.engine.library.LibraryFacade
import com.enve.engine.prefs.PreferencesFacade
import com.enve.engine.sources.SourcesFacade
import com.enve.hearth.includesLibraryBook
import com.enve.hearth.observeLastOpenedBook
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class QuietDisplayViewModel @Inject constructor(
    delivery: com.enve.engine.delivery.RoomDeliveryFacade,
    private val library: LibraryFacade,
    private val eink: EinkFacade,
    prefs: PreferencesFacade,
    annotations: AnnotationsFacade,
    sources: SourcesFacade,
    lastOpenedBookStore: LastOpenedBookStore,
) : ViewModel() {
    internal val deliveries = com.enve.hearth.detail.RoomDelivery(delivery, viewModelScope)
    internal val inboxes = library.allBooks.map { books ->
        books.filter { it.source == com.enve.core.data.model.BookSource.ENVE_LIBRARY &&
            !it.connectionId.isNullOrBlank() && (it.id.toIntOrNull() ?: 0) > 0
        }.distinctBy { it.connectionId }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val einkState: StateFlow<EinkState> = eink.state

    val preferences: StateFlow<QuietDisplayPreferences> =
        eink.quietDisplay.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), QuietDisplayPreferences())

    val readingEnabled: StateFlow<Boolean> =
        prefs.readingEnabled.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), true)

    private val continueBooks: Flow<List<Book>> = visible(library.continueBooks, prefs.readingEnabled)

    internal val shelves: StateFlow<Map<QuietShelf, List<Book>>> = combine(
        continueBooks,
        visible(library.recentlyAdded, prefs.readingEnabled),
        visible(library.downloaded, prefs.readingEnabled),
    ) { inProgress, recent, downloaded ->
        mapOf(
            QuietShelf.CONTINUE to inProgress,
            QuietShelf.RECENT to recent,
            QuietShelf.DOWNLOADED to downloaded,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyMap())

    val resumeBook: StateFlow<Book?> = combine(
        library.observeLastOpenedBook(lastOpenedBookStore),
        library.continueBooks,
        prefs.readingEnabled,
    ) { lastOpened, inProgress, reading ->
        QuietBooks.resume(lastOpened, inProgress, reading)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    val historySessions: StateFlow<List<HistorySession>> =
        library.historySessions.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    internal val highlights: StateFlow<List<QuietHighlight>> = combine(
        eink.quietDisplay.map { it.showHighlights }.distinctUntilChanged(),
        continueBooks.map { it.take(QuietHighlights.BOOK_LIMIT) }.distinctUntilChanged(),
    ) { shown, books -> if (shown) books else emptyList() }
        .flatMapLatest { books ->
            if (books.isEmpty()) {
                flowOf(emptyList())
            } else {
                combine(books.map { book -> annotations.annotationsForBook(book).map { book to it } }) { byBook ->
                    QuietHighlights.recent(byBook.toList())
                }
            }
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val connectionIds: StateFlow<Set<String>?> = sources.connections
        .map { connections -> connections.filter { it.enabled }.map { it.id }.toSet() }
        .distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    private val syncInterrupted = MutableStateFlow(false)

    internal val syncStatus: StateFlow<QuietSyncStatus> = combine(
        library.isRefreshing,
        library.syncOutcome,
        library.refreshError,
        syncInterrupted,
    ) { refreshing, outcome, error, interrupted ->
        quietSyncStatus(refreshing, outcome, error, interrupted)
    }.stateIn(
        viewModelScope,
        SharingStarted.WhileSubscribed(5000),
        quietSyncStatus(refreshing = false, outcome = null, refreshError = null, interrupted = false),
    )

    private val _nowMs = MutableStateFlow(System.currentTimeMillis())
    val nowMs: StateFlow<Long> = _nowMs.asStateFlow()

    fun refreshClock() {
        _nowMs.value = System.currentTimeMillis()
    }

    fun syncNow() {
        if (library.isRefreshing.value) return
        viewModelScope.launch {
            syncInterrupted.value = false
            try {
                library.refresh()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                syncInterrupted.value = true
            }
            refreshClock()
        }
    }

    fun requestFullRefresh(view: View) = eink.requestFullRefresh(view)

    fun setHighlightsShown(shown: Boolean) = launch { eink.setQuietHighlightsShown(shown) }
    fun setIdleScreenEnabled(enabled: Boolean) = launch { eink.setQuietIdleScreenEnabled(enabled) }
    fun setIdleContent(content: QuietIdleContent) = launch { eink.setQuietIdleContent(content) }
    fun setIdleDelayMinutes(minutes: Int) = launch { eink.setQuietIdleDelayMinutes(minutes) }
    fun clearIdlePassage() = launch { eink.setQuietPassage(null) }

    internal fun useAsIdlePassage(highlight: QuietHighlight) = launch {
        eink.setQuietPassage(highlight.toPassage())
        eink.setQuietIdleContent(QuietIdleContent.PASSAGE)
    }

    private fun visible(books: Flow<List<Book>>, readingEnabled: Flow<Boolean>): Flow<List<Book>> =
        combine(books, readingEnabled) { list, reading -> list.filter { includesLibraryBook(it, reading) } }

    private inline fun launch(crossinline block: suspend () -> Unit) {
        viewModelScope.launch { block() }
    }
}

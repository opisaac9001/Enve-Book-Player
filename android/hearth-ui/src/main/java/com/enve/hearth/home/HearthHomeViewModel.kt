package com.enve.hearth.home

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.enve.core.data.local.HearthDismissedShelfStore
import com.enve.core.data.local.LastOpenedBookStore
import com.enve.core.data.local.PreferencesManager
import com.enve.core.data.model.Book
import com.enve.engine.library.KavitaReadingList
import com.enve.engine.library.KavitaWantToReadSeries
import com.enve.engine.library.LibraryEditionLink
import com.enve.engine.library.LibraryFacade
import com.enve.engine.library.LibrarySyncOutcome
import com.enve.engine.playback.PlaybackFacade
import com.enve.engine.prefs.HearthHomeSection
import com.enve.engine.prefs.PreferencesFacade
import com.enve.engine.sources.SourcesFacade
import com.enve.hearth.MarkUnreadAction
import com.enve.hearth.includesLibraryBook
import com.enve.hearth.library.SourceAttention
import com.enve.hearth.library.homeSourceAttention
import com.enve.hearth.observeLastOpenedBook
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class HearthHomeViewModel @Inject constructor(
    private val library: LibraryFacade,
    lastOpenedBookStore: LastOpenedBookStore,
    prefs: PreferencesManager,
    private val preferences: PreferencesFacade,
    private val dismissedShelfStore: HearthDismissedShelfStore,
    private val markUnreadAction: MarkUnreadAction,
    @ApplicationContext context: Context,
    sources: SourcesFacade,
    playback: PlaybackFacade,
) : ViewModel() {

    internal val sourceAttention: StateFlow<List<SourceAttention>> =
        combine(sources.connections, library.importIssues, library.refreshError) { connections, issues, error ->
            homeSourceAttention(connections, issues, error)
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val hasDismissableImportIssues: StateFlow<Boolean> =
        library.importIssues.map { it.isNotEmpty() }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), false)
    val syncOutcome: StateFlow<LibrarySyncOutcome?> =
        library.syncOutcome.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    fun dismissImportIssues() {
        viewModelScope.launch { library.dismissImportIssues(library.importIssues.first()) }
    }

    val networkAvailable: StateFlow<Boolean> = callbackFlow {
        val manager = context.getSystemService(ConnectivityManager::class.java)
        fun publish() {
            val capabilities = manager.getNetworkCapabilities(manager.activeNetwork)
            trySend(capabilities?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true)
        }
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) = publish()
            override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) = publish()
            override fun onLost(network: Network) = publish()
        }
        manager.registerDefaultNetworkCallback(callback)
        publish()
        awaitClose { manager.unregisterNetworkCallback(callback) }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), true)

    val dismissedShelfKeys: StateFlow<Set<String>> = dismissedShelfStore.keys

    val lastSyncMillis: StateFlow<Long> =
        prefs.lastSyncTime.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), 0L)

    val readingEnabled: StateFlow<Boolean> =
        preferences.readingEnabled.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), true)

    private fun Flow<List<Book>>.forReadingMode(): Flow<List<Book>> =
        combine(this, preferences.readingEnabled) { books, reading -> books.filter { includesLibraryBook(it, reading) } }

    val continueBooks: StateFlow<List<Book>> =
        library.continueBooks.forReadingMode().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val lastOpenedBook: StateFlow<Book?> =
        combine(library.observeLastOpenedBook(lastOpenedBookStore), preferences.readingEnabled) { book, reading ->
            book?.takeIf { includesLibraryBook(it, reading) }
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)
    val editionLinks: StateFlow<List<LibraryEditionLink>> =
        library.editionLinks.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val recentlyAdded: StateFlow<List<Book>> =
        library.recentlyAdded.forReadingMode().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val allBooks: StateFlow<List<Book>> =
        library.allBooks.forReadingMode().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val downloaded: StateFlow<List<Book>> =
        library.downloaded.forReadingMode()
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val isRefreshing: StateFlow<Boolean> = library.isRefreshing
    val homeSectionOrder: StateFlow<List<HearthHomeSection>> =
        preferences.homeSectionOrder.stateIn(
            viewModelScope,
            SharingStarted.WhileSubscribed(5000),
            HearthHomeSection.entries,
        )
    val hiddenHomeSections: StateFlow<Set<HearthHomeSection>> =
        preferences.hiddenHomeSections.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptySet())
    val showTodayStack: StateFlow<Boolean> =
        preferences.showTodayStack.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), true)
    val narrationSpeed: StateFlow<Float> =
        preferences.defaultSpeed.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), 1f)
    val liveNarrationSpeeds: StateFlow<Map<String, Float>> =
        combine(playback.nowPlaying, playback.transport) { nowPlaying, transport ->
            if (nowPlaying == null || !transport.hasMedia) emptyMap() else mapOf(nowPlaying.bookKey to transport.speed)
        }.distinctUntilChanged().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyMap())
    internal val readingPaces: StateFlow<Map<String, ObservedReadingPace>> =
        combine(continueBooks, library.historySessions) { books, sessions ->
            observedReadingPaces(books.map { it.uniqueKey }, sessions)
        }.distinctUntilChanged().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyMap())

    private val kavitaWantToReadPager = KavitaShelfPager<KavitaWantToReadSeries>(
        scope = viewModelScope,
        failure = "Couldn't load Want to Read. Please retry.",
        key = { "${it.connectionId}:${it.seriesId}" },
        load = library::kavitaWantToRead,
    )
    private val kavitaReadingListPager = KavitaShelfPager<KavitaReadingList>(
        scope = viewModelScope,
        failure = "Couldn't load reading lists. Please retry.",
        key = { "${it.connectionId}:${it.id}" },
        load = library::kavitaReadingLists,
    )
    internal val kavitaWantToRead: StateFlow<KavitaShelfState<KavitaWantToReadSeries>> = kavitaWantToReadPager.state
    internal val kavitaReadingLists: StateFlow<KavitaShelfState<KavitaReadingList>> = kavitaReadingListPager.state

    private val _kavitaDestinations = MutableStateFlow<List<KavitaDestination>>(emptyList())
    internal val kavitaDestination: StateFlow<KavitaDestination?> =
        _kavitaDestinations.map { it.lastOrNull() }.stateIn(viewModelScope, SharingStarted.Eagerly, null)
    private val _kavitaEntries = MutableStateFlow(KavitaEntriesState())
    internal val kavitaEntries: StateFlow<KavitaEntriesState> = _kavitaEntries.asStateFlow()
    private var kavitaEntriesList: KavitaReadingList? = null
    private var kavitaEntriesJob: Job? = null

    init {
        viewModelScope.launch {
            library.kavitaShelfConnections.collect { connections ->
                val ids = connections.map { it.id }
                kavitaEntriesJob?.cancel()
                kavitaEntriesList = null
                _kavitaEntries.value = KavitaEntriesState()
                _kavitaDestinations.value = emptyList()
                kavitaWantToReadPager.submit(ids, reloadIfUnchanged = true)
                kavitaReadingListPager.submit(ids, reloadIfUnchanged = true)
            }
        }
    }

    internal fun openKavita(destination: KavitaDestination) = _kavitaDestinations.update { it + destination }

    fun closeKavita() = _kavitaDestinations.update { it.dropLast(1) }

    fun loadMoreKavitaWantToRead() = kavitaWantToReadPager.loadMore()

    fun retryKavitaWantToRead() = kavitaWantToReadPager.retry()

    fun loadMoreKavitaReadingLists() = kavitaReadingListPager.loadMore()

    fun retryKavitaReadingLists() = kavitaReadingListPager.retry()

    fun openKavitaSeries(series: KavitaWantToReadSeries) {
        kavitaEntriesJob?.cancel()
        kavitaEntriesList = null
        _kavitaEntries.value = KavitaEntriesState(entries = kavitaSeriesEntries(series))
        openKavita(KavitaDestination.Entries(series.name))
    }

    fun openKavitaReadingList(list: KavitaReadingList) {
        kavitaEntriesList = list
        openKavita(KavitaDestination.Entries(list.title))
        loadKavitaEntries()
    }

    fun retryKavitaEntries() = loadKavitaEntries()

    private fun loadKavitaEntries() {
        val list = kavitaEntriesList ?: return
        kavitaEntriesJob?.cancel()
        _kavitaEntries.value = KavitaEntriesState(loading = true)
        kavitaEntriesJob = viewModelScope.launch {
            _kavitaEntries.value = try {
                KavitaEntriesState(entries = library.kavitaReadingListEntries(list))
            } catch (error: kotlinx.coroutines.CancellationException) {
                throw error
            } catch (error: Exception) {
                KavitaEntriesState(error = "Couldn't load this reading list. Please retry.")
            }
        }
    }

    suspend fun linkedAudiobook(book: Book): Book? = library.linkedAudiobook(book)

    suspend fun linkedEbook(book: Book): Book? = library.linkedEbook(book)

    fun refresh() {
        viewModelScope.launch {
            library.refresh()
            kavitaWantToReadPager.reload()
            kavitaReadingListPager.reload()
        }
    }

    fun dismissFromShelf(book: Book) = dismissedShelfStore.dismiss(book.uniqueKey)

    fun setFinished(book: Book, finished: Boolean) {
        viewModelScope.launch { library.setFinished(book, finished) }
    }

    fun resetProgress(book: Book) {
        viewModelScope.launch { library.resetProgress(book) }
    }

    fun markUnread(book: Book) {
        viewModelScope.launch { markUnreadAction(book) }
    }

    fun supportsDownload(book: Book): Boolean = library.supportsDownload(book)

    fun download(book: Book) {
        viewModelScope.launch {
            try {
                library.download(book)
            } catch (error: kotlinx.coroutines.CancellationException) {
                throw error
            } catch (_: Exception) {
            }
        }
    }
}

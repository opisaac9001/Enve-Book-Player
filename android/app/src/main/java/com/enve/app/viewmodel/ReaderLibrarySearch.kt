package com.enve.app.viewmodel

import com.enve.app.data.reader.ReaderSearchPreferences
import com.enve.app.data.reader.search.EbookSavedPlace
import com.enve.app.data.reader.search.LibrarySearchGroup
import com.enve.app.data.reader.search.LibrarySearchService
import com.enve.app.data.reader.search.PersonalSearchGroup
import java.util.Collections
import java.util.WeakHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

internal const val LIBRARY_SEARCH_MATCHES_PER_BOOK = 3
private const val MAX_QUERY_LENGTH = 200

data class ReaderLibrarySearchState(
    val showSheet: Boolean = false,
    val query: String = "",
    val hideUnread: Boolean = false,
    val personal: List<PersonalSearchGroup> = emptyList(),
    val personalSearched: Boolean = false,
    val fullTextRequested: Boolean = false,
    val fullTextCoverage: Int? = null,
    val groups: List<LibrarySearchGroup> = emptyList(),
    val searching: Boolean = false,
    val searchedBooks: Int = 0,
    val totalBooks: Int = 0,
    val unreadableBooks: Int = 0,
    val finished: Boolean = false,
    val error: String? = null,
    val openedHitKey: String? = null,
    val scrollIndex: Int = 0,
    val scrollOffset: Int = 0,
    val scrollResetGeneration: Long = 0L,
)

internal class ReaderLibrarySearch(
    private val scope: CoroutineScope,
    private val service: LibrarySearchService,
    private val preferences: ReaderSearchPreferences,
) {
    private companion object {
        val pendingSearch = Collections.synchronizedMap(WeakHashMap<LibrarySearchService, ReaderLibrarySearchState>())
    }

    private val _state = MutableStateFlow(pendingSearch.remove(service) ?: ReaderLibrarySearchState())
    val state: StateFlow<ReaderLibrarySearchState> = _state.asStateFlow()
    private var job: Job? = null
    private var coverageJob: Job? = null
    private var lastSeededQuery: String? = null

    fun open(query: String): Boolean {
        val incoming = query.trim().take(MAX_QUERY_LENGTH)
        val current = _state.value
        val hasRememberedSession = current.query.isNotBlank() || current.personalSearched || current.fullTextRequested
        val adoptSeed = incoming.isNotEmpty() && incoming != current.query.trim() && incoming != lastSeededQuery
        refreshCoverage()
        if (adoptSeed) {
            cancel()
            lastSeededQuery = incoming
            _state.update { it.cleared(incoming).copy(showSheet = true) }
            return true
        }
        if (hasRememberedSession) {
            _state.update { it.copy(showSheet = true) }
            return false
        }
        cancel()
        _state.update { it.copy(showSheet = true) }
        return false
    }

    private fun refreshCoverage() {
        coverageJob?.cancel()
        coverageJob = scope.launch {
            try {
                val coverage = service.fullTextCoverage()
                _state.update { it.copy(fullTextCoverage = coverage) }
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
            }
        }
    }

    fun close() {
        cancel()
        _state.update { it.copy(showSheet = false) }
    }

    fun updateQuery(query: String) {
        val clamped = query.take(MAX_QUERY_LENGTH)
        if (clamped == _state.value.query) return
        cancel()
        _state.update { it.cleared(clamped) }
    }

    fun updateHideUnread(hideUnread: Boolean) {
        if (_state.value.hideUnread == hideUnread) return
        _state.update { it.copy(hideUnread = hideUnread) }
    }

    fun rememberOpenedHit(hitKey: String, switchingBooks: Boolean) {
        _state.update { it.copy(openedHitKey = hitKey) }
        if (switchingBooks) pendingSearch[service] = _state.value.copy(showSheet = false, searching = false)
    }

    fun rememberScroll(index: Int, offset: Int) {
        val clampedIndex = index.coerceAtLeast(0)
        val clampedOffset = offset.coerceAtLeast(0)
        val current = _state.value
        if (current.scrollIndex == clampedIndex && current.scrollOffset == clampedOffset) return
        _state.update { it.copy(scrollIndex = clampedIndex, scrollOffset = clampedOffset) }
    }

    fun cancel() {
        job?.cancel()
        job = null
        _state.update { it.copy(searching = false) }
    }

    fun run(currentBookKey: String?, currentBookPlace: EbookSavedPlace? = null) {
        val current = _state.value
        val query = current.query.trim()
        if (query.isEmpty()) return
        if (current.personalSearched) {
            searchFullText(query, currentBookKey, currentBookPlace)
        } else {
            searchPersonal(query, currentBookKey)
        }
    }

    private fun searchPersonal(query: String, currentBookKey: String?) {
        cancel()
        _state.update { it.cleared(it.query).copy(searching = true) }
        job = scope.launch {
            try {
                val personal = service.searchPersonal(query, preferences.wholeWords.first(), currentBookKey)
                _state.update { it.copy(personal = personal, personalSearched = true, searching = false) }
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                _state.update { it.copy(searching = false, error = "Search could not finish. Please try again.") }
            }
        }
    }

    private fun searchFullText(query: String, currentBookKey: String?, currentBookPlace: EbookSavedPlace?) {
        cancel()
        _state.update {
            it.copy(
                fullTextRequested = true,
                searching = true,
                groups = emptyList(),
                searchedBooks = 0,
                totalBooks = 0,
                unreadableBooks = 0,
                finished = false,
                error = null,
            )
        }
        job = scope.launch {
            try {
                service.search(
                    query = query,
                    wholeWords = preferences.wholeWords.first(),
                    perBook = LIBRARY_SEARCH_MATCHES_PER_BOOK,
                    currentBookKey = currentBookKey,
                    currentBookPlace = currentBookPlace,
                ).collect { update ->
                    _state.update {
                        it.copy(
                            groups = update.groups,
                            searchedBooks = update.searchedBooks,
                            totalBooks = update.totalBooks,
                            unreadableBooks = update.unreadableBooks,
                            fullTextCoverage = update.totalBooks,
                            searching = !update.done,
                            finished = update.done,
                        )
                    }
                }
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                _state.update { it.copy(searching = false, error = "Full-text search could not finish. Please try again.") }
            }
        }
    }

    private fun ReaderLibrarySearchState.cleared(query: String) =
        ReaderLibrarySearchState(
            showSheet = showSheet,
            query = query,
            hideUnread = hideUnread,
            fullTextCoverage = fullTextCoverage,
            scrollResetGeneration = scrollResetGeneration + 1L,
        )
}

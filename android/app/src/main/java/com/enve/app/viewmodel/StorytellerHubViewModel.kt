package com.enve.app.viewmodel

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.enve.core.data.local.ConnectionRegistry
import com.enve.core.data.model.BookSource
import com.enve.core.data.model.ProviderConnection
import com.enve.core.data.remote.ConnectionScope
import com.enve.storyteller.StorytellerAccess
import com.enve.storyteller.StorytellerBookEdit
import com.enve.storyteller.StorytellerHubRepository
import com.enve.storyteller.dto.StorytellerCollectionDto
import com.enve.storyteller.StorytellerProcessRestart
import com.enve.storyteller.storytellerProcessCandidates
import com.enve.storyteller.dto.StorytellerAlignmentFacetsDto
import com.enve.storyteller.dto.StorytellerAlignmentReportDto
import com.enve.storyteller.dto.StorytellerBookDto
import com.enve.storyteller.dto.StorytellerShelfDto
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class StorytellerHubState(
    val connections: List<ProviderConnection> = emptyList(),
    val selectedConnectionId: String? = null,
    val isLoading: Boolean = false,
    val loaded: Boolean = false,
    val collections: List<StorytellerCollectionDto> = emptyList(),
    val collectionsError: String? = null,
    val access: StorytellerAccess? = null,
    val libraryBusy: Boolean = false,
    val libraryError: String? = null,
    val libraryRevision: Long = 0,
    val shelves: List<StorytellerShelfDto> = emptyList(),
    val shelvesError: String? = null,
    val facets: StorytellerAlignmentFacetsDto? = null,
    val books: List<StorytellerBookDto> = emptyList(),
    val alignmentError: String? = null,
    val processingError: String? = null,
    val report: StorytellerAlignmentReportDto? = null,
    val reportLoading: Boolean = false,
    val busyShelfId: String? = null,
    val busyBookId: String? = null,
    val message: String? = null,
) {
    val storytellerConnections: List<ProviderConnection>
        get() = connections.filter { it.source == BookSource.STORYTELLER && it.enabled }

    val selectedConnection: ProviderConnection?
        get() = storytellerConnections.firstOrNull { it.id == selectedConnectionId }
            ?: storytellerConnections.firstOrNull()

    val candidates: List<StorytellerBookDto>
        get() = storytellerProcessCandidates(books)
}

@HiltViewModel
class StorytellerHubViewModel @Inject constructor(
    connectionRegistry: ConnectionRegistry,
    private val hubRepository: StorytellerHubRepository,
    savedStateHandle: SavedStateHandle,
) : ViewModel() {
    val uploader get() = hubRepository.uploader
    private var libraryJob: Job? = null
    private var refreshJob: Job? = null
    private var processingRefreshJob: Job? = null
    private val localState = MutableStateFlow(
        StorytellerHubState(selectedConnectionId = savedStateHandle["connectionId"]),
    )

    val state: StateFlow<StorytellerHubState> = combine(
        connectionRegistry.connections,
        localState,
    ) { connections, local ->
        val available = connections.filter { it.source == BookSource.STORYTELLER && it.enabled }
        val selected = local.selectedConnectionId?.takeIf { id -> available.any { it.id == id } }
            ?: available.firstOrNull()?.id
        if (local.selectedConnectionId != selected) StorytellerHubState(connections, selected)
        else local.copy(connections = connections)
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = localState.value,
    )

    init {
        viewModelScope.launch {
            state.collect { current ->
                val localId = localState.value.selectedConnectionId
                if (current.selectedConnectionId != localId) {
                    if (current.storytellerConnections.any { it.id == localId }) return@collect
                    resetConnection(current.selectedConnectionId)
                }
                if (!current.loaded && !current.isLoading && current.selectedConnection != null) {
                    refresh()
                }
            }
        }
    }

    fun selectConnection(connectionId: String) = resetConnection(connectionId)

    private fun resetConnection(connectionId: String?) {
        refreshJob?.cancel()
        processingRefreshJob?.cancel()
        libraryJob?.cancel()
        localState.value = StorytellerHubState(selectedConnectionId = connectionId)
    }

    fun refresh() {
        if (localState.value.isLoading || localState.value.libraryBusy) return
        val connection = state.value.selectedConnection ?: return
        processingRefreshJob?.cancel()
        refreshJob = viewModelScope.launch {
            localState.update {
                it.copy(
                    selectedConnectionId = connection.id,
                    isLoading = true,
                    loaded = true,
                    message = null,
                )
            }
            try {
                val refreshed = scoped(connection) {
                    coroutineScope {
                        val shelves = async { hubRepository.getShelves() }
                        val facets = async { hubRepository.getAlignmentFacets() }
                        val books = async { hubRepository.getBooks() }
                        val collections = async { hubRepository.getCollections() }
                        val access = async { hubRepository.getAccess() }
                        val permissions = access.await().getOrNull()
                        val shelfResult = shelves.await()
                        val bookResult = books.await()
                        val facetResult = facets.await()
                        val collectionResult = collections.await()
                        localState.value.copy(
                            shelves = shelfResult.getOrDefault(emptyList()),
                            shelvesError = shelfResult.exceptionOrNull()?.message,
                            facets = facetResult.getOrNull(),
                            books = bookResult.getOrDefault(emptyList()),
                            alignmentError = facetResult.exceptionOrNull()?.message,
                            processingError = bookResult.exceptionOrNull()?.message,
                            collections = collectionResult.getOrDefault(emptyList()),
                            collectionsError = collectionResult.exceptionOrNull()?.message,
                            access = permissions,
                        )
                    }
                }
                if (isSelected(connection)) localState.value = refreshed
            } finally {
                if (isSelected(connection)) {
                    localState.update { it.copy(isLoading = false) }
                }
            }
        }
    }

    fun saveCollection(collection: StorytellerCollectionDto?, name: String, description: String, isPublic: Boolean) =
        editLibrary { user -> hubRepository.saveCollection(user, collection, name, description, isPublic) }

    fun deleteCollection(collection: StorytellerCollectionDto) =
        editLibrary { user -> hubRepository.deleteCollection(user, collection) }

    fun setMember(collection: StorytellerCollectionDto, bookId: String, add: Boolean) =
        editLibrary { user -> hubRepository.changeMembership(user, collection, bookId, add) }

    fun saveBook(book: StorytellerBookDto, edit: StorytellerBookEdit) =
        editLibrary { user -> hubRepository.saveBook(user, book, edit) }

    fun clearLibraryError() = localState.update { it.copy(libraryError = null) }

    private fun editLibrary(operation: suspend (String) -> Result<Unit>) {
        val current = state.value
        val connection = current.selectedConnection ?: return
        val access = current.access ?: return
        if (current.isLoading || localState.value.libraryBusy || !isSelected(connection)) return
        processingRefreshJob?.cancel()
        libraryJob = viewModelScope.launch {
            localState.update { it.copy(libraryBusy = true, libraryError = null) }
            try {
                val saved = scoped(connection) { operation(access.userId) }
                if (!isSelected(connection)) return@launch
                if (saved.isFailure) {
                    val latest = scoped(connection) { hubRepository.getAccess().getOrNull() }
                    if (!isSelected(connection)) return@launch
                    if (latest != null && (latest.userId != access.userId || !latest.permissions.bookList)) {
                        localState.value = StorytellerHubState(selectedConnectionId = connection.id)
                        return@launch
                    }
                    localState.update {
                        it.copy(
                            access = latest,
                            libraryError = saved.exceptionOrNull()?.message ?: "Couldn’t save changes.",
                        )
                    }
                    return@launch
                }
                localState.update { it.copy(libraryRevision = it.libraryRevision + 1, libraryBusy = false) }
                refresh()
            } finally {
                if (isSelected(connection)) localState.update { it.copy(libraryBusy = false) }
            }
        }
    }

    fun createShelf(name: String, description: String?) {
        val trimmed = name.trim()
        if (trimmed.isBlank()) return
        mutateShelves("create", "Shelf created") {
            hubRepository.createShelf(trimmed, description?.trim()?.takeIf { it.isNotBlank() })
        }
    }

    fun renameShelf(shelf: StorytellerShelfDto, name: String) {
        val trimmed = name.trim()
        if (trimmed.isBlank() || trimmed == shelf.name) return
        mutateShelves(shelf.uuid, "Shelf renamed") { hubRepository.updateShelf(shelf, trimmed) }
    }

    fun deleteShelf(shelf: StorytellerShelfDto) {
        mutateShelves(shelf.uuid, "Shelf deleted") { hubRepository.deleteShelf(shelf.uuid) }
    }

    fun updateShelfBooks(shelf: StorytellerShelfDto, bookIds: List<String>) {
        val currentIds = shelf.books.orEmpty().map { it.bookUuid }
        if (currentIds == bookIds) return
        mutateShelves(shelf.uuid, "Shelf books saved") {
            hubRepository.updateShelfBooks(shelf.uuid, bookIds)
        }
    }

    private fun mutateShelves(
        shelfId: String,
        successMessage: String,
        operation: suspend () -> Result<Unit>,
    ) {
        val connection = state.value.selectedConnection ?: return
        if (state.value.busyShelfId != null) return
        viewModelScope.launch {
            localState.update { it.copy(busyShelfId = shelfId, message = null) }
            val result = scoped(connection) { operation() }
            if (!isSelected(connection)) return@launch
            result.onFailure { error ->
                localState.update {
                    it.copy(
                        busyShelfId = null,
                        message = error.message ?: "Storyteller shelf update failed",
                    )
                }
                return@launch
            }
            val shelves = scoped(connection) { hubRepository.getShelves() }
            if (!isSelected(connection)) return@launch
            localState.update { current ->
                current.copy(
                    busyShelfId = null,
                    shelves = shelves.getOrDefault(current.shelves),
                    shelvesError = shelves.exceptionOrNull()?.message,
                    message = if (shelves.isSuccess) successMessage else shelves.exceptionOrNull()?.message,
                )
            }
        }
    }

    fun openReport(bookId: String) {
        val connection = state.value.selectedConnection ?: return
        viewModelScope.launch {
            localState.update { it.copy(reportLoading = true, report = null, message = null) }
            val result = scoped(connection) { hubRepository.getAlignmentReport(bookId) }
            if (!isSelected(connection)) return@launch
            localState.update { current ->
                current.copy(
                    reportLoading = false,
                    report = result.getOrNull(),
                    message = result.exceptionOrNull()?.message,
                )
            }
        }
    }

    fun closeReport() {
        localState.update { it.copy(report = null, reportLoading = false) }
    }

    fun startProcessing(bookId: String, restart: StorytellerProcessRestart?) {
        runProcessAction(bookId) { hubRepository.startProcessing(bookId, restart) }
    }

    fun cancelProcessing(bookId: String) {
        runProcessAction(bookId) { hubRepository.cancelProcessing(bookId) }
    }

    private fun runProcessAction(bookId: String, action: suspend () -> Result<Unit>) {
        val connection = state.value.selectedConnection ?: return
        if (state.value.busyBookId != null) return
        viewModelScope.launch {
            localState.update { it.copy(busyBookId = bookId, message = null) }
            val result = scoped(connection) { action() }
            if (!isSelected(connection)) return@launch
            result.onFailure { error ->
                localState.update {
                    it.copy(busyBookId = null, message = error.message ?: "Storyteller processing request failed")
                }
                return@launch
            }
            delay(1_000)
            val (books, facets) = fetchProcessingData(connection)
            if (!isSelected(connection)) return@launch
            localState.update { current ->
                current.copy(
                    busyBookId = null,
                    books = books.getOrDefault(current.books),
                    facets = facets.getOrNull() ?: current.facets,
                    alignmentError = facets.exceptionOrNull()?.message,
                    processingError = books.exceptionOrNull()?.message,
                )
            }
        }
    }

    fun refreshProcessing() {
        val connection = state.value.selectedConnection ?: return
        if (state.value.isLoading || state.value.libraryBusy || state.value.busyBookId != null || processingRefreshJob?.isActive == true) return
        processingRefreshJob = viewModelScope.launch {
            val (books, facets) = fetchProcessingData(connection)
            if (!isSelected(connection)) return@launch
            localState.update { current ->
                current.copy(
                    books = books.getOrDefault(current.books),
                    facets = facets.getOrNull() ?: current.facets,
                    alignmentError = facets.exceptionOrNull()?.message,
                    processingError = books.exceptionOrNull()?.message,
                )
            }
        }
    }

    private suspend fun fetchProcessingData(
        connection: ProviderConnection,
    ): Pair<Result<List<StorytellerBookDto>>, Result<StorytellerAlignmentFacetsDto>> = scoped(connection) {
        coroutineScope {
            val books = async { hubRepository.getBooks() }
            val facets = async { hubRepository.getAlignmentFacets() }
            books.await() to facets.await()
        }
    }

    fun clearMessage() {
        localState.update { it.copy(message = null) }
    }

    private suspend fun <T> scoped(connection: ProviderConnection, block: suspend () -> T): T =
        withContext(ConnectionScope.asContextElement(connection.id)) { block() }

    private fun isSelected(connection: ProviderConnection): Boolean =
        localState.value.selectedConnectionId == connection.id && state.value.selectedConnection?.id == connection.id
}

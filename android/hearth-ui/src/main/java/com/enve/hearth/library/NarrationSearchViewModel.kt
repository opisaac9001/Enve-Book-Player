package com.enve.hearth.library

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.enve.engine.library.LibraryFacade
import com.enve.engine.library.NarrationSearchFacade
import com.enve.engine.library.NarrationSearchFailure
import com.enve.engine.library.NarrationSearchHit
import com.enve.engine.library.NarrationSearchPage
import com.enve.engine.library.NarrationSearchServer
import com.enve.engine.playback.PlaybackFacade
import com.enve.hearth.detail.mediumUnavailableMessage
import com.enve.hearth.hasPlayableAudio
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

internal const val NARRATION_QUERY_MIN = 2
internal const val NARRATION_QUERY_MAX = 200
internal const val NARRATION_HITS_PER_SERVER = 300

data class NarrationServerResults(
    val server: NarrationSearchServer,
    val hits: List<NarrationSearchHit> = emptyList(),
    val next: Long? = null,
    val loading: Boolean = true,
    val failure: NarrationSearchFailure? = null,
)

data class NarrationSearchState(
    val servers: List<NarrationSearchServer> = emptyList(),
    val selected: Set<String> = emptySet(),
    val submitted: String? = null,
    val results: List<NarrationServerResults> = emptyList(),
    val opening: NarrationSearchHit? = null,
)

@HiltViewModel
class NarrationSearchViewModel @Inject constructor(
    private val narration: NarrationSearchFacade,
    private val library: LibraryFacade,
    private val playback: PlaybackFacade,
) : ViewModel() {
    val query = MutableStateFlow("")
    val notice = MutableStateFlow<String?>(null)
    private val excluded = MutableStateFlow<Set<String>>(emptySet())
    private val submitted = MutableStateFlow<String?>(null)
    private val results = MutableStateFlow<List<NarrationServerResults>>(emptyList())
    private val opening = MutableStateFlow<NarrationSearchHit?>(null)
    private var generation = SupervisorJob(viewModelScope.coroutineContext[Job])

    private val servers = narration.servers.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    val state: StateFlow<NarrationSearchState> = combine(servers, excluded, submitted, results, opening) { all, off, phrase, found, pending ->
        NarrationSearchState(all, all.map { it.connectionId }.toSet() - off, phrase, found, pending)
    }.stateIn(viewModelScope, SharingStarted.Eagerly, NarrationSearchState())

    fun setQuery(value: String) {
        query.value = value.take(NARRATION_QUERY_MAX)
    }

    fun toggleServer(connectionId: String) = excluded.update { if (connectionId in it) it - connectionId else it + connectionId }

    fun submit() {
        val phrase = query.value.trim()
        val targets = servers.value.filter { it.connectionId !in excluded.value }
        if (phrase.length < NARRATION_QUERY_MIN || targets.isEmpty()) return
        generation.cancel()
        generation = SupervisorJob(viewModelScope.coroutineContext[Job])
        submitted.value = phrase
        results.value = targets.map(::NarrationServerResults)
        targets.forEach { server -> load(phrase, server.connectionId, after = null) }
    }

    fun loadMore(connectionId: String) {
        val phrase = submitted.value ?: return
        val current = results.value.firstOrNull { it.server.connectionId == connectionId } ?: return
        val cursor = current.next?.takeUnless { current.loading } ?: return
        updateServer(connectionId) { it.copy(loading = true, failure = null) }
        load(phrase, connectionId, cursor)
    }

    private fun load(phrase: String, connectionId: String, after: Long?) {
        CoroutineScope(viewModelScope.coroutineContext + generation).launch {
            val page = narration.search(connectionId, phrase, after)
            updateServer(connectionId) { mergeNarrationPage(it, page) }
        }
    }

    private fun updateServer(connectionId: String, transform: (NarrationServerResults) -> NarrationServerResults) =
        results.update { list -> list.map { if (it.server.connectionId == connectionId) transform(it) else it } }

    fun open(hit: NarrationSearchHit, onStarted: () -> Unit) {
        if (opening.value != null) return
        opening.value = hit
        viewModelScope.launch {
            try {
                val book = library.bookByKeyFlow(hit.bookKey).first() ?: narration.book(hit)
                val readiness = book?.let { library.offlineReadiness(listOf(it)).first()[it.uniqueKey] }
                notice.value = when {
                    book == null -> "Couldn't open \"${hit.title}\". It may no longer be available to this account."
                    !book.hasPlayableAudio -> "\"${book.title}\" has no narration to play."
                    !libraryOpenAllowed(readiness, listen = true) -> mediumUnavailableMessage(book, listen = true)
                    !narration.isCurrent(hit) -> "Could not verify this recording. Check your connection and search again."
                    else -> {
                        playback.open(book, hit.startMs)
                        onStarted()
                        null
                    }
                }
            } finally {
                opening.value = null
            }
        }
    }

    fun dismissNotice() {
        notice.value = null
    }
}

internal fun mergeNarrationPage(current: NarrationServerResults, page: NarrationSearchPage): NarrationServerResults {
    val hits = (current.hits + page.hits).distinctBy { it.id }.take(NARRATION_HITS_PER_SERVER)
    return current.copy(
        hits = hits,
        next = (if (page.failure == null) page.next else current.next)?.takeIf { hits.size < NARRATION_HITS_PER_SERVER },
        loading = false,
        failure = page.failure,
    )
}

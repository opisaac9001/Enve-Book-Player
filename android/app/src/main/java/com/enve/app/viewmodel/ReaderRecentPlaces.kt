package com.enve.app.viewmodel

import com.enve.app.data.reader.ReaderPlace
import com.enve.app.data.reader.ReaderPlacesStore
import com.enve.app.data.reader.RecentPlaces
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.json.JSONException
import org.json.JSONObject
import org.readium.r2.shared.publication.Locator

data class ReaderPlacesState(
    val places: List<ReaderPlace> = emptyList(),
    val undo: ReaderPlace? = null,
    val showSheet: Boolean = false,
)

internal class ReaderRecentPlaces(
    private val scope: CoroutineScope,
    private val store: ReaderPlacesStore,
) {
    private val _state = MutableStateFlow(ReaderPlacesState())
    val state: StateFlow<ReaderPlacesState> = _state.asStateFlow()
    private var bookKey: String? = null
    private var loading: Job? = null
    private var saving: Job? = null

    fun attach(bookKey: String) {
        if (this.bookKey == bookKey) return
        this.bookKey = bookKey
        loading = scope.launch {
            val saved = try {
                store.places(bookKey)
            } catch (_: IOException) {
                emptyList()
            }
            _state.update { current -> current.copy(places = (current.places + saved).distinctBy { it.locatorJson }.take(RecentPlaces.LIMIT)) }
        }
    }

    fun remember(leaving: Locator?, progression: Double?, label: String, destination: Double?, offerUndo: Boolean) {
        val key = bookKey ?: return
        val locatorJson = leaving?.toJSON()?.toString() ?: return
        val at = (progression ?: leaving.locations.totalProgression ?: return).coerceIn(0.0, 1.0)
        val place = ReaderPlace(locatorJson, at, label.trim(), System.currentTimeMillis())
        val places = RecentPlaces.remember(_state.value.places, place, destination) ?: return
        _state.update { it.copy(places = places, undo = if (offerUndo) place else it.undo) }
        val previous = saving
        saving = scope.launch {
            loading?.join()
            previous?.join()
            try {
                store.save(key, _state.value.places)
            } catch (_: IOException) {
            }
        }
    }

    fun consumeUndo(): ReaderPlace? = _state.value.undo.also { _state.update { it.copy(undo = null) } }

    fun dismissUndo() = _state.update { it.copy(undo = null) }

    fun showSheet(show: Boolean) = _state.update { it.copy(showSheet = show) }
}

internal fun ReaderPlace.locator(): Locator? =
    try {
        Locator.fromJSON(JSONObject(locatorJson))
    } catch (_: JSONException) {
        null
    }

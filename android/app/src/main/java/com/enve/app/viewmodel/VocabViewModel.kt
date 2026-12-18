package com.enve.app.viewmodel

import android.database.SQLException
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.enve.core.data.local.PreferencesManager
import com.enve.core.data.local.VocabPracticeStore
import java.io.IOException
import java.time.LocalDate
import com.enve.app.data.repository.VocabRepository
import com.enve.core.data.model.VocabEntry
import com.enve.core.data.vocab.LeitnerScheduler
import com.enve.core.data.vocab.VocabStudyPlan
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.flow
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

data class VocabHubState(
    val entries: List<VocabEntry> = emptyList(),
    val plan: VocabStudyPlan = VocabStudyPlan(emptyList(), 0),
    val bookTitles: Map<String, String> = emptyMap(),
    val total: Int = 0,
    val practicedToday: Int = 0,
    val due: Int = 0,
    val new: Int = 0,
    val dailyNewLimit: Int = 10,
)

data class VocabSettingsState(
    val autoLog: Boolean = true,
    val offlineOnly: Boolean = false,
    val dailyNewLimit: Int = 10,
    val showSentenceFirst: Boolean = false,
    val shuffleQueue: Boolean = true,
)

data class StudySessionState(
    val queue: List<VocabEntry> = emptyList(),
    val bookTitles: Map<String, String> = emptyMap(),
    val practice: Boolean = false,
    val loading: Boolean = true,
    val saving: Boolean = false,
    val saveError: String? = null,
    val missed: List<VocabEntry> = emptyList(),
    val index: Int = 0,
    val revealed: Boolean = false,
    val showSentenceFirst: Boolean = false,
    val gotIt: Int = 0,
    val again: Int = 0,
    val mastered: Int = 0,
) {
    val current: VocabEntry? get() = queue.getOrNull(index)
    val finished: Boolean get() = queue.isNotEmpty() && index >= queue.size
    val isEmpty: Boolean get() = queue.isEmpty()
}

@HiltViewModel
class VocabViewModel @Inject constructor(
    private val repo: VocabRepository,
    private val prefs: PreferencesManager,
    private val practiceStore: VocabPracticeStore,
) : ViewModel() {

    val hub: StateFlow<VocabHubState> =
        combine(repo.all, prefs.vocabDailyNewLimit, repo.bookTitles, practiceStore.dailyCount, flow {
            while (true) {
                emit(Unit)
                delay(60_000)
            }
        }) { entries, limit, titles, activity, _ ->
            val plan = VocabStudyPlan(entries, limit)
            VocabHubState(
                entries = entries,
                bookTitles = titles,
                plan = plan,
                total = entries.size,
                practicedToday = activity.on(LocalDate.now()),
                due = plan.due.size,
                new = entries.count { it.isNew },
                dailyNewLimit = limit,
            )
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), VocabHubState())

    val settings: StateFlow<VocabSettingsState> =
        combine(
            prefs.vocabAutoLogLookups,
            prefs.vocabOfflineOnly,
            prefs.vocabDailyNewLimit,
            prefs.vocabShowSentenceFirst,
            prefs.vocabShuffleQueue,
        ) { auto, offline, limit, sentence, shuffle ->
            VocabSettingsState(auto, offline, limit, sentence, shuffle)
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), VocabSettingsState())

    suspend fun setOfflineOnly(v: Boolean) = prefs.setVocabOfflineOnly(v)
    suspend fun setAutoLog(v: Boolean) = prefs.setVocabAutoLogLookups(v)
    suspend fun setDailyNewLimit(v: Int) = prefs.setVocabDailyNewLimit(v)
    suspend fun setShowSentenceFirst(v: Boolean) = prefs.setVocabShowSentenceFirst(v)
    suspend fun setShuffleQueue(v: Boolean) = prefs.setVocabShuffleQueue(v)

    private val _session = MutableStateFlow(StudySessionState())
    val session: StateFlow<StudySessionState> = _session.asStateFlow()

    private var activeSession: String? = null

    fun startSession(selection: VocabSelection?, sessionId: String) {
        if (activeSession == sessionId) return
        activeSession = sessionId
        _session.value = StudySessionState()
        viewModelScope.launch {
            val all = repo.getAll()
            val shuffle = prefs.vocabShuffleQueue.first()
            val queue = if (selection == null) {
                VocabStudyPlan(all, prefs.vocabDailyNewLimit.first()).queue(shuffle)
            } else {
                val selected = all.filter(selection::matches)
                if (shuffle) selected.shuffled() else selected
            }
            val titles = repo.bookTitles.first()
            val sentenceFirst = prefs.vocabShowSentenceFirst.first()
            if (activeSession != sessionId) return@launch
            _session.value = StudySessionState(
                queue = queue,
                bookTitles = titles,
                showSentenceFirst = sentenceFirst,
                practice = selection != null,
                loading = false,
            )
        }
    }

    fun reveal() = _session.update { it.copy(revealed = true) }

    fun nextPractice() {
        val state = _session.value
        if (!state.practice || !state.revealed || state.saving || state.finished) return
        saveCard(state) {
            practiceStore.record()
            state.copy(index = state.index + 1, revealed = false)
        }
    }

    fun retryMissed() {
        val state = _session.value
        if (!state.finished || state.missed.isEmpty()) return
        _session.value = StudySessionState(
            queue = state.missed,
            bookTitles = state.bookTitles,
            showSentenceFirst = state.showSentenceFirst,
            practice = true,
            loading = false,
        )
    }

    fun updateDefinition(text: String) {
        val state = _session.value
        val card = state.current ?: return
        if (state.saving) return
        val definition = text.trim().ifEmpty { null }
        saveCard(state) {
            if (!repo.updateDefinition(card.id, definition)) return@saveCard null
            val edited = state.queue.toMutableList()
            edited[state.index] = card.copy(definitionSnapshot = definition)
            state.copy(queue = edited)
        }
    }

    fun grade(action: LeitnerScheduler.Action) {
        val state = _session.value
        val card = state.current ?: return
        if (!state.revealed || state.practice || state.saving) return
        saveCard(state) {
            if (!repo.review(card, action)) return@saveCard null
            state.copy(
                index = state.index + 1,
                revealed = false,
                missed = if (action == LeitnerScheduler.Action.AGAIN) state.missed + card else state.missed,
                gotIt = state.gotIt + if (action == LeitnerScheduler.Action.GOT_IT) 1 else 0,
                again = state.again + if (action == LeitnerScheduler.Action.AGAIN) 1 else 0,
                mastered = state.mastered + if (action == LeitnerScheduler.Action.MASTERED) 1 else 0,
            )
        }
    }

    private fun saveCard(state: StudySessionState, write: suspend () -> StudySessionState?) {
        val sessionId = activeSession
        _session.value = state.copy(saving = true, saveError = null)
        viewModelScope.launch {
            val result = try {
                write() ?: state.copy(saveError = "This card changed. Reopen the session to refresh it.")
            } catch (_: IOException) {
                state.copy(saveError = "Couldn’t save practice. Try again.")
            } catch (_: SQLException) {
                state.copy(saveError = "Couldn’t save this card. Try again.")
            }
            if (activeSession == sessionId) _session.value = result
        }
    }

    fun delete(entry: VocabEntry) {
        viewModelScope.launch { repo.delete(entry.id) }
    }

    private inline fun MutableStateFlow<StudySessionState>.update(block: (StudySessionState) -> StudySessionState) {
        value = block(value)
    }
}

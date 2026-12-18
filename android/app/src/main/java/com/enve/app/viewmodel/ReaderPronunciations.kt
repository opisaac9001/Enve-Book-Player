package com.enve.app.viewmodel

import com.enve.app.readium.pronunciation.NameCandidate
import com.enve.app.readium.pronunciation.PronunciationDictionary
import com.enve.app.readium.pronunciation.PronunciationException
import com.enve.app.readium.pronunciation.PronunciationMatcher
import com.enve.app.readium.pronunciation.PronunciationRule
import com.enve.app.readium.pronunciation.PronunciationScope
import com.enve.app.readium.pronunciation.PronunciationStore
import com.enve.app.readium.pronunciation.SpokenText
import com.enve.app.readium.pronunciation.likelyNames
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.readium.r2.shared.publication.Publication

data class ReaderPronunciationState(
    val bookKey: String = "",
    val dictionary: PronunciationDictionary = PronunciationDictionary(),
    val showSheet: Boolean = false,
    val error: String? = null,
    val names: List<NameCandidate>? = null,
    val findingNames: Boolean = false,
)

internal class ReaderPronunciations(
    private val scope: CoroutineScope,
    private val store: PronunciationStore,
    private val onRulesChanged: () -> Unit,
) {
    private val _state = MutableStateFlow(ReaderPronunciationState())
    val state: StateFlow<ReaderPronunciationState> = _state.asStateFlow()
    private var matcher = PronunciationMatcher.Empty
    private var activeRules: List<PronunciationRule> = emptyList()
    private var observer: Job? = null
    private var nameSearch: Job? = null

    fun attach(bookKey: String) {
        if (_state.value.bookKey == bookKey) return
        nameSearch?.cancel()
        _state.update { it.copy(bookKey = bookKey, names = null, findingNames = false) }
        observer?.cancel()
        observer = scope.launch {
            store.dictionary.collect { dictionary ->
                _state.update { it.copy(dictionary = dictionary) }
                val rules = dictionary.activeRules(bookKey)
                if (rules == activeRules) return@collect
                activeRules = rules
                matcher = PronunciationMatcher(rules)
                onRulesChanged()
            }
        }
    }

    fun speak(text: String): SpokenText = matcher.speak(text)

    fun showSheet(show: Boolean) = _state.update { it.copy(showSheet = show, error = null) }

    suspend fun save(scope: PronunciationScope, rule: PronunciationRule): Boolean {
        val saved = change { it.saveRule(_state.value.bookKey, scope, rule) }
        if (saved) {
            _state.update { state ->
                state.copy(names = state.names?.filterNot { it.written.equals(rule.written.trim(), ignoreCase = true) })
            }
        }
        return saved
    }

    fun findNames(publication: suspend () -> Publication) {
        if (nameSearch?.isActive == true) return
        val bookKey = _state.value.bookKey
        _state.update { it.copy(findingNames = true, error = null) }
        nameSearch = scope.launch {
            try {
                val dictionary = _state.value.dictionary
                val known = (dictionary.shared + dictionary.book(bookKey).rules).map { it.written }
                val book = publication()
                val names = withContext(Dispatchers.Default) { book.likelyNames(known) }
                _state.update { if (it.bookKey == bookKey) it.copy(names = names, findingNames = false) else it }
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                _state.update { it.copy(findingNames = false, error = "Enve couldn't look for names in this book.") }
            }
        }
    }

    suspend fun delete(scope: PronunciationScope, id: String): Boolean =
        change { it.deleteRule(_state.value.bookKey, scope, id) }

    fun setBookEnabled(enabled: Boolean) {
        scope.launch { change { it.setBookEnabled(_state.value.bookKey, enabled) } }
    }

    fun setRuleEnabled(id: String, enabled: Boolean) {
        scope.launch { change { it.setRuleEnabled(_state.value.bookKey, id, enabled) } }
    }

    fun clearError() = _state.update { it.copy(error = null) }

    private suspend fun change(transform: (PronunciationDictionary) -> PronunciationDictionary): Boolean =
        try {
            store.edit(transform)
            _state.update { it.copy(error = null) }
            true
        } catch (error: PronunciationException) {
            _state.update { it.copy(error = error.message) }
            false
        } catch (_: IOException) {
            _state.update { it.copy(error = "Enve couldn't save pronunciations on this device.") }
            false
        }
}

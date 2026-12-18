package com.enve.app.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.enve.app.data.hardcover.HardcoverChangeSelection
import com.enve.app.data.hardcover.HardcoverMatchState
import com.enve.app.data.hardcover.HardcoverReconciliationCoordinator
import com.enve.app.data.hardcover.HardcoverReconciliationField
import com.enve.app.data.hardcover.HardcoverReconciliationPolicy
import com.enve.app.data.hardcover.HardcoverReconciliationRecord
import com.enve.app.data.hardcover.HardcoverReconciliationRow
import com.enve.app.data.hardcover.HardcoverReconciliationState
import com.enve.app.data.hardcover.HardcoverTransferBook
import com.enve.app.data.hardcover.HardcoverTransferDirection
import com.enve.app.data.hardcover.hardcoverRowSelections
import com.enve.app.data.hardcover.hardcoverSuggestedSelections
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

enum class HardcoverCompareFilter(val label: String) {
    CHANGES("Changes"),
    REVIEW("Review"),
    UNMATCHED("Unmatched"),
    DUPLICATES("Formats"),
    SYNCED("In sync"),
    REJECTED("Rejected"),
}

sealed interface HardcoverCompareConfirmation {
    data class Apply(val title: String, val selections: List<HardcoverChangeSelection>) : HardcoverCompareConfirmation
    data class Bulk(val counts: Map<HardcoverReconciliationField, Int>) : HardcoverCompareConfirmation
    data class ApproveConfident(val count: Int) : HardcoverCompareConfirmation
    data class Undo(val record: HardcoverReconciliationRecord) : HardcoverCompareConfirmation
    data class Reject(val row: HardcoverReconciliationRow, val remoteId: Int?) : HardcoverCompareConfirmation
}

data class HardcoverCompareUi(
    val filter: HardcoverCompareFilter = HardcoverCompareFilter.CHANGES,
    val query: String = "",
    val directions: Map<String, Map<HardcoverReconciliationField, HardcoverTransferDirection?>> = emptyMap(),
    val confirmation: HardcoverCompareConfirmation? = null,
    val matching: HardcoverReconciliationRow? = null,
    val matchQuery: String = "",
)

@HiltViewModel
class HardcoverReconciliationViewModel @Inject constructor(
    private val coordinator: HardcoverReconciliationCoordinator,
) : ViewModel() {
    val state: StateFlow<HardcoverReconciliationState> = coordinator.state

    private val mutableUi = MutableStateFlow(HardcoverCompareUi())
    val ui: StateFlow<HardcoverCompareUi> = mutableUi.asStateFlow()

    val rows: StateFlow<List<HardcoverReconciliationRow>> = combine(
        coordinator.state.map { it.scan?.rows.orEmpty() }.distinctUntilChanged(),
        mutableUi.map { it.filter to it.query.trim() }.distinctUntilChanged(),
    ) { rows, (filter, query) ->
        rows.filter { it.matches(filter) && (query.isEmpty() || it.book.title.contains(query, true) || it.book.author.orEmpty().contains(query, true)) }
    }.flowOn(Dispatchers.Default).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val counts: StateFlow<Map<HardcoverCompareFilter, Int>> = coordinator.state
        .map { it.scan?.rows.orEmpty() }
        .distinctUntilChanged()
        .map { rows -> HardcoverCompareFilter.entries.associateWith { filter -> rows.count { it.matches(filter) } } }
        .flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyMap())

    val matchResults: StateFlow<List<HardcoverTransferBook>> = combine(
        coordinator.state.map { it.scan?.remote.orEmpty() }.distinctUntilChanged(),
        mutableUi.map { it.matchQuery.trim() }.distinctUntilChanged(),
    ) { remote, query ->
        if (query.length < 2) emptyList()
        else remote.asSequence()
            .filter { it.title.contains(query, true) || it.author.orEmpty().contains(query, true) }
            .take(MATCH_LIMIT)
            .toList()
    }.flowOn(Dispatchers.Default).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    fun onForeground(force: Boolean) {
        viewModelScope.launch { coordinator.foreground(force) }
    }

    fun refreshAccount() {
        viewModelScope.launch { coordinator.refreshAccount() }
    }

    fun accountChanged() {
        mutableUi.value = HardcoverCompareUi()
        viewModelScope.launch { coordinator.refreshAccount() }
    }

    fun scan() {
        mutableUi.update { it.copy(directions = emptyMap()) }
        viewModelScope.launch { coordinator.scan() }
    }

    fun setFilter(filter: HardcoverCompareFilter) = mutableUi.update { it.copy(filter = filter) }

    fun setQuery(query: String) = mutableUi.update { it.copy(query = query) }

    fun setDirection(row: HardcoverReconciliationRow, field: HardcoverReconciliationField, direction: HardcoverTransferDirection?) {
        mutableUi.update { ui ->
            val current = ui.directions[row.key].orEmpty()
            ui.copy(directions = ui.directions + (row.key to current + (field to direction)))
        }
    }

    fun setFieldEnabled(field: HardcoverReconciliationField, enabled: Boolean) {
        coordinator.updateSettings { it.copy(enabledFields = if (enabled) it.enabledFields + field.key else it.enabledFields - field.key) }
        refreshPlan()
    }

    fun setPolicy(field: HardcoverReconciliationField, policy: HardcoverReconciliationPolicy) {
        coordinator.updateSettings { it.copy(policies = it.policies + (field.key to policy.key)) }
        refreshPlan()
    }

    private fun refreshPlan() {
        mutableUi.update { it.copy(directions = emptyMap(), confirmation = null) }
        viewModelScope.launch { coordinator.refreshPlan() }
    }

    fun setAutomaticScan(enabled: Boolean) = coordinator.updateSettings { it.copy(automaticScan = enabled) }

    fun setAutomaticApply(enabled: Boolean) = coordinator.updateSettings { it.copy(automaticApply = enabled) }

    fun requestApply(row: HardcoverReconciliationRow) {
        val selections = hardcoverRowSelections(row, mutableUi.value.directions[row.key].orEmpty())
        if (selections.isEmpty()) return
        mutableUi.update { it.copy(confirmation = HardcoverCompareConfirmation.Apply(row.book.title, selections)) }
    }

    fun requestBulk() {
        val rows = coordinator.state.value.scan?.rows ?: return
        val counts = HardcoverReconciliationField.entries
            .associateWith { field -> hardcoverSuggestedSelections(rows, setOf(field)).size }
            .filterValues { it > 0 }
        if (counts.isEmpty()) return
        mutableUi.update { it.copy(confirmation = HardcoverCompareConfirmation.Bulk(counts)) }
    }

    fun requestApproveConfident() {
        val count = coordinator.state.value.scan?.summary?.confident ?: 0
        if (count == 0) return
        mutableUi.update { it.copy(confirmation = HardcoverCompareConfirmation.ApproveConfident(count)) }
    }

    fun requestUndo(record: HardcoverReconciliationRecord) =
        mutableUi.update { it.copy(confirmation = HardcoverCompareConfirmation.Undo(record)) }

    fun requestReject(row: HardcoverReconciliationRow, remoteId: Int?) =
        mutableUi.update { it.copy(confirmation = HardcoverCompareConfirmation.Reject(row, remoteId)) }

    fun dismissConfirmation() = mutableUi.update { it.copy(confirmation = null) }

    fun confirm(fields: Set<HardcoverReconciliationField> = emptySet()) {
        val confirmation = mutableUi.value.confirmation ?: return
        mutableUi.update { it.copy(confirmation = null) }
        viewModelScope.launch {
            when (confirmation) {
                is HardcoverCompareConfirmation.Apply -> {
                    coordinator.apply(confirmation.selections)
                    val keys = confirmation.selections.mapTo(mutableSetOf()) { it.key }
                    mutableUi.update { ui -> ui.copy(directions = ui.directions - keys) }
                }
                is HardcoverCompareConfirmation.Bulk -> {
                    val rows = coordinator.state.value.scan?.rows ?: return@launch
                    coordinator.apply(hardcoverSuggestedSelections(rows, fields))
                }
                is HardcoverCompareConfirmation.ApproveConfident -> coordinator.approveConfident()
                is HardcoverCompareConfirmation.Undo -> coordinator.undo(confirmation.record)
                is HardcoverCompareConfirmation.Reject -> coordinator.reject(confirmation.row.key, confirmation.remoteId)
            }
        }
    }

    fun approve(row: HardcoverReconciliationRow, remoteId: Int) {
        mutableUi.update { it.copy(matching = null, matchQuery = "") }
        viewModelScope.launch { coordinator.approve(row.key, remoteId) }
    }

    fun restore(token: String) {
        viewModelScope.launch { coordinator.restore(token) }
    }

    fun retry(record: HardcoverReconciliationRecord) {
        viewModelScope.launch { coordinator.retry(record) }
    }

    fun beginMatching(row: HardcoverReconciliationRow) =
        mutableUi.update { it.copy(matching = row, matchQuery = row.book.title) }

    fun setMatchQuery(query: String) = mutableUi.update { it.copy(matchQuery = query) }

    fun cancelMatching() = mutableUi.update { it.copy(matching = null, matchQuery = "") }

    fun clearMessages() = coordinator.clearMessages()

    private fun HardcoverReconciliationRow.matches(filter: HardcoverCompareFilter): Boolean = when (filter) {
        HardcoverCompareFilter.CHANGES -> state == HardcoverMatchState.LINKED && items.isNotEmpty()
        HardcoverCompareFilter.REVIEW -> state == HardcoverMatchState.CONFIDENT || state == HardcoverMatchState.REVIEW
        HardcoverCompareFilter.UNMATCHED -> state == HardcoverMatchState.UNMATCHED
        HardcoverCompareFilter.DUPLICATES -> formats > 1
        HardcoverCompareFilter.SYNCED -> state == HardcoverMatchState.LINKED && items.isEmpty()
        HardcoverCompareFilter.REJECTED -> state == HardcoverMatchState.REJECTED
    }

    private companion object {
        const val MATCH_LIMIT = 40
    }
}

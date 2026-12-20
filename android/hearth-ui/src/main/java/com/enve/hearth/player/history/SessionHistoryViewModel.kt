package com.enve.hearth.player.history

import androidx.lifecycle.ViewModel
import com.enve.engine.sessionhistory.SessionHistory
import com.enve.engine.sessionhistory.SessionHistoryEntry
import com.enve.engine.sessionhistory.SessionHistoryFacade
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.StateFlow
import javax.inject.Inject

@HiltViewModel
class SessionHistoryViewModel @Inject constructor(
    private val facade: SessionHistoryFacade,
) : ViewModel() {
    val history: StateFlow<SessionHistory> = facade.history

    fun refresh() = facade.refreshServerSessions()

    fun jumpTo(entry: SessionHistoryEntry): Boolean = facade.jumpTo(entry)
}

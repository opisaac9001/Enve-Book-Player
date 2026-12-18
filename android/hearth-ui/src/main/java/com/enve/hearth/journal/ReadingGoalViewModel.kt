package com.enve.hearth.journal

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.enve.core.data.local.DailyReadingGoal
import com.enve.core.data.local.ReadingGoalReminder
import com.enve.core.data.local.ReadingGoalStore
import com.enve.engine.library.LibraryFacade
import com.enve.engine.prefs.PreferencesFacade
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.ZoneId
import javax.inject.Inject

@HiltViewModel
class ReadingGoalViewModel @Inject constructor(
    library: LibraryFacade,
    preferences: PreferencesFacade,
    private val goals: ReadingGoalStore,
) : ViewModel() {
    val progress: StateFlow<DailyGoalProgress?> = combine(
        goals.timeline,
        library.historySessions,
        preferences.readingEnabled,
        ReadingHistory.minuteTicks(),
    ) { timeline, sessions, readingEnabled, nowMs ->
        if (readingEnabled) {
            ReadingGoalPolicy.progress(timeline.goal, sessions, nowMs, ZoneId.systemDefault(), timeline.changes, timeline.rules)
        } else {
            null
        }
    }
        .distinctUntilChanged()
        .flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    val reminder: StateFlow<ReadingGoalReminder> = goals.timeline
        .map { it.reminder }
        .distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), ReadingGoalReminder())

    fun save(goal: DailyReadingGoal, reminderEnabled: Boolean, reminderMinute: Int) {
        viewModelScope.launch {
            goals.save(goal)
            goals.saveReminder(reminderEnabled, reminderMinute)
        }
    }

    fun disable() {
        viewModelScope.launch { goals.disable() }
    }

    fun pauseReminders() {
        viewModelScope.launch { goals.pauseReminders(LocalDate.now().plusDays(REMINDER_PAUSE_DAYS - 1)) }
    }

    fun resumeReminders() {
        viewModelScope.launch { goals.resumeReminders() }
    }

    private companion object {
        const val REMINDER_PAUSE_DAYS = 7L
    }
}

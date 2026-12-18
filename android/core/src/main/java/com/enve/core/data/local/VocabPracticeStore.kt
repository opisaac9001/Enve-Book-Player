package com.enve.core.data.local

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import dagger.hilt.android.qualifiers.ApplicationContext
import java.time.LocalDate
import javax.inject.Inject
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

class VocabPracticeStore(private val dataStore: DataStore<Preferences>) {
    @Inject
    constructor(@ApplicationContext context: Context) : this(context.enveDataStore)

    private val dayKey = longPreferencesKey("vocabulary.practiceDay")
    private val countKey = intPreferencesKey("vocabulary.practiceCount")

    data class DailyCount(val day: Long?, val attempts: Int) {
        fun on(date: LocalDate) = if (day == date.toEpochDay()) attempts else 0
    }

    val dailyCount = dataStore.data.map { DailyCount(it[dayKey], it[countKey] ?: 0) }.distinctUntilChanged()

    suspend fun record(day: LocalDate = LocalDate.now()) {
        dataStore.edit {
            val date = day.toEpochDay()
            val count = if (it[dayKey] == date) it[countKey] ?: 0 else 0
            it[dayKey] = date
            it[countKey] = count + 1
        }
    }
}

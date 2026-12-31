package com.enve.core.data.local

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class ComicReadingDirectionOverrideStore(private val dataStore: DataStore<Preferences>) {
    @Inject
    constructor(@ApplicationContext context: Context) : this(context.enveDataStore)

    val defaultDirection = dataStore.data.map { it[defaultKey] ?: "LEFT_TO_RIGHT" }

    suspend fun saveDefaultDirection(direction: String) {
        dataStore.edit { it[defaultKey] = direction }
    }

    val continueSeries = dataStore.data.map { it[continueSeriesKey] ?: false }

    suspend fun saveContinueSeries(enabled: Boolean) {
        dataStore.edit { it[continueSeriesKey] = enabled }
    }

    val inspectContrast = dataStore.data.map { it[inspectContrastKey] ?: false }

    suspend fun saveInspectContrast(enabled: Boolean) {
        dataStore.edit { it[inspectContrastKey] = enabled }
    }

    val inspectPower = dataStore.data.map { it[inspectPowerKey] ?: "X2" }

    suspend fun saveInspectPower(power: String) {
        dataStore.edit { it[inspectPowerKey] = power }
    }

    suspend fun direction(bookKey: String): String? = dataStore.data.first()[key(bookKey)]

    suspend fun save(bookKey: String, direction: String) {
        dataStore.edit { preferences -> preferences[key(bookKey)] = direction }
    }

    suspend fun clear(bookKey: String) {
        dataStore.edit { preferences -> preferences.remove(key(bookKey)) }
    }

    suspend fun providerDirection(bookKey: String): String? = dataStore.data.first()[providerKey(bookKey)]

    suspend fun saveProviderDirection(bookKey: String, direction: String?) {
        dataStore.edit { preferences ->
            if (direction == null) preferences.remove(providerKey(bookKey))
            else preferences[providerKey(bookKey)] = direction
        }
    }

    private val defaultKey = stringPreferencesKey("reader.comic.defaultDirection")
    private val continueSeriesKey = booleanPreferencesKey("reader.comic.continueSeries")
    private val inspectContrastKey = booleanPreferencesKey("reader.comic.inspectContrast")
    private val inspectPowerKey = stringPreferencesKey("reader.comic.inspectPower")

    private fun providerKey(bookKey: String) =
        stringPreferencesKey("reader.comic.providerDirection.$bookKey")

    private fun key(bookKey: String) =
        stringPreferencesKey("reader.comic.directionOverride.$bookKey")
}

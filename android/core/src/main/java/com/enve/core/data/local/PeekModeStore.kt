package com.enve.core.data.local

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import com.enve.core.data.model.Book
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class PeekModeStore(private val dataStore: DataStore<Preferences>) {
    @Inject
    constructor(@ApplicationContext context: Context) : this(context.enveDataStore)

    private fun key(book: Book) = booleanPreferencesKey("reader.peek.${book.uniqueKey}")

    fun observe(book: Book) = dataStore.data.map { it[key(book)] == true }.distinctUntilChanged()

    suspend fun choose(book: Book, peek: Boolean) {
        dataStore.edit { preferences ->
            if (peek) preferences[key(book)] = true else preferences.remove(key(book))
        }
    }
}

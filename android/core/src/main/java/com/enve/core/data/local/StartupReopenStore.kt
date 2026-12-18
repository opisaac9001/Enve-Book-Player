package com.enve.core.data.local

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import com.enve.core.data.model.AppMediaType
import com.enve.core.data.model.Book
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

private val ENABLED = booleanPreferencesKey("startupReopen.enabled")
private val FORMAT = stringPreferencesKey("startupReopen.format")
private val PENDING_ATTEMPT = stringPreferencesKey("startupReopen.pendingAttempt")

enum class StartupReopenFormat(val label: String) {
    LAST_USED("Last used"),
    EBOOK("Ebook first"),
    AUDIOBOOK("Audiobook first"),
}

sealed interface StartupReopenTarget {
    val book: Book

    data class Reader(override val book: Book) : StartupReopenTarget
    data class Player(override val book: Book) : StartupReopenTarget
    data class Detail(override val book: Book) : StartupReopenTarget
}

class StartupReopenStore(private val dataStore: DataStore<Preferences>) {
    val enabled: Flow<Boolean> = dataStore.data.map { it[ENABLED] ?: false }.distinctUntilChanged()

    val format: Flow<StartupReopenFormat> = dataStore.data.map { formatFor(it[FORMAT]) }.distinctUntilChanged()

    suspend fun setEnabled(enabled: Boolean) {
        dataStore.edit { it[ENABLED] = enabled }
    }

    suspend fun setFormat(format: StartupReopenFormat) {
        dataStore.edit { it[FORMAT] = format.name }
    }

    suspend fun beginAttempt(bookKey: String): Boolean {
        val updated = dataStore.edit { preferences ->
            if (preferences[PENDING_ATTEMPT] != null) preferences.remove(PENDING_ATTEMPT)
            else preferences[PENDING_ATTEMPT] = bookKey
        }
        return updated[PENDING_ATTEMPT] == bookKey
    }

    suspend fun finishAttempt() {
        dataStore.edit { it.remove(PENDING_ATTEMPT) }
    }

    companion object {
        fun formatFor(raw: String?): StartupReopenFormat =
            StartupReopenFormat.entries.firstOrNull { it.name == raw } ?: StartupReopenFormat.LAST_USED

        fun usesReader(book: Book): Boolean = book.mediaType == AppMediaType.EBOOK

        fun target(
            lastOpened: Book,
            counterpart: Book?,
            format: StartupReopenFormat,
            canRead: (Book) -> Boolean,
            canPresentPlayer: (Book) -> Boolean,
        ): StartupReopenTarget? {
            val candidates = listOfNotNull(lastOpened, counterpart)
            val ordered = when (format) {
                StartupReopenFormat.LAST_USED -> candidates
                StartupReopenFormat.EBOOK -> candidates.sortedBy { !usesReader(it) }
                StartupReopenFormat.AUDIOBOOK -> candidates.sortedBy { usesReader(it) }
            }
            ordered.firstOrNull { if (usesReader(it)) canRead(it) else canPresentPlayer(it) }?.let { book ->
                return if (usesReader(book)) StartupReopenTarget.Reader(book) else StartupReopenTarget.Player(book)
            }
            return ordered.firstOrNull { it.mediaType == AppMediaType.AUDIOBOOK }?.let(StartupReopenTarget::Detail)
        }
    }
}

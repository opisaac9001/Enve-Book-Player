package com.enve.app.hearth

import android.content.Context
import android.content.SharedPreferences
import com.enve.app.data.repository.GrimmoryRepository
import com.enve.audiobookshelf.AudiobookshelfRepository
import com.enve.bookorbit.BookOrbitRepository
import com.enve.core.data.local.ConnectionRegistry
import com.enve.core.data.local.DEFAULT_ADULT_PROFILE_ID
import com.enve.core.data.local.ProfileStorageLocations
import com.enve.core.data.model.Book
import com.enve.core.data.model.BookSource
import com.enve.core.data.model.ProviderConnection
import com.enve.engine.library.LibraryFacade
import com.enve.engine.library.SavedBookList
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito.RETURNS_SELF
import org.mockito.Mockito.mock
import org.mockito.Mockito.times
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`

class SavedBooksFacadeImplTest {
    private val connection = ProviderConnection("server", BookSource.GRIMMORY, "Books", "https://example.org", "reader")
    private val book = Book("grimmory-ab-7", "Title", connectionId = connection.id)
    private val grimmory = mock(GrimmoryRepository::class.java)

    private fun facade(): SavedBooksFacadeImpl {
        val context = mock(Context::class.java)
        val prefs = mock(SharedPreferences::class.java)
        val editor = mock(SharedPreferences.Editor::class.java, RETURNS_SELF)
        `when`(context.getSharedPreferences("saved_books", Context.MODE_PRIVATE)).thenReturn(prefs)
        `when`(prefs.edit()).thenReturn(editor)
        val locations = mock(ProfileStorageLocations::class.java)
        `when`(locations.profileId).thenReturn(DEFAULT_ADULT_PROFILE_ID)
        val library = mock(LibraryFacade::class.java)
        `when`(library.allBooks).thenReturn(flowOf(listOf(book, book.copy(id = "7"))))
        `when`(library.libraries).thenReturn(flowOf(emptyList()))
        val connections = mock(ConnectionRegistry::class.java)
        `when`(connections.getConnectionsSync()).thenReturn(listOf(connection))
        return SavedBooksFacadeImpl(
            context, library, connections, mock(AudiobookshelfRepository::class.java),
            mock(BookOrbitRepository::class.java), grimmory, locations,
        )
    }

    @Test
    fun skippedAssignmentRollsBackAndRequiresAnotherTap() = runBlocking<Unit> {
        val saved = facade()
        `when`(grimmory.setSavedShelfBook(book, "Favorites", true)).thenReturn(Result.success(Unit))
        `when`(grimmory.savedShelfBookIds("Favorites")).thenReturn(Result.success(emptySet()))
        `when`(grimmory.savedShelfBookIds("Enve For Later")).thenReturn(Result.success(emptySet()))
        saved.toggle(book, SavedBookList.FAVORITES)
        assertFalse(saved.contains(book, SavedBookList.FAVORITES))
        assertTrue(book.uniqueKey in saved.syncErrors.value)
        saved.refresh()
        verify(grimmory, times(1)).setSavedShelfBook(book, "Favorites", true)
        `when`(grimmory.savedShelfBookIds("Favorites")).thenReturn(Result.success(setOf("7")))
        saved.toggle(book, SavedBookList.FAVORITES)
        assertTrue(saved.contains(book, SavedBookList.FAVORITES))
        assertFalse(book.uniqueKey in saved.syncErrors.value)
    }

    @Test
    fun skippedCompanionRemovalReportsFailureWhenBothFormatsAreAvailable() = runBlocking<Unit> {
        val saved = facade()
        `when`(grimmory.savedShelfBookIds("Favorites")).thenReturn(Result.success(setOf("7")))
        `when`(grimmory.savedShelfBookIds("Enve For Later")).thenReturn(Result.success(emptySet()))
        `when`(grimmory.setSavedShelfBook(book, "Favorites", false)).thenReturn(Result.success(Unit))
        saved.refresh()
        saved.toggle(book, SavedBookList.FAVORITES)
        assertTrue(saved.contains(book, SavedBookList.FAVORITES))
        assertTrue(book.uniqueKey in saved.syncErrors.value)
        saved.refresh()
        verify(grimmory, times(1)).setSavedShelfBook(book, "Favorites", false)
    }

    @Test
    fun offlineCompanionRemovalStaysHiddenUntilRetried() = runBlocking<Unit> {
        val saved = facade()
        val present = Result.success(setOf("7"))
        `when`(grimmory.savedShelfBookIds("Favorites")).thenReturn(present, present, Result.success(emptySet()))
        `when`(grimmory.savedShelfBookIds("Enve For Later")).thenReturn(Result.success(emptySet()))
        `when`(grimmory.setSavedShelfBook(book, "Favorites", false))
            .thenReturn(Result.failure(java.io.IOException("Offline")), Result.success(Unit))
        saved.refresh()
        saved.toggle(book, SavedBookList.FAVORITES)
        assertFalse(saved.contains(book, SavedBookList.FAVORITES))
        assertTrue(book.uniqueKey in saved.syncErrors.value)
        saved.refresh()
        verify(grimmory, times(2)).setSavedShelfBook(book, "Favorites", false)
        assertFalse(saved.contains(book, SavedBookList.FAVORITES))
        assertFalse(book.uniqueKey in saved.syncErrors.value)
    }

    @Test
    fun failedRequestStaysPendingForRetry() = runBlocking<Unit> {
        val saved = facade()
        `when`(grimmory.setSavedShelfBook(book, "Favorites", true))
            .thenReturn(Result.failure(java.io.IOException("Offline")), Result.success(Unit))
        `when`(grimmory.savedShelfBookIds("Favorites"))
            .thenReturn(Result.success(emptySet()), Result.success(setOf("7")))
        `when`(grimmory.savedShelfBookIds("Enve For Later")).thenReturn(Result.success(emptySet()))
        saved.toggle(book, SavedBookList.FAVORITES)
        assertTrue(saved.contains(book, SavedBookList.FAVORITES))
        assertTrue(book.uniqueKey in saved.syncErrors.value)
        saved.refresh()
        verify(grimmory, times(2)).setSavedShelfBook(book, "Favorites", true)
        assertTrue(saved.contains(book, SavedBookList.FAVORITES))
        assertFalse(book.uniqueKey in saved.syncErrors.value)
    }
}

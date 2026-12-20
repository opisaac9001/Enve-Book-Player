package com.enve.core.data.local

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import com.enve.core.data.model.Book
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

class PeekModeStoreTest {
    @Test
    fun preferenceIsPerProfileAndConnectionAndCanBeCleared() = runBlocking {
        val directory = Files.createTempDirectory("peek").toFile()
        val job = SupervisorJob()
        val scope = CoroutineScope(job + Dispatchers.IO)
        try {
            val profile = PreferenceDataStoreFactory.create(scope = scope) { directory.resolve("one.preferences_pb") }
            val other = PreferenceDataStoreFactory.create(scope = scope) { directory.resolve("two.preferences_pb") }
            val store = PeekModeStore(profile)
            val book = Book(id = "1", title = "One", connectionId = "a")
            assertFalse(store.observe(book).first())
            store.choose(book, true)
            assertTrue(PeekModeStore(profile).observe(book).first())
            assertFalse(store.observe(book.copy(connectionId = "b")).first())
            assertFalse(store.observe(book.copy(id = "2")).first())
            assertFalse(PeekModeStore(other).observe(book).first())
            store.choose(book, false)
            assertFalse(store.observe(book).first())
        } finally {
            job.cancelAndJoin()
            directory.deleteRecursively()
        }
    }
}

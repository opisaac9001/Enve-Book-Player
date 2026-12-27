package com.enve.app.hearth

import com.enve.core.data.model.Book
import com.enve.core.data.model.ReaderAnnotation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StorytellerBookCopyTest {
    private val target = Book(id = "b", title = "River", connectionId = "server2")

    @Test fun keepsReaderDataWithoutCopyingProviderIdentifiers() {
        val source = ReaderAnnotation(
            id = "id", bookId = "old", connectionId = "server1", serverId = "42",
            selectedText = "Near the bridge", note = "Rain", locatorJson = "c2", syncEtag = "v1",
        )
        val copy = requireNotNull(source.detachedCopy(target))
        assertEquals(target.id, copy.bookId)
        assertEquals(target.connectionId, copy.connectionId)
        assertEquals(source.note, copy.note)
        assertEquals(source.selectedText, copy.selectedText)
        assertEquals(source.locatorJson, copy.locatorJson)
        assertNotEquals(source.id, copy.id)
        assertNull(copy.syncEtag)
        assertNull(copy.serverId)
        assertNull(source.copy(deletedAt = 1L).detachedCopy(target))
        assertNull(source.copy(connectionUnresolved = true).detachedCopy(target))
    }

    @Test fun protectsExistingDestinationPositions() {
        assertFalse(target.hasPosition())
        assertTrue(target.copy(epubLocator = "chapter1").hasPosition())
        assertTrue(target.copy(isFinished = true).hasPosition())
        assertTrue(target.copy(currentTime = 1).hasPosition())
        assertTrue(target.copy(epubProgress = 0.0001f).hasPosition())
    }
}

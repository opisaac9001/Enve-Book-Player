package com.enve.hearth.player

import com.enve.core.data.model.Book
import com.enve.hearth.shell.needsStoryReminder
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StoryReminderTest {
    @Test fun remindersWaitThreeDaysAndExcludeUnstartedAndFinishedBooks() {
        val book = Book("id", "Book", lastReadTime = 10, epubProgress = 0.25f)
        val now = 10 + 3 * 86_400_000L
        assertTrue(book.needsStoryReminder(now))
        assertFalse(book.needsStoryReminder(now - 1))
        assertFalse(book.copy(lastReadTime = 0).needsStoryReminder(now))
        assertFalse(book.copy(epubProgress = null).needsStoryReminder(now))
        assertFalse(book.copy(isFinished = true).needsStoryReminder(now))
    }
}

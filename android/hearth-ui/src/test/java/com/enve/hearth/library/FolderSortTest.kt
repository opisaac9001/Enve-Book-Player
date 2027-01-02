package com.enve.hearth.library

import com.enve.core.data.model.Book
import org.junit.Assert.assertEquals
import org.junit.Test

class FolderSortTest {
    private val early = Book("1", "Second", publishedDate = "2024-01-27", addedOn = 10, lastReadTime = 100)
    private val late = Book("2", "First", publishedDate = "2024-10-12", addedOn = 20)
    private val unknown = Book("3", "Absent")
    private val books = listOf(unknown, late, early)

    @Test fun datesUseDayPrecisionAndPutUnknownLastInEitherDirection() {
        val yearOnly = Book("4", "Year", publishedDate = "2023")
        fun ordered(direction: SortDirection) = (books + yearOnly).sortedWith(
            comparatorFor(listOf(SortDescriptor(LibrarySort.PUBLICATION, direction))),
        )
        assertEquals(listOf(yearOnly, early, late, unknown), ordered(SortDirection.ASCENDING))
        assertEquals(listOf(late, early, yearOnly, unknown), ordered(SortDirection.DESCENDING))
    }

    @Test fun downloadsAndCatalogAdditionsAreIndependentOfReadingActivity() {
        val dates = mapOf(early.uniqueKey to 90L, late.uniqueKey to 70L)
        fun ordered(field: LibrarySort) = books.sortedWith(comparatorFor(listOf(SortDescriptor(field, SortDirection.DESCENDING)), dates))
        assertEquals(listOf(early, late, unknown), ordered(LibrarySort.DOWNLOAD))
        assertEquals(listOf(late, early, unknown), ordered(LibrarySort.ADDED))
    }

    @Test fun preferencesPreservePriorityAndDefaultOrder() {
        val settings = FolderOptions(StatusFilter.UNREAD, listOf(
            SortDescriptor(LibrarySort.PUBLICATION, SortDirection.DESCENDING),
            SortDescriptor(LibrarySort.TITLE, SortDirection.ASCENDING),
        ))
        assertEquals(settings, FolderOptions.decode(settings.encode()))
        assertEquals(FolderOptions(), FolderOptions.decode(""))
        assertEquals(FolderOptions(), FolderOptions.decode(FolderOptions().encode()))
        for (kind in BookFilterKind.entries) {
            val titles = listOf(early, late).map { it.copy(author = "A", narrator = "A", seriesName = "A", categories = listOf("A")) }
            assertEquals(titles, filterTitleGroups(BookFilter(kind, "A"), titles, emptyList(), preserveOrder = true).map { it.primary })
        }
    }
}

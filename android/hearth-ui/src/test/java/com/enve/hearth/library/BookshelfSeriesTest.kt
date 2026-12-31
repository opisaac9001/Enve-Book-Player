package com.enve.hearth.library

import com.enve.core.data.model.Book
import org.junit.Assert.assertEquals
import org.junit.Test

class BookshelfSeriesTest {
    @Test
    fun groupingPreservesFirstPositionAndScope() {
        val issues = (1..128).map {
            Book(
                id = it.toString(), title = "Issue $it", connectionId = "source", libraryId = "comics",
                seriesName = "Saga", seriesNumber = it.toString(), isFinished = it == 1,
                readProgress = if (it == 101) .3f else 0f,
            )
        }
        val other = issues.first().copy(connectionId = "another")
        val separate = issues[1].copy(libraryId = "other")
        val grouped = groupBookshelf(listOf(other) + issues.reversed() + separate)
        assertEquals(listOf("1", "128", "2"), grouped.shelf.map { it.id })
        assertEquals(1, grouped.boxes.size)
        val box = grouped.boxes.getValue(issues.last().uniqueKey)
        assertEquals(issues, box.volumes)
        assertEquals("101", box.next?.id)
        assertEquals(1, box.finished)
    }
}

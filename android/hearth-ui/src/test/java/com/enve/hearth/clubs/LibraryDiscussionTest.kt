package com.enve.hearth.clubs

import com.enve.core.data.model.LibraryClubPost
import com.enve.core.data.model.LibraryClubPosts
import com.enve.core.data.model.LibraryClubRead
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LibraryDiscussionTest {
    private fun post(id: Int, point: Int) = LibraryClubPost(id, "Reader", "Thought", point, "2030-01-01T12:00:00Z", false)
    private val read = LibraryClubRead(
        3, 42, "Letters", null, 42, 0,
        listOf(post(25, 50), post(21, 25), post(18, 0), post(7, 25)),
        listOf(25, 50),
    )

    @Test
    fun newestCheckpointPageUsesOnlyItsOwnLastId() {
        val page = read.thread(25, null)
        assertEquals(listOf(21, 7), page.posts.map { it.id })
        assertEquals(7, page.next)
        assertNull(read.thread(0, null).next)
        assertFalse(read.unlocked(10))
    }

    @Test
    fun manualProgressUnlocksTheNextDiscussionWithoutChangingLibraryProgress() {
        val farther = read.copy(offline = 50)
        assertFalse(read.unlocked(50))
        assertTrue(farther.unlocked(50))
        assertEquals(42, farther.progress)
        assertEquals(listOf(25), farther.thread(50, null).posts.map { it.id })
    }

    @Test
    fun aRewindHidesCachedAndPagedSpoilersAndCursors() {
        val page = LibraryClubPosts(listOf(post(6, 25), post(5, 50)), 4)
        assertEquals(listOf(6), read.thread(25, page).posts.map { it.id })
        val rewound = read.copy(progress = 12)
        assertTrue(rewound.thread(25, page).posts.isEmpty())
        assertNull(rewound.thread(25, page).next)
        assertTrue(rewound.thread(25, null).posts.isEmpty())
        assertNull(read.thread(25, page.copy(next = null)).next)
    }
}

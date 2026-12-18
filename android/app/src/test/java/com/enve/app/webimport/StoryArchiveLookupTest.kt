package com.enve.app.webimport

import com.enve.app.data.fileimport.WebStoryFollow
import com.enve.app.data.fileimport.WebStoryFollowKind
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class StoryArchiveLookupTest {

    @get:Rule
    val folder = TemporaryFolder()

    private fun identity(portable: String, book: String) = StoryIdentity(portable, book, emptyMap(), "d", 1L)

    private fun follow(book: String, newChapters: Int = 1) = WebStoryFollow(
        bookId = book,
        kind = WebStoryFollowKind.ROYAL_ROAD,
        title = book,
        sourceUrl = "https://example.com/fiction/$book",
        newChapters = newChapters,
        unreadHrefs = List(newChapters) { "c$it.xhtml" },
        updatedAt = 1L,
    )

    @Test
    fun archivedBookIdsMapsOnlyArchivedPortableStories() {
        val state = StorySyncState(shelf = mapOf("p1" to StoryShelfChange(true, 2), "p2" to StoryShelfChange(false, 3), "p3" to StoryShelfChange(true, 4)))
        assertEquals(setOf("b1"), state.archivedBookIds(listOf(identity("p1", "b1"), identity("p2", "b2"))))
    }

    @Test
    fun shelfHidesArchivedStoriesAndKeepsTheirUnreadState() {
        val archived = follow("a", newChapters = 3)
        val stories = listOf(archived, follow("b"))
        assertEquals(listOf("b"), stories.shelfStories(setOf("a")).map { it.bookId })
        assertEquals(listOf("a", "b"), stories.shelfStories(emptySet()).map { it.bookId }.sorted())
        assertEquals(3, archived.newChapters)
    }

    @Test
    fun lookupFollowsArchiveAndUnarchiveWrites() = runBlocking {
        val directory = File(folder.root, "story-transfer")
        StoryIdentityStore(File(directory, "books.json")).save(listOf(identity("p1", "b1")))
        val store = StorySyncStore(File(directory, "sync-review.json"))
        val lookup = StoryArchiveLookup.at(directory)
        assertTrue(lookup.refresh().isEmpty())

        store.write(StorySyncState(shelf = mapOf("p1" to StoryShelfChange(true, 1))))
        assertEquals(setOf("b1"), lookup.archived.value)

        store.write(StorySyncState(shelf = mapOf("p1" to StoryShelfChange(false, 2))))
        assertTrue(lookup.archived.value.isEmpty())
    }

    @Test
    fun lookupPicksUpRemoteChangesOnRefresh() = runBlocking {
        val directory = File(folder.root, "story-transfer")
        StoryIdentityStore(File(directory, "books.json")).save(listOf(identity("p1", "b1")))
        val lookup = StoryArchiveLookup.at(directory)
        assertTrue(lookup.refresh().isEmpty())

        File(directory, "sync-review.json").writeText("""{"shelf":{"p1":{"archived":true,"modified":5}}}""")
        assertEquals(setOf("b1"), lookup.refresh())
    }

    @Test
    fun lookupsAreIsolatedPerProfileDirectory() = runBlocking {
        val first = File(folder.root, "one/story-transfer")
        val second = File(folder.root, "two/story-transfer")
        StoryIdentityStore(File(first, "books.json")).save(listOf(identity("p1", "b1")))
        StoryIdentityStore(File(second, "books.json")).save(listOf(identity("p1", "b1")))
        StorySyncStore(File(first, "sync-review.json")).write(StorySyncState(shelf = mapOf("p1" to StoryShelfChange(true, 1))))

        assertEquals(setOf("b1"), StoryArchiveLookup.at(first).refresh())
        assertTrue(StoryArchiveLookup.at(second).refresh().isEmpty())
    }
}

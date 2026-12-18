package com.enve.app.data.fileimport

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class WebStoryFollowStoreTest {

    @get:Rule
    val folder = TemporaryFolder()

    private fun follow(id: String = "local-1") =
        WebStoryFollow(id, WebStoryFollowKind.ROYAL_ROAD, "  The   Long Road ", "https://www.royalroad.com/fiction/77")

    @Test
    fun followsPersistAcrossStoreInstancesAndAreSanitized() = runBlocking {
        val file = File(folder.root, "a/follows.json")
        val store = WebStoryFollowStore.at(file)
        store.put(
            follow().copy(
                newChapters = -3,
                etag = "\"ok\"\n",
                filter = "  Chapter  ",
                seenPosts = listOf("abc", "ABC", "abc", "../x"),
                pendingPosts = listOf(
                    WebStoryFeedPost("k1", "  Post   one ", "https://blog.example/1"),
                    WebStoryFeedPost("k2", "Secret", "https://user:pw@blog.example/2"),
                    WebStoryFeedPost("k1", "Dup", "https://blog.example/1"),
                ),
            ),
        )

        val saved = checkNotNull(store.get("local-1"))
        assertEquals("The Long Road", saved.title)
        assertEquals(0, saved.newChapters)
        assertNull(saved.etag)
        assertEquals("Chapter", saved.filter)
        assertEquals(listOf("abc"), saved.seenPosts)
        assertEquals(listOf("Post one"), saved.pendingPosts.map { it.title })
        assertEquals(listOf(saved), store.follows.value)
        assertTrue(file.isFile)
        assertFalse(File(file.parentFile, "follows.json.tmp").exists())

        assertTrue(WebStoryFollowStore.at(File(folder.root, "a/follows.json")) === store)
        file.copyTo(File(folder.root, "b/follows.json"))
        assertEquals(listOf(saved), WebStoryFollowStore.at(File(folder.root, "b/follows.json")).all())
    }

    @Test
    fun invalidFollowsAreRefusedAndUpdatesStayOnTheirBook() = runBlocking {
        val store = WebStoryFollowStore.at(File(folder.root, "follows.json"))
        assertThrows(IllegalArgumentException::class.java) { runBlocking { store.put(follow("../escape")) } }
        assertThrows(IllegalArgumentException::class.java) { runBlocking { store.put(follow().copy(sourceUrl = "file:///etc/passwd")) } }
        assertThrows(IllegalArgumentException::class.java) { runBlocking { store.put(follow().copy(sourceUrl = "https://u:p@royalroad.com/fiction/1")) } }
        assertThrows(IllegalArgumentException::class.java) { runBlocking { store.put(follow().copy(kind = WebStoryFollowKind.FEED)) } }
        assertThrows(IllegalArgumentException::class.java) { runBlocking { store.put(follow().copy(title = "   ")) } }
        assertTrue(store.all().isEmpty())

        store.put(follow("local-1"))
        store.put(follow("local-2"))
        store.update("local-1") { it.copy(newChapters = 4) }
        assertThrows(IllegalArgumentException::class.java) { runBlocking { store.update("local-1") { it.copy(bookId = "local-2") } } }
        assertNull(store.update("missing") { it.copy(newChapters = 9) })
        assertEquals(listOf(4, 0), store.all().map { it.newChapters })

        store.markSeen("local-1")
        assertEquals(0, checkNotNull(store.get("local-1")).newChapters)
        store.remove("local-1")
        assertEquals(listOf("local-2"), store.all().map { it.bookId })
    }

    @Test
    fun corruptOrOversizedFilesLoadEmpty() = runBlocking {
        val corrupt = File(folder.root, "corrupt.json").apply { writeText("{not json") }
        assertTrue(WebStoryFollowStore.at(corrupt).all().isEmpty())
        val huge = File(folder.root, "huge.json").apply { writeBytes(ByteArray(5 * 1024 * 1024) { ' '.code.toByte() }) }
        assertTrue(WebStoryFollowStore.at(huge).all().isEmpty())
    }

    @Test
    fun capsLimitTheNumberOfFollows() = runBlocking {
        val store = WebStoryFollowStore.at(File(folder.root, "many.json"))
        repeat(WebStoryFollowStore.MAX_FOLLOWS) { store.put(follow("local-$it")) }
        assertThrows(IllegalStateException::class.java) { runBlocking { store.put(follow("local-extra")) } }
        store.put(follow("local-0").copy(newChapters = 1))
        assertEquals(WebStoryFollowStore.MAX_FOLLOWS, store.all().size)
    }

    @Test
    fun unreadChaptersAreTrackedByHrefAndClearIndividually() = runBlocking {
        val file = File(folder.root, "unread.json")
        val store = WebStoryFollowStore.at(file)
        store.put(
            follow().copy(
                newChapters = 9,
                unreadHrefs = listOf("chapter-0004.xhtml", "../x", "chapter-0002.xhtml", "chapter-0004.xhtml"),
                revisionSummary = "  1 new chapter ",
            ),
        )
        val saved = checkNotNull(store.get("local-1"))
        assertEquals(listOf("chapter-0004.xhtml", "chapter-0002.xhtml"), saved.unreadHrefs)
        assertEquals(2, saved.newChapters)
        assertEquals("1 new chapter", saved.revisionSummary)

        store.markChapterRead("local-1", "chapter-0004.xhtml")
        store.markChapterRead("local-1", "chapter-0009.xhtml")
        assertEquals(listOf("chapter-0002.xhtml"), checkNotNull(store.get("local-1")).unreadHrefs)
        assertEquals(1, checkNotNull(store.get("local-1")).newChapters)

        store.markChapterRead("local-1", "chapter-0002.xhtml")
        assertEquals(0, checkNotNull(store.get("local-1")).newChapters)

        store.put(follow("local-2").copy(newChapters = 3))
        assertEquals(3, checkNotNull(store.get("local-2")).newChapters)
        store.update("local-2") { it.copy(unreadHrefs = listOf("chapter-0001.xhtml")) }
        store.markSeen("local-2")
        val seen = checkNotNull(store.get("local-2"))
        assertEquals(0, seen.newChapters)
        assertTrue(seen.unreadHrefs.isEmpty())
    }
}

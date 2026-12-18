package com.enve.app.webimport

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StorySyncDeletionsTest {
    private val note = "11111111-1111-4111-8111-111111111111"
    private val other = "22222222-2222-4222-8222-222222222222"
    private val now = 1_000_000L

    private fun mark(id: String, modified: Long, text: String = "Remember") =
        StoryMark(id, "note", "c1", 0.5, 0.5, "quiet valley", "In the ", ".", text, "", "", modified)

    private fun progress(modified: Long) = StoryMark("progress", "progress", "c1", 0.2, 0.2, "", "", "", "", "", "", modified)

    private fun library(device: String, vararg marks: StoryMark, deletions: List<StoryDeletion> = emptyList()) = StoryArchive(
        "enve-stories", 1, device,
        listOf(
            PortableStory(
                "book", "Bright river", "", listOf(StorySection("c1", "River", "In the quiet valley.", null, false)),
                null, marks.toList(), emptyList(), 1L, null, null,
            ),
        ),
        emptyList(), deletions,
    )

    @Test
    fun offlineEditsAndReorderConvergeAcrossTwoThousandChapters() {
        val seed = library("a", mark(note, 10), mark(other, 10).copy(kind = "bookmark"),
            mark("33333333-3333-4333-8333-333333333333", 10).copy(kind = "highlight"),
            progress(10).copy(quote = "quiet valley", before = "In the ", after = "."))
        val text = "The lantern shines on the river. ".repeat(12)
        val chapters = seed.books.single().chapters + (1..1999).map { StorySection("x$it", "Part $it", text, null, true) }
        val book = seed.books.single().copy(chapters = chapters)
        val base = seed.copy(books = listOf(book))
        val later = base.copy(books = listOf(book.copy(modified = 21, chapters = chapters.toMutableList().apply {
            this[1] = this[1].copy(text = "At midnight.")
        })))
        val earlier = base.copy(device = "b", books = listOf(book.copy(modified = 11, chapters = chapters.toMutableList().apply {
            this[0] = this[0].copy(text = "Before sunrise. " + this[0].text)
            this[1] = this[1].copy(title = "At the gate")
            reverse()
        })))
        val result = StoryLibraryMerge.merge(later, earlier, base)
        val peer = StoryLibraryMerge.merge(earlier, later, base)
        val merged = StoryArchiveCodec.decode(StoryArchiveCodec.encode(result)).books.single()
        assertEquals(peer.books.single().chapters, merged.chapters)
        assertEquals(chapters.map { it.id }.reversed(), merged.chapters.map { it.id })
        assertEquals("At the gate", merged.chapters[1998].title)
        assertEquals("At midnight.", merged.chapters[1998].text)
        assertTrue(merged.chapters.last().text.startsWith("Before sunrise."))
        assertEquals(book.marks.map { it.id }.toSet(), merged.marks.map { it.id }.toSet())
        assertTrue(merged.marks.all { it.chapter == "c1" })
        assertEquals(merged.chapters, StoryLibraryMerge.merge(result, later, result).books.single().chapters)
        val divergent = later.copy(books = listOf(book.copy(modified = 21, chapters = chapters.drop(1) + chapters.first())))
        assertTrue(runCatching { StoryLibraryMerge.merge(divergent, earlier, base) }.isFailure)
    }

    @Test
    fun versionOneArchivesWithoutDeletionsStillRoundTrip() {
        val plain = library("a", mark(note, 10))
        val encoded = StoryArchiveCodec.encode(plain).decodeToString()
        assertFalse("deletions" in encoded)
        assertEquals(plain, StoryArchiveCodec.decode(encoded.toByteArray()))
        val tracked = library("a", deletions = listOf(StoryDeletion("book", note, 20)))
        assertEquals(tracked, StoryArchiveCodec.decode(StoryArchiveCodec.encode(tracked)))
        val invalid = library("a", deletions = listOf(StoryDeletion("book", "progress", 20)))
        assertTrue(runCatching { StoryArchiveCodec.encode(invalid) }.isFailure)
    }

    @Test
    fun detectsOnlyMarksRemovedSinceThisDevicesLastSnapshot() {
        val base = library("a", mark(note, 10), mark(other, 10), progress(10))
        val local = library("a", mark(other, 10))
        val found = StorySyncDeletions.detect(local, base, mapOf(note to 500L), now)
        assertEquals(listOf(StoryDeletion("book", note, 500)), found)
        assertTrue(StorySyncDeletions.detect(local.copy(books = emptyList()), base, emptyMap(), now).isEmpty())
        assertTrue(StorySyncDeletions.detect(local, null, emptyMap(), now).isEmpty())
    }

    @Test
    fun appliesPeerDeletionsToUnchangedPreviouslySyncedMarks() {
        val base = library("a", mark(note, 10), mark(other, 10))
        val deletion = StoryDeletion("book", note, 20)
        val conflicts = mutableListOf<StoryConflict>()
        val result = StorySyncDeletions.apply(base, listOf(deletion), emptyList(), base, conflicts)
        assertEquals(listOf(other), result.archive.books.single().marks.map { it.id })
        assertEquals(note, result.removed.single().second.id)
        assertTrue(conflicts.isEmpty())
        val held = StorySyncDeletions.apply(base, listOf(deletion), emptyList(), base, conflicts) { _, _ -> true }
        assertEquals(1, held.held)
        assertEquals(2, held.archive.books.single().marks.size)
        assertEquals(listOf(deletion), StorySyncDeletions.retain(listOf(deletion), held.archive, now))
    }

    @Test
    fun newerEditsAndUnsyncedMarksSurviveDeletion() {
        val base = library("a", mark(note, 10))
        val edited = library("a", mark(note, 30, "Changed"))
        val deletion = StoryDeletion("book", note, 20)
        val conflicts = mutableListOf<StoryConflict>()
        val result = StorySyncDeletions.apply(edited, listOf(deletion), emptyList(), base, conflicts)
        assertEquals(edited, result.archive)
        assertEquals(1, conflicts.size)
        assertTrue(StorySyncDeletions.retain(listOf(deletion), result.archive, now).isEmpty())
        val unsynced = StorySyncDeletions.apply(library("a", mark(note, 10)), listOf(deletion), emptyList(), library("a"), conflicts)
        assertTrue(unsynced.removed.isEmpty())
        assertEquals(1, conflicts.size)
    }

    @Test
    fun ownDeletionIsNotResurrectedByAnUnchangedPeerCopy() {
        val base = library("a", mark(note, 10))
        val local = library("a")
        val peer = library("b", mark(note, 10))
        val own = StorySyncDeletions.detect(local, base, emptyMap(), now)
        val merged = StoryLibraryMerge.merge(local, peer, base, mutableListOf())
        assertEquals(1, merged.books.single().marks.size)
        val result = StorySyncDeletions.apply(merged, own, own, base, mutableListOf())
        assertTrue(result.archive.books.single().marks.isEmpty())
        assertEquals(own, StorySyncDeletions.retain(own, result.archive, now))
        assertTrue(StorySyncDeletions.retain(own, result.archive, now + 181L * 24 * 60 * 60 * 1000).isEmpty())
    }

    @Test
    fun conflictsAreReportedDeterministicallyAndUnsafeBooksKeepTheLocalCopy() {
        val base = library("a", mark(note, 10))
        val left = library("a", mark(note, 15, "Left"))
        val right = library("b", mark(note, 20, "Right"))
        val conflicts = mutableListOf<StoryConflict>()
        val merged = StoryLibraryMerge.merge(left, right, base, conflicts)
        assertEquals(2, merged.books.single().marks.size)
        assertEquals(1, conflicts.size)
        val again = mutableListOf<StoryConflict>()
        assertEquals(merged, StoryLibraryMerge.merge(merged, right, merged, again))
        assertTrue(again.isEmpty())

        val rewritten = right.copy(books = right.books.map { book ->
            book.copy(modified = 5, marks = emptyList(), chapters = book.chapters.map { it.copy(text = "Unrelated prose") })
        })
        val unsafe = mutableListOf<StoryConflict>()
        val recovered = StoryLibraryMerge.merge(left, rewritten, null, unsafe)
        assertEquals(left.books.single(), recovered.books.first())
        assertEquals(rewritten.books.single().chapters, recovered.books.last().chapters)
        assertEquals(2, recovered.books.size)
        assertEquals(recovered, StoryLibraryMerge.merge(recovered, rewritten, recovered, mutableListOf()))
        val reciprocal = StoryLibraryMerge.merge(rewritten, recovered, null, mutableListOf())
        assertEquals(2, reciprocal.books.size)
        assertEquals(rewritten.books.single(), reciprocal.books.first())
        assertEquals(left.books.single().chapters, reciprocal.books.last().chapters)
        assertEquals(recovered, StoryLibraryMerge.merge(recovered, reciprocal, recovered, mutableListOf()))
        assertEquals(1, unsafe.size)
        assertEquals(unsafe, mutableListOf<StoryConflict>().also { StoryLibraryMerge.merge(left, rewritten, null, it) })
    }
}

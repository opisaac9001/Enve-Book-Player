package com.enve.app.webimport

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class StoryArchiveTest {
    private val still = """{"format":"still-reader-backup","version":1,"library":[{"id":"fox","title":"Bright river","kind":"story","text":"🌊 River\n\nIn the quiet valley.\n\nSecond part\n\nFoxtrot came home.","updatedAt":"2025-04-05T12:01:05.000Z","chapters":[{"title":"River","start":0},{"title":"Second part","start":32}],"position":45,"bookmarks":[{"index":45,"note":"Meet here"}]},{"id":"plain","title":"Winter","kind":"text","text":"It began to snow."}],"settings":{"pronunciations":{"shared":[{"id":"st","from":"Dr.","to":"Doctor","caseSensitive":true}],"stories":{"fox":{"rules":[{"id":"test","from":"Foxtrot","to":"Fox trot"}],"disabled":[],"enabled":true}}}}}"""

    @Test
    fun importsCharacterOffsetsPronunciationsAndBookmarkNotes() {
        val library = StoryArchiveCodec.decode(still.toByteArray())
        val fox = library.books.first()
        assertEquals(2, library.books.size)
        assertEquals("Doctor", library.rules.single().to)
        assertEquals("Fox trot", fox.rules.single().to)
        assertEquals("Meet here", fox.marks.single { it.kind == "bookmark" }.note)
        assertTrue(fox.marks.all { it.chapter == "c2" && it.quote == "Foxtrot came home." })
        assertEquals(library, StoryLibraryMerge.merge(library, library))
        assertEquals(library, StoryArchiveCodec.decode(StoryArchiveCodec.encode(library)))
        val broken = still.replace("\"position\":45", "\"position\":1")
        assertTrue(runCatching { StoryArchiveCodec.decode(broken.toByteArray()) }.isFailure)
    }

    @Test
    fun matchesWatchIdsWithoutCountingTheStoryTitle() {
        val data = """{"format":"still-reader-backup","version":1,"library":[{"id":"test","title":"Lantern","text":"Lantern\n\nOne\nNext\nTwo\nEnd","chapters":[{"title":"One","start":9},{"title":"Two","start":18}],"position":20,"source":"https://www.royalroad.com/fiction/42/lantern"}],"watch":{"version":1,"stories":{"test":{"posts":[101,202],"fresh":[1],"auto":false}}}}"""
        val story = StoryArchiveCodec.decode(data.toByteArray()).books.single()
        assertEquals("royalroad:42", story.id)
        assertTrue(story.chapters.first().local)
        assertEquals("202", story.marks.single().chapter)
        assertEquals(listOf("202"), story.follow?.unread)
        assertEquals(false, story.follow?.automatic)
    }

    @Test
    fun concurrentNotesAndReadingPositionsSurviveRepeatedSync() {
        val base = StoryArchiveCodec.decode(still.toByteArray())
        val fox = base.books.first()
        fun edit(note: String, fraction: Double, age: Long) = base.copy(books = listOf(fox.copy(
            marks = fox.marks.map {
                if (it.kind == "progress") it.copy(quote = "", fraction = fraction, modified = it.modified + age)
                else it.copy(note = note, modified = it.modified + age)
            },
        )))
        val remote = edit("Right", 0.8, 10)
        val merged = StoryLibraryMerge.merge(edit("Left", 0.2, 5), remote, base)
        val marks = merged.books.first().marks
        assertEquals(4, marks.size)
        assertTrue(marks.any { it.note == "Left" })
        assertTrue(marks.any { it.note == "Right" })
        assertTrue(marks.any { it.kind == "bookmark" && it.fraction == 0.2 })
        assertEquals(0.8, marks.single { it.kind == "progress" }.fraction, 0.000001)
        assertEquals(merged, StoryLibraryMerge.merge(merged, remote, merged))
    }

    @Test
    fun unsafeRevisionPreservesOriginal() {
        val base = StoryArchiveCodec.decode(still.toByteArray())
        val fox = base.books.first()
        val edited = fox.copy(modified = fox.modified + 1, marks = emptyList(),
            chapters = fox.chapters.map { it.copy(text = "Unrelated prose") })
        assertTrue(runCatching { StoryLibraryMerge.merge(base, base.copy(books = listOf(edited))) }.isFailure)
    }
}

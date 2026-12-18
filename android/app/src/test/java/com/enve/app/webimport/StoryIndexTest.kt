package com.enve.app.webimport

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StoryIndexTest {
    @Test fun unreadPassagesStayOutOfNamesAndQuotes() = runBlocking<Unit> {
        val book = StoryArchiveCodec.decode("""{"format":"still-reader-backup","version":1,"library":[{"id":"index","title":"Journey","text":"Arden saw Arden by the side of a small river. The rest of the valley was quiet. Lyric found Lyric.","position":41}]}""".toByteArray()).books.single()
        val visible = StoryIndex.terms(book, false)
        assertEquals(2, visible.single { it.word == "Arden" }.count)
        assertFalse(visible.any { term -> term.references.any { it.excerpt.contains("Lyric") } })
        assertTrue(StoryIndex.terms(book, true).any { it.word == "Lyric" })
        assertTrue(StoryIndex.terms(book.copy(marks = emptyList()), false).isEmpty())
    }
}

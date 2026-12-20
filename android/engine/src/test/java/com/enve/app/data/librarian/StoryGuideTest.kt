package com.enve.app.data.librarian

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StoryGuideTest {
    @Test fun selectionCutsOffBothTheExcerptAndNavigationContext() = runBlocking {
        val index = StoryGuide.Index("Mara")
        val anchor = LibrarianReadingAnchor(href = "b", highlight = "Mara", before = "Then")
        index.scan("Marathon began. Mara said hello.", "One", "a")
        index.scan("Mara hesitated. Then Mara revealed the secret. Mara ran.", "Two", "b", anchor)
        val result = index.finish()
        assertFalse(result.previousSectionsOnly)
        assertEquals(2, result.count)
        assertEquals("Likely character", result.kind)
        assertEquals(listOf("One", "Two"), result.mentions.map { it.chapter })
        assertEquals("Mara hesitated. Then ", result.mentions.last().excerpt)
        assertFalse(result.mentions.last().after.contains("secret"))
    }

    @Test fun ambiguousSelectionExcludesTheWholeOpenSection() = runBlocking {
        val index = StoryGuide.Index("Van Isle")
        index.scan("They camped near Van Isle.", "One", "a")
        index.scan(
            "Van Isle fell. Van Isle rose.",
            "Two", "b", LibrarianReadingAnchor(href = "b", highlight = "Van Isle"),
        )
        val result = index.finish()
        assertTrue(result.previousSectionsOnly)
        assertEquals("Likely place", result.kind)
        assertEquals("a", result.mentions.single().href)
    }

    @Test fun keepsFirstAndLatestPassagesWithLiteralUnicodeMatches() = runBlocking {
        val index = StoryGuide.Index("sé.al")
        for (i in 1..9) index.scan("Sé.al, sé.al, séxal, sé.ala", i.toString(), "a")
        val result = index.finish()
        assertEquals(18, result.count)
        assertEquals("Term", result.kind)
        assertEquals(listOf("1", "5", "6", "7", "8", "9"), result.mentions.map { it.chapter })
    }
}

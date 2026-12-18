package com.enve.app.ui.screens.reader

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReaderStripExcerptTest {
    @Test
    fun plainTextDropsMarkupHeadScriptsRubyAndDecodesEntities() {
        val html = """
            <html><head><title>Secret title</title><style>p{color:red}</style></head>
            <body><p>Tom &amp; Mara&#8217;s map&nbsp;was <em>old</em>.</p>
            <script>alert(1)</script><p>漢<rt>kan</rt> &#x2014; end &bogus;</p></body></html>
        """.trimIndent()
        assertEquals("Tom & Mara’s map was old . 漢 — end &bogus;", ReaderStripExcerptMath.plainText(html))
    }

    @Test
    fun excerptStartsAtTheSentenceContainingTheProgression() {
        val text = "The lamp hissed. Mara turned the map toward the window. The harbour lights came on."
        val anchor = text.indexOf("toward").toDouble() / text.length
        assertEquals("Mara turned the map toward the window. The harbour lights came on.", ReaderStripExcerptMath.excerpt(text, anchor))
    }

    @Test
    fun excerptTrimsToWholeWordsAndMarksCuts() {
        val text = "one two three four five six seven eight nine ten"
        assertEquals("one two three…", ReaderStripExcerptMath.excerpt(text, 0.0, maxChars = 15))
        val middle = ReaderStripExcerptMath.excerpt(text, 0.5, maxChars = 12)!!
        assertTrue(middle.startsWith("…"))
        assertTrue(middle.endsWith("…"))
        assertNull(ReaderStripExcerptMath.excerpt("   ", 0.5))
    }

    @Test
    fun spoilerSafeHidesOnlyTextAheadOfTheReader() {
        assertTrue(ReaderStripExcerptMath.revealable(0.2f, 0.5f, 100, spoilerSafe = true))
        assertTrue(ReaderStripExcerptMath.revealable(0.5f, 0.5f, 100, spoilerSafe = true))
        assertFalse(ReaderStripExcerptMath.revealable(0.6f, 0.5f, 100, spoilerSafe = true))
        assertTrue(ReaderStripExcerptMath.revealable(0.9f, 0.5f, 100, spoilerSafe = false))
    }

    @Test
    fun excerptsCacheTextPerPublicationAndResetWhenItChanges() = runBlocking {
        val cache = ReaderStripExcerpts()
        val first = Any()
        var loads = 0
        val load: suspend () -> String? = {
            loads++
            "<p>Alpha beta.</p>"
        }
        assertEquals("Alpha beta.", cache.excerpt(first, "a.xhtml", 0.0, load))
        assertEquals("Alpha beta.", cache.excerpt(first, "a.xhtml", 0.0, load))
        assertEquals(1, loads)
        cache.excerpt(Any(), "a.xhtml", 0.0, load)
        assertEquals(2, loads)
        assertNull(cache.excerpt(first, "missing.xhtml", 0.0) { null })
    }
}

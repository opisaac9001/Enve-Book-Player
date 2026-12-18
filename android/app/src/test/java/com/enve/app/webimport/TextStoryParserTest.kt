package com.enve.app.webimport

import com.enve.app.webimport.WebStoryImportException.Reason
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class TextStoryParserTest {

    @get:Rule
    val folder = TemporaryFolder()

    @Test
    fun plainTextSplitsAtChapterHeadings() {
        val text = "Opening note.\r\n\r\nChapter 1\r\n\r\nThe first line\r\ncontinues here.\r\n\r\nChapter Two: The Road\r\n\r\nA <second> & final part.\r\n"
        val draft = TextStoryParser.parse(text, TextStoryFormat.PLAIN, "notes", maxSections = 10)
        assertEquals("notes", draft.title)
        assertEquals(listOf("notes", "Chapter 1", "Chapter Two: The Road"), draft.sections.map { it.title })
        assertEquals("<p>The first line<br />continues here.</p>", draft.sections[1].bodyXhtml)
        assertEquals("<p>A &lt;second&gt; &amp; final part.</p>", draft.sections[2].bodyXhtml)
        assertEquals(5, draft.sections[2].words)
    }

    @Test
    fun aLoneNumberedLineIsNotAChapter() {
        val single = TextStoryParser.parse("1. Introduction\n\nBody text here.", TextStoryFormat.PLAIN, "Doc", maxSections = 10)
        assertEquals(1, single.sections.size)
        val pair = TextStoryParser.parse("1. Arrival\n\nBody one.\n\n2. Departure\n\nBody two.", TextStoryFormat.PLAIN, "Doc", maxSections = 10)
        assertEquals(listOf("1. Arrival", "2. Departure"), pair.sections.map { it.title })
        assertEquals(setOf(0, 4), TextStoryParser.detectHeadings("Prologue\n\nx\n\nEpilogue\n\ny".split('\n')))
    }

    @Test
    fun markdownUsesTheTopHeadingAsTitleAndConvertsBlocks() {
        val markdown = """
            # The Glass Orchard

            ## Seeds

            Planted *carefully* with **care** and `tools`.

            - one
            - two

            ```
            # not a heading
            ```

            ## Harvest

            > Quiet words.

            See [the map](https://example.com/map).
        """.trimIndent()
        val draft = TextStoryParser.parse(markdown, TextStoryFormat.MARKDOWN, "file", maxSections = 10)
        assertEquals("The Glass Orchard", draft.title)
        assertEquals(listOf("Seeds", "Harvest"), draft.sections.map { it.title })
        val seeds = draft.sections[0].bodyXhtml
        assertTrue(seeds.contains("<em>carefully</em>"))
        assertTrue(seeds.contains("<strong>care</strong>"))
        assertTrue(seeds.contains("<code>tools</code>"))
        assertTrue(seeds.contains("<ul><li>one</li><li>two</li></ul>"))
        assertTrue(seeds.contains("<pre><code># not a heading</code></pre>"))
        val harvest = draft.sections[1].bodyXhtml
        assertTrue(harvest.contains("<blockquote><p>Quiet words.</p></blockquote>"))
        assertTrue(harvest.contains("<a href=\"https://example.com/map\">the map</a>"))
    }

    @Test
    fun htmlIsSanitizedAndSplitAtHeadings() {
        val html = """<html><head><title>Saved Page</title><script>alert(1)</script></head><body>
            <div><h2>Part A</h2><p onclick="x()">Alpha text.</p></div><script>steal()</script>
            <h2>Part B</h2><div><div><p>Beta text.</p></div></div></body></html>"""
        val draft = TextStoryParser.parse(html, TextStoryFormat.HTML, "file", maxSections = 10)
        assertEquals("Saved Page", draft.title)
        assertEquals(listOf("Part A", "Part B"), draft.sections.map { it.title })
        assertTrue(draft.sections[0].bodyXhtml.contains("Alpha text."))
        assertFalse(draft.sections.any { it.bodyXhtml.contains("onclick") || it.bodyXhtml.contains("steal") || it.bodyXhtml.contains("<div") })
    }

    @Test
    fun joinedSectionsBecomeHeadingsInsideTheirChapter() {
        val draft = TextStoryParser.parse("Chapter 1\n\nOne.\n\nChapter 2\n\nTwo.\n\nChapter 3\n\nThree.", TextStoryFormat.PLAIN, "Book", 10)
        val edited = draft.copy(sections = draft.sections.mapIndexed { index, section -> if (index == 1) section.copy(startsChapter = false) else section })
        assertEquals(2, edited.chapterCount)
        val chapters = edited.chapters()
        assertEquals(listOf("Chapter 1", "Chapter 3"), chapters.map { it.first })
        assertEquals("<p>One.</p><h2>Chapter 2</h2><p>Two.</p>", chapters[0].second)
    }

    @Test
    fun draftsBecomeValidEpubs() {
        val draft = TextStoryParser.parse("Chapter 1\n\nOne & only.\n\nChapter 2\n\nTwo.", TextStoryFormat.PLAIN, "Book", 10)
            .copy(title = "Edited <Title>", author = "Ana")
        val file = draft.writeEpub(folder.newFolder(), maxBytes = 1024 * 1024)
        val entries = epubEntries(file)
        parseXml(entries.text("OEBPS/chapter-0001.xhtml"))
        parseXml(entries.text("OEBPS/chapter-0002.xhtml"))
        val opf = entries.text("OEBPS/content.opf")
        parseXml(opf)
        assertTrue(opf.contains("Edited &lt;Title&gt;"))
        assertTrue(opf.contains(">Ana</dc:creator>"))
        assertFalse(entries.containsKey("OEBPS/${WebStorySourceManifest.PATH}"))
    }

    @Test
    fun emptyOversizedAndOverlongInputsAreRejected() {
        assertEquals(Reason.NO_CONTENT, reason { TextStoryParser.parse(" \n\n ", TextStoryFormat.PLAIN, "x", 10) })
        assertEquals(Reason.STORY_TOO_LARGE, reason { TextStoryParser.parse("Chapter 1\n\na\n\nChapter 2\n\nb\n\nChapter 3\n\nc", TextStoryFormat.PLAIN, "x", 2) })
        assertEquals(Reason.TOO_LARGE, reason { TextStoryParser.parse("a".repeat(TextStoryParser.MAX_CHARS + 1), TextStoryFormat.PLAIN, "x", 10) })
    }

    @Test
    fun formatsAreDetectedFromNameOrType() {
        assertEquals(TextStoryFormat.MARKDOWN, TextStoryFormat.detect("story.MD", null))
        assertEquals(TextStoryFormat.HTML, TextStoryFormat.detect(null, "text/html"))
        assertEquals(TextStoryFormat.PLAIN, TextStoryFormat.detect("story.txt", "application/octet-stream"))
        assertEquals(null, TextStoryFormat.detect("story.pdf", "application/pdf"))
    }

    private fun reason(block: () -> Unit) = assertThrows(WebStoryImportException::class.java) { block() }.reason
}

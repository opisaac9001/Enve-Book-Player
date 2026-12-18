package com.enve.app.webimport

import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class TextStoryEditorTest {

    private fun draft() = TextStoryParser.parse(
        "Chapter 1\n\nFirst <b> one.\n\nSecond one.\n\nChapter 2\n\nOther text.",
        TextStoryFormat.PLAIN,
        "Book",
        maxSections = 10,
    )

    @Test
    fun unchangedBodyKeepsOriginalMarkup() {
        val original = TextStoryParser.section("A", "<p><em>Styled</em> text</p>")
        val draft = TextStoryDraft("T", "", listOf(original))
        val same = TextStoryEditor.setBody(draft, 0, TextStoryEditor.bodyText(original.bodyXhtml))
        assertEquals("<p><em>Styled</em> text</p>", same.sections[0].bodyXhtml)
    }

    @Test
    fun editedBodyBecomesEscapedParagraphs() {
        val edited = TextStoryEditor.setBody(draft(), 0, "New & <odd>\nline two\n\n\nNext")
        assertEquals("<p>New &amp; &lt;odd&gt;<br />line two</p><p>Next</p>", edited.sections[0].bodyXhtml)
        assertEquals(6, edited.sections[0].words)
        assertEquals("Chapter 1", edited.sections[0].title)
    }

    @Test
    fun splitAtParagraphStartCreatesChapter() {
        val draft = draft()
        val text = TextStoryEditor.bodyText(draft.sections[0].bodyXhtml)
        val split = TextStoryEditor.split(draft, 0, text.indexOf("Second"))
        assertEquals(3, split.sections.size)
        assertEquals("<p>First &lt;b&gt; one.</p>", split.sections[0].bodyXhtml)
        assertEquals(TextStoryEditor.NEW_CHAPTER, split.sections[1].title)
        assertEquals("<p>Second one.</p>", split.sections[1].bodyXhtml)
        assertEquals(3, split.chapterCount)
    }

    @Test
    fun splitUsesLeadingHeadingAsTitle() {
        val section = TextStoryParser.section("Start", "<p>Intro.</p><p>Chapter 9</p><p>Story.</p>")
        val split = TextStoryEditor.split(TextStoryDraft("T", "", listOf(section)), 0, "Intro.\n\n".length)
        assertEquals("Chapter 9", split.sections[1].title)
        assertEquals("<p>Story.</p>", split.sections[1].bodyXhtml)
    }

    @Test
    fun splitAtEdgesDoesNothing() {
        val draft = draft()
        assertSame(draft, TextStoryEditor.split(draft, 0, 0))
        assertSame(draft, TextStoryEditor.split(draft, 0, 10_000))
    }

    @Test
    fun mergeReorderExcludeAndInsert() {
        val merged = TextStoryEditor.mergeWithPrevious(draft(), 1)
        assertEquals(1, merged.sections.size)
        assertTrue(merged.sections[0].bodyXhtml.contains("<h2>Chapter 2</h2><p>Other text.</p>"))

        val moved = TextStoryEditor.move(draft(), 1, -1)
        assertEquals(listOf("Chapter 2", "Chapter 1"), moved.sections.map { it.title })
        assertSame(moved, TextStoryEditor.move(moved, 0, -1))

        val excluded = TextStoryEditor.setIncluded(draft(), 0, false)
        assertFalse(excluded.sections[0].included)
        assertEquals(listOf("Chapter 2"), excluded.chapters().map { it.first })
        assertEquals(1, excluded.chapterCount)

        val inserted = TextStoryEditor.insertChapter(draft(), 0)
        assertEquals(listOf("Chapter 1", TextStoryEditor.NEW_CHAPTER, "Chapter 2"), inserted.sections.map { it.title })
    }

    @Test
    fun excludedFirstSectionLetsNextStartTheBook() {
        val draft = draft().let { d -> d.copy(sections = d.sections.map { it.copy(startsChapter = false) }) }
        val excluded = TextStoryEditor.setIncluded(draft, 0, false)
        assertEquals(listOf("Chapter 2"), excluded.chapters().map { it.first })
    }

    @Test
    fun webPageBecomesEditableSection() {
        val page = WebStoryPreview.Page(
            WebStoryMetadata("Article", "Writer", null, "en", "https://example.com/a".toHttpUrl()),
            WebStoryPage("https://example.com/a".toHttpUrl(), "<p>Hello world.</p>"),
        )
        val draft = TextStoryEditor.fromPage(page)
        assertEquals("Article", draft.title)
        assertEquals("Writer", draft.author)
        assertEquals("<p>Hello world.</p>", draft.sections.single().bodyXhtml)
    }
}

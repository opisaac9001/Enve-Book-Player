package com.enve.app.data.librarian

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class LibrarianReadingContextTest {
    private val chapters = listOf(
        chapter(0, "Mara carries a lantern."),
        chapter(1, "Mara reaches the pier. Osa meets Mara. The lighthouse falls."),
        chapter(2, "Mara returns home."),
    )

    @Test fun pageAndSelectionHaveDifferentBoundariesAtTheSameAnchor() {
        val anchor = LibrarianReadingAnchor("Text/1.xhtml#first", "Osa")
        val page = readingContext(chapters, anchor, BookIntelligenceScope.CURRENT_CHAPTER_SO_FAR, "What happened?")
        assertEquals("Mara reaches the pier.", page.text)
        val selected = readingContext(chapters, anchor.copy(selected = true), BookIntelligenceScope.CURRENT_CHAPTER_SO_FAR, "Who is Osa?")
        assertEquals("Mara reaches the pier. Osa", selected.text)
        val prompt = selected.readingPrompt("Who is Osa?")!!
        assertFalse(prompt.contains("lighthouse"))
        assertFalse(selected.citations.single().locatorJson.contains("lighthouse"))
        val locator = Json.parseToJsonElement(selected.citations.single().locatorJson).jsonObject
        assertEquals("Text/1.xhtml", locator.getValue("href").jsonPrimitive.content)
        assertEquals(selected.text, locator.getValue("text").jsonObject.getValue("highlight").jsonPrimitive.content)
    }

    @Test fun repeatedNameRequiresUniqueContextAndMissingResourceYieldsNothing() {
        val anchor = LibrarianReadingAnchor("Text/1.xhtml", "Mara", selected = true)
        val question = "Who is Mara?"
        val scope = BookIntelligenceScope.BOOK_SO_FAR
        assertEquals(chapters[0].text, readingContext(chapters, anchor, scope, question).text)
        assertEquals(chapters[0].text, readingContext(chapters, anchor.copy(highlight = ""), scope, question).text)
        val matched = readingContext(chapters, anchor.copy(before = "Osa meets"), scope, question)
        assertTrue(matched.text.endsWith("Osa meets Mara"))
        assertTrue(readingContext(chapters, anchor.copy(href = "Missing/1.xhtml"), scope, question).isEmpty)
    }

    @Test fun recentPagesAndPreviousChapterRespectSpineOrderAndSelectedScope() {
        val anchor = LibrarianReadingAnchor("Text/2.xhtml", "returns")
        val recent = readingContext(chapters.reversed(), anchor, BookIntelligenceScope.RECENT_PAGES, "Catch me up.")
        assertTrue(recent.text.startsWith(chapters[1].text))
        assertTrue(recent.text.endsWith("Mara"))
        assertFalse(recent.text.contains("home"))
        val previous = readingContext(chapters.reversed(), anchor, BookIntelligenceScope.PREVIOUS_CHAPTER, "Who is Mara?")
        assertEquals(chapters[1].text, previous.text)
        assertTrue(readingContext(chapters, anchor.copy(href = "Text/0.xhtml"), BookIntelligenceScope.PREVIOUS_CHAPTER, "").isEmpty)
    }

    @Test fun modelsCanOnlyCiteNumberedExcerptsInTheirRequest() {
        val anchor = LibrarianReadingAnchor("Text/2.xhtml", "Mara")
        val context = readingContext(chapters, anchor, BookIntelligenceScope.BOOK_SO_FAR, "Who is Mara?")
        assertEquals(2, context.citations.size)
        val answer = context.generatedAnswer("""{"answer":"She carries a lantern.","sources":[1,1]}""", "server")
        assertEquals(listOf(context.citations.first()), answer.citations)
        assertThrows(EnveLibrarianException::class.java) {
            context.generatedAnswer("""{"answer":"Unknown source.","sources":[1,3]}""", "server")
        }
        assertThrows(EnveLibrarianException::class.java) {
            context.generatedAnswer("""{"answer":"Unsupported claim.","sources":[]}""", "server")
        }
        assertTrue(context.generatedAnswer("""{"answer":"","sources":[]}""", "server").citations.isEmpty())
        val local = context.extractiveReadingAnswer("Who carries a lantern?", "Basic Local")
        assertEquals(listOf(context.citations.first()), local.citations)
        assertTrue(local.text.contains("Mara carries a lantern."))
    }

    @Test fun extractionDropsFootnotesAndNonReadingTextBeforeIndexing() {
        val body = readableBodyText("""
            <html><head><title>Secret title</title></head><body>
            <p>Already read.</p><aside epub:type="footnote">Future clue.</aside>
            <div role="doc-endnote">Another clue.</div><span hidden>Hidden clue.</span>
            <p>Next sentence.</p></body></html>
        """.trimIndent())
        assertEquals(listOf("Already read.", "Next sentence."), body.lines())
    }

    @Test fun citationKeepsParagraphsAndLocalQuotesStartWithTheStory() {
        val text = readableBodyText("""
            <h1>The Bell Tower</h1><div><p>Mara <em>climbed</em> the tower.</p>
            <p>She rang the bell.</p><p>Future news came later.</p></div>
        """.trimIndent())
        val context = readingContext(
            listOf(chapter(0, text).copy(title = "The Bell Tower")),
            LibrarianReadingAnchor("Text/0.xhtml", "Future news"),
            BookIntelligenceScope.CURRENT_CHAPTER_SO_FAR,
            "Catch me up.",
        )
        val source = context.citations.single()
        assertEquals("Mara climbed the tower.\nShe rang the bell.", source.excerpt)
        assertFalse(source.locatorJson.contains("Future news"))
        val locator = Json.parseToJsonElement(source.locatorJson).jsonObject
        assertEquals("Mara climbed the tower.", locator.getValue("text").jsonObject.getValue("highlight").jsonPrimitive.content)
        assertEquals("“Mara climbed the tower.”\n\n“She rang the bell.”", context.extractiveReadingAnswer("Catch me up.", "Basic Local").text)
    }

    private fun chapter(index: Int, text: String) =
        EbookContextChunk("section$index", "book", "Chapter $index", "Text/$index.xhtml", index, index / 3.0, (index + 1) / 3.0, text)
}

package com.enve.app.ui.screens.reader

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PdfReflowTest {
    private fun line(text: String, top: Float, left: Float = 0.1f, right: Float = 0.9f) =
        PdfTextLine(text, left, top, right, top + 0.02f)

    private fun paragraphs(page: PdfReflowPage) = page.blocks.filterIsInstance<PdfReflowBlock.Paragraph>().map { it.text }

    @Test
    fun joinsLinesAndRemovesHyphenation() {
        val page = PdfReflow.page(
            0,
            listOf(line("The quick brown fox jumps over the lazy dog and keeps run-", 0.1f), line("ning into the night.", 0.125f, right = 0.4f), line("12", 0.95f)),
            geometric = true,
            imageCount = 0,
        )
        assertEquals(listOf("The quick brown fox jumps over the lazy dog and keeps running into the night."), paragraphs(page))
        assertTrue(page.blocks.first() is PdfReflowBlock.Boundary)
    }

    @Test
    fun ordersTwoColumnsLeftThenRight() {
        val left = (0 until 5).map { line("Left $it", 0.1f + it * 0.03f, 0.05f, 0.45f) }
        val right = (0 until 5).map { line("Right $it", 0.1f + it * 0.03f, 0.55f, 0.95f) }
        val page = PdfReflow.page(0, (left zip right).flatMap { listOf(it.first, it.second) }, geometric = true, imageCount = 0)
        val text = paragraphs(page).joinToString(" ")
        assertTrue(text.indexOf("Left 4") < text.indexOf("Right 0"))
        assertTrue(PdfPageFlag.COLUMNS in page.flags)
    }

    @Test
    fun keepsOriginalForAmbiguousColumns() {
        val left = (0 until 5).map { line("Left $it", 0.1f + it * 0.06f, 0.05f, 0.45f) }
        val right = (0 until 5).map { line("Right $it", 0.1f + it * 0.06f, 0.55f, 0.95f) }
        val page = PdfReflow.page(0, left + right + line("Spanning banner across the page", 0.2f), geometric = true, imageCount = 0)
        assertTrue(page.blocks.any { it is PdfReflowBlock.Region && it.top == 0f && it.bottom == 1f })
    }

    @Test
    fun keepsEquationAsRegionWithCaption() {
        val page = PdfReflow.page(
            0,
            listOf(line("Energy follows the relation.", 0.1f, right = 0.5f), line("E = m · c^2 ± ∆", 0.14f), line("Equation 3 mass energy", 0.17f)),
            geometric = true,
            imageCount = 0,
        )
        val region = page.blocks.filterIsInstance<PdfReflowBlock.Region>().single()
        assertEquals("Equation 3 mass energy", region.caption)
        assertTrue(PdfPageFlag.COMPLEX in page.flags)
    }

    @Test
    fun flagsPagesWithoutTextForOcr() {
        val page = PdfReflow.page(4, emptyList(), geometric = true, imageCount = 1)
        assertEquals(setOf(PdfPageFlag.NEEDS_OCR), page.flags)
    }

    @Test
    fun samplesRepresentativePages() {
        assertEquals(listOf(100, 200), PdfReflow.samplePages(300))
        assertEquals(listOf(0), PdfReflow.samplePages(1))
    }

    @Test
    fun encodingRoundTrips() {
        val pages = listOf(
            PdfReflowPage(
                0,
                listOf(PdfReflowBlock.Boundary(0), PdfReflowBlock.Paragraph(0, "Tab\there\nand \\slash"), PdfReflowBlock.Region(0, 0.2f, 0.5f, "Figure 1")),
                setOf(PdfPageFlag.SPARSE, PdfPageFlag.COMPLEX),
            ),
            PdfReflowPage(1, listOf(PdfReflowBlock.Boundary(1)), emptySet()),
        )
        assertEquals(pages, PdfReflow.decode(PdfReflow.encode(pages)))
    }

    @Test
    fun keepsTablesAsCaptionedRegionsInsteadOfProse() {
        val cells = listOf(0.3f, 0.33f, 0.36f).flatMap { top ->
            listOf(line("12.5", top, 0.1f, 0.25f), line("7.25", top, 0.4f, 0.55f), line("3.0", top, 0.7f, 0.85f))
        }
        val page = PdfReflow.page(
            0,
            listOf(line("Measurements were taken at each station.", 0.1f)) + cells +
                listOf(line("Table 2 Results by station", 0.39f, 0.1f, 0.5f), line("The second station drifted overnight.", 0.5f)),
            geometric = true,
            imageCount = 0,
        )
        val region = page.blocks.filterIsInstance<PdfReflowBlock.Region>().single()
        assertEquals(0.3f, region.top, 0.001f)
        assertEquals("Table 2 Results by station", region.caption)
        assertEquals(listOf("Measurements were taken at each station.", "The second station drifted overnight."), paragraphs(page))
        assertTrue(PdfPageFlag.COMPLEX in page.flags)
    }

    @Test
    fun paragraphsCarryTheirPlaceOnTheOriginalPage() {
        val page = PdfReflow.page(2, listOf(line("A short opening line that ends here.", 0.2f, 0.1f, 0.6f)), geometric = true, imageCount = 0)
        val paragraph = page.blocks.filterIsInstance<PdfReflowBlock.Paragraph>().single()
        assertEquals(PdfBand(0.1f, 0.2f, 0.6f, 0.2f + 0.02f), paragraph.band)
        assertEquals(listOf(page), PdfReflow.decode(PdfReflow.encode(listOf(page))))
        assertEquals(1, PdfReflow.blockAt(page.blocks, 2, 0.3f, 0.21f))
        assertEquals(null, PdfReflow.blockAt(page.blocks, 2, 0.3f, 0.5f))
    }

    @Test
    fun recognizedTextReplacesPagesThatNeededOcr() {
        val scanned = PdfReflow.page(0, emptyList(), geometric = true, imageCount = 1)
        val text = PdfReflow.page(1, listOf(line("Plenty of real text sits on this page already.", 0.1f)), geometric = true, imageCount = 0)
        val recognized = mapOf(
            0 to PdfReflow.recognized(0, listOf(line("Recognized words from the scan.", 0.1f))),
            1 to PdfReflow.recognized(1, listOf(line("Should not replace extracted text.", 0.1f))),
        )
        val merged = PdfReflow.merge(listOf(scanned, text), recognized)
        assertTrue(PdfPageFlag.RECOGNIZED in merged[0].flags)
        assertEquals(listOf("Recognized words from the scan."), paragraphs(merged[0]))
        assertEquals(text, merged[1])
    }

    @Test
    fun emptyRecognitionStillNeedsOcr() {
        assertEquals(setOf(PdfPageFlag.NEEDS_OCR), PdfReflow.recognized(3, emptyList()).flags)
    }
}

package com.enve.app.webimport

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PdfStoryReaderTest {

    @get:Rule
    val folder = TemporaryFolder()

    @Test
    fun reflowJoinsWrappedLinesAndKeepsHeadings() {
        val pages = listOf(
            "My Book\nChapter 1\nThe rain had been falling since\nmorning and the streets were emp-\nty of anyone.\nShe waited.\n1",
            "My Book\nIt went on for hours and hours, and\nnobody came.\n2",
            "My Book\nChapter 2\nA new day began without much fuss at all\nand then it ended.\n3",
        )
        val text = PdfTextReflow.reflow(pages)
        assertFalse(text.contains("My Book"))
        assertTrue(text.contains("Chapter 1\n\nThe rain had been falling since morning and the streets were empty of anyone."))
        assertTrue(text.contains("It went on for hours and hours, and nobody came."))
        val draft = TextStoryParser.parse(text, TextStoryFormat.PLAIN, "file", maxSections = 10)
        assertEquals(listOf("Chapter 1", "Chapter 2"), draft.sections.map { it.title })
    }

    @Test
    fun encryptedPdfIsRefusedWhileCopying() {
        val target = folder.newFile("out.pdf")
        val bytes = "%PDF-1.7\n1 0 obj\n<<>>\nendobj\ntrailer\n<< /Root 1 0 R /Encrypt 5 0 R >>\n%%EOF".toByteArray()
        val failure = assertThrows(PdfImportException::class.java) { PdfStoryReader.copyChecked(bytes.inputStream(), target) }
        assertEquals(PdfStoryReader.PROTECTED, failure.message)
    }

    @Test
    fun plainPdfCopiesUnchanged() {
        val target = folder.newFile("out.pdf")
        val bytes = "%PDF-1.7\n/Enc /Encryp trailer << /Root 1 0 R >>\n%%EOF".toByteArray()
        PdfStoryReader.copyChecked(bytes.inputStream(), target)
        assertTrue(target.readBytes().contentEquals(bytes))
    }

    @Test
    fun recognisesPdfByNameOrType() {
        assertTrue(PdfStoryReader.isPdf("Novel.PDF", null))
        assertTrue(PdfStoryReader.isPdf(null, "application/pdf"))
        assertFalse(PdfStoryReader.isPdf("novel.txt", "text/plain"))
    }
}

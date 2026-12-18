package com.enve.app.ui.screens.reader

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PdfDocumentHintsTest {
    private val noCopyNoAccessibility = -1 and (1 shl 4).inv() and (1 shl 9).inv()
    private val accessibilityOnly = -1 and (1 shl 4).inv()

    @Test
    fun unencryptedDocumentsAllowExtraction() {
        assertEquals(PdfDocumentHints(), PdfDocumentHintsParser.parse("%PDF-1.7\n1 0 obj << /Type /Catalog /Pages 2 0 R >> endobj"))
    }

    @Test
    fun copyBitAllowsExtraction() {
        val text = "trailer << /Encrypt 9 0 R >>\n9 0 obj << /Filter /Standard /V 2 /R 3 /P -1 >> endobj"
        assertTrue(PdfDocumentHintsParser.parse(text).extractionAllowed)
    }

    @Test
    fun clearedCopyAndAccessibilityBitsBlockExtraction() {
        val text = "9 0 obj << /Filter /Standard /V 2 /R 3 /P $noCopyNoAccessibility >> endobj"
        assertFalse(PdfDocumentHintsParser.parse(text).extractionAllowed)
    }

    @Test
    fun accessibilityBitAloneAllowsExtraction() {
        assertTrue(PdfDocumentHintsParser.parse("<< /Filter/Standard /P $accessibilityOnly >>").extractionAllowed)
    }

    @Test
    fun ignoresPageReferencesNamedP() {
        val text = "<< /Type /Annot /P 528 0 R >> << /Filter /Standard /R 3 /P $noCopyNoAccessibility >>"
        assertFalse(PdfDocumentHintsParser.parse(text).extractionAllowed)
    }

    @Test
    fun readsRightToLeftViewerPreference() {
        assertTrue(PdfDocumentHintsParser.parse("<< /ViewerPreferences << /Direction /R2L >> >>").rightToLeft)
        assertFalse(PdfDocumentHintsParser.parse("<< /ViewerPreferences << /Direction /L2R >> >>").rightToLeft)
    }
}

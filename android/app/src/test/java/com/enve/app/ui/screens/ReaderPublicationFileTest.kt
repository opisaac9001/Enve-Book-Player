package com.enve.app.ui.screens

import com.enve.app.document.EbookSourceFormat
import java.io.IOException
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ReaderPublicationFileTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun detectsFixedLayoutAndNarratedPackagesBeforeOpeningFoliate() {
        fun layout(opf: String, smil: Boolean = false): EpubLayout {
            val file = folder.newFile()
            ZipOutputStream(file.outputStream()).use { zip ->
                zip.putNextEntry(ZipEntry("book.opf"))
                zip.write(opf.toByteArray())
                if (smil) zip.putNextEntry(ZipEntry("audio/chapter.SMIL"))
            }
            return epubLayout(file)
        }
        assertEquals(EpubLayout(true), layout("<package/>"))
        assertEquals(EpubLayout(false), layout("""<meta property="rendition:layout">pre-paginated</meta>"""))
        assertEquals(EpubLayout(true, true), layout("""<item media-type="application/smil+xml" href="narration.xml"/>"""))
        assertEquals(EpubLayout(true, true), layout("<package/>", smil = true))
    }

    @Test fun interruptedDownloadPreservesCachedEdition() {
        val book = folder.newFile("book.azw3").apply { writeText("previous edition") }

        assertThrows(IOException::class.java) {
            book.writePublication(EbookSourceFormat.AZW3) {
                it.write(1)
                throw IOException("Connection closed")
            }
        }

        assertEquals("previous edition", book.readText())
        assertEquals(listOf(book), folder.root.listFiles()!!.toList())
    }
}

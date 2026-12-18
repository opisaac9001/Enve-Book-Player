package com.enve.app.webimport

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.time.Instant
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

class TextStoryAppenderTest {

    @get:Rule
    val folder = TemporaryFolder()

    private fun book(): File {
        val draft = TextStoryParser.parse("Chapter 1\n\nOne.\n\nChapter 2\n\nTwo.", TextStoryFormat.PLAIN, "Book", maxSections = 10)
            .copy(author = "Writer")
        return draft.writeEpub(folder.newFolder(), Long.MAX_VALUE)
    }

    private fun ZipFile.bytes(name: String) = getInputStream(getEntry(name)).use { it.readBytes() }

    private fun identifier(opf: String) = Regex("<dc:identifier id=\"book-id\">([^<]+)</dc:identifier>").find(opf)!!.groupValues[1]

    @Test
    fun appendKeepsExistingChaptersAndMetadata() {
        val source = book()
        val existing = checkNotNull(TextStoryAppender.inspect(source))
        assertEquals(2, existing.chapterCount)
        val output = folder.newFile("out.epub")
        TextStoryAppender.append(source, existing, listOf("Chapter 3" to "<p>Three &amp; more.</p>"), output, Long.MAX_VALUE, Instant.EPOCH)

        val appended = checkNotNull(TextStoryAppender.inspect(output))
        assertEquals(3, appended.chapterCount)
        ZipFile(source).use { before ->
            ZipFile(output).use { after ->
                assertEquals("mimetype", after.entries().nextElement().name)
                for (name in listOf("OEBPS/chapter-0001.xhtml", "OEBPS/chapter-0002.xhtml", "OEBPS/style.css", "META-INF/container.xml")) {
                    assertTrue(name, before.bytes(name).contentEquals(after.bytes(name)))
                }
                val beforeOpf = String(before.bytes("OEBPS/content.opf"))
                val afterOpf = String(after.bytes("OEBPS/content.opf"))
                assertEquals(identifier(beforeOpf), identifier(afterOpf))
                assertTrue(afterOpf.contains("<dc:title>Book</dc:title>"))
                assertTrue(afterOpf.contains("<dc:creator id=\"creator\">Writer</dc:creator>"))
                assertTrue(afterOpf.contains("<itemref idref=\"chapter-3\"/></spine>"))
                assertTrue(afterOpf.contains("1970-01-01T00:00:00Z"))
                val nav = String(after.bytes("OEBPS/nav.xhtml"))
                assertTrue(nav.contains("<li><a href=\"chapter-0003.xhtml\">Chapter 3</a></li></ol></nav>"))
                assertTrue(String(after.bytes("OEBPS/chapter-0003.xhtml")).contains("<h1>Chapter 3</h1><p>Three &amp; more.</p>"))
            }
        }
    }

    @Test
    fun appendRespectsSizeLimit() {
        val source = book()
        val existing = TextStoryAppender.inspect(source)!!
        assertThrows(WebStoryImportException::class.java) {
            TextStoryAppender.append(source, existing, listOf("Big" to "<p>x</p>"), folder.newFile("out.epub"), 10, Instant.EPOCH)
        }
    }

    @Test
    fun foreignEpubIsNotAppendable() {
        val foreign = folder.newFile("foreign.epub")
        ZipOutputStream(foreign.outputStream()).use { zip ->
            for ((name, text) in listOf(
                "mimetype" to "application/epub+zip",
                "META-INF/container.xml" to "<container/>",
                "OEBPS/content.opf" to "<package unique-identifier=\"pub-id\"><manifest></manifest><spine></spine></package>",
                "OEBPS/nav.xhtml" to "<nav><ol></ol></nav>",
                "OEBPS/style.css" to "",
            )) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(text.toByteArray())
                zip.closeEntry()
            }
        }
        assertNull(TextStoryAppender.inspect(foreign))
        assertNull(TextStoryAppender.inspect(folder.newFile("empty.epub")))
    }
}

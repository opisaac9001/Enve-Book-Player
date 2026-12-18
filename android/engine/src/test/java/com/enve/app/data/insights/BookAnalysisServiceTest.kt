package com.enve.app.data.insights

import com.enve.core.data.model.Book
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class BookAnalysisServiceTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun readingOrderLanguageAndProfileCache() = runBlocking {
        val file = temp.newFile("test.epub")
        ZipOutputStream(file.outputStream()).use { zip ->
            fun add(path: String, text: String) {
                zip.putNextEntry(ZipEntry(path))
                zip.write(text.toByteArray())
                zip.closeEntry()
            }
            add("META-INF/container.xml", """<container><rootfiles><rootfile full-path="OPS/content.opf"/></rootfiles></container>""")
            add("OPS/content.opf", """<package><metadata><dc:language>en-US</dc:language></metadata>
                <manifest><item id="a" href="first%20section.xhtml" media-type="application/xhtml+xml"/>
                <item id="b" href="last.xhtml" media-type="application/xhtml+xml"/></manifest>
                <spine><itemref idref="b"/><itemref idref="a"/></spine></package>""")
            add("OPS/first section.xhtml", "<h1>Arrival</h1><p>Here is a lantern.</p><script>hidden</script>")
            add("OPS/last.xhtml", "<h1>Departure</h1><p>“Bring the lantern!”</p><nav>hidden</nav>")
        }
        val service = BookAnalysisService { InsightLexicon(it, byteArrayOf()) }
        val analysis = service.analyze(file, "es") {}
        assertEquals("en", analysis.language)
        assertEquals(listOf("Departure", "Arrival"), analysis.sections.map { it.title })
        assertEquals(2, analysis.counts["lantern"])
        assertNull(analysis.counts["hidden"])
        assertTrue(analysis.dialogue in 0.1..0.9)
        assertEquals(analysis.words, analysis.sections.sumOf { it.words })
        assertEquals(analysis.sentences, analysis.histogram.sum())
        val cache = BookAnalysisCache(temp.newFolder())
        val book = Book(id = "1", title = "Story", connectionId = "one")
        cache.save(book, file, analysis)
        assertEquals(analysis, cache.read(book, file, true))
        assertTrue(cache.read(book, file, false)!!.counts.isEmpty())
        assertNull(cache.read(book.copy(connectionId = "two"), file, true))
        file.appendText("changed")
        assertNull(cache.read(book, file, true))
        cache.clear()
        assertEquals(0L, cache.bytes())
    }

    @Test fun bundledReferenceFrequencyUsesTheCorrectLanguage() {
        val bytes = File("src/main/assets/insights/ReadingFrequency-en.bin").readBytes()
        val lexicon = InsightLexicon("en", bytes)
        assertTrue(lexicon.isCommon("The"))
        assertTrue(lexicon.zipf("the")!! > lexicon.zipf("lantern")!!)
        assertEquals(lexicon.zipf("lantern"), lexicon.zipf("Lantern"))
        assertNull(lexicon.zipf("qzxwipnth"))
    }
}

package com.enve.app.webimport

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.util.zip.ZipFile
import kotlin.io.path.createTempDirectory
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeNotNull
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LiveRoyalRoadImportTest {
    @Test
    fun previewAndSaveOneChapter() = runBlocking<Unit> {
        val args = InstrumentationRegistry.getArguments()
        val url = args.getString("ENVE_WEB_IMPORT_LIVE_URL")
        assumeNotNull(url)
        val cache = InstrumentationRegistry.getInstrumentation().targetContext.cacheDir
        val work = createTempDirectory(cache.toPath(), "royal-road").toFile()
        try {
            val importer = WebStoryImporter()
            val serial = importer.preview(requireNotNull(url), work) as WebStoryPreview.Serial
            assertTrue(serial.chapters.isNotEmpty())
            assertNotNull(serial.currentIndex)
            args.getString("ENVE_WEB_IMPORT_LIVE_CHAPTER_COUNT")?.let { assertEquals(it.toInt(), serial.chapters.size) }
            args.getString("ENVE_WEB_IMPORT_LIVE_TITLE")?.let { assertEquals(it, serial.metadata.title) }
            val result = importer.import(serial, WebStoryScope.THIS_CHAPTER, work, follow = true) {}
            assertEquals(1, result.chapters)
            assertNull(result.follow)
            ZipFile(result.file).use { epub ->
                assertNotNull(epub.getEntry("META-INF/container.xml"))
                val title = serial.chapters[requireNotNull(serial.currentIndex)].title
                assertTrue(epub.entries().asSequence().filter { it.name.endsWith(".xhtml") }.any {
                    epub.getInputStream(it).bufferedReader().use { reader ->
                        org.jsoup.Jsoup.parse(reader.readText()).text().contains(title)
                    }
                })
            }
        } finally {
            work.deleteRecursively()
        }
    }
}

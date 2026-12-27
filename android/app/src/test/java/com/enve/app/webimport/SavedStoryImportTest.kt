package com.enve.app.webimport

import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.time.Instant

class SavedStoryImportTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun singleStoryUsesUtf16OffsetsAndRejectsBrokenBoundaries() {
        val data = """{"format":"still-reader-backup","version":1,"library":[{"kind":"story","title":"East","text":"🚉GoWest","chapters":[{"title":"First","start":0},{"title":"Last","start":4}]}]}"""
        val draft = StillReaderStory.parse(data, 20)
        assertEquals(listOf("🚉Go", "West"), draft.sections.map { it.excerpt })
        assertThrows(WebStoryImportException::class.java) {
            StillReaderStory.parse(data.replace(":4", ":1"), 20)
        }
        assertThrows(WebStoryImportException::class.java) {
            StillReaderStory.parse(data.replace("story", "text"), 20)
        }
    }

    @Test fun earlierEnveBooksCanBeFollowedOnlyWhenChapterLinksAgree() {
        val source = "https://www.royalroad.com/fiction/42/east".toHttpUrl()
        fun snapshot(fileName: String, storyId: Int, illustrated: Boolean = false) = folder.newFile(fileName).also { file ->
            WebStoryEpubWriter(file, 1024 * 1024).use { writer ->
                val url = "https://www.royalroad.com/fiction/$storyId/east/chapter/95/home".toHttpUrl()
                val html = if (illustrated) {
                    writer.addIllustration("https://example.org/art.jpg".toHttpUrl(), byteArrayOf(-1, -40, -1, -32))
                    """<p>Once more. <a href="https://example.org/home">Map</a></p>"""
                } else "<p>Once more.</p>"
                writer.addChapter("Home", html, "en", url)
                writer.finish(WebStoryMetadata("East", null, null, "en", source), Instant.now())
            }
        }
        WebStoryPackage.open(snapshot("old.epub", 42), 10).use {
            assertEquals("95", it.manifest.chapters.single().id)
            assertEquals(source, it.manifest.source)
        }
        WebStoryPackage.open(snapshot("illustrated.epub", 42, illustrated = true), 10).use {
            assertEquals("95", it.manifest.chapters.single().id)
        }
        assertThrows(WebStoryImportException::class.java) {
            WebStoryPackage.open(snapshot("other.epub", 77), 10).close()
        }
    }
}

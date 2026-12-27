package com.enve.app.webimport

import java.net.InetAddress
import java.time.Instant
import java.util.zip.ZipFile
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.jsoup.Jsoup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class StoryVisualsTest {
    @get:Rule val folder = TemporaryFolder()

    private val single = """{"id":"west","title":"West","kind":"story","text":"🚉GoWest","chapters":[{"title":"A","start":0},{"title":"B","start":4}],"bookmarks":[{"index":4,"note":"Next"}],"annotations":[{"start":2,"end":6,"style":"bold"},{"start":1,"end":2,"style":"italic"},{"start":4,"end":8,"href":"https://example.org/map"},{"start":4,"end":4,"href":"https://example.org/art.jpg","image":true,"alt":"Map"},{"start":5,"end":7,"href":"javascript:alert(1)"},{"start":3,"end":4,"href":"https://user:pass@example.org/"}]}"""

    @Test fun splitsUtf16RangesWithoutMovingNotesOrChangingSpeechText() {
        val backup = """{"format":"still-reader-backup","version":1,"library":[$single]}"""
        val parsed = StillReaderStory.parse(single, 3)
        assertEquals(parsed, StillReaderStory.parse(backup, 3))
        assertTrue(parsed.sections.first().bodyXhtml.contains("🚉<strong>Go</strong>"))
        assertFalse(parsed.sections.joinToString { it.bodyXhtml }.contains("javascript"))
        assertFalse(parsed.sections.joinToString { it.bodyXhtml }.contains("user:pass"))
        val story = StoryArchiveCodec.decode(backup.toByteArray())
        assertEquals(story, StoryArchiveCodec.decode(single.toByteArray()))
        assertEquals(story, StoryArchiveCodec.decode(StoryArchiveCodec.encode(story)))
        val book = story.books.single()
        val note = book.marks.single()
        assertEquals("Next", note.note)
        assertEquals("West", note.quote)
        assertEquals("c2", note.chapter)
        val second = book.chapters.last()
        val art = second.annotations!!.single { it.image }
        assertEquals(0, art.start)
        assertEquals(0, art.end)
        val html = StoryVisuals.xhtml(second.text, second.annotations)
        assertEquals(second.text, StoryBookText.plain(html))
        assertEquals(2, StoryBookText.content(html).annotations!!.count { it.href != null })
        assertTrue(Jsoup.parse(html).select("a a").isEmpty())
    }

    @Test fun indexRespectsReadBoundaryAndDeduplicatesTrackingLinks() = runBlocking {
        val book = StoryArchiveCodec.decode(single.toByteArray()).books.single()
        assertTrue(StoryLinks.index(book, false).isEmpty())
        val results = StoryLinks.index(book, true)
        assertEquals(2, results.size)
        assertTrue(results.all { it.first == "B" })
        val links = StoryLinks.media(Jsoup.parse("<p>See https://example.org/post?utm_source=test. https://example.org/post</p>").body())
        assertEquals(1, links.size)
    }

    @Test fun epubUsesOnlyLocalImageSourcesAndKeepsLinksOutOfTheReadingOrder() {
        val page = "https://example.org/story".toHttpUrl()
        val html = """<p>Visit <a href="/map"><img src="/art.jpg" alt="A map"/></a> home.</p><script>alert()</script>"""
        val safe = WebStorySanitizer.sanitize(Jsoup.parse(html).body(), page, emptySet(), null)!!
        val image = StoryLinks.images(safe).single()
        assertEquals("https://example.org/art.jpg", image.toString())
        assertTrue(Jsoup.parse(safe).select("img,script").isEmpty())
        val epub = folder.newFile("west.epub")
        WebStoryEpubWriter(epub, 512 * 1024).use {
            it.addIllustration(image, byteArrayOf(-1, -40, -1, -32))
            it.addChapter("Coast", safe, "en", page, "42")
            it.finish(WebStoryMetadata("West", "Sam", null, "en", page), Instant.EPOCH, com.enve.app.data.fileimport.WebStoryFollowKind.FEED)
        }
        ZipFile(epub).use { zip ->
            fun read(path: String) = zip.getInputStream(zip.getEntry("OEBPS/$path")).bufferedReader().use { it.readText() }
            val chapter = read("chapter-0001.xhtml")
            val dom = Jsoup.parse(chapter)
            assertTrue(dom.select("a img").isEmpty())
            val path = dom.select("img").single().attr("src")
            assertTrue(path.matches(Regex("media/[0-9a-f]{64}[.]jpg")))
            assertTrue(zip.getEntry("OEBPS/$path") != null)
            assertTrue(read("links.xhtml").contains("A map"))
            assertFalse(read("content.opf").substringAfter("<spine>").contains("story-links"))
            assertEquals("Visit home.", StoryBookText.plain(chapter))
        }
        val revised = folder.newFile("revised.epub")
        WebStoryPackage.open(epub, 4).use { saved ->
            WebStoryEpubWriter(revised, 512 * 1024, illustrationSource = saved.file).use { writer ->
                val first = saved.manifest.chapters.single()
                val (stream, size) = saved.chapter(first)
                writer.copyChapter(first, page, stream, size, saved)
                writer.addChapter("Revised", safe.replace("Visit", "Return"), "en", page)
                writer.finishDocument("West", "Sam", "en", Instant.EPOCH)
            }
        }
        ZipFile(revised).use { zip ->
            fun read(path: String) = zip.getInputStream(zip.getEntry("OEBPS/$path")).bufferedReader().use { it.readText() }
            val paths = Jsoup.parse(read("links.xhtml")).select("[data-offline]").map { it.attr("data-offline") }
            assertEquals(2, paths.size)
            val saved = paths.distinct().single()
            assertTrue(zip.getEntry("OEBPS/$saved") != null)
            assertEquals(saved, Jsoup.parse(read("chapter-0002.xhtml")).select("img").single().attr("src"))
            assertEquals("Return home.", StoryBookText.plain(read("chapter-0002.xhtml")))
        }
    }

    @Test fun annotationsAndReadingMarksFollowMovedChaptersAndEditedText() {
        val chapter = StoryBookText.normalized("  🌊   One\n\nTwo", listOf(StoryVisual(7, 10, style = "bold")))
        assertEquals("🌊 One\n\nTwo", chapter.text)
        val moved = StoryVisuals.relocated(chapter.text, "Prefix " + chapter.text, chapter.annotations)!!.single()
        assertEquals("One", ("Prefix " + chapter.text).substring(moved.start, moved.end))
        val original = StoryArchiveCodec.decode(single.toByteArray())
        val book = original.books.single()
        val edited = book.copy(chapters = book.chapters.reversed(), modified = book.modified + 10)
        val result = StoryLibraryMerge.merge(original, original.copy(books = listOf(edited)), original).books.single()
        assertEquals("c2", result.chapters.first().id)
        assertEquals("Next", result.marks.single().note)
        assertEquals("West", result.marks.single().quote)
        assertTrue(result.chapters.first().annotations.orEmpty().any { it.image })
    }

    @Test fun ao3ArchivePreservesWorkAndNumericChapterIds() {
        val story = single.replace("\"id\":\"west\"", "\"id\":\"west\",\"source\":\"https://archiveofourown.org/works/123\"")
        val data = """{"format":"still-reader-backup","version":1,"library":[$story],"watch":{"version":1,"stories":{"west":{"posts":[43,98]}}}}"""
        val book = StoryArchiveCodec.decode(data.toByteArray()).books.single()
        assertEquals("ao3:123", book.id)
        assertEquals("ao3", book.follow?.kind)
        assertEquals("98", book.marks.single().chapter)
        assertEquals("https://archiveofourown.org/works/123/chapters/98", book.chapters.last().url)
    }

    @Test fun guardsNetworkAndBoundsOverlappingRanges() {
        for (address in listOf("127.0.0.1", "192.168.0.2", "169.254.1.2", "::1", "fc00::1", "100.64.0.1")) {
            assertFalse(publicStoryImageAddress(InetAddress.getByName(address)))
        }
        assertNull(StoryLinks.url("data:image/png;base64,AAA"))
        assertNull(StoryLinks.url("https://name:password@example.org"))
        val spans = generateSequence { StoryVisual(0, 4, "italic") }.take(100)
        assertEquals(16, StoryVisuals.validated("Four", spans).size)
    }
}

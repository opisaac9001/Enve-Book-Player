package com.enve.app.webimport

import com.enve.app.data.fileimport.WebStoryFollowKind
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.net.InetAddress
import java.util.Collections

class WebStoryChapterSelectionTest {

    @get:Rule
    val folder = TemporaryFolder()

    private val server = MockWebServer()
    private val requested: MutableList<String> = Collections.synchronizedList(mutableListOf())
    private val text = "Lanterns swung from the masts while the crew counted the last of the cargo."

    @Before
    fun setUp() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                requested += path
                val id = Regex("^/chapter/(\\d+)/$").find(path)?.groupValues?.get(1) ?: return MockResponse().setResponseCode(404)
                return MockResponse()
                    .setHeader("Content-Type", "text/html; charset=utf-8")
                    .setBody("<html><body><article><p>Chapter $id. $text</p></article></body></html>")
            }
        }
        server.start(InetAddress.getByName("127.0.0.1"), 0)
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun rangeParsesOneBasedInclusiveBounds() {
        assertEquals(1..3, WebStoryChapterSelection.range("2", " 4 ", 5))
        assertEquals(0..4, WebStoryChapterSelection.range("1", "5", 5))
        assertNull(WebStoryChapterSelection.range("0", "3", 5))
        assertNull(WebStoryChapterSelection.range("4", "2", 5))
        assertNull(WebStoryChapterSelection.range("1", "6", 5))
        assertNull(WebStoryChapterSelection.range("", "2", 5))
        assertTrue(WebStoryChapterSelection.isPartial(1..3, 5))
        assertFalse(WebStoryChapterSelection.isPartial(0..4, 5))
    }

    @Test
    fun partialRangeImportsOnlyChosenChaptersAndIsNotFollowed() = runBlocking {
        val preview = serial(5)
        val result = importer().import(preview, WebStoryScope.WHOLE_STORY, folder.newFolder("partial"), follow = true, range = 1..2) {}
        assertEquals(2, result.chapters)
        assertNull(result.follow)
        val entries = epubEntries(result.file)
        assertTrue(entries.text("OEBPS/chapter-0001.xhtml").contains("Chapter 2."))
        assertTrue(entries.text("OEBPS/chapter-0002.xhtml").contains("Chapter 3."))
        assertEquals(listOf("/chapter/2/", "/chapter/3/"), requested.toList())
    }

    @Test
    fun fullRangeStillFollowsTheStory() = runBlocking {
        val preview = serial(3)
        val result = importer().import(preview, WebStoryScope.WHOLE_STORY, folder.newFolder("full"), follow = true, range = 0..2) {}
        assertEquals(3, result.chapters)
        assertNotNull(result.follow)
        assertEquals(3, result.follow?.chapterCount)
    }

    private fun importer() = WebStoryImporter(WebPageFetcher.defaultClient(), WebStoryLimits(), requestSpacingMs = 0)

    private fun serial(count: Int): WebStoryPreview.Serial {
        val index = server.url("/index.html")
        return WebStoryPreview.Serial(
            metadata = WebStoryMetadata("Harbour Lights", null, null, "en", index),
            chapters = (1..count).map { WebStoryChapterRef("Chapter $it", server.url("/chapter/$it/"), it.toString()) },
            currentIndex = null,
            currentPage = null,
            series = WebStorySeries(WebStoryFollowKind.FEED, server.url("/feed.xml")),
        )
    }
}

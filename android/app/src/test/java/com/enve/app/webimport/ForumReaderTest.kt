package com.enve.app.webimport

import com.enve.app.data.fileimport.WebStoryFollow
import com.enve.app.data.fileimport.WebStoryFollowKind
import com.enve.app.webimport.WebStoryImportException.Reason
import kotlinx.coroutines.runBlocking
import okhttp3.Dns
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.net.InetAddress
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap

class ForumReaderTest {

    @get:Rule
    val folder = TemporaryFolder()

    private val loopback = InetAddress.getByName("127.0.0.1")
    private val server = MockWebServer()
    private val pages = ConcurrentHashMap<Int, String>()
    private val requested: MutableList<String> = Collections.synchronizedList(mutableListOf())
    private lateinit var client: OkHttpClient

    @Before
    fun setUp() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                requested += path
                val number = when {
                    path == "$THREAD/reader/" -> 1
                    path.startsWith("$THREAD/reader/page-") -> path.substringAfter("page-").toIntOrNull()
                    else -> null
                }
                val body = number?.let(pages::get) ?: return MockResponse().setResponseCode(404)
                return MockResponse().setHeader("Content-Type", "text/html; charset=utf-8").setBody(body)
            }
        }
        server.start(loopback, 0)
        client = WebPageFetcher.defaultClient().newBuilder()
            .dns(object : Dns {
                override fun lookup(hostname: String) = listOf(loopback)
            })
            .build()
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun readerModeCollectsEveryThreadmarkInOrder() = runBlocking {
        serve(listOf(listOf(1, 2), listOf(3)), total = 3)

        val preview = importer().preview("$base$THREAD/reader/page-2", folder.newFolder()) as WebStoryPreview.Collected

        assertEquals("Ash Garden", preview.metadata.title)
        assertEquals("Wren", preview.metadata.author)
        assertEquals(listOf("post-1", "post-2", "post-3"), preview.chapters.map { it.sourceId })
        assertEquals(listOf("Part 1", "Part 2", "Part 3"), preview.chapters.map { it.title })
        assertEquals(WebStoryFollowKind.FORUM, preview.series.kind)
        assertEquals(2, preview.series.perPage)
        assertEquals("$base$THREAD/threadmarks.rss?threadmark_category=1", preview.series.feedUrl.toString())
        assertEquals("$base$THREAD/reader/", preview.metadata.sourceUrl.toString())
    }

    @Test
    fun threadmarkCountMustMatchTheCollectedPosts() {
        serve(listOf(listOf(1, 2), listOf(3)), total = 4)
        expectReason(Reason.STORY_INCOMPLETE) { importer().preview("$base$THREAD/reader/", folder.newFolder()) }
    }

    @Test
    fun repeatedSkippedChangedOrForeignPagesAreRejected() {
        serve(listOf(listOf(1, 2), listOf(1, 2)), total = 4)
        expectReason(Reason.PAGINATION) { importer().preview("$base$THREAD/reader/", folder.newFolder()) }

        serve(listOf(listOf(1, 2), listOf(3)), total = 3, nextOverride = mapOf(1 to "$THREAD/reader/page-3"))
        expectReason(Reason.PAGINATION) { importer().preview("$base$THREAD/reader/", folder.newFolder()) }

        serve(listOf(listOf(1, 2), listOf(2, 3)), total = 3, bodies = mapOf(2 to "Rewritten body"))
        expectReason(Reason.PAGINATION) { importer().preview("$base$THREAD/reader/", folder.newFolder()) }

        serve(listOf(listOf(1, 2), listOf(3)), total = 3, nextOverride = mapOf(1 to "/threads/other-story.999/reader/page-2"))
        expectReason(Reason.PAGINATION) { importer().preview("$base$THREAD/reader/", folder.newFolder()) }

        serve(listOf(listOf(1, 2), listOf(3)), total = 3, category = 2)
        expectReason(Reason.PAGINATION) { importer().preview("$base$THREAD/reader/", folder.newFolder()) }
    }

    @Test
    fun routeAcceptsOnlyForumReaderAddresses() {
        assertNull(ForumReaderSource.route("https://example.com$THREAD/reader/".toHttpUrl()))
        assertNull(ForumReaderSource.route("https://forums.spacebattles.com$THREAD/".toHttpUrl()))
        val route = checkNotNull(ForumReaderSource.route("https://forums.sufficientvelocity.com$THREAD/reader/page-4?threadmark_category=13".toHttpUrl()))
        assertEquals(4, route.page)
        assertEquals("13", route.category)
        assertEquals("https://forums.sufficientvelocity.com$THREAD/reader/page-2?threadmark_category=13", route.page(2).toString())
        assertThrows(WebStoryImportException::class.java) {
            ForumReaderSource.route("https://forums.spacebattles.com$THREAD/reader/?threadmark_category=1&threadmark_category=2".toHttpUrl())
        }
        assertThrows(WebStoryImportException::class.java) {
            ForumReaderSource.route("https://forums.spacebattles.com/threads/../reader/".toHttpUrl())
        }
    }

    @Test
    fun updateReadsOnlyTheTailPageAndKeepsSavedChapters() = runBlocking {
        serve(listOf(listOf(1, 2), listOf(3)), total = 3)
        val (book, follow) = importThread()
        serve(listOf(listOf(1, 2), listOf(3, 4)), total = 4)
        requested.clear()

        val outcome = updater().check(follow, book, folder.newFolder(), thorough = true) as WebStoryUpdater.Outcome.Updated

        assertEquals(1, outcome.added)
        assertEquals(listOf("$THREAD/reader/page-2"), requested.toList())
        val before = epubEntries(book)
        val after = epubEntries(outcome.file)
        (0..2).forEach { index ->
            val name = "OEBPS/${WebStoryPackage.chapterHref(index)}"
            assertArrayEquals(name, before.getValue(name), after.getValue(name))
        }
        assertTrue(after.text("OEBPS/chapter-0004.xhtml").contains("Body of post 4."))
        val old = WebStoryPackage.open(book, 100).use { it.manifest }
        val new = WebStoryPackage.open(outcome.file, 100).use { it.manifest }
        assertEquals(old.packageId, new.packageId)
        assertEquals(listOf("post-1", "post-2", "post-3", "post-4"), new.chapters.map { it.id })
    }

    @Test
    fun reorderedThreadmarksFailTheUpdate() = runBlocking {
        serve(listOf(listOf(1, 2), listOf(3)), total = 3)
        val (book, follow) = importThread()
        serve(listOf(listOf(1, 3), listOf(2, 4)), total = 4)
        val work = folder.newFolder()
        expectReason(Reason.SOURCE_CHANGED) { updater().check(follow, book, work, thorough = true) }
        assertTrue(work.walk().none { it.isFile })
    }

    @Test
    fun unchangedThreadStaysCurrent() = runBlocking {
        serve(listOf(listOf(1, 2), listOf(3)), total = 3)
        val (book, follow) = importThread()
        val outcome = updater().check(follow, book, folder.newFolder(), thorough = true)
        assertTrue(outcome is WebStoryUpdater.Outcome.Current)
        assertFalse(requested.contains("$THREAD/reader/page-3"))
    }

    private suspend fun importThread(): Pair<File, WebStoryFollow> {
        val work = folder.newFolder()
        val importer = importer()
        val preview = importer.preview("$base$THREAD/reader/", work)
        val result = importer.import(preview, WebStoryScope.WHOLE_STORY, work, follow = true) {}
        val seed = checkNotNull(result.follow)
        return result.file to WebStoryFollow(
            bookId = "local-forum",
            kind = seed.kind,
            title = seed.title,
            sourceUrl = seed.sourceUrl.toString(),
            feedUrl = seed.feedUrl?.toString(),
            chapterCount = seed.chapterCount,
        )
    }

    private fun importer() = WebStoryImporter(client, WebStoryLimits(), requestSpacingMs = 0)

    private fun updater() = WebStoryUpdater(client, WebStoryLimits(), requestSpacingMs = 0)

    private val base get() = "http://forums.spacebattles.com:${server.port}"

    private fun serve(
        layout: List<List<Int>>,
        total: Int,
        nextOverride: Map<Int, String> = emptyMap(),
        bodies: Map<Int, String> = emptyMap(),
        category: Int = 1,
    ) {
        pages.clear()
        val last = layout.size
        layout.forEachIndexed { index, posts ->
            val number = index + 1
            val next = nextOverride[number] ?: if (number < last) "$THREAD/reader/page-${number + 1}" else null
            val navigation = if (last > 1) {
                (next?.let { "<a class=\"pageNavSimple-el pageNavSimple-el--next\" href=\"$it\">Next</a>" }.orEmpty()) +
                    "<span class=\"pageNavSimple-el pageNavSimple-el--current\">$number of $last</span>"
            } else {
                ""
            }
            val articles = posts.joinToString("") { id ->
                val body = if (number > 1 && id in bodies) bodies.getValue(id) else "Body of post $id. The lanterns burned low over the river."
                """
                <article class="message message--post threadmark-category-$category" data-content="post-$id" data-author="Wren">
                <span class="threadmarkLabel">Part $id</span>
                <time datetime="2026-11-0${id}T10:00:00Z" data-timestamp="${1_764_000_000L + id * 86_400L}"></time>
                <div class="message-body"><div class="bbWrapper"><p>$body</p></div></div>
                </article>
                """
            }
            pages[number] = """
                <html><head><title>Ash Garden | SpaceBattles</title></head><body>
                <h1 class="p-title-value">Ash Garden</h1>
                <div class="threadmarkListingHeader">Statistics ($total threadmarks)</div>
                $articles
                <nav class="pageNavSimple">$navigation</nav>
                </body></html>
            """.trimIndent()
        }
    }

    private fun expectReason(reason: Reason, block: suspend () -> Unit) {
        val error = assertThrows(WebStoryImportException::class.java) { runBlocking { block() } }
        assertEquals(error.displayMessage, reason, error.reason)
    }

    private companion object {
        const val THREAD = "/threads/ash-garden.123"
    }
}

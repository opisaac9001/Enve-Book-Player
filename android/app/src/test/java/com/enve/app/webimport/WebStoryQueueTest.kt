package com.enve.app.webimport

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.net.InetAddress
import java.util.Collections
import java.util.concurrent.atomic.AtomicInteger

class WebStoryQueueTest {

    @get:Rule
    val folder = TemporaryFolder()

    private val server = MockWebServer()
    private val routes = HashMap<String, () -> MockResponse>()
    private val requested: MutableList<String> = Collections.synchronizedList(mutableListOf())
    private val text = "The ferry bell rang twice before the fog lifted from the river mouth."

    @Before
    fun setUp() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                requested += request.path.orEmpty()
                return routes[request.path.orEmpty()]?.invoke() ?: MockResponse().setResponseCode(404)
            }
        }
        server.start(InetAddress.getByName("127.0.0.1"), 0)
        routes["/a.html"] = { page("Alpha") }
        routes["/b.html"] = { page("Beta") }
        routes["/c.html"] = { page("Gamma") }
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun addSkipsDuplicatesInvalidAndSavedLinks() {
        val existing = listOf(WebStoryQueueItem("https://example.com/story/", WebStoryQueueItem.Status.DONE))
        val saved = setOf(checkNotNull(WebStoryQueue.key("https://www.royalroad.com/fiction/42/name")))
        val result = WebStoryQueue.add(
            existing,
            "https://www.example.com/story\nnot-a-link https://royalroad.com/fiction/42/other/chapter/9 " +
                "https://example.com/new https://example.com/new/",
            saved,
        )
        assertEquals(1, result.added)
        assertEquals(3, result.duplicates)
        assertEquals(1, result.invalid)
        assertEquals(listOf("https://example.com/story/", "https://example.com/new"), result.items.map { it.url })
    }

    @Test
    fun addStopsAtTheQueueLimit() {
        val full = (1..WebStoryQueue.MAX_ITEMS).map { WebStoryQueueItem("https://example.com/$it") }
        val result = WebStoryQueue.add(full, "https://example.com/extra", emptySet())
        assertEquals(0, result.added)
        assertEquals(1, result.overflow)
        assertEquals(WebStoryQueue.MAX_ITEMS, result.items.size)
    }

    @Test
    fun retryRequeuesOnlyFailedItems() {
        val items = listOf(
            WebStoryQueueItem("https://example.com/1", WebStoryQueueItem.Status.DONE),
            WebStoryQueueItem("https://example.com/2", WebStoryQueueItem.Status.FAILED, error = "x"),
        )
        val retried = WebStoryQueue.retryFailed(items)
        assertEquals(WebStoryQueueItem.Status.DONE, retried[0].status)
        assertEquals(WebStoryQueueItem.Status.PENDING, retried[1].status)
        assertNull(retried[1].error)
        assertEquals("https://example.com/2", WebStoryQueue.next(retried)?.url)
    }

    @Test
    fun storeRoundTripsAndToleratesCorruption() = runBlocking {
        val file = File(folder.root, "profile/queue.json")
        val store = WebStoryQueueStore(file)
        val items = listOf(WebStoryQueueItem("https://example.com/1", WebStoryQueueItem.Status.FAILED, "T", "E"))
        store.save(items)
        assertEquals(items, store.load())
        file.writeText("{not json")
        assertEquals(emptyList<WebStoryQueueItem>(), store.load())
    }

    @Test
    fun importsSequentiallyAndRecordsFailures() = runBlocking {
        val file = File(folder.root, "queue.json")
        val commits = Collections.synchronizedList(mutableListOf<String>())
        val queue = session(file)
        queue.add("${local("/a.html")} ${local("/missing.html")} ${local("/b.html")}")
        waitFor(queue) { it.pending == 3 }
        queue.start { epub -> "book-${commits.size}".also { commits += epub.name } }
        val final = waitFor(queue) { !it.running && it.pending == 0 }
        assertEquals(2, commits.size)
        assertEquals(listOf("Alpha", null, "Beta"), final.items.map { it.title })
        assertEquals(WebStoryQueueItem.Status.FAILED, final.items[1].status)
        assertTrue(final.items[1].error!!.isNotBlank())
        assertEquals(final.items, WebStoryQueueStore(file).load())
    }

    @Test
    fun pausedQueueResumesFromFirstUnfinishedLinkAfterRelaunchWithoutReimporting() = runBlocking {
        val file = File(folder.root, "queue.json")
        val stalled = CompletableDeferred<Unit>()
        routes["/b.html"] = {
            stalled.complete(Unit)
            MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE)
        }
        val commits = AtomicInteger()
        val first = session(file)
        first.add("${local("/a.html")} ${local("/b.html")} ${local("/c.html")}")
        waitFor(first) { it.pending == 3 }
        first.start { "book-${commits.incrementAndGet()}" }
        withTimeout(10_000) { stalled.await() }
        first.pause()
        waitFor(first) { !it.running }
        assertEquals(1, commits.get())

        routes["/b.html"] = { page("Beta") }
        requested.clear()
        val relaunched = session(file)
        val restored = waitFor(relaunched) { it.items.size == 3 }
        assertEquals(listOf(WebStoryQueueItem.Status.DONE, WebStoryQueueItem.Status.PENDING, WebStoryQueueItem.Status.PENDING), restored.items.map { it.status })
        assertTrue(requested.isEmpty())
        relaunched.add(local("/a.html"))
        assertEquals(3, waitFor(relaunched) { it.message != null }.items.size)
        relaunched.start { "book-${commits.incrementAndGet()}" }
        waitFor(relaunched) { !it.running && it.pending == 0 }
        assertEquals(3, commits.get())
        assertTrue(requested.none { it == "/a.html" })
    }

    private fun kotlinx.coroutines.CoroutineScope.session(file: File) = WebStoryQueueSession(
        scope = this,
        importer = WebStoryImporter(WebPageFetcher.defaultClient(), WebStoryLimits(), requestSpacingMs = 0),
        store = WebStoryQueueStore(file),
        workDir = File(folder.root, "work"),
        itemSpacingMs = 0,
    )

    private suspend fun waitFor(queue: WebStoryQueueSession, predicate: (WebStoryQueueState) -> Boolean): WebStoryQueueState =
        withTimeout(10_000) { queue.state.first(predicate) }

    private fun page(title: String) = MockResponse()
        .setHeader("Content-Type", "text/html; charset=utf-8")
        .setBody("<html><head><title>$title</title></head><body><article><p>$title. $text</p></article></body></html>")

    private fun local(path: String) = server.url(path).toString()
}

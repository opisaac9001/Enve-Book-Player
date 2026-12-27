package com.enve.app.webimport

import java.io.File
import java.time.Instant
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class WebImportRunTest {
    @get:Rule val temp = TemporaryFolder()
    private val page = "https://forums.spacebattles.com/threads/rivers.123/reader/page-2".toHttpUrl()

    @Test fun backoffAndWaitBudgetAreBounded() {
        val run = WebImportRun()
        assertEquals(listOf(15, 30, 60, null), (0..3).map { run.retrySeconds(page, null, it) })
        assertEquals(180, run.retrySeconds(page, "180", 0))
        assertNull(run.retrySeconds(page, "180", 1))
        assertEquals(2, run.retrySeconds(page, "0", 0))
        assertNull(run.retrySeconds(page, "9999999999999999999999", 0))
        assertEquals(4, run.retrySeconds(page, "Thu, 01 Jan 1970 00:00:04 GMT", 0, Instant.EPOCH))
        assertNull(WebImportRun().retrySeconds(page, "301", 0))
    }

    @Test fun ao3WaitsOnceAndOnlyOnTheEntireWork() {
        val run = WebImportRun()
        val whole = "https://archiveofourown.org/works/42?view_full_work=true".toHttpUrl()
        assertEquals(60, run.retrySeconds(whole, "1", 0))
        assertEquals(90, run.retrySeconds(whole, "90", 0))
        assertNull(run.retrySeconds(whole, "90", 1))
        assertNull(run.retrySeconds("https://archiveofourown.org/works/42/navigate".toHttpUrl(), null, 0))
        assertFalse(WebStoryPageCache.eligible(whole))
    }

    @Test fun cancellingDuringRetryDoesNotSendAnotherRequest() = runBlocking {
        val server = MockWebServer()
        server.start()
        try {
            server.enqueue(MockResponse().setResponseCode(429).addHeader("Retry-After", "30"))
            val waiting = CompletableDeferred<Int>()
            val notices = mutableListOf<Int?>()
            val run = WebImportRun { seconds ->
                notices += seconds
                if (seconds != null) waiting.complete(seconds)
            }
            val limits = WebStoryLimits()
            val fetcher = WebPageFetcher(WebPageFetcher.defaultClient(), limits)
            val job = launch(run) {
                fetcher.fetchDocument(server.url("/reader"), WebFetchBudget(limits), null)
            }
            assertEquals(30, withTimeout(5_000) { waiting.await() })
            job.cancelAndJoin()
            assertEquals(listOf(30, null), notices)
            assertEquals(1, server.requestCount)
        } finally {
            server.shutdown()
        }
    }

    @Test fun resumeIsLimitedToTheOriginalPublicPageAndProfile() = runBlocking {
        val root = WebStoryPageCache.profileDirectory(temp.root, File(temp.root, "one/list"))
        val other = WebStoryPageCache.profileDirectory(temp.root, File(temp.root, "two/list"))
        val cache = WebStoryPageCache(root, "item-1")
        val bytes = "<html><p>A public chapter.</p></html>".toByteArray()
        cache.save(page, response(), bytes)
        assertArrayEquals(bytes, WebStoryPageCache(root, "item-1").load(page, 1024))
        assertNull(WebStoryPageCache(root, "item-2").load(page, 1024))
        assertNull(WebStoryPageCache(other, "item-1").load(page, 1024))
        assertNull(cache.load(page.newBuilder().addQueryParameter("threadmark_category", "2").build(), 1024))
        val file = root.walk().single { it.isFile }
        assertTrue(file.setLastModified(System.currentTimeMillis() - 3_601_000L))
        assertNull(cache.load(page, 1024))
        cache.save(page, response(), bytes)
        cache.clear()
        assertNull(cache.load(page, 1024))
    }

    @Test fun ignoresCredentialsCookiesAndRestrictedResponses() {
        val cache = WebStoryPageCache(temp.root, "item-1")
        val restricted = listOf(
            response("Cache-Control", "private"), response("Cache-Control", "no-store"),
            response("Set-Cookie", "session=test"), response("Vary", "Accept-Encoding, Cookie"),
            response(request = Request.Builder().url(page).header("Cookie", "session=test").build()),
            response(request = Request.Builder().url(page).header("Authorization", "test").build()),
        )
        restricted.forEach { cache.save(page, it, "not public".toByteArray()) }
        assertNull(cache.load(page, 1024))
        assertFalse(WebStoryPageCache.eligible(page.newBuilder().addQueryParameter("token", "test").build()))
        assertTrue(WebStoryPageCache.eligible("https://www.royalroad.com/fiction/42/book/chapter/22/name".toHttpUrl()))
    }

    private fun response(
        header: String? = null,
        value: String = "",
        request: Request = Request.Builder().url(page).build(),
    ) = Response.Builder()
        .request(request)
        .protocol(Protocol.HTTP_1_1)
        .code(200)
        .message("OK")
        .apply { if (header != null) this.header(header, value) }
        .build()
}

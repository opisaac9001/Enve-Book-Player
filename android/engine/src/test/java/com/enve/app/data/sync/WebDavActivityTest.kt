package com.enve.app.data.sync

import kotlinx.serialization.json.Json
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

class WebDavActivityTest {
    private val fixture = """{"version":1,"media":"ebook","position":{"updated":1400,"fraction":0.25,"seconds":0,"finished":false,"locator":"chapter-3"},"marks":[{"id":"h","kind":"highlight","updated":1200,"created":1000,"position":0.2,"text":"island","note":"map","deleted":false},{"id":"n","kind":"note","updated":1350,"created":1300,"position":0.1,"text":"","note":"lighthouse","deleted":false}]}"""
    private val server = Json.decodeFromString<WebDavActivity>(fixture).checked()

    @Test fun newerRewindSurvivesStaleProgressAndConcurrentEdits() {
        val removed = server.marks.first().copy(text = "", note = null, deleted = true)
        val bookmark = removed.copy(id = "b", kind = "bookmark", deleted = false)
        val stale = server.copy(position = server.position!!.copy(updated = 1100, fraction = .98), marks = listOf(removed, bookmark))
        val merged = server.merged(stale)
        assertEquals("chapter-3", merged.position?.locator)
        assertEquals(listOf("b", "h", "n"), merged.marks.map { it.id })
        assertTrue(merged.marks[1].deleted)
        assertEquals("lighthouse", merged.marks[2].note)
        assertEquals(merged, merged.merged(server))
        assertThrows(IllegalArgumentException::class.java) { server.copy(marks = listOf(removed, removed)).checked() }
    }

    @Test fun sidecarsStayInsideTheConnection() {
        val base = "https://books.test/dav".toHttpUrl()
        assertEquals("https://books.test/dav/.My%20Book.epub.enve.json",
            activitySidecar(base, "https://books.test/dav/My%20Book.epub".toHttpUrl()).toString())
        listOf("http://books.test/dav/x", "https://other.test/dav/x", "https://books.test/dav/../x",
            "https://books.test/dav2/x", "https://books.test/dav/a%2Fb", "https://books.test/dav/x?t=1").forEach {
            assertNull(activitySidecar(base, it.toHttpUrl()))
        }
    }

    @Test fun concurrentCreationRetriesAgainstTheNewVersion() {
        MockWebServer().use { web ->
            web.enqueue(MockResponse().setResponseCode(404))
            web.enqueue(MockResponse().setResponseCode(412))
            web.enqueue(MockResponse().setHeader("ETag", "\"v2\"").setBody(fixture))
            web.enqueue(MockResponse().setResponseCode(204))
            val local = server.copy(position = null, marks = listOf(server.marks.last().copy(id = "z")))
            val result = WebDavActivityTransport(OkHttpClient()).exchange(web.url("/activity"), local)
            assertEquals(3, result.marks.size)
            assertEquals("GET", web.takeRequest().method)
            assertEquals("*", web.takeRequest().getHeader("If-None-Match"))
            assertEquals("GET", web.takeRequest().method)
            val final = web.takeRequest()
            assertEquals("\"v2\"", final.getHeader("If-Match"))
            assertEquals(result, Json.decodeFromString<WebDavActivity>(final.body.readUtf8()))
        }
    }

    @Test fun serverWithoutVersionCannotBeOverwritten() {
        MockWebServer().use { web ->
            web.enqueue(MockResponse().setBody(fixture))
            val local = server.copy(position = server.position!!.copy(updated = 1900))
            assertThrows(IOException::class.java) { WebDavActivityTransport(OkHttpClient()).exchange(web.url("/activity"), local) }
            assertEquals(1, web.requestCount)
        }
    }
}

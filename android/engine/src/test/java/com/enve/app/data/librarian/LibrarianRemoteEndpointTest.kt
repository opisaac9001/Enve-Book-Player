package com.enve.app.data.librarian

import org.junit.Assert.assertEquals
import org.junit.Test

class LibrarianRemoteEndpointTest {
    @Test
    fun canonicalizesHostedAndLocalEndpoints() {
        assertEquals("https://example.org/v1", normalizeLlmBaseUrl("EXAMPLE.org/"))
        assertEquals("http://192.168.1.4:11434/v1", normalizeLlmBaseUrl("192.168.1.4:11434"))
        assertEquals("http://localhost/v1", normalizeLlmBaseUrl("localhost"))
        assertEquals("http://[::1]:8080/v1", normalizeLlmBaseUrl("[::1]:8080"))
        assertEquals("https://localhost/v1", normalizeLlmBaseUrl("https://localhost"))
        assertEquals("https://example.org/proxy/v2", normalizeLlmBaseUrl("https://example.org/proxy/v2/chat/completions/"))
    }

    @Test
    fun rejectsCredentialsQueryAndFragments() {
        listOf("file:///tmp/server", "https://user:secret@example.org", "https://example.org/?api_key=value", "https://example.org/#secret").forEach {
            assertEquals("", normalizeLlmBaseUrl(it))
        }
    }
}

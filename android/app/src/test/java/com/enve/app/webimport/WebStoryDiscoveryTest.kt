package com.enve.app.webimport

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class WebStoryDiscoveryTest {

    @Test
    fun searchUsesTheOfficialRoyalRoadSearchPage() {
        val url = checkNotNull(WebStoryDiscovery.royalRoadSearch("  Mother   of Learning & more "))
        assertEquals("www.royalroad.com", url.host)
        assertEquals("https", url.scheme)
        assertEquals("/fictions/search", url.encodedPath)
        assertEquals("Mother of Learning & more", url.queryParameter("title"))
        assertEquals(listOf("title"), url.queryParameterNames.toList())
    }

    @Test
    fun blankOrControlQueriesAreRejected() {
        assertNull(WebStoryDiscovery.royalRoadSearch("   "))
        assertNull(WebStoryDiscovery.royalRoadSearch("a\u0000b"))
    }

    @Test
    fun longQueriesAreTrimmed() {
        assertEquals(200, WebStoryDiscovery.royalRoadSearch("x".repeat(500))?.queryParameter("title")?.length)
    }

    @Test
    fun trendingPointsAtRoyalRoad() {
        assertEquals("https://www.royalroad.com/fictions/trending", WebStoryDiscovery.royalRoadTrending.toString())
    }
}

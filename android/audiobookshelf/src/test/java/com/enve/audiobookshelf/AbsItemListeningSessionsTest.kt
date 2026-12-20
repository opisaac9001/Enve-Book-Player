package com.enve.audiobookshelf

import com.enve.audiobookshelf.dto.AbsItemListeningSessionsResponse
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AbsItemListeningSessionsTest {
    private val json = Json { ignoreUnknownKeys = true; coerceInputValues = true }

    @Test
    fun decodesPagedItemSessions() {
        val response = json.decodeFromString<AbsItemListeningSessionsResponse>(
            """
            {"total":2,"numPages":1,"page":0,"itemsPerPage":50,
             "sessions":[
               {"id":"ses_1","userId":"u1","libraryItemId":"li_1","episodeId":null,"mediaType":"book",
                "startTime":1200.5,"currentTime":1830.25,"timeListening":629.75,
                "startedAt":1754992800000,"updatedAt":1754993430000,
                "deviceInfo":{"deviceId":"d1","clientName":"Abs Android","deviceName":"Google Pixel 7","model":"Pixel 7"}},
               {"id":"ses_2","libraryItemId":"li_1","startTime":0,"currentTime":60,"startedAt":1754900000000,"updatedAt":null,
                "deviceInfo":{"clientName":"Abs Web"}}
             ]}
            """.trimIndent(),
        )

        val sessions = response.sessions.mapNotNull { it.toItemListeningSession() }

        assertEquals(2, sessions.size)
        val first = sessions[0]
        assertEquals("ses_1", first.id)
        assertEquals(1200.5, first.startTimeSeconds, 0.0001)
        assertEquals(1830.25, first.currentTimeSeconds, 0.0001)
        assertEquals(1_754_992_800_000L, first.startedAtMs)
        assertEquals(1_754_993_430_000L, first.updatedAtMs)
        assertEquals("Google Pixel 7", first.device)
        assertNull(sessions[1].updatedAtMs)
        assertEquals("Abs Web", sessions[1].device)
    }

    @Test
    fun sessionWithoutIdIsDropped() {
        val response = json.decodeFromString<AbsItemListeningSessionsResponse>("""{"sessions":[{"currentTime":10}]}""")
        assertNull(response.sessions.single().toItemListeningSession())
    }
}

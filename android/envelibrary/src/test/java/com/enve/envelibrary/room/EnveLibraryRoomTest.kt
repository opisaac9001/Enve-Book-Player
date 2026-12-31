package com.enve.envelibrary.room

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EnveLibraryRoomTest {
    private val placement = """{"lamp":{"row":"desk","side":"left"},"plant":{"row":"finished","side":"right"},""" +
        """"hourglass":{"row":"desk","side":"hidden"},"trophy":{"row":"finished","side":"left"},""" +
        """"calendar":{"row":"arrivals","side":"left"},"quote":{"row":"arrivals","side":"right"},""" +
        """"stack":{"row":"desk","side":"right"},"envelope":{"row":"arrivals","side":"hidden"}}"""
    private val room = """{"shelves":"oak","material":"leather","ornament":"lamp","season":"autumn",""" +
        """"furniture":"reading","architecture":"abbey","featured":[4,9],"placement":$placement}"""

    private fun parse(raw: String) = Json.parseToJsonElement(raw) as JsonObject

    @Test
    fun readsTheRoomContract() {
        val copy = enveRoomCopy(parse("""{"revision":7,"room":$room}"""))!!
        assertEquals(7, copy.revision)
        val decoded = copy.room!!
        assertEquals("oak", decoded.shelves)
        assertEquals("abbey", decoded.architecture)
        assertEquals(listOf(4, 9), decoded.featured)
        assertEquals(EnveRoomSpot("desk", "hidden"), decoded.placement["hourglass"])
        assertEquals(ENVE_ROOM_OBJECTS, decoded.placement.keys)
    }

    @Test
    fun acceptsAnAccountWithoutARoom() {
        assertEquals(EnveRoomCopy(0, null), enveRoomCopy(parse("""{"revision":0}""")))
        assertEquals(EnveRoomCopy(3, null), enveRoomCopy(parse("""{"revision":3,"room":null}""")))
    }

    @Test
    fun rejectsAnythingOutsideTheStrictFields() {
        assertNull(enveRoomCopy(parse("""{"room":$room}""")))
        assertNull(enveRoomCopy(parse("""{"revision":"7","room":$room}""")))
        assertNull(enveRoomCopy(parse("""{"revision":-1,"room":$room}""")))
        assertNull(enveRoomCopy(parse("""{"revision":1,"room":${room.replace("\"oak\"", "\"pine\"")}}""")))
        assertNull(enveRoomCopy(parse("""{"revision":1,"room":${room.replace("[4,9]", "[4,\"9\"]")}}""")))
        assertNull(enveRoomCopy(parse("""{"revision":1,"room":${room.replace("[4,9]", "[0]")}}""")))
        assertNull(enveRoomCopy(parse("""{"revision":1,"room":${room.replace("\"side\":\"hidden\"}}", "\"side\":\"floor\"}}")}}""")))
        assertNull(enveRoomCopy(parse("""{"revision":1,"room":${room.replace("\"envelope\"", "\"parcel\"")}}""")))
        val crowded = (1..ENVE_ROOM_FEATURED_LIMIT + 1).joinToString(",")
        assertNull(enveRoomCopy(parse("""{"revision":1,"room":${room.replace("[4,9]", "[$crowded]")}}""")))
    }

    @Test
    fun writesEveryFieldBackIncludingWebOnlyOnes() {
        val decoded = enveRoomCopy(parse("""{"revision":7,"room":$room}"""))!!.room!!
        val body = enveRoomBody(7, decoded.copy(shelves = "ebony"))!!
        assertEquals(EnveRoomCopy(7, decoded.copy(shelves = "ebony")), enveRoomCopy(body))
        assertEquals(parse(room.replace("\"oak\"", "\"ebony\"")), body["room"])
    }

    @Test
    fun refusesToSendAnInvalidRoom() {
        val decoded = enveRoomCopy(parse("""{"revision":7,"room":$room}"""))!!.room!!
        assertNull(enveRoomBody(-1, decoded))
        assertNull(enveRoomBody(1, decoded.copy(material = "velvet")))
        assertNull(enveRoomBody(1, decoded.copy(placement = decoded.placement - "envelope")))
        assertNull(enveRoomBody(1, decoded.copy(featured = List(ENVE_ROOM_FEATURED_LIMIT + 1) { it + 1 })))
    }

    @Test
    fun requiresTheAdvertisedFeature() {
        assertTrue(enveRoomSupported(parse("""{"product":"Enve Library","apiVersion":1,"features":["native-sessions","room-settings-v1"]}""")))
        assertFalse(enveRoomSupported(parse("""{"product":"Enve Library","apiVersion":1,"features":["native-sessions"]}""")))
        assertFalse(enveRoomSupported(parse("""{"product":"Enve Library","apiVersion":1}""")))
        assertFalse(enveRoomSupported(parse("""{"product":"Other","apiVersion":1,"features":["room-settings-v1"]}""")))
        assertFalse(enveRoomSupported(null))
    }

    @Test
    fun mapsHttpFailures() {
        assertNull(enveRoomFailure(200))
        assertEquals(EnveRoomError.DENIED, enveRoomFailure(403))
        assertEquals(EnveRoomError.UNSUPPORTED, enveRoomFailure(404))
        assertEquals(EnveRoomError.CONFLICT, enveRoomFailure(409))
        assertEquals(EnveRoomError.FAILED, enveRoomFailure(500))
    }
}

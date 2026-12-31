package com.enve.envelibrary.room

import com.enve.core.data.model.BookSource
import com.enve.envelibrary.EnveLibraryEndpoints
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import retrofit2.Response
import retrofit2.Retrofit
import retrofit2.http.Body
import retrofit2.http.GET
import retrofit2.http.PUT

internal const val ENVE_ROOM_FEATURE = "room-settings-v1"
internal const val ENVE_ROOM_FEATURED_LIMIT = 100

internal val ENVE_ROOM_SHELVES = setOf("walnut", "oak", "glass", "ebony")
internal val ENVE_ROOM_MATERIALS = setOf("cloth", "leather", "paper", "vintage")
internal val ENVE_ROOM_ORNAMENTS = setOf("assorted", "plant", "lamp", "hourglass", "none")
internal val ENVE_ROOM_SEASONS = setOf("automatic", "spring", "summer", "autumn", "winter", "off")
internal val ENVE_ROOM_FURNITURE = setOf("furnished", "reading", "minimal")
internal val ENVE_ROOM_ARCHITECTURE = setOf("automatic", "observatory", "abbey", "conservatory")
internal val ENVE_ROOM_OBJECTS = setOf("lamp", "plant", "hourglass", "trophy", "calendar", "quote", "stack", "envelope")
internal val ENVE_ROOM_ROWS = setOf("desk", "arrivals", "finished")
internal val ENVE_ROOM_SIDES = setOf("left", "right", "hidden")

internal interface EnveRoomApi {
    @GET("api/v1/enve")
    suspend fun marker(): Response<JsonObject>

    @GET("api/v1/enve/room")
    suspend fun room(): Response<JsonObject>

    @PUT("api/v1/enve/room")
    suspend fun save(@Body body: JsonObject): Response<JsonObject>
}

data class EnveRoomSpot(val row: String, val side: String)

data class EnveRoom(
    val shelves: String,
    val material: String,
    val ornament: String,
    val season: String,
    val furniture: String,
    val architecture: String,
    val featured: List<Int>,
    val placement: Map<String, EnveRoomSpot>,
)

data class EnveRoomCopy(val revision: Int, val room: EnveRoom?)

enum class EnveRoomError { UNSUPPORTED, DENIED, CONFLICT, INVALID, FAILED }

class EnveRoomException(val error: EnveRoomError, val current: EnveRoomCopy? = null) :
    IOException("Enve Library room: $error")

@Singleton
class EnveLibraryRoom @Inject constructor(
    retrofit: Retrofit,
    private val endpoints: EnveLibraryEndpoints,
) {
    private val api = retrofit.create(EnveRoomApi::class.java)

    suspend fun load(connectionId: String): EnveRoomCopy = scoped(connectionId) {
        val marker = api.marker()
        enveRoomFailure(marker.code())?.let { throw EnveRoomException(it) }
        if (!enveRoomSupported(marker.body())) throw EnveRoomException(EnveRoomError.UNSUPPORTED)
        fetch()
    }

    suspend fun save(connectionId: String, revision: Int, room: EnveRoom): EnveRoomCopy = scoped(connectionId) {
        val body = enveRoomBody(revision, room) ?: throw EnveRoomException(EnveRoomError.INVALID)
        val response = api.save(body)
        if (response.code() == 409) {
            val current = try {
                fetch()
            } catch (_: IOException) {
                null
            }
            throw EnveRoomException(EnveRoomError.CONFLICT, current)
        }
        enveRoomFailure(response.code())?.let { throw EnveRoomException(it) }
        enveRoomCopy(response.body()) ?: throw EnveRoomException(EnveRoomError.INVALID)
    }

    private suspend fun fetch(): EnveRoomCopy {
        val response = api.room()
        enveRoomFailure(response.code())?.let { throw EnveRoomException(it) }
        return enveRoomCopy(response.body()) ?: throw EnveRoomException(EnveRoomError.INVALID)
    }

    private suspend fun scoped(connectionId: String, block: suspend () -> EnveRoomCopy): EnveRoomCopy {
        val connection = endpoints.currentConnection()?.takeIf { it.id == connectionId }
            ?: throw EnveRoomException(EnveRoomError.FAILED)
        val copy = block()
        if (endpoints.currentConnection() != connection) throw EnveRoomException(EnveRoomError.FAILED)
        return copy
    }
}

internal fun enveRoomFailure(code: Int): EnveRoomError? = when (code) {
    in 200..299 -> null
    401, 403 -> EnveRoomError.DENIED
    404, 405, 501 -> EnveRoomError.UNSUPPORTED
    409 -> EnveRoomError.CONFLICT
    else -> EnveRoomError.FAILED
}

internal fun enveRoomSupported(marker: JsonObject?): Boolean {
    if (marker == null) return false
    if (marker["product"] != JsonPrimitive(BookSource.ENVE_LIBRARY.displayName) || marker["apiVersion"] != JsonPrimitive(1)) return false
    val features = marker["features"] as? JsonArray ?: return false
    return JsonPrimitive(ENVE_ROOM_FEATURE) in features
}

internal fun enveRoomCopy(body: JsonObject?): EnveRoomCopy? {
    val revision = body?.get("revision").wholeNumber()?.takeIf { it >= 0 } ?: return null
    val raw = body?.get("room")
    if (raw == null || raw is JsonNull) return EnveRoomCopy(revision, null)
    val room = (raw as? JsonObject)?.let(::enveRoom) ?: return null
    return EnveRoomCopy(revision, room)
}

internal fun enveRoom(raw: JsonObject): EnveRoom? {
    val featured = (raw["featured"] as? JsonArray)?.map { it.wholeNumber()?.takeIf { id -> id > 0 } ?: return null } ?: return null
    val spots = raw["placement"] as? JsonObject ?: return null
    if (spots.keys != ENVE_ROOM_OBJECTS) return null
    val placement = spots.mapValues { (_, value) ->
        val spot = value as? JsonObject ?: return null
        EnveRoomSpot(spot.choice("row", ENVE_ROOM_ROWS) ?: return null, spot.choice("side", ENVE_ROOM_SIDES) ?: return null)
    }
    return EnveRoom(
        shelves = raw.choice("shelves", ENVE_ROOM_SHELVES) ?: return null,
        material = raw.choice("material", ENVE_ROOM_MATERIALS) ?: return null,
        ornament = raw.choice("ornament", ENVE_ROOM_ORNAMENTS) ?: return null,
        season = raw.choice("season", ENVE_ROOM_SEASONS) ?: return null,
        furniture = raw.choice("furniture", ENVE_ROOM_FURNITURE) ?: return null,
        architecture = raw.choice("architecture", ENVE_ROOM_ARCHITECTURE) ?: return null,
        featured = featured,
        placement = placement,
    ).takeIf(::enveRoomValid)
}

internal fun enveRoomValid(room: EnveRoom): Boolean =
    room.shelves in ENVE_ROOM_SHELVES && room.material in ENVE_ROOM_MATERIALS && room.ornament in ENVE_ROOM_ORNAMENTS &&
        room.season in ENVE_ROOM_SEASONS && room.furniture in ENVE_ROOM_FURNITURE &&
        room.architecture in ENVE_ROOM_ARCHITECTURE && room.featured.size <= ENVE_ROOM_FEATURED_LIMIT &&
        room.featured.all { it > 0 } && room.placement.keys == ENVE_ROOM_OBJECTS &&
        room.placement.values.all { it.row in ENVE_ROOM_ROWS && it.side in ENVE_ROOM_SIDES }

internal fun enveRoomBody(revision: Int, room: EnveRoom): JsonObject? {
    if (revision < 0 || !enveRoomValid(room)) return null
    return buildJsonObject {
        put("revision", revision)
        put("room", buildJsonObject {
            put("shelves", room.shelves)
            put("material", room.material)
            put("ornament", room.ornament)
            put("season", room.season)
            put("furniture", room.furniture)
            put("architecture", room.architecture)
            put("featured", buildJsonArray { room.featured.forEach { add(JsonPrimitive(it)) } })
            put("placement", buildJsonObject {
                ENVE_ROOM_OBJECTS.forEach { name ->
                    val spot = room.placement.getValue(name)
                    put(name, buildJsonObject {
                        put("row", spot.row)
                        put("side", spot.side)
                    })
                }
            })
        })
    }
}

private fun JsonElement?.wholeNumber(): Int? = (this as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull

private fun JsonObject.choice(key: String, allowed: Set<String>): String? =
    (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf { it in allowed }

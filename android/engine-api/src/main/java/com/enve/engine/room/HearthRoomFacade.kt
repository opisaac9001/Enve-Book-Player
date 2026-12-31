package com.enve.engine.room

import kotlinx.coroutines.flow.Flow

enum class RoomShelves(val label: String) {
    WALNUT("Walnut"),
    OAK("Oak"),
    GLASS("Glass"),
    EBONY("Ebony"),
}

enum class RoomMaterial(val label: String) {
    CLOTH("Cloth"),
    LEATHER("Leather"),
    PAPER("Paper"),
    VINTAGE("Vintage"),
}

enum class RoomSeason(val label: String) {
    AUTOMATIC("Automatic"),
    SPRING("Spring"),
    SUMMER("Summer"),
    AUTUMN("Autumn"),
    WINTER("Winter"),
    OFF("Off"),
}

enum class RoomObject(val label: String) {
    LAMP("Lamp"),
    PLANT("Plant"),
    HOURGLASS("Hourglass"),
    TROPHY("Trophy"),
    CALENDAR("Calendar"),
    QUOTE("Framed passage"),
    STACK("Stack"),
    ENVELOPE("Envelope"),
}

enum class RoomRow(val label: String) {
    DESK("Desk"),
    ARRIVALS("Arrivals"),
    FINISHED("Finished"),
}

enum class RoomSide(val label: String) {
    LEFT("Left"),
    RIGHT("Right"),
    HIDDEN("Put away"),
}

enum class RoomLighting(val label: String) {
    WARM("Warm"),
    BRIGHT("Bright"),
    DIM("Dim"),
}

enum class RoomSize(val label: String) {
    COMPACT("Compact"),
    COMFORTABLE("Comfortable"),
    LARGE("Large"),
}

data class RoomPlacement(val row: RoomRow, val side: RoomSide)

data class RoomDesign(
    val shelves: RoomShelves = RoomShelves.WALNUT,
    val material: RoomMaterial = RoomMaterial.CLOTH,
    val season: RoomSeason = RoomSeason.AUTOMATIC,
    val placement: Map<RoomObject, RoomPlacement> = DefaultPlacement,
    val ornament: String = DEFAULT_ORNAMENT,
    val furniture: String = DEFAULT_FURNITURE,
    val architecture: String = DEFAULT_ARCHITECTURE,
    val featured: List<Int> = emptyList(),
) {
    fun placementOf(target: RoomObject): RoomPlacement = placement[target] ?: DefaultPlacement.getValue(target)

    fun keepingAccountFields(from: RoomDesign): RoomDesign = copy(
        ornament = from.ornament,
        furniture = from.furniture,
        architecture = from.architecture,
        featured = from.featured,
        placement = placement + (RoomObject.ENVELOPE to from.placementOf(RoomObject.ENVELOPE)),
    )

    companion object {
        const val DEFAULT_ORNAMENT = "assorted"
        const val DEFAULT_FURNITURE = "furnished"
        const val DEFAULT_ARCHITECTURE = "automatic"

        val DefaultPlacement: Map<RoomObject, RoomPlacement> = mapOf(
            RoomObject.LAMP to RoomPlacement(RoomRow.DESK, RoomSide.LEFT),
            RoomObject.HOURGLASS to RoomPlacement(RoomRow.DESK, RoomSide.LEFT),
            RoomObject.STACK to RoomPlacement(RoomRow.DESK, RoomSide.RIGHT),
            RoomObject.CALENDAR to RoomPlacement(RoomRow.ARRIVALS, RoomSide.LEFT),
            RoomObject.QUOTE to RoomPlacement(RoomRow.ARRIVALS, RoomSide.RIGHT),
            RoomObject.TROPHY to RoomPlacement(RoomRow.FINISHED, RoomSide.LEFT),
            RoomObject.PLANT to RoomPlacement(RoomRow.FINISHED, RoomSide.RIGHT),
            RoomObject.ENVELOPE to RoomPlacement(RoomRow.ARRIVALS, RoomSide.HIDDEN),
        )
    }
}

data class RoomDevice(
    val lighting: RoomLighting = RoomLighting.WARM,
    val size: RoomSize = RoomSize.COMFORTABLE,
    val effects: Boolean = true,
    val privacy: Boolean = false,
    val motion: Boolean = true,
)

data class RoomPassage(val bookKey: String, val annotationId: String)

data class RoomFocusWindow(val startMs: Long, val endMs: Long)

data class RoomFocus(
    val minutes: Int = DEFAULT_MINUTES,
    val runningSinceMs: Long? = null,
    val windows: List<RoomFocusWindow> = emptyList(),
    val finished: Boolean = false,
) {
    companion object {
        const val MIN_MINUTES = 5
        const val MAX_MINUTES = 180
        const val DEFAULT_MINUTES = 25
    }
}

data class RoomAccountLink(val connectionId: String, val revision: Int)

data class HearthRoomSettings(
    val enabled: Boolean = false,
    val design: RoomDesign = RoomDesign(),
    val device: RoomDevice = RoomDevice(),
    val trophyKey: String? = null,
    val passage: RoomPassage? = null,
    val focus: RoomFocus = RoomFocus(),
    val account: RoomAccountLink? = null,
)

data class RoomAccount(val id: String, val name: String)

sealed interface RoomAccountResult {
    data class Copy(val revision: Int, val design: RoomDesign?) : RoomAccountResult
    data class Conflict(val revision: Int, val design: RoomDesign?) : RoomAccountResult
    data object Unsupported : RoomAccountResult
    data object Denied : RoomAccountResult
    data object Unavailable : RoomAccountResult
}

interface HearthRoomFacade {
    val settings: Flow<HearthRoomSettings>
    val accounts: Flow<List<RoomAccount>>

    suspend fun update(transform: (HearthRoomSettings) -> HearthRoomSettings)
    suspend fun accountCopy(connectionId: String): RoomAccountResult
    suspend fun saveAccountCopy(connectionId: String, revision: Int, design: RoomDesign): RoomAccountResult
}

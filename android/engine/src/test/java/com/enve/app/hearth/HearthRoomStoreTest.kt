package com.enve.app.hearth

import androidx.datastore.preferences.core.mutablePreferencesOf
import androidx.datastore.preferences.core.stringPreferencesKey
import com.enve.engine.room.HearthRoomSettings
import com.enve.engine.room.RoomAccountLink
import com.enve.engine.room.RoomDesign
import com.enve.engine.room.RoomDevice
import com.enve.engine.room.RoomFocus
import com.enve.engine.room.RoomFocusWindow
import com.enve.engine.room.RoomLighting
import com.enve.engine.room.RoomMaterial
import com.enve.engine.room.RoomObject
import com.enve.engine.room.RoomPassage
import com.enve.engine.room.RoomPlacement
import com.enve.engine.room.RoomRow
import com.enve.engine.room.RoomSeason
import com.enve.engine.room.RoomShelves
import com.enve.engine.room.RoomSide
import com.enve.engine.room.RoomSize
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class HearthRoomStoreTest {
    private val chosen = HearthRoomSettings(
        enabled = true,
        design = RoomDesign(
            shelves = RoomShelves.EBONY,
            material = RoomMaterial.VINTAGE,
            season = RoomSeason.AUTUMN,
            placement = RoomDesign.DefaultPlacement +
                (RoomObject.PLANT to RoomPlacement(RoomRow.DESK, RoomSide.RIGHT)) +
                (RoomObject.ENVELOPE to RoomPlacement(RoomRow.FINISHED, RoomSide.LEFT)),
            ornament = "lamp",
            furniture = "reading",
            architecture = "observatory",
            featured = listOf(12, 7),
        ),
        device = RoomDevice(RoomLighting.DIM, RoomSize.LARGE, effects = false, privacy = true, motion = false),
        trophyKey = "series:saga",
        passage = RoomPassage("conn:9", "note-1"),
        focus = RoomFocus(minutes = 45, runningSinceMs = 5_000L, windows = listOf(RoomFocusWindow(1_000L, 2_000L))),
        account = RoomAccountLink("conn", 4),
    )

    @Test
    fun aRestartRestoresEveryChoice() {
        val prefs = mutablePreferencesOf()
        encodeRoomSettings(prefs, chosen)
        assertEquals(chosen, decodeRoomSettings(prefs))
    }

    @Test
    fun clearingOptionalChoicesRemovesThem() {
        val prefs = mutablePreferencesOf()
        encodeRoomSettings(prefs, chosen)
        encodeRoomSettings(prefs, chosen.copy(trophyKey = null, passage = null, account = null, focus = RoomFocus()))
        val restored = decodeRoomSettings(prefs)
        assertNull(restored.trophyKey)
        assertNull(restored.passage)
        assertNull(restored.account)
        assertEquals(RoomFocus(), restored.focus)
    }

    @Test
    fun anEmptyOrDamagedStoreFallsBackToDefaults() {
        assertEquals(HearthRoomSettings(), decodeRoomSettings(mutablePreferencesOf()))
        val prefs = mutablePreferencesOf(
            stringPreferencesKey("hearth.room.shelves") to "MARBLE",
            stringPreferencesKey("hearth.room.placement") to "LAMP:ATTIC:LEFT,PLANT:DESK:LEFT,nonsense",
            stringPreferencesKey("hearth.room.focus.windows") to "9-3,x-1,10-20",
        )
        val restored = decodeRoomSettings(prefs)
        assertEquals(RoomShelves.WALNUT, restored.design.shelves)
        assertEquals(RoomDesign.DefaultPlacement.getValue(RoomObject.LAMP), restored.design.placementOf(RoomObject.LAMP))
        assertEquals(RoomPlacement(RoomRow.DESK, RoomSide.LEFT), restored.design.placementOf(RoomObject.PLANT))
        assertEquals(listOf(RoomFocusWindow(10L, 20L)), restored.focus.windows)
    }

    @Test
    fun accountMappingKeepsWebOnlyFieldsBothWays() {
        val wire = chosen.design.toEnveRoom()
        assertEquals("ebony", wire.shelves)
        assertEquals("vintage", wire.material)
        assertEquals("autumn", wire.season)
        assertEquals("observatory", wire.architecture)
        assertEquals(listOf(12, 7), wire.featured)
        assertEquals(RoomObject.entries.map { it.name.lowercase() }.toSet(), wire.placement.keys)
        assertEquals("finished", wire.placement.getValue("envelope").row)
        assertEquals("left", wire.placement.getValue("envelope").side)
        assertEquals(chosen.design, wire.toRoomDesign())
    }
}

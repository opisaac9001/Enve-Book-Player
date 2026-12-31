package com.enve.app.hearth

import com.enve.core.data.local.ConnectionRegistry
import com.enve.core.data.local.ProfileServerSyncStore
import com.enve.core.data.model.BookSource
import com.enve.core.data.model.ProviderConnection
import com.enve.core.data.remote.ConnectionScope
import com.enve.engine.room.HearthRoomFacade
import com.enve.engine.room.HearthRoomSettings
import com.enve.engine.room.RoomAccount
import com.enve.engine.room.RoomAccountResult
import com.enve.engine.room.RoomDesign
import com.enve.engine.room.RoomObject
import com.enve.engine.room.RoomPlacement
import com.enve.engine.room.RoomRow
import com.enve.engine.room.RoomSide
import com.enve.envelibrary.room.EnveLibraryRoom
import com.enve.envelibrary.room.EnveRoom
import com.enve.envelibrary.room.EnveRoomCopy
import com.enve.envelibrary.room.EnveRoomError
import com.enve.envelibrary.room.EnveRoomException
import com.enve.envelibrary.room.EnveRoomSpot
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class HearthRoomFacadeImpl @Inject constructor(
    private val store: HearthRoomStore,
    private val connections: ConnectionRegistry,
    private val serverSync: ProfileServerSyncStore,
    private val room: EnveLibraryRoom,
) : HearthRoomFacade {
    override val settings: Flow<HearthRoomSettings> = store.settings

    override val accounts: Flow<List<RoomAccount>> = combine(connections.connections, serverSync.enabled) { list, enabled ->
        if (!enabled) emptyList()
        else list.filter(::syncable).sortedBy { it.id }.map { connection ->
            RoomAccount(connection.id, connection.name.trim().ifBlank { BookSource.ENVE_LIBRARY.displayName })
        }
    }.distinctUntilChanged()

    override suspend fun update(transform: (HearthRoomSettings) -> HearthRoomSettings) = store.update(transform)

    override suspend fun accountCopy(connectionId: String): RoomAccountResult =
        request(connectionId) { room.load(connectionId) }

    override suspend fun saveAccountCopy(connectionId: String, revision: Int, design: RoomDesign): RoomAccountResult =
        request(connectionId) { room.save(connectionId, revision, design.toEnveRoom()) }

    private suspend fun request(connectionId: String, block: suspend () -> EnveRoomCopy): RoomAccountResult {
        if (!serverSync.isEnabled) return RoomAccountResult.Unavailable
        val connection = connections.connections.first().firstOrNull { it.id == connectionId && syncable(it) }
            ?: return RoomAccountResult.Unavailable
        return try {
            val copy = withContext(ConnectionScope.asContextElement(connection.id)) { block() }
            RoomAccountResult.Copy(copy.revision, copy.room?.toRoomDesign())
        } catch (e: CancellationException) {
            throw e
        } catch (e: EnveRoomException) {
            when (e.error) {
                EnveRoomError.CONFLICT -> e.current?.let { RoomAccountResult.Conflict(it.revision, it.room?.toRoomDesign()) }
                    ?: RoomAccountResult.Unavailable
                EnveRoomError.UNSUPPORTED -> RoomAccountResult.Unsupported
                EnveRoomError.DENIED -> RoomAccountResult.Denied
                EnveRoomError.INVALID, EnveRoomError.FAILED -> RoomAccountResult.Unavailable
            }
        } catch (_: Exception) {
            RoomAccountResult.Unavailable
        }
    }

    private fun syncable(connection: ProviderConnection): Boolean =
        connection.enabled && !connection.needsReauth && connection.source == BookSource.ENVE_LIBRARY
}

internal fun RoomDesign.toEnveRoom(): EnveRoom = EnveRoom(
    shelves = shelves.name.lowercase(),
    material = material.name.lowercase(),
    ornament = ornament,
    season = season.name.lowercase(),
    furniture = furniture,
    architecture = architecture,
    featured = featured,
    placement = RoomObject.entries.associate { target ->
        val spot = placementOf(target)
        target.name.lowercase() to EnveRoomSpot(spot.row.name.lowercase(), spot.side.name.lowercase())
    },
)

internal fun EnveRoom.toRoomDesign(): RoomDesign {
    val defaults = RoomDesign()
    return RoomDesign(
        shelves = wireChoice(shelves, defaults.shelves),
        material = wireChoice(material, defaults.material),
        season = wireChoice(season, defaults.season),
        placement = RoomObject.entries.associateWith { target ->
            val fallback = defaults.placementOf(target)
            val spot = placement[target.name.lowercase()]
            RoomPlacement(
                row = wireChoice<RoomRow>(spot?.row, fallback.row),
                side = wireChoice<RoomSide>(spot?.side, fallback.side),
            )
        },
        ornament = ornament,
        furniture = furniture,
        architecture = architecture,
        featured = featured,
    )
}

private inline fun <reified T : Enum<T>> wireChoice(wire: String?, default: T): T =
    enumValues<T>().firstOrNull { it.name.lowercase() == wire } ?: default

package com.enve.app.hearth

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import com.enve.core.data.local.ProfilePreferences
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
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

private val KEY_ENABLED = booleanPreferencesKey("hearth.room.enabled")
private val KEY_SHELVES = stringPreferencesKey("hearth.room.shelves")
private val KEY_MATERIAL = stringPreferencesKey("hearth.room.material")
private val KEY_SEASON = stringPreferencesKey("hearth.room.season")
private val KEY_PLACEMENT = stringPreferencesKey("hearth.room.placement")
private val KEY_ORNAMENT = stringPreferencesKey("hearth.room.ornament")
private val KEY_FURNITURE = stringPreferencesKey("hearth.room.furniture")
private val KEY_ARCHITECTURE = stringPreferencesKey("hearth.room.architecture")
private val KEY_FEATURED = stringPreferencesKey("hearth.room.featured")
private val KEY_LIGHTING = stringPreferencesKey("hearth.room.device.lighting")
private val KEY_SIZE = stringPreferencesKey("hearth.room.device.size")
private val KEY_EFFECTS = booleanPreferencesKey("hearth.room.device.effects")
private val KEY_PRIVACY = booleanPreferencesKey("hearth.room.device.privacy")
private val KEY_MOTION = booleanPreferencesKey("hearth.room.device.motion")
private val KEY_TROPHY = stringPreferencesKey("hearth.room.trophy")
private val KEY_PASSAGE_BOOK = stringPreferencesKey("hearth.room.passage.book")
private val KEY_PASSAGE_ANNOTATION = stringPreferencesKey("hearth.room.passage.annotation")
private val KEY_FOCUS_MINUTES = intPreferencesKey("hearth.room.focus.minutes")
private val KEY_FOCUS_RUNNING_SINCE = longPreferencesKey("hearth.room.focus.runningSince")
private val KEY_FOCUS_WINDOWS = stringPreferencesKey("hearth.room.focus.windows")
private val KEY_FOCUS_FINISHED = booleanPreferencesKey("hearth.room.focus.finished")
private val KEY_ACCOUNT = stringPreferencesKey("hearth.room.account")
private val KEY_ACCOUNT_REVISION = intPreferencesKey("hearth.room.account.revision")

private const val FEATURED_LIMIT = 100
private const val FOCUS_WINDOW_LIMIT = 64

@Singleton
class HearthRoomStore(
    private val dataStore: DataStore<Preferences>,
) {
    @Inject
    constructor(@ApplicationContext context: Context) : this(ProfilePreferences.owner(context).hearth)

    val settings: Flow<HearthRoomSettings> = dataStore.data.map(::decodeRoomSettings).distinctUntilChanged()

    suspend fun update(transform: (HearthRoomSettings) -> HearthRoomSettings) {
        dataStore.edit { prefs -> encodeRoomSettings(prefs, transform(decodeRoomSettings(prefs))) }
    }
}

internal fun decodeRoomSettings(prefs: Preferences): HearthRoomSettings {
    val defaults = RoomDesign()
    val device = RoomDevice()
    val passageBook = prefs[KEY_PASSAGE_BOOK]?.takeIf(String::isNotBlank)
    val passageAnnotation = prefs[KEY_PASSAGE_ANNOTATION]?.takeIf(String::isNotBlank)
    val account = prefs[KEY_ACCOUNT]?.takeIf(String::isNotBlank)
    val revision = prefs[KEY_ACCOUNT_REVISION]?.takeIf { it >= 0 }
    return HearthRoomSettings(
        enabled = prefs[KEY_ENABLED] ?: false,
        design = RoomDesign(
            shelves = choice(prefs[KEY_SHELVES], defaults.shelves),
            material = choice(prefs[KEY_MATERIAL], defaults.material),
            season = choice(prefs[KEY_SEASON], defaults.season),
            placement = decodePlacement(prefs[KEY_PLACEMENT]),
            ornament = prefs[KEY_ORNAMENT] ?: defaults.ornament,
            furniture = prefs[KEY_FURNITURE] ?: defaults.furniture,
            architecture = prefs[KEY_ARCHITECTURE] ?: defaults.architecture,
            featured = prefs[KEY_FEATURED].orEmpty().split(',').mapNotNull { it.toIntOrNull()?.takeIf { id -> id > 0 } }
                .take(FEATURED_LIMIT),
        ),
        device = RoomDevice(
            lighting = choice(prefs[KEY_LIGHTING], device.lighting),
            size = choice(prefs[KEY_SIZE], device.size),
            effects = prefs[KEY_EFFECTS] ?: device.effects,
            privacy = prefs[KEY_PRIVACY] ?: device.privacy,
            motion = prefs[KEY_MOTION] ?: device.motion,
        ),
        trophyKey = prefs[KEY_TROPHY]?.takeIf(String::isNotBlank),
        passage = if (passageBook != null && passageAnnotation != null) RoomPassage(passageBook, passageAnnotation) else null,
        focus = RoomFocus(
            minutes = (prefs[KEY_FOCUS_MINUTES] ?: RoomFocus.DEFAULT_MINUTES).coerceIn(RoomFocus.MIN_MINUTES, RoomFocus.MAX_MINUTES),
            runningSinceMs = prefs[KEY_FOCUS_RUNNING_SINCE]?.takeIf { it > 0L },
            windows = decodeWindows(prefs[KEY_FOCUS_WINDOWS]),
            finished = prefs[KEY_FOCUS_FINISHED] ?: false,
        ),
        account = if (account != null && revision != null) RoomAccountLink(account, revision) else null,
    )
}

internal fun encodeRoomSettings(prefs: MutablePreferences, settings: HearthRoomSettings) {
    val design = settings.design
    prefs[KEY_ENABLED] = settings.enabled
    prefs[KEY_SHELVES] = design.shelves.name
    prefs[KEY_MATERIAL] = design.material.name
    prefs[KEY_SEASON] = design.season.name
    prefs[KEY_PLACEMENT] = RoomObject.entries.joinToString(",") { target ->
        val spot = design.placementOf(target)
        "${target.name}:${spot.row.name}:${spot.side.name}"
    }
    prefs[KEY_ORNAMENT] = design.ornament
    prefs[KEY_FURNITURE] = design.furniture
    prefs[KEY_ARCHITECTURE] = design.architecture
    prefs[KEY_FEATURED] = design.featured.take(FEATURED_LIMIT).joinToString(",")
    prefs[KEY_LIGHTING] = settings.device.lighting.name
    prefs[KEY_SIZE] = settings.device.size.name
    prefs[KEY_EFFECTS] = settings.device.effects
    prefs[KEY_PRIVACY] = settings.device.privacy
    prefs[KEY_MOTION] = settings.device.motion
    prefs.putOrRemove(KEY_TROPHY, settings.trophyKey)
    prefs.putOrRemove(KEY_PASSAGE_BOOK, settings.passage?.bookKey)
    prefs.putOrRemove(KEY_PASSAGE_ANNOTATION, settings.passage?.annotationId)
    prefs[KEY_FOCUS_MINUTES] = settings.focus.minutes
    prefs.putOrRemove(KEY_FOCUS_RUNNING_SINCE, settings.focus.runningSinceMs)
    prefs[KEY_FOCUS_WINDOWS] = settings.focus.windows.takeLast(FOCUS_WINDOW_LIMIT).joinToString(",") { "${it.startMs}-${it.endMs}" }
    prefs[KEY_FOCUS_FINISHED] = settings.focus.finished
    prefs.putOrRemove(KEY_ACCOUNT, settings.account?.connectionId)
    prefs.putOrRemove(KEY_ACCOUNT_REVISION, settings.account?.revision)
}

private fun <T : Any> MutablePreferences.putOrRemove(key: Preferences.Key<T>, value: T?) {
    if (value == null) remove(key) else this[key] = value
}

private inline fun <reified T : Enum<T>> choice(name: String?, default: T): T =
    enumValues<T>().firstOrNull { it.name == name } ?: default

private fun decodePlacement(raw: String?): Map<RoomObject, RoomPlacement> {
    val stored = raw.orEmpty().split(',').mapNotNull { entry ->
        val parts = entry.split(':')
        if (parts.size != 3) return@mapNotNull null
        val target = RoomObject.entries.firstOrNull { it.name == parts[0] } ?: return@mapNotNull null
        val row = RoomRow.entries.firstOrNull { it.name == parts[1] } ?: return@mapNotNull null
        val side = RoomSide.entries.firstOrNull { it.name == parts[2] } ?: return@mapNotNull null
        target to RoomPlacement(row, side)
    }
    return RoomDesign.DefaultPlacement + stored
}

private fun decodeWindows(raw: String?): List<RoomFocusWindow> = raw.orEmpty().split(',').mapNotNull { entry ->
    val start = entry.substringBefore('-').toLongOrNull() ?: return@mapNotNull null
    val end = entry.substringAfter('-', "").toLongOrNull() ?: return@mapNotNull null
    RoomFocusWindow(start, end).takeIf { start > 0L && end > start }
}

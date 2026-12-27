package com.enve.app.data.reader

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import com.enve.core.data.local.ProfileStorageLocations
import com.enve.core.di.ApplicationScope
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.abs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.serialization.SerializationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json

private const val PLACES_KEY = "places"
private const val MAX_BOOKS = 200

@Serializable
data class ReaderPlace(
    val locatorJson: String,
    val progression: Double,
    val label: String,
    val savedAt: Long,
)

object RecentPlaces {
    const val LIMIT = 8
    const val MIN_JUMP = 0.01
    const val SAME_PLACE = 0.003

    fun remember(places: List<ReaderPlace>, leaving: ReaderPlace, destination: Double?): List<ReaderPlace>? {
        if (destination != null && abs(destination - leaving.progression) < MIN_JUMP) return null
        val kept = places.filterNot {
            abs(it.progression - leaving.progression) < SAME_PLACE ||
                (destination != null && abs(it.progression - destination) < SAME_PLACE)
        }
        return (listOf(leaving) + kept).take(LIMIT)
    }

    fun sanitized(places: List<ReaderPlace>): List<ReaderPlace> =
        places.filter { it.locatorJson.isNotBlank() && it.progression in 0.0..1.0 && it.savedAt > 0 }.take(LIMIT)
}

@Singleton
class ReaderPlacesStore @Inject constructor(
    locations: ProfileStorageLocations,
    @ApplicationScope scope: CoroutineScope,
) {
    private val store = PreferenceDataStoreFactory.create(scope = scope) {
        File(locations.filesDirectory, "datastore/reader-places.preferences_pb")
    }
    private val key = stringPreferencesKey(PLACES_KEY)
    private val json = Json { ignoreUnknownKeys = true }
    private val serializer = MapSerializer(String.serializer(), ListSerializer(ReaderPlace.serializer()))

    suspend fun originalMarkRevision(bookKey: String, revision: String, readOnly: Boolean): String? {
        val revisionKey = stringPreferencesKey("markRevision:$bookKey")
        val saved = store.data.first()[revisionKey]
        if (saved != null || readOnly) return saved
        return store.edit { prefs ->
            if (prefs[revisionKey] == null) prefs[revisionKey] = revision
        }[revisionKey]
    }

    suspend fun places(bookKey: String): List<ReaderPlace> =
        RecentPlaces.sanitized(decode(store.data.first()[key])[bookKey].orEmpty())

    suspend fun save(bookKey: String, places: List<ReaderPlace>) {
        store.edit { prefs ->
            val all = decode(prefs[key]) + (bookKey to places)
            val kept = all.entries
                .sortedByDescending { (_, list) -> list.maxOfOrNull { it.savedAt } ?: 0L }
                .take(MAX_BOOKS)
                .filter { it.value.isNotEmpty() }
                .associate { it.key to it.value }
            prefs[key] = json.encodeToString(serializer, kept)
        }
    }

    private fun decode(value: String?): Map<String, List<ReaderPlace>> {
        if (value == null) return emptyMap()
        return try {
            json.decodeFromString(serializer, value)
        } catch (_: SerializationException) {
            emptyMap()
        } catch (_: IllegalArgumentException) {
            emptyMap()
        }
    }
}

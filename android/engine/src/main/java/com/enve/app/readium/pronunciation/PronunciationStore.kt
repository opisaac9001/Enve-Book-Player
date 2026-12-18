package com.enve.app.readium.pronunciation

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import com.enve.app.readium.ReadBackTuning
import com.enve.core.data.local.ProfileStorageLocations
import com.enve.core.di.ApplicationScope
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json

private const val DICTIONARY_KEY = "dictionary"
private const val READ_BACK_KEY = "read_back"

@Singleton
class PronunciationStore @Inject constructor(
    locations: ProfileStorageLocations,
    @ApplicationScope scope: CoroutineScope,
) {
    private val store = PreferenceDataStoreFactory.create(scope = scope) {
        File(locations.filesDirectory, "datastore/reader-pronunciations.preferences_pb")
    }
    private val key = stringPreferencesKey(DICTIONARY_KEY)
    private val readBackKey = stringPreferencesKey(READ_BACK_KEY)
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    val dictionary: Flow<PronunciationDictionary> = store.data.map { prefs -> decode(prefs[key]) }

    suspend fun edit(transform: (PronunciationDictionary) -> PronunciationDictionary): PronunciationDictionary {
        lateinit var saved: PronunciationDictionary
        store.edit { prefs ->
            saved = transform(decode(prefs[key]))
            prefs[key] = json.encodeToString(PronunciationDictionary.serializer(), saved)
        }
        return saved
    }

    val readBack: Flow<ReadBackTuning> = store.data.map { prefs -> decodeReadBack(prefs[readBackKey]) }

    suspend fun editReadBack(transform: (ReadBackTuning) -> ReadBackTuning): ReadBackTuning {
        lateinit var saved: ReadBackTuning
        store.edit { prefs ->
            saved = transform(decodeReadBack(prefs[readBackKey])).sanitized()
            prefs[readBackKey] = json.encodeToString(ReadBackTuning.serializer(), saved)
        }
        return saved
    }

    private fun decodeReadBack(value: String?): ReadBackTuning {
        if (value == null) return ReadBackTuning()
        return try {
            json.decodeFromString(ReadBackTuning.serializer(), value).sanitized()
        } catch (_: SerializationException) {
            ReadBackTuning()
        } catch (_: IllegalArgumentException) {
            ReadBackTuning()
        }
    }

    private fun decode(value: String?): PronunciationDictionary {
        if (value == null) return PronunciationDictionary()
        return try {
            json.decodeFromString(PronunciationDictionary.serializer(), value).sanitized()
        } catch (_: SerializationException) {
            PronunciationDictionary()
        } catch (_: IllegalArgumentException) {
            PronunciationDictionary()
        }
    }
}

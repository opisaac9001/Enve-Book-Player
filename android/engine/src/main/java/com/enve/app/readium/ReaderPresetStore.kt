package com.enve.app.readium

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import com.enve.app.readium.pronunciation.PronunciationEdit
import com.enve.app.readium.pronunciation.SpokenText
import com.enve.core.data.local.ProfileStorageLocations
import com.enve.core.di.ApplicationScope
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.serialization.SerializationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

private const val PRESETS_KEY = "presets"
private const val MAX_PRESETS = 50

@Serializable
data class ReaderPresetSpeech(
    val voice: String? = null,
    val narratorPack: String? = null,
    val narratorVoice: String? = null,
    val skipAuthorNotes: Boolean = false,
)

@Serializable
data class ReaderPresets(
    val skipAuthorNotes: Boolean = false,
    val speech: Map<String, ReaderPresetSpeech> = emptyMap(),
) {
    fun saving(profileId: String, speech: ReaderPresetSpeech): ReaderPresets =
        copy(speech = (this.speech - profileId + (profileId to speech)).entries.toList().takeLast(MAX_PRESETS).associate { it.key to it.value })

    fun deleting(profileId: String): ReaderPresets = copy(speech = speech - profileId)
}

object ReaderPresetAuthorNotes {
    private val marker = Regex(
        "^[\\s\\p{Ps}\\p{Pi}*_—–-]*(?:a/n|t/n|an:|tl ?note|(?:author|translator)['’]?s? ?notes?)(?:\\W|$)",
        RegexOption.IGNORE_CASE,
    )

    fun isAuthorNote(paragraph: String): Boolean = marker.containsMatchIn(paragraph)

    fun silenced(paragraph: String): SpokenText =
        SpokenText(paragraph, listOf(PronunciationEdit(0, paragraph.length, "")))
}

@Singleton
class ReaderPresetStore @Inject constructor(
    locations: ProfileStorageLocations,
    @ApplicationScope scope: CoroutineScope,
) {
    private val store = PreferenceDataStoreFactory.create(scope = scope) {
        File(locations.filesDirectory, "datastore/reader-presets.preferences_pb")
    }
    private val key = stringPreferencesKey(PRESETS_KEY)
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    val presets: Flow<ReaderPresets> = store.data.map { prefs -> decode(prefs[key]) }

    suspend fun edit(transform: (ReaderPresets) -> ReaderPresets) {
        store.edit { prefs ->
            prefs[key] = json.encodeToString(ReaderPresets.serializer(), transform(decode(prefs[key])))
        }
    }

    private fun decode(value: String?): ReaderPresets {
        if (value == null) return ReaderPresets()
        return try {
            json.decodeFromString(ReaderPresets.serializer(), value)
        } catch (_: SerializationException) {
            ReaderPresets()
        } catch (_: IllegalArgumentException) {
            ReaderPresets()
        }
    }
}

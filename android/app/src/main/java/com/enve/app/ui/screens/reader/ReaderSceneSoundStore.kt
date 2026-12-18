package com.enve.app.ui.screens.reader

import android.content.ContentResolver
import android.net.Uri
import android.provider.OpenableColumns
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import com.enve.core.data.local.ProfileStorageLocations
import com.enve.core.di.ApplicationScope
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import java.io.File
import java.io.IOException
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

private const val SETTINGS_KEY = "scene_sound"
private const val SOUNDS_DIRECTORY = "reader-sounds"

class ReaderSoundImportException(message: String) : IOException(message)

@Singleton
class ReaderSceneSoundStore @Inject constructor(
    locations: ProfileStorageLocations,
    @ApplicationScope scope: CoroutineScope,
) {
    private val store = PreferenceDataStoreFactory.create(scope = scope) {
        File(locations.filesDirectory, "datastore/reader-scene-sound.preferences_pb")
    }
    private val key = stringPreferencesKey(SETTINGS_KEY)
    private val soundsDirectory = File(locations.filesDirectory, SOUNDS_DIRECTORY)
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    val settings: Flow<ReaderSceneSoundSettings> = store.data
        .catch { error -> if (error is IOException) emit(emptyPreferences()) else throw error }
        .map { prefs -> decode(prefs[key]) }

    suspend fun edit(transform: (ReaderSceneSoundSettings) -> ReaderSceneSoundSettings) {
        store.edit { prefs ->
            prefs[key] = json.encodeToString(ReaderSceneSoundSettings.serializer(), transform(decode(prefs[key])))
        }
    }

    suspend fun importSound(resolver: ContentResolver, uri: Uri): ReaderSoundFile = withContext(Dispatchers.IO) {
        val (displayName, size) = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)
            ?.use { cursor ->
                if (!cursor.moveToFirst()) return@use null to null
                val name = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME).takeIf { it >= 0 && !cursor.isNull(it) }?.let(cursor::getString)
                val bytes = cursor.getColumnIndex(OpenableColumns.SIZE).takeIf { it >= 0 && !cursor.isNull(it) }?.let(cursor::getLong)
                name to bytes
            } ?: (null to null)
        val count = decode(store.data.first()[key]).files.size
        readerSoundImportProblem(count, size)?.let { throw ReaderSoundImportException(it) }
        soundsDirectory.mkdirs()
        val id = UUID.randomUUID().toString()
        val target = File(soundsDirectory, id)
        try {
            val input = resolver.openInputStream(uri) ?: throw IOException("No content")
            input.use { source ->
                target.outputStream().use { sink ->
                    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                    var copied = 0L
                    while (true) {
                        val read = source.read(buffer)
                        if (read < 0) break
                        copied += read
                        readerSoundImportProblem(0, copied)?.let { throw ReaderSoundImportException(it) }
                        sink.write(buffer, 0, read)
                    }
                    if (copied == 0L) throw ReaderSoundImportException("That file is empty.")
                }
            }
            val file = ReaderSoundFile(id, readerSoundFileName(displayName), target.absolutePath)
            edit { settings ->
                readerSoundImportProblem(settings.files.size, null)?.let { throw ReaderSoundImportException(it) }
                settings.copy(files = settings.files + file)
            }
            file
        } catch (error: Throwable) {
            target.delete()
            throw error
        }
    }

    suspend fun deleteSound(file: ReaderSoundFile) {
        withContext(Dispatchers.IO) { File(soundsDirectory, File(file.path).name).delete() }
    }

    private fun decode(value: String?): ReaderSceneSoundSettings {
        if (value == null) return ReaderSceneSoundSettings()
        return try {
            json.decodeFromString(ReaderSceneSoundSettings.serializer(), value)
        } catch (_: SerializationException) {
            ReaderSceneSoundSettings()
        } catch (_: IllegalArgumentException) {
            ReaderSceneSoundSettings()
        }
    }
}

@EntryPoint
@InstallIn(SingletonComponent::class)
interface ReaderSceneSoundEntryPoint {
    fun readerSceneSoundStore(): ReaderSceneSoundStore
}

package com.enve.app.data.reader

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import com.enve.core.data.local.ProfileStorageLocations
import com.enve.core.di.ApplicationScope
import java.io.File
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.Json
import kotlin.math.max
import kotlin.math.roundToInt

private const val SETTINGS_KEY = "settings"
private const val THEMES_KEY = "themes"
private const val PROFILES_KEY = "profiles"
private const val MAX_PIXEL_DIMENSION = 1600
private const val JPEG_QUALITY = 72

@Singleton
class ReaderStudioStore @Inject constructor(
    private val locations: ProfileStorageLocations,
    @ApplicationScope scope: CoroutineScope,
) {
    private val store = PreferenceDataStoreFactory.create(scope = scope) {
        File(locations.filesDirectory, "datastore/reader-studio.preferences_pb")
    }
    private val settingsKey = stringPreferencesKey(SETTINGS_KEY)
    private val themesKey = stringPreferencesKey(THEMES_KEY)
    private val profilesKey = stringPreferencesKey(PROFILES_KEY)
    private val json = Json {
        ignoreUnknownKeys = true
        coerceInputValues = true
    }
    private val themeListSerializer = ListSerializer(ReaderStudioTheme.serializer())
    private val profileListSerializer = ListSerializer(ReaderStudioProfile.serializer())
    private val backgroundDirectory: File get() = File(locations.filesDirectory, "reader-studio")

    val themes: Flow<List<ReaderStudioTheme>> = store.data.map { prefs ->
        prefs[themesKey]?.let { decodeOrNull<List<ReaderStudioTheme>>(it) }.orEmpty()
    }

    val profiles: Flow<List<ReaderStudioProfile>> = store.data.map { prefs ->
        prefs[profilesKey]?.let { decodeOrNull<List<ReaderStudioProfile>>(it) }.orEmpty()
    }

    suspend fun settings(): ReaderStudioSettings =
        store.data.first()[settingsKey]
            ?.let { decodeOrNull<ReaderStudioSettings>(it) }
            ?.sanitized()
            ?: ReaderStudioSettings()

    suspend fun saveSettings(settings: ReaderStudioSettings) {
        store.edit { it[settingsKey] = json.encodeToString(ReaderStudioSettings.serializer(), settings) }
    }

    suspend fun upsertTheme(theme: ReaderStudioTheme) {
        editThemes { themes ->
            val index = themes.indexOfFirst { it.id == theme.id }
            if (index >= 0) themes.toMutableList().apply { set(index, theme) } else themes + theme
        }
    }

    suspend fun deleteTheme(id: String) {
        editThemes { themes -> themes.filterNot { it.id == id } }
    }

    suspend fun saveProfile(name: String, preferences: ReaderPreferences) {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) return
        editProfiles { profiles ->
            val index = profiles.indexOfFirst { it.name == trimmed }
            if (index >= 0) {
                profiles.toMutableList().apply { set(index, profiles[index].copy(preferences = preferences)) }
            } else {
                profiles + ReaderStudioProfile(name = trimmed, preferences = preferences)
            }
        }
    }

    suspend fun deleteProfile(id: String) {
        editProfiles { profiles -> profiles.filterNot { it.id == id } }
    }

    fun backgroundFile(background: ReaderStudioBackground): File =
        File(backgroundDirectory, File(background.fileName).name)

    suspend fun importBackground(
        open: () -> java.io.InputStream?,
        previous: ReaderStudioBackground?,
    ): ReaderStudioBackground? = withContext(Dispatchers.IO) {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        open()?.use { BitmapFactory.decodeStream(it, null, bounds) } ?: return@withContext null
        val longest = max(bounds.outWidth, bounds.outHeight)
        if (longest <= 0) return@withContext null
        var sample = 1
        while (longest / (sample * 2) >= MAX_PIXEL_DIMENSION) sample *= 2
        val decoded = open()?.use {
            BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample })
        } ?: return@withContext null
        val scale = MAX_PIXEL_DIMENSION.toFloat() / max(decoded.width, decoded.height)
        val bitmap = if (scale < 1f) {
            Bitmap.createScaledBitmap(
                decoded,
                (decoded.width * scale).roundToInt().coerceAtLeast(1),
                (decoded.height * scale).roundToInt().coerceAtLeast(1),
                true,
            ).also { if (it !== decoded) decoded.recycle() }
        } else {
            decoded
        }
        backgroundDirectory.mkdirs()
        val fileName = "${UUID.randomUUID()}.jpg"
        val target = File(backgroundDirectory, fileName)
        val partial = File(backgroundDirectory, "$fileName.partial")
        try {
            partial.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, it) }
        } finally {
            bitmap.recycle()
        }
        if (!partial.renameTo(target)) {
            partial.delete()
            return@withContext null
        }
        ReaderStudioBackground(
            fileName = fileName,
            sizing = previous?.sizing ?: ReaderBackgroundSizing.FILL,
            opacity = previous?.opacity ?: ReaderStudioBackground.DEFAULT_OPACITY,
        )
    }

    suspend fun removeBackgroundIfUnused(background: ReaderStudioBackground, current: ReaderStudioSettings) {
        if (current.background?.fileName == background.fileName) return
        if (profiles.first().any { it.preferences.studio.background?.fileName == background.fileName }) return
        withContext(Dispatchers.IO) { backgroundFile(background).delete() }
    }

    private suspend fun editThemes(transform: (List<ReaderStudioTheme>) -> List<ReaderStudioTheme>) {
        store.edit { prefs ->
            val current = prefs[themesKey]?.let { decodeOrNull<List<ReaderStudioTheme>>(it) }.orEmpty()
            prefs[themesKey] = json.encodeToString(themeListSerializer, transform(current))
        }
    }

    private suspend fun editProfiles(transform: (List<ReaderStudioProfile>) -> List<ReaderStudioProfile>) {
        store.edit { prefs ->
            val current = prefs[profilesKey]?.let { decodeOrNull<List<ReaderStudioProfile>>(it) }.orEmpty()
            prefs[profilesKey] = json.encodeToString(profileListSerializer, transform(current))
        }
    }

    private inline fun <reified T> decodeOrNull(value: String): T? =
        try {
            json.decodeFromString<T>(value)
        } catch (_: SerializationException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        }
}

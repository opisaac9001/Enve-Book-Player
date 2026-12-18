package com.enve.app.data.hardcover

import com.enve.core.data.local.ProfileStorageLocations
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.Json
import java.io.File
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

private const val DIRECTORY = "hardcover_insights"

@Singleton
class HardcoverInsightsStore internal constructor(private val directory: File) {
    @Inject
    constructor(locations: ProfileStorageLocations) : this(File(locations.filesDirectory, DIRECTORY))

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = false }
    private val mutex = Mutex()

    suspend fun settings(accountKey: String): HardcoverInsightsSettings =
        read(File(directory, "settings_$accountKey.json"), HardcoverInsightsSettings.serializer()) ?: HardcoverInsightsSettings()

    suspend fun saveSettings(accountKey: String, settings: HardcoverInsightsSettings) =
        write(File(directory, "settings_$accountKey.json"), HardcoverInsightsSettings.serializer(), settings)

    suspend fun snapshot(accountKey: String): HardcoverInsightsSnapshot =
        read(accountFile(accountKey), HardcoverInsightsSnapshot.serializer()) ?: HardcoverInsightsSnapshot()

    suspend fun saveSnapshot(accountKey: String, snapshot: HardcoverInsightsSnapshot) =
        write(accountFile(accountKey), HardcoverInsightsSnapshot.serializer(), snapshot)

    private fun accountFile(accountKey: String) = File(directory, "account_$accountKey.json")

    private suspend fun <T> read(file: File, serializer: KSerializer<T>): T? = mutex.withLock {
        withContext(Dispatchers.IO) {
            if (!file.exists()) return@withContext null
            try {
                json.decodeFromString(serializer, file.readText())
            } catch (failure: IllegalArgumentException) {
                throw IOException("Couldn’t open saved Hardcover data. The existing file has been kept.", failure)
            }
        }
    }

    private suspend fun <T> write(file: File, serializer: KSerializer<T>, value: T) = mutex.withLock {
        withContext(Dispatchers.IO) {
            directory.mkdirs()
            val temp = File(directory, "${file.name}.tmp")
            temp.writeText(json.encodeToString(serializer, value))
            if (!temp.renameTo(file)) {
                temp.copyTo(file, overwrite = true)
                temp.delete()
            }
        }
    }
}

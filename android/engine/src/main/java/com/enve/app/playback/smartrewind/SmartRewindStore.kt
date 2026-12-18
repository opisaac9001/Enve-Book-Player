package com.enve.app.playback.smartrewind

import com.enve.app.playback.ProfileJsonFile
import com.enve.core.data.local.ProfileStorageLocations
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

private const val SMART_REWIND_FILE = "playback/smart-rewind.json"

@Singleton
class SmartRewindStore @Inject constructor(locations: ProfileStorageLocations) {
    private val file = ProfileJsonFile(
        File(locations.filesDirectory, SMART_REWIND_FILE),
        SmartRewindSettings.serializer(),
    ) { SmartRewindSettings() }
    private val mutex = Mutex()
    private val _settings = MutableStateFlow(SmartRewindSettings())
    val settings: StateFlow<SmartRewindSettings> = _settings.asStateFlow()

    private var loaded = false

    suspend fun load() = mutex.withLock { ensureLoaded() }

    suspend fun update(transform: (SmartRewindSettings) -> SmartRewindSettings) = mutex.withLock {
        ensureLoaded()
        val updated = transform(_settings.value).sanitized()
        if (updated == _settings.value) return@withLock
        file.write(updated)
        _settings.value = updated
    }

    private suspend fun ensureLoaded() {
        if (loaded) return
        _settings.value = file.read().sanitized()
        loaded = true
    }
}

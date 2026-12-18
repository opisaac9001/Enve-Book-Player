package com.enve.app.webimport

import com.enve.core.data.local.ProfileStorageLocations
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

internal class StoryArchiveLookup private constructor(directory: File) {
    private val sync = StorySyncStore(File(directory, "sync-review.json"))
    private val identities = StoryIdentityStore(File(directory, "books.json"))
    private val _archived = MutableStateFlow<Set<String>>(emptySet())
    val archived: StateFlow<Set<String>> = _archived.asStateFlow()

    suspend fun refresh(): Set<String> {
        try {
            publish(sync.read())
        } catch (_: IOException) {
        }
        return _archived.value
    }

    internal suspend fun publish(state: StorySyncState) {
        _archived.value = state.archivedBookIds(identities.all())
    }

    companion object {
        private val lookups = ConcurrentHashMap<String, StoryArchiveLookup>()

        fun of(locations: ProfileStorageLocations): StoryArchiveLookup = at(File(locations.filesDirectory, "story-transfer"))

        fun at(directory: File): StoryArchiveLookup =
            lookups.getOrPut(directory.absoluteFile.path) { StoryArchiveLookup(directory.absoluteFile) }
    }
}

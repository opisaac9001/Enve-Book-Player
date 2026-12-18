package com.enve.app.webimport

import com.enve.app.cloud.completedFileImporter
import com.enve.app.data.fileimport.WebStoryFollowStore
import com.enve.app.profiles.ActiveProfileRuntime
import com.enve.app.profiles.ProfileRuntimeComponent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

internal object WebStoryProfileUpdates {
    private val MIN_FOREGROUND_INTERVAL_MS = TimeUnit.MINUTES.toMillis(15)
    private val lastForegroundCheck = ConcurrentHashMap<String, Long>()

    fun service(component: ProfileRuntimeComponent, retired: () -> Boolean = { false }): WebStoryUpdateService {
        val locations = component.storageLocations()
        val storage = component.comicStorage()
        val importer = component.completedFileImporter()
        return WebStoryUpdateService(
            store = WebStoryFollowStore.of(locations),
            bookFile = { id -> withContext(Dispatchers.IO) { storage.getDownloadedFile(id) } },
            replaceBook = { id, file -> importer.replaceEbook(id, file) },
            workDir = File(locations.cacheDirectory, "web-story-updates"),
            retired = retired,
            findCopies = storage::savedStories,
            readerMarks = importer::readerMarks,
            reviseBook = { id, file, moves -> importer.replaceEbook(id, file, moves) },
            backupDir = File(locations.filesDirectory, "web-story-backups"),
            history = WebStoryHistory(File(locations.filesDirectory, "web-story-history")),
            previewDir = File(locations.cacheDirectory, "web-story-previews"),
            background = WebStoryBackground(component.resources().context, locations),
            archive = StoryArchiveLookup.of(locations),
        )
    }

    fun onForeground(runtime: ActiveProfileRuntime, now: Long = System.currentTimeMillis()) {
        val component = runtime.component
        val key = component.storageLocations().filesDirectory.absolutePath
        val previous = lastForegroundCheck[key]
        if (previous != null && now - previous < MIN_FOREGROUND_INTERVAL_MS) return
        lastForegroundCheck[key] = now
        val scope = component.resources().scope
        scope.launch {
            try {
                service(component).checkDue()
            } catch (e: CancellationException) {
                throw e
            } catch (_: IOException) {
            } catch (_: IllegalStateException) {
            }
        }
    }
}

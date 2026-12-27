package com.enve.app.webimport

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import java.io.File
import java.util.UUID
import java.util.concurrent.TimeUnit

internal class WebStoryImportViewModel(
    application: Application,
    updates: WebStoryUpdateService,
    queueFile: File,
) : AndroidViewModel(application) {

    private val root = File(application.cacheDir, WORK_DIRECTORY)
    private val workDir = File(root, UUID.randomUUID().toString())
    private val session = WebStoryImportSession(
        scope = viewModelScope,
        importer = WebStoryImporter(),
        workDir = workDir,
        onFollow = updates::follow,
        pageRoot = WebStoryPageCache.profileDirectory(root, queueFile),
    )
    private val queue = WebStoryQueueSession(
        scope = viewModelScope,
        importer = WebStoryImporter(),
        store = WebStoryQueueStore(queueFile),
        workDir = File(root, "$QUEUE_DIRECTORY-${UUID.randomUUID()}"),
        savedKeys = { updates.follows.value.mapNotNullTo(HashSet()) { WebStoryQueue.key(it.sourceUrl) } },
    )

    val state: StateFlow<WebStoryImportUiState> = session.state
    val queueState: StateFlow<WebStoryQueueState> = queue.state

    init {
        viewModelScope.launch(Dispatchers.IO) {
            WebStoryPageCache.prune(WebStoryPageCache.profileDirectory(root, queueFile))
            val cutoff = System.currentTimeMillis() - TimeUnit.HOURS.toMillis(STALE_HOURS)
            root.listFiles()?.filter { it.lastModified() < cutoff }?.forEach { it.deleteRecursively() }
        }
    }

    fun preview(input: String) = session.preview(input)

    fun previewCaptured(url: String, html: String) = session.previewCaptured(url, html)

    fun import(scope: WebStoryScope, follow: Boolean, range: IntRange?, onImport: suspend (File) -> String, saveImages: Boolean = false) =
        session.import(scope, follow, range, saveImages, onImport)

    fun cancel() = session.cancel()

    fun startOver() = session.startOver()

    fun enqueue(text: String) = queue.add(text)

    fun startQueue(onImport: suspend (File) -> String, saveImages: Boolean = false) = queue.start(saveImages, onImport)

    fun pauseQueue() = queue.pause()

    fun retryQueue(onImport: suspend (File) -> String, saveImages: Boolean = false) = queue.retryFailed(saveImages, onImport)

    fun removeQueued(url: String) = queue.remove(url)

    fun clearFinishedQueue() = queue.clearFinished()

    override fun onCleared() {
        queue.pause()
        session.close()
    }

    companion object {
        private const val WORK_DIRECTORY = "web-story-import"
        private const val QUEUE_DIRECTORY = "queue"
        private const val STALE_HOURS = 6L

        fun factory(application: Application, updates: WebStoryUpdateService, queueFile: File): ViewModelProvider.Factory = viewModelFactory {
            initializer { WebStoryImportViewModel(application, updates, queueFile) }
        }
    }
}

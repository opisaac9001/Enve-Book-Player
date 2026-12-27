package com.enve.app.webimport

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID

@Serializable
data class WebStoryQueueItem(
    val url: String,
    val status: Status = Status.PENDING,
    val title: String? = null,
    val error: String? = null,
) {
    enum class Status { PENDING, FAILED, DONE }
}

data class WebStoryQueueState(
    val items: List<WebStoryQueueItem> = emptyList(),
    val running: Boolean = false,
    val current: String? = null,
    val progress: WebStoryImportProgress? = null,
    val message: String? = null,
) {
    val pending: Int get() = items.count { it.status == WebStoryQueueItem.Status.PENDING }
    val failed: Int get() = items.count { it.status == WebStoryQueueItem.Status.FAILED }
    val done: Int get() = items.count { it.status == WebStoryQueueItem.Status.DONE }
}

internal object WebStoryQueue {
    const val MAX_ITEMS = 200
    private val separators = Regex("\\s+")

    data class Added(val items: List<WebStoryQueueItem>, val added: Int, val duplicates: Int, val invalid: Int, val overflow: Int)

    fun key(url: HttpUrl): String {
        WebStoryUrls.royalRoadFictionId(url)?.let { return "royalroad:$it" }
        val port = if (url.port == HttpUrl.defaultPort(url.scheme)) "" else ":${url.port}"
        val query = url.encodedQuery?.let { "?$it" }.orEmpty()
        return "${url.scheme}://${url.host.removePrefix("www.")}$port${url.encodedPath.trimEnd('/')}$query"
    }

    fun key(raw: String): String? = try {
        key(WebStoryUrls.parseInput(raw))
    } catch (_: WebStoryImportException) {
        null
    }

    fun add(items: List<WebStoryQueueItem>, text: String, saved: Set<String>): Added {
        val known = HashSet(saved).apply { items.mapNotNullTo(this) { key(it.url) } }
        val next = items.toMutableList()
        var added = 0
        var duplicates = 0
        var invalid = 0
        var overflow = 0
        for (token in text.split(separators)) {
            if (token.isBlank()) continue
            val url = try {
                WebStoryUrls.parseInput(token)
            } catch (_: WebStoryImportException) {
                invalid++
                continue
            }
            when {
                !known.add(key(url)) -> duplicates++
                next.size >= MAX_ITEMS -> overflow++
                else -> {
                    next += WebStoryQueueItem(url.toString())
                    added++
                }
            }
        }
        return Added(next, added, duplicates, invalid, overflow)
    }

    fun summary(added: Added): String = buildList {
        add(if (added.added == 1) "Added 1 link" else "Added ${added.added} links")
        if (added.duplicates > 0) add("${added.duplicates} already queued or saved")
        if (added.invalid > 0) add("${added.invalid} not a web address")
        if (added.overflow > 0) add("${added.overflow} over the $MAX_ITEMS-link limit")
    }.joinToString(" · ")

    fun next(items: List<WebStoryQueueItem>): WebStoryQueueItem? = items.firstOrNull { it.status == WebStoryQueueItem.Status.PENDING }

    fun retryFailed(items: List<WebStoryQueueItem>): List<WebStoryQueueItem> = items.map {
        if (it.status == WebStoryQueueItem.Status.FAILED) it.copy(status = WebStoryQueueItem.Status.PENDING, error = null) else it
    }

    fun replace(items: List<WebStoryQueueItem>, item: WebStoryQueueItem): List<WebStoryQueueItem> =
        items.map { if (it.url == item.url) item else it }
}

internal class WebStoryQueueStore(private val file: File) {
    fun cacheRoot(workDir: File) = WebStoryPageCache.profileDirectory(workDir.parentFile ?: workDir, file)

    private val json = Json { ignoreUnknownKeys = true }
    private val serializer = ListSerializer(WebStoryQueueItem.serializer())

    suspend fun load(): List<WebStoryQueueItem> = withContext(Dispatchers.IO) {
        if (!file.isFile) return@withContext emptyList()
        try {
            json.decodeFromString(serializer, file.readText())
        } catch (_: SerializationException) {
            emptyList()
        } catch (_: IllegalArgumentException) {
            emptyList()
        }
    }

    suspend fun save(items: List<WebStoryQueueItem>) = withContext(Dispatchers.IO) {
        val parent = checkNotNull(file.absoluteFile.parentFile)
        check(parent.isDirectory || parent.mkdirs()) { SAVE_FAILED }
        val staging = File(parent, "${file.name}.tmp")
        FileOutputStream(staging).use { output ->
            output.write(json.encodeToString(serializer, items).toByteArray())
            output.fd.sync()
        }
        Files.move(staging.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
    }

    private companion object {
        const val SAVE_FAILED = "Enve couldn't save the import queue. Check the available storage and try again."
    }
}

internal class WebStoryQueueSession(
    private val scope: CoroutineScope,
    private val importer: WebStoryImporter,
    private val store: WebStoryQueueStore,
    private val workDir: File,
    private val savedKeys: () -> Set<String> = { emptySet() },
    private val itemSpacingMs: Long = 1_000,
) {
    private val _state = MutableStateFlow(WebStoryQueueState())
    val state: StateFlow<WebStoryQueueState> = _state.asStateFlow()

    private val pageRoot = store.cacheRoot(workDir)
    private val edits = Mutex()
    private var loaded = false
    private var halt = false
    private var job: Job? = null

    init {
        scope.launch { edit { it } }
    }

    fun add(text: String) {
        scope.launch {
            var summary = ""
            edit { items ->
                val result = WebStoryQueue.add(items, text, savedKeys())
                summary = WebStoryQueue.summary(result)
                result.items
            }
            _state.update { it.copy(message = summary) }
        }
    }

    fun start(saveImages: Boolean = false, onImport: suspend (File) -> String) {
        if (job?.isActive == true) return
        val previous = job
        _state.update { it.copy(running = true, message = null) }
        job = scope.launch {
            previous?.join()
            _state.update { it.copy(running = true) }
            try {
                var first = true
                while (true) {
                    val item = edit { it }.let(WebStoryQueue::next) ?: break
                    if (!first) delay(itemSpacingMs)
                    first = false
                    _state.update { it.copy(current = item.url, progress = null) }
                    val outcome = importOne(item, saveImages, onImport)
                    edit { WebStoryQueue.replace(it, outcome) }
                    if (halt) {
                        halt = false
                        _state.update { it.copy(message = "Paused: ${outcome.error}") }
                        break
                    }
                }
            } finally {
                _state.update { it.copy(running = false, current = null, progress = null) }
            }
        }
    }

    fun pause() {
        job?.cancel()
    }

    fun retryFailed(saveImages: Boolean = false, onImport: suspend (File) -> String) {
        scope.launch {
            edit(WebStoryQueue::retryFailed)
            start(saveImages, onImport)
        }
    }

    fun remove(url: String) {
        if (_state.value.current == url) return
        scope.launch {
            edit { items -> items.filterNot { it.url == url } }
            WebStoryPageCache(pageRoot, "queue:$url").clear()
        }
    }

    fun clearFinished() {
        scope.launch { edit { items -> items.filterNot { it.status == WebStoryQueueItem.Status.DONE } } }
    }

    private suspend fun importOne(item: WebStoryQueueItem, saveImages: Boolean, onImport: suspend (File) -> String): WebStoryQueueItem {
        val dir = File(workDir, UUID.randomUUID().toString())
        val pages = WebStoryPageCache(pageRoot, "queue:${item.url}")
        val run = WebImportRun(pages) { seconds ->
            _state.update { state ->
                state.copy(message = seconds?.let { "The site asked Enve to wait. Retrying in $it seconds." })
            }
        }
        return try {
            val result = withContext(run) {
                val progress: (WebStoryImportProgress) -> Unit = { value -> _state.update { it.copy(progress = value) } }
                val preview = importer.preview(item.url, dir, progress)
                importer.import(preview, WebStoryScope.WHOLE_STORY, dir, saveImages = saveImages, onProgress = progress)
            }
            withContext(NonCancellable) {
                try {
                    onImport(result.file)
                    pages.clear()
                    item.copy(status = WebStoryQueueItem.Status.DONE, title = result.title, error = null).also { done ->
                        edit { WebStoryQueue.replace(it, done) }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    item.copy(status = WebStoryQueueItem.Status.FAILED, title = result.title, error = COMMIT_FAILED)
                } finally {
                    result.file.delete()
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: WebStoryImportException) {
            halt = e.reason in pausingReasons
            if (!halt) pages.clear()
            item.copy(status = WebStoryQueueItem.Status.FAILED, error = e.displayMessage)
        } catch (_: IOException) {
            halt = true
            item.copy(status = WebStoryQueueItem.Status.FAILED, error = FILE_FAILED)
        } finally {
            withContext(NonCancellable + Dispatchers.IO) { dir.deleteRecursively() }
        }
    }

    private suspend fun edit(change: (List<WebStoryQueueItem>) -> List<WebStoryQueueItem>): List<WebStoryQueueItem> = edits.withLock {
        if (!loaded) {
            _state.update { it.copy(items = store.load()) }
            loaded = true
        }
        val before = _state.value.items
        val after = change(before)
        if (after != before) {
            try {
                store.save(after)
            } catch (_: IOException) {
                _state.update { it.copy(message = SAVE_FAILED) }
            } catch (_: IllegalStateException) {
                _state.update { it.copy(message = SAVE_FAILED) }
            }
            _state.update { it.copy(items = after) }
        }
        after
    }

    private companion object {
        const val FILE_FAILED = "Enve couldn’t save the temporary file. Check the available storage and try again."
        const val COMMIT_FAILED = "Enve couldn't add the book to the library. Try again."
        const val SAVE_FAILED = "Enve couldn't save the import queue. Check the available storage and try again."
        val pausingReasons = setOf(WebStoryImportException.Reason.NETWORK, WebStoryImportException.Reason.RATE_LIMITED)
    }
}

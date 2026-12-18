package com.enve.app.webimport

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.net.Uri
import android.provider.DocumentsContract
import androidx.core.content.edit
import com.enve.app.profiles.ProfileSwitchCoordinator
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.text.DateFormat
import java.util.Date
import java.util.UUID

internal const val STORY_FILE_LIMIT = 96L * 1024 * 1024
private const val STORY_TOTAL_LIMIT = 256L * 1024 * 1024
private const val KEPT_SNAPSHOTS = 2
private const val ATTEMPTS = 3
private const val RETRY_DELAY_MS = 2_000L
private const val KEY_FOLDER = "folder"
private const val KEY_PENDING = "pending"
private const val KEY_STATUS = "status"
private val SNAPSHOT_NAME = Regex("""enve-(stories|state)-([0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12})(?:-(\d+))?\.json""")

internal class StorySyncFolder(context: Context, profileId: String) {
    private val resolver: ContentResolver = context.contentResolver
    private val prefs = context.getSharedPreferences("story_folder_sync_$profileId", Context.MODE_PRIVATE)
    private val _folder = MutableStateFlow(prefs.getString(KEY_FOLDER, null)?.let(Uri::parse))

    val folder: StateFlow<Uri?> = _folder.asStateFlow()
    data class Status(val message: String, val pending: Boolean)

    val status = callbackFlow {
        fun refresh() {
            val status = prefs.getString(KEY_STATUS, null).orEmpty()
            trySend(Status(status, prefs.contains(KEY_PENDING)))
        }
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> refresh() }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        refresh()
        awaitClose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }

    fun enqueue() {
        if (prefs.contains(KEY_FOLDER)) prefs.edit { putString(KEY_PENDING, UUID.randomUUID().toString()) }
    }

    fun connect(tree: Uri) {
        resolver.takePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        _folder.value?.takeIf { it != tree }?.let(::release)
        prefs.edit {
            putString(KEY_FOLDER, tree.toString())
            remove(KEY_STATUS)
        }
        _folder.value = tree
        enqueue()
    }

    fun disconnect() {
        _folder.value?.let(::release)
        prefs.edit {
            remove(KEY_FOLDER)
            remove(KEY_PENDING)
            remove(KEY_STATUS)
        }
        _folder.value = null
    }

    suspend fun sync(transfer: StoryTransfer): String {
        val tree = checkNotNull(_folder.value) { "Choose a sync folder first." }
        if (!lock.tryLock()) throw IllegalStateException("A story sync is already running.")
        return try {
            enqueue()
            val job = prefs.getString(KEY_PENDING, null)
            var attempt = 1
            val message = withContext(Dispatchers.IO) {
                while (true) {
                    try {
                        val parent = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
                        val files = list(tree)
                        val device = transfer.device
                        val (archives, full) = readAll(files, device)
                        val result = transfer.sync(archives)
                        check(result.isNotEmpty()) { "Sync produced an empty library, so nothing was uploaded." }
                        val checkpoint = full?.let { StoryCheckpoint.make(result, it) }
                        val own = files.filter { it.device == device }
                        val stamp = maxOf(System.currentTimeMillis(), (own.maxOfOrNull { it.stamp } ?: 0L) + 1)
                        val prefix = if (checkpoint == null) "enve-stories" else "enve-state"
                        check(tree.toString() == prefs.getString(KEY_FOLDER, null))
                        publish(parent, "$prefix-$device-$stamp.json", checkpoint ?: result)
                        prune(own, checkpoint != null)
                        break
                    } catch (e: IOException) {
                        if (attempt >= ATTEMPTS) throw e
                        delay(RETRY_DELAY_MS shl (attempt - 1))
                        attempt++
                    }
                }
                val synced = "Synced ${DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date())}"
                transfer.review().summary?.let { "$synced. $it." } ?: synced
            }
            if (prefs.getString(KEY_PENDING, null) == job && transfer.review().deferred == 0) {
                prefs.edit { remove(KEY_PENDING) }
            }
            record(message)
            message
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val attempts = if (e is IOException) " after $ATTEMPTS attempts" else ""
            record("Sync failed$attempts: ${(e.message ?: "unknown error").trimEnd('.')}. Enve will retry when the folder is available.")
            throw e
        } finally {
            lock.unlock()
        }
    }

    suspend fun drain(transfer: StoryTransfer, initialDelay: Long = 0L) {
        var wait = 30_000L
        delay(initialDelay)
        while (kotlinx.coroutines.currentCoroutineContext().isActive && prefs.contains(KEY_PENDING)) {
            try {
                sync(transfer)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
            }
            if (!prefs.contains(KEY_PENDING)) break
            delay(wait)
            wait = minOf(wait * 2, 300_000L)
        }
    }

    private fun record(message: String) {
        prefs.edit { putString(KEY_STATUS, message) }
    }

    private fun release(tree: Uri) {
        runCatching {
            resolver.releasePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        }
    }

    private data class Snapshot(val uri: Uri, val device: String, val stamp: Long, val size: Long, val checkpoint: Boolean)

    private fun list(tree: Uri): List<Snapshot> {
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        val columns = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_SIZE,
        )
        return resolver.query(children, columns, null, null, null).let(::checkNotNull).use { cursor ->
            buildList {
                while (cursor.moveToNext()) {
                    val match = SNAPSHOT_NAME.matchEntire(cursor.getString(1) ?: continue) ?: continue
                    add(
                        Snapshot(
                            uri = DocumentsContract.buildDocumentUriUsingTree(tree, cursor.getString(0)),
                            device = match.groupValues[2],
                            checkpoint = match.groupValues[1] == "state",
                            stamp = match.groupValues[3].ifEmpty { "0" }.toLongOrNull()?.takeIf { it in 0..253402300799999L } ?: continue,
                            size = if (cursor.isNull(2)) -1L else cursor.getLong(2),
                        ),
                    )
                }
            }
        }
    }

    private fun readAll(files: List<Snapshot>, device: String): Pair<List<ByteArray>, ByteArray?> {
        var total = 0L
        var own: ByteArray? = null
        fun read(file: Snapshot): ByteArray {
            check(file.size <= STORY_FILE_LIMIT) { "A sync file is larger than 96 MB." }
            val data = readLimited(file.uri, STORY_FILE_LIMIT)
            total += data.size
            check(total <= STORY_TOTAL_LIMIT) { "The sync folder holds more than 256 MB of story data." }
            return data
        }
        val archives = files.groupBy { it.device }.map { (id, group) ->
            val book = group.filterNot { it.checkpoint }.maxByOrNull { it.stamp } ?: error(StoryCheckpoint.REVISION)
            val full = read(book)
            require(StoryArchiveCodec.decode(full).device == id) { StoryArchiveCodec.INVALID }
            if (id == device) own = full
            val state = group.filter { it.checkpoint && it.stamp > book.stamp }.maxByOrNull { it.stamp }
            if (state == null) full else StoryCheckpoint.restore(read(state), full)
        }
        return archives to own
    }

    private fun readLimited(uri: Uri, limit: Long): ByteArray =
        checkNotNull(resolver.openInputStream(uri)) { "Couldn't open a sync file." }.use { it.readLimited(limit) }

    private fun publish(parent: Uri, name: String, data: ByteArray) {
        val staged = checkNotNull(DocumentsContract.createDocument(resolver, parent, "application/octet-stream", "$name.part")) {
            "Couldn't write to the sync folder."
        }
        try {
            write(staged, data)
            val renamed = runCatching { DocumentsContract.renameDocument(resolver, staged, name) }.getOrNull()
            if (renamed != null) {
                verify(renamed, data)
            } else {
                DocumentsContract.deleteDocument(resolver, staged)
                val direct = checkNotNull(DocumentsContract.createDocument(resolver, parent, "application/json", name)) {
                    "Couldn't write to the sync folder."
                }
                try {
                    write(direct, data)
                    verify(direct, data)
                } catch (e: Exception) {
                    runCatching { DocumentsContract.deleteDocument(resolver, direct) }
                    throw e
                }
            }
        } catch (e: Exception) {
            runCatching { DocumentsContract.deleteDocument(resolver, staged) }
            throw e
        }
    }

    private fun write(uri: Uri, data: ByteArray) {
        checkNotNull(resolver.openOutputStream(uri, "wt")) { "Couldn't write to the sync folder." }.use { it.write(data) }
        verify(uri, data)
    }

    private fun verify(uri: Uri, data: ByteArray) {
        check(readLimited(uri, data.size.toLong()).contentEquals(data)) { "The sync folder didn't save the library correctly." }
    }

    private fun prune(previous: List<Snapshot>, checkpoint: Boolean) {
        val (states, books) = previous.partition { it.checkpoint }
        val keep = if (checkpoint) KEPT_SNAPSHOTS else KEPT_SNAPSHOTS - 1
        (states + books.sortedByDescending { it.stamp }.drop(keep))
            .forEach { runCatching { DocumentsContract.deleteDocument(resolver, it.uri) } }
    }

    companion object {
        private val lock = Mutex()

        fun onForeground(context: Context, coordinator: ProfileSwitchCoordinator): Job? {
            val state = coordinator.state.value
            if (state.locked || state.switching) return null
            val runtime = coordinator.activeRuntime.value ?: return null
            val folder = StorySyncFolder(context.applicationContext, runtime.profileId)
            if (folder.folder.value == null) return null
            val retired = { coordinator.activeRuntime.value?.generation != runtime.generation || coordinator.state.value.locked }
            folder.enqueue()
            return runtime.component.resources().scope.launch {
                folder.drain(StoryTransfer(runtime.component, retired))
            }
        }
    }
}

internal fun InputStream.readLimited(limit: Long): ByteArray {
    val out = ByteArrayOutputStream()
    val buffer = ByteArray(64 * 1024)
    var total = 0L
    while (true) {
        val read = read(buffer)
        if (read < 0) break
        total += read
        check(total <= limit) { "The file is too large." }
        out.write(buffer, 0, read)
    }
    return out.toByteArray()
}

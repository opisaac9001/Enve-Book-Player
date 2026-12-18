package com.enve.app.ui.screens.reader

import com.enve.core.data.local.ProfileStorageLocations
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

private const val STATE_FILE = "notebook.json"
private const val VOICE_DIRECTORY = "voice"
private const val PENDING_PREFIX = "pending-"
private const val VOICE_EXTENSION = ".m4a"

internal class ReaderNotebookStore(private val directory: File, val shareDirectory: File) {
    private val file = File(directory, STATE_FILE)
    private val voiceDirectory = File(directory, VOICE_DIRECTORY)
    private val mutex = Mutex()
    private val _state = MutableStateFlow(NotebookState())
    val state: StateFlow<NotebookState> = _state.asStateFlow()
    private var loaded = false

    suspend fun load() {
        mutex.withLock { ensureLoaded() }
    }

    suspend fun rememberInk(hex: String) = update { it.copy(recentInks = ReaderNotebook.rememberInk(it.recentInks, hex)) }

    suspend fun saveMeanings(meanings: List<InkMeaning>) = update { state ->
        state.copy(
            meanings = meanings.map { it.copy(hex = it.hex.uppercase(), label = it.label.trim()) }
                .filter { it.label.isNotEmpty() }
                .distinctBy { it.hex },
        )
    }

    fun newRecordingFile(): File {
        voiceDirectory.mkdirs()
        return File(voiceDirectory, "$PENDING_PREFIX${UUID.randomUUID()}$VOICE_EXTENSION")
    }

    fun recordingFile(note: VoiceNote): File = File(voiceDirectory, note.fileName)

    suspend fun commitRecording(pending: File, note: VoiceNote): VoiceNote {
        val saved = note.copy(fileName = "${note.id}$VOICE_EXTENSION")
        withContext(Dispatchers.IO) {
            if (!pending.renameTo(File(voiceDirectory, saved.fileName))) throw IOException("Couldn’t keep the recording.")
        }
        update { it.copy(voiceNotes = it.voiceNotes + saved) }
        return saved
    }

    suspend fun discardRecording(pending: File) {
        withContext(Dispatchers.IO) { pending.delete() }
    }

    suspend fun deleteVoiceNote(id: String) {
        var removed: VoiceNote? = null
        update { state ->
            removed = state.voiceNotes.firstOrNull { it.id == id }
            state.copy(voiceNotes = state.voiceNotes.filterNot { it.id == id })
        }
        removed?.let { note -> withContext(Dispatchers.IO) { recordingFile(note).delete() } }
    }

    suspend fun startTrail(end: TrailEnd) = update { it.copy(pendingTrail = end) }

    suspend fun cancelTrail() = update { it.copy(pendingTrail = null) }

    suspend fun finishTrail(end: TrailEnd, now: Long = System.currentTimeMillis()) = update { state ->
        val start = state.pendingTrail ?: return@update state
        if (start.bookKey == end.bookKey && start.locatorJson == end.locatorJson && start.position == end.position) {
            return@update state.copy(pendingTrail = null)
        }
        state.copy(
            pendingTrail = null,
            trails = state.trails + PassageTrail(UUID.randomUUID().toString(), start, end, now),
        )
    }

    suspend fun deleteTrail(id: String) = update { state -> state.copy(trails = state.trails.filterNot { it.id == id }) }

    private suspend fun update(transform: (NotebookState) -> NotebookState): NotebookState = mutex.withLock {
        ensureLoaded()
        val current = _state.value
        val next = transform(current)
        if (next != current) {
            withContext(Dispatchers.IO) { write(next) }
            _state.value = next
        }
        next
    }

    private suspend fun ensureLoaded() {
        if (loaded) return
        _state.value = withContext(Dispatchers.IO) {
            voiceDirectory.listFiles { f -> f.name.startsWith(PENDING_PREFIX) }?.forEach(File::delete)
            read()
        }
        loaded = true
    }

    private fun read(): NotebookState {
        if (!file.exists()) return NotebookState()
        return try {
            json.decodeFromString(NotebookState.serializer(), file.readText())
        } catch (_: IllegalArgumentException) {
            file.renameTo(File(directory, "$STATE_FILE.unreadable"))
            NotebookState()
        }
    }

    private fun write(state: NotebookState) {
        directory.mkdirs()
        val pending = File(directory, "$STATE_FILE.tmp")
        pending.writeText(json.encodeToString(NotebookState.serializer(), state))
        if (!pending.renameTo(file)) throw IOException("Couldn’t save the notebook.")
    }

    companion object {
        private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
        private val stores = ConcurrentHashMap<String, ReaderNotebookStore>()

        fun forProfile(locations: ProfileStorageLocations): ReaderNotebookStore {
            val directory = File(locations.filesDirectory, "reader-notebook")
            return stores.computeIfAbsent(directory.absolutePath) {
                ReaderNotebookStore(directory, File(locations.cacheDirectory, "annotation-exports/study-packet"))
            }
        }
    }
}

internal fun annotationInkName(hex: String): String = when (hex.uppercase()) {
    "#FFF59D" -> "Yellow"
    "#A5D6A7" -> "Green"
    "#90CAF9" -> "Blue"
    "#F8BBD0" -> "Pink"
    "#FFCC80" -> "Orange"
    "#CE93D8" -> "Purple"
    else -> hex
}

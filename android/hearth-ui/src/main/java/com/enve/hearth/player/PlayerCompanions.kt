package com.enve.hearth.player

import com.enve.core.data.local.ProfileStorageLocations
import com.enve.core.data.model.Book
import com.enve.core.data.model.BookSource
import com.enve.engine.companions.CompanionDocument
import com.enve.engine.companions.CompanionException
import com.enve.engine.companions.CompanionFacade
import com.enve.engine.companions.CompanionFailure
import com.enve.engine.companions.CompanionPdf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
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
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject

@Serializable
data class CompanionView(val page: Int = 0, val zoom: Float = MIN_ZOOM) {
    fun within(pageCount: Int): CompanionView = CompanionView(
        page = page.coerceIn(0, (pageCount - 1).coerceAtLeast(0)),
        zoom = if (zoom.isFinite()) zoom.coerceIn(MIN_ZOOM, MAX_ZOOM) else MIN_ZOOM,
    )

    fun zoomed(step: Int): CompanionView {
        val index = ZOOM_STEPS.indexOfLast { it <= zoom + 0.001f }.coerceAtLeast(0)
        return copy(zoom = ZOOM_STEPS[(index + step).coerceIn(0, ZOOM_STEPS.lastIndex)])
    }

    companion object {
        const val MIN_ZOOM = 1f
        const val MAX_ZOOM = 4f
        val ZOOM_STEPS = listOf(1f, 1.25f, 1.5f, 2f, 3f, 4f)
    }
}

class PlayerCompanionStore(private val file: File) {
    @Inject
    constructor(locations: ProfileStorageLocations) : this(File(locations.filesDirectory, "player/companions.json"))

    private val lock = locks.computeIfAbsent(file.absolutePath) { Mutex() }

    suspend fun load(key: String): CompanionView = lock.withLock { read()[key] ?: CompanionView() }

    suspend fun save(key: String, view: CompanionView) = lock.withLock {
        val views = read() - key + (key to view)
        withContext(Dispatchers.IO) {
            val parent = checkNotNull(file.parentFile)
            if (!parent.isDirectory && !parent.mkdirs()) throw IOException("Can't create ${parent.name}")
            val temp = File(parent, "${file.name}.tmp")
            val kept = views.entries.toList().takeLast(MAX_VIEWS).associate { it.toPair() }
            temp.writeText(json.encodeToString(serializer, kept))
            Files.move(temp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        }
    }

    private suspend fun read(): Map<String, CompanionView> = withContext(Dispatchers.IO) {
        try {
            if (file.exists()) json.decodeFromString(serializer, file.readText()) else emptyMap()
        } catch (_: SerializationException) {
            emptyMap()
        } catch (_: IllegalArgumentException) {
            emptyMap()
        } catch (_: IOException) {
            emptyMap()
        }
    }

    companion object {
        const val MAX_VIEWS = 200

        fun key(bookKey: String, pdf: CompanionPdf): String = "$bookKey|${pdf.bookId}:${pdf.fileId}|${pdf.version}"

        private val locks = ConcurrentHashMap<String, Mutex>()
        private val serializer = MapSerializer(String.serializer(), CompanionView.serializer())
        private val json = Json { ignoreUnknownKeys = true }
    }
}

data class CompanionUiState(
    val bookKey: String? = null,
    val loading: Boolean = false,
    val items: List<CompanionPdf> = emptyList(),
    val failure: CompanionFailure? = null,
    val opening: CompanionPdf? = null,
    val document: CompanionDocument? = null,
    val view: CompanionView = CompanionView(),
)

class PlayerCompanions(
    private val facade: CompanionFacade,
    private val store: PlayerCompanionStore,
    private val scope: CoroutineScope,
) {
    private val mutableState = MutableStateFlow(CompanionUiState())
    val state: StateFlow<CompanionUiState> = mutableState.asStateFlow()
    private var book: Book? = null
    private var viewKey: String? = null
    private var loadJob: Job? = null
    private var saveJob: Job? = null

    fun load(target: Book) {
        if (target.source != BookSource.ENVE_LIBRARY) return
        val current = mutableState.value
        if (current.bookKey == target.uniqueKey && (current.loading || (current.failure == null && book != null))) return
        book = target
        loadJob?.cancel()
        mutableState.update { it.copy(bookKey = target.uniqueKey, loading = true, items = emptyList(), failure = null, opening = null) }
        loadJob = scope.launch {
            val result = try {
                facade.companions(target) to null
            } catch (e: CompanionException) {
                emptyList<CompanionPdf>() to e.failure
            }
            mutableState.update { it.copy(loading = false, items = result.first, failure = result.second) }
        }
    }

    fun open(pdf: CompanionPdf) {
        val target = book ?: return
        if (mutableState.value.opening != null) return
        mutableState.update { it.copy(opening = pdf, failure = null) }
        loadJob = scope.launch {
            mutableState.value.document?.let { facade.close(it) }
            val key = PlayerCompanionStore.key(target.uniqueKey, pdf)
            try {
                val view = store.load(key)
                val document = facade.open(target, pdf)
                viewKey = key
                mutableState.update { it.copy(opening = null, document = document, view = view) }
            } catch (e: CompanionException) {
                mutableState.update { it.copy(opening = null, failure = e.failure) }
            }
        }
    }

    fun updateView(view: CompanionView) {
        if (mutableState.value.document == null || view == mutableState.value.view) return
        mutableState.update { it.copy(view = view) }
        val key = viewKey ?: return
        saveJob?.cancel()
        saveJob = scope.launch {
            delay(SAVE_DELAY_MS)
            persist(key, view)
        }
    }

    fun close() {
        val document = mutableState.value.document ?: return
        val key = viewKey
        val view = mutableState.value.view
        saveJob?.cancel()
        viewKey = null
        mutableState.update { it.copy(document = null, view = CompanionView()) }
        scope.launch {
            key?.let { persist(it, view) }
            facade.close(document)
        }
    }

    private suspend fun persist(key: String, view: CompanionView) {
        try {
            store.save(key, view)
        } catch (_: IOException) {
        }
    }

    private companion object {
        const val SAVE_DELAY_MS = 400L
    }
}

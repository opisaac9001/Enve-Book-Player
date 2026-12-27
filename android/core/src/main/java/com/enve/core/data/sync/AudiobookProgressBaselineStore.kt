package com.enve.core.data.sync

import com.enve.core.data.local.ProfileStorageLocations
import com.enve.core.data.model.Book
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.abs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json

private const val POSITION_TOLERANCE_SEC = 2.0
private const val PERCENTAGE_TOLERANCE = 0.001f
private const val FINISHED_PERCENTAGE = 0.99f

@Serializable
data class AudiobookProgressPoint(val positionSec: Double, val percentage: Float) {
    fun matches(other: AudiobookProgressPoint): Boolean = when {
        percentage >= FINISHED_PERCENTAGE && other.percentage >= FINISHED_PERCENTAGE -> true
        positionSec <= 0.0 && other.positionSec <= 0.0 -> abs(percentage - other.percentage) <= PERCENTAGE_TOLERANCE
        else -> abs(positionSec - other.positionSec) <= POSITION_TOLERANCE_SEC
    }

    companion object {
        val START = AudiobookProgressPoint(0.0, 0f)

        fun of(snapshot: SyncSnapshot?, durationSec: Long): AudiobookProgressPoint = when {
            snapshot == null -> START
            snapshot.positionMs != null -> AudiobookProgressPoint(snapshot.positionMs / 1000.0, snapshot.percentage)
            else -> AudiobookProgressPoint(durationSec.coerceAtLeast(0L) * snapshot.percentage.toDouble(), snapshot.percentage)
        }
    }
}

enum class AudiobookProgressDivergence {
    IN_SYNC, PUSH_LOCAL, ADOPT_REMOTE, CONFLICT;

    companion object {
        fun evaluate(
            base: AudiobookProgressPoint?,
            local: AudiobookProgressPoint,
            remote: AudiobookProgressPoint,
        ): AudiobookProgressDivergence = when {
            local.matches(remote) -> IN_SYNC
            base == null -> if (remote.matches(AudiobookProgressPoint.START)) PUSH_LOCAL else CONFLICT
            remote.matches(base) -> PUSH_LOCAL
            local.matches(base) -> ADOPT_REMOTE
            else -> CONFLICT
        }
    }
}

@Serializable
data class AudiobookProgressConflict(
    val local: AudiobookProgressPoint,
    val remote: AudiobookProgressPoint,
    val remoteUpdatedAt: Long?,
    val remoteSource: String,
    val detectedAt: Long,
)

@Serializable
data class AudiobookProgressBaseline(
    val base: AudiobookProgressPoint? = null,
    val conflict: AudiobookProgressConflict? = null,
    val preferLocal: Boolean = false,
)

data class AudiobookProgressKey(val source: String, val connectionKey: String, val bookId: String) {
    internal val storageKey: String get() = "$source\n$connectionKey\n$bookId"

    companion object {
        fun of(book: Book, connectionId: String? = book.connectionId) =
            AudiobookProgressKey(book.source.name, connectionId.orEmpty(), book.id)
    }
}

@Singleton
class AudiobookProgressBaselineStore internal constructor(private val file: File) {
    @Inject constructor(locations: ProfileStorageLocations) :
        this(File(locations.filesDirectory, "sync/audiobook_progress_baselines.json"))

    private val mutex = Mutex()
    private val verified = ConcurrentHashMap.newKeySet<String>()
    private var entries: Map<String, AudiobookProgressBaseline>? = null

    suspend fun get(key: AudiobookProgressKey): AudiobookProgressBaseline? =
        withContext(Dispatchers.IO) { mutex.withLock { loaded()[key.storageKey] } }

    suspend fun conflict(key: AudiobookProgressKey): AudiobookProgressConflict? = get(key)?.conflict

    fun isVerified(key: AudiobookProgressKey): Boolean = key.storageKey in verified

    fun markVerified(key: AudiobookProgressKey) {
        verified += key.storageKey
    }

    fun unverify(key: AudiobookProgressKey) {
        verified -= key.storageKey
    }

    suspend fun confirm(key: AudiobookProgressKey, point: AudiobookProgressPoint) {
        update(key) { AudiobookProgressBaseline(base = point) }
    }

    suspend fun seed(key: AudiobookProgressKey, point: AudiobookProgressPoint) {
        update(key) { current -> if (current?.conflict != null) current else AudiobookProgressBaseline(base = point) }
    }

    suspend fun confirmIfTracked(key: AudiobookProgressKey, point: AudiobookProgressPoint) {
        update(key) { current -> current?.let { AudiobookProgressBaseline(base = point) } }
    }

    suspend fun recordConflict(key: AudiobookProgressKey, conflict: AudiobookProgressConflict) {
        verified -= key.storageKey
        update(key) { current -> (current ?: AudiobookProgressBaseline()).copy(conflict = conflict, preferLocal = false) }
    }

    suspend fun replaceConflict(
        key: AudiobookProgressKey,
        expected: AudiobookProgressConflict,
        conflict: AudiobookProgressConflict,
    ): Boolean = compareAndSet(key, expected) { it.copy(conflict = conflict) }

    suspend fun resolve(key: AudiobookProgressKey, expected: AudiobookProgressConflict, base: AudiobookProgressPoint): Boolean =
        compareAndSet(key, expected) { AudiobookProgressBaseline(base = base) }

    suspend fun preferLocalIfTracked(key: AudiobookProgressKey) {
        verified -= key.storageKey
        update(key) { current -> current?.copy(conflict = null, preferLocal = true) }
    }

    private suspend fun compareAndSet(
        key: AudiobookProgressKey,
        expected: AudiobookProgressConflict,
        transform: (AudiobookProgressBaseline) -> AudiobookProgressBaseline,
    ): Boolean {
        var changed = false
        update(key) { current ->
            if (current?.conflict == expected) {
                changed = true
                transform(current)
            } else current
        }
        if (changed) verified -= key.storageKey
        return changed
    }

    private suspend fun update(
        key: AudiobookProgressKey,
        transform: (AudiobookProgressBaseline?) -> AudiobookProgressBaseline?,
    ) = withContext(Dispatchers.IO) {
        mutex.withLock {
            val values = loaded()
            val current = values[key.storageKey]
            val next = transform(current)
            if (next == current) return@withLock
            val updated = values.toMutableMap().apply { if (next == null) remove(key.storageKey) else put(key.storageKey, next) }
            write(updated)
            entries = updated
        }
    }

    private fun loaded(): Map<String, AudiobookProgressBaseline> = entries ?: read().also { entries = it }

    private fun read(): Map<String, AudiobookProgressBaseline> =
        if (!file.exists()) emptyMap()
        else runCatching { json.decodeFromString(serializer, file.readText()) }.getOrDefault(emptyMap())

    private fun write(values: Map<String, AudiobookProgressBaseline>) {
        file.parentFile?.mkdirs()
        val temporary = File(file.parentFile, "${file.name}.tmp")
        temporary.writeText(json.encodeToString(serializer, values))
        check(temporary.renameTo(file)) { "Could not save listening position baselines" }
    }

    private companion object {
        val json = Json { ignoreUnknownKeys = true }
        val serializer = MapSerializer(String.serializer(), AudiobookProgressBaseline.serializer())
    }
}

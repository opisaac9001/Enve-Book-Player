package com.enve.hearth.player

import com.enve.core.data.local.ProfileStorageLocations
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject

@Serializable
data class ClubCheckpointRef(val clubId: String, val readId: String, val checkpointId: String)

@Serializable
data class StopPoint(
    val id: String,
    val positionMs: Long,
    val label: String,
    val checkpoint: ClubCheckpointRef? = null,
)

@Serializable
data class BookRecall(
    val loop: PracticeLoop? = null,
    val loopOwnsSpeed: Boolean = false,
    val sleepStarts: List<Long> = emptyList(),
    val sleepStop: PlayerRecovery.SleepStop? = null,
    val ownStops: List<StopPoint> = emptyList(),
    val clubStops: List<StopPoint> = emptyList(),
    val autoStop: Boolean = true,
    val releasedStopId: String? = null,
) {
    val empty: Boolean
        get() = loop == null && sleepStarts.isEmpty() && sleepStop == null && ownStops.isEmpty() &&
            clubStops.isEmpty() && autoStop && releasedStopId == null
}

@Serializable
data class PlayerRecall(
    val hiddenLandmarks: Set<LandmarkKind> = emptySet(),
    val books: Map<String, BookRecall> = emptyMap(),
) {
    fun with(bookKey: String, book: BookRecall): PlayerRecall {
        val others = books - bookKey
        val kept = if (book.empty) others else others + (bookKey to book)
        return copy(books = kept.entries.toList().takeLast(MAX_BOOKS).associate { it.toPair() })
    }

    companion object {
        const val MAX_BOOKS = 200
    }
}

class PlayerRecallStore(private val file: File) {
    @Inject
    constructor(locations: ProfileStorageLocations) : this(File(locations.filesDirectory, "player/recall.json"))

    private val lock = locks.computeIfAbsent(file.absolutePath) { Mutex() }

    suspend fun load(): PlayerRecall = lock.withLock {
        withContext(Dispatchers.IO) {
            try {
                if (file.exists()) json.decodeFromString(PlayerRecall.serializer(), file.readText()) else PlayerRecall()
            } catch (_: SerializationException) {
                PlayerRecall()
            } catch (_: IllegalArgumentException) {
                PlayerRecall()
            } catch (_: IOException) {
                PlayerRecall()
            }
        }
    }

    suspend fun save(recall: PlayerRecall) = lock.withLock {
        withContext(Dispatchers.IO) {
            val parent = checkNotNull(file.parentFile)
            if (!parent.isDirectory && !parent.mkdirs()) throw IOException("Can't create ${parent.name}")
            val temp = File(parent, "${file.name}.tmp")
            temp.writeText(json.encodeToString(PlayerRecall.serializer(), recall))
            Files.move(temp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        }
    }

    private companion object {
        val locks = ConcurrentHashMap<String, Mutex>()
        val json = Json {
            ignoreUnknownKeys = true
            encodeDefaults = false
        }
    }
}

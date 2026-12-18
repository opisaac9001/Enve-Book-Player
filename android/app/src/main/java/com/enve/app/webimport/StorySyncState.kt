package com.enve.app.webimport

import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json

@Serializable
internal data class StoryConflict(
    val id: String,
    val book: String,
    val title: String,
    val detail: String,
    val at: Long,
) {
    companion object {
        fun of(book: PortableStory, subject: String, detail: String, at: Long) =
            StoryConflict(StoryArchiveCodec.stableID("conflict-report:${book.id}:$subject:$detail"), book.id, book.title, detail, at)
    }
}

@Serializable
internal data class StoryRemoval(
    val book: String,
    val bookId: String,
    val annotation: String,
    val title: String,
    val mark: StoryMark,
    val at: Long,
) {
    val key: String get() = "$book/${mark.id}"
}

@Serializable
internal data class StorySyncState(
    val conflicts: List<StoryConflict> = emptyList(),
    val removed: List<StoryRemoval> = emptyList(),
    val deferred: Int = 0,
    val shelf: Map<String, StoryShelfChange> = emptyMap(),
) {
    val summary: String?
        get() = listOfNotNull(
            conflicts.size.takeIf { it > 0 }?.let { "$it ${if (it == 1) "conflict" else "conflicts"} to review" },
            removed.size.takeIf { it > 0 }?.let { "$it recoverable ${if (it == 1) "removal" else "removals"}" },
            deferred.takeIf { it > 0 }?.let { "$it waiting for an open book to close" },
        ).joinToString("; ").ifEmpty { null }

    fun archivedBookIds(identities: List<StoryIdentity>): Set<String> {
        val archived = shelf.filterValues { it.archived }.keys
        return identities.filter { it.portableId in archived }.mapTo(hashSetOf()) { it.bookId }
    }
}

internal class StorySyncStore(private val file: File) {
    suspend fun read(): StorySyncState = withContext(Dispatchers.IO) {
        if (!file.isFile) return@withContext StorySyncState()
        try {
            json.decodeFromString<StorySyncState>(file.readText())
        } catch (_: SerializationException) {
            StorySyncState()
        } catch (_: IllegalArgumentException) {
            StorySyncState()
        }
    }

    suspend fun record(conflicts: List<StoryConflict>, removed: List<StoryRemoval>, deferred: Int, shelf: Map<String, StoryShelfChange>? = null) {
        val state = read()
        write(
            state.copy(
                conflicts = (state.conflicts + conflicts).distinctBy { it.id }.takeLast(LIMIT),
                removed = (state.removed + removed).reversed().distinctBy { it.key }.reversed().takeLast(LIMIT),
                deferred = deferred,
                shelf = shelf ?: state.shelf,
            ),
        )
    }

    suspend fun write(state: StorySyncState) = withContext(Dispatchers.IO) {
        val directory = checkNotNull(file.parentFile)
        check(directory.isDirectory || directory.mkdirs())
        val staged = File(directory, file.name + ".tmp")
        staged.writeText(json.encodeToString(StorySyncState.serializer(), state))
        check(staged.renameTo(file)) { "Enve couldn't save the sync review." }
        StoryArchiveLookup.at(directory).publish(state)
    }

    private companion object {
        const val LIMIT = 200
        val json = Json { ignoreUnknownKeys = true }
    }
}

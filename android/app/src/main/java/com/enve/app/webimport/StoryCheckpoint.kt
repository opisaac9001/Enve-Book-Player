package com.enve.app.webimport

import java.security.MessageDigest
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable
internal data class StoryShelfChange(val archived: Boolean, val modified: Long) {
    fun newer(other: StoryShelfChange): StoryShelfChange =
        if (modified > other.modified || modified == other.modified && archived) this else other
}

@Serializable
internal class StoryCheckpoint private constructor(
    private val format: String,
    private val version: Int,
    private val device: String,
    private val base: String,
    private val books: Map<String, State>,
    private val rules: List<StoryRule>,
    private val deletions: List<StoryDeletion>,
    private val shelf: Map<String, StoryShelfChange>,
) {
    @Serializable
    private data class State(
        val marks: List<StoryMark>,
        val recentPlaces: List<StoryMark> = emptyList(),
        val rules: List<StoryRule>,
        val follow: StorySubscription?,
        val modified: Long,
    ) {
        fun applyTo(book: PortableStory) = book.copy(marks = marks, recentPlaces = recentPlaces, rules = rules, follow = follow, modified = modified)
    }

    companion object {
        const val REVISION = "Waiting for the matching story revision in the sync folder."
        private const val FORMAT = "enve-story-checkpoint"
        private val json = Json { explicitNulls = false; ignoreUnknownKeys = true }

        private fun digest(data: ByteArray) = MessageDigest.getInstance("SHA-256").digest(data)
            .joinToString("") { (it.toInt() and 255).toString(16).padStart(2, '0') }

        fun make(current: ByteArray, full: ByteArray): ByteArray? {
            val previous = StoryArchiveCodec.decode(full)
            val next = StoryArchiveCodec.decode(current)
            if (previous.device != next.device || previous.books.size != next.books.size) return null
            val originals = previous.books.associateBy { it.id }
            val changes = next.books.associate { book ->
                val state = State(book.marks, book.recentPlaces, book.rules, book.follow, book.modified)
                if (state.applyTo(originals[book.id] ?: return null) != book) return null
                book.id to state
            }
            val checkpoint = StoryCheckpoint(FORMAT, 1, next.device, digest(full), changes, next.rules, next.deletions, next.shelf)
            return json.encodeToString(checkpoint).toByteArray().takeIf { it.size <= StoryArchiveCodec.LIMIT }
        }

        fun restore(data: ByteArray, full: ByteArray): ByteArray {
            val state = json.decodeFromString<StoryCheckpoint>(data.decodeToString())
            require(state.format == FORMAT && state.version == 1 && state.base == digest(full)) { REVISION }
            val archive = StoryArchiveCodec.decode(full)
            require(archive.device == state.device && archive.books.size == state.books.size) { REVISION }
            val books = archive.books.map { state.books.getValue(it.id).applyTo(it) }
            return StoryArchiveCodec.encode(archive.copy(books = books, rules = state.rules, deletions = state.deletions, shelf = state.shelf))
        }
    }
}

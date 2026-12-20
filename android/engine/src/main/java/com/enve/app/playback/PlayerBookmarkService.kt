package com.enve.app.playback

import android.content.Context
import com.enve.app.data.sync.WebDavActivity
import android.util.AtomicFile
import com.enve.core.data.local.DEFAULT_ADULT_PROFILE_ID
import com.enve.core.data.local.ProfileStorageLocations
import com.enve.core.data.model.AppMediaType
import com.enve.core.data.model.AudiobookBookmark
import com.enve.core.data.model.Book
import com.enve.core.data.model.BookSource
import java.security.MessageDigest
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class PlayerBookmarkService(locations: ProfileStorageLocations) {
    @Inject
    constructor(@ApplicationContext context: Context) : this(
        ProfileStorageLocations.forProfile(context, DEFAULT_ADULT_PROFILE_ID),
    )

    private val profileId = locations.profileId
    private val mutex = Mutex()
    private val bookmarksDirectory = File(locations.filesDirectory, "audiobook-bookmarks")

    init {
        if (locations.profileId != DEFAULT_ADULT_PROFILE_ID) {
            check(bookmarksDirectory.isDirectory || bookmarksDirectory.mkdirs())
        }
    }

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    @Serializable
    private data class BookmarkPayload(
        val bookmarks: List<AudiobookBookmark> = emptyList(),
        val removed: Map<String, Long> = emptyMap(),
    )

    internal suspend fun webDavMarks(book: Book): List<WebDavActivity.Mark> = mutex.withLock {
        val payload = readPayload(storageKey(book))
        payload.bookmarks.map {
            WebDavActivity.Mark(it.id, "bookmark", it.timestamp, it.timestamp, it.position.toDouble(),
                it.title, it.note, it.locator, it.chapterTitle)
        } + payload.removed.map { (id, time) -> WebDavActivity.Mark(id, "bookmark", time, time, 0.0, "", deleted = true) }
    }

    internal suspend fun reconcileWebDav(
        book: Book, expected: List<WebDavActivity.Mark>, merged: List<WebDavActivity.Mark>,
    ) {
        if (expected == merged) return
        mutex.withLock {
            val key = storageKey(book)
            val payload = readPayload(key)
            val entries = payload.bookmarks.associateByTo(mutableMapOf()) { it.id }
            val removed = payload.removed.toMutableMap()
            for (mark in merged) {
                val localTime = entries[mark.id]?.timestamp ?: removed[mark.id] ?: 0L
                if (localTime >= mark.updated) continue
                if (mark.deleted) {
                    entries.remove(mark.id)
                    removed[mark.id] = mark.updated
                } else {
                    removed.remove(mark.id)
                    entries[mark.id] = AudiobookBookmark(id = mark.id, bookId = book.id,
                        title = mark.text, position = mark.position.toLong(), note = mark.note,
                        chapterTitle = mark.chapter, timestamp = mark.updated, locator = mark.locator)
                }
            }
            writeBookmarks(key, entries.values.toList(), removed)
        }
    }

    suspend fun loadBookmarks(book: Book): List<AudiobookBookmark> = mutex.withLock { readBookmarks(storageKey(book)) }

    suspend fun addBookmark(
        book: Book,
        position: Long,
        title: String?,
        note: String?,
        chapterTitle: String?,
    ): AudiobookBookmark {
        val bookmark = AudiobookBookmark(
            bookId = book.id,
            position = position.coerceAtLeast(0),
            title = buildTitle(
                requestedTitle = title,
                mediaType = book.mediaType,
                position = position,
                chapterTitle = chapterTitle,
            ),
            note = note?.takeIf { it.isNotBlank() },
            mediaType = book.mediaType,
            chapterTitle = chapterTitle?.takeIf { it.isNotBlank() },
        )
        upsertLocal(storageKey(book), bookmark)
        return bookmark
    }

    suspend fun updateBookmark(book: Book, bookmark: AudiobookBookmark, title: String, note: String?): AudiobookBookmark {
        val updated = bookmark.copy(
            title = title.ifBlank { bookmark.title },
            timestamp = if (book.source == BookSource.WEBDAV) System.currentTimeMillis() else bookmark.timestamp,
            note = note?.takeIf { it.isNotBlank() },
        )
        upsertLocal(storageKey(book), updated)
        return updated
    }

    suspend fun deleteBookmark(book: Book, bookmark: AudiobookBookmark) = mutex.withLock {
        val key = storageKey(book)
        val payload = readPayload(key)
        val removed = if (book.source == BookSource.WEBDAV) payload.removed + (bookmark.id to System.currentTimeMillis()) else payload.removed
        writeBookmarks(key, payload.bookmarks.filterNot { it.id == bookmark.id }, removed)
    }

    fun buildTitle(
        requestedTitle: String?,
        mediaType: AppMediaType,
        position: Long,
        chapterTitle: String?,
    ): String {
        if (!requestedTitle.isNullOrBlank()) return requestedTitle.trim()
        if (mediaType == AppMediaType.EBOOK) {
            return chapterTitle?.takeIf { it.isNotBlank() } ?: "Bookmark at ${(position * 100).toInt()}%"
        }
        if (!chapterTitle.isNullOrBlank()) return "Bookmark: $chapterTitle"
        return "Bookmark at ${AudiobookBookmark.formatTime(position)}"
    }

    private suspend fun upsertLocal(bookId: String, bookmark: AudiobookBookmark) = mutex.withLock {
        val payload = readPayload(bookId)
        val updated = payload.bookmarks.toMutableList()
        val index = updated.indexOfFirst { it.id == bookmark.id }
        if (index >= 0) updated[index] = bookmark else updated.add(bookmark)
        writeBookmarks(bookId, updated, payload.removed - bookmark.id)
    }

    private suspend fun readBookmarks(bookId: String) = readPayload(bookId).bookmarks

    private suspend fun readPayload(bookId: String): BookmarkPayload = withContext(Dispatchers.IO) {
        try {
            val file = bookmarkFile(bookId)
            if (!file.exists() && !File("${file.path}.bak").exists()) return@withContext BookmarkPayload()
            val stored = AtomicFile(file).openRead().bufferedReader().use { it.readText() }
            json.decodeFromString<BookmarkPayload>(stored)
        } catch (error: Exception) {
            if (error is CancellationException || profileId != DEFAULT_ADULT_PROFILE_ID) throw error
            BookmarkPayload()
        }
    }

    private suspend fun writeBookmarks(bookId: String, bookmarks: List<AudiobookBookmark>, removed: Map<String, Long>) = withContext(Dispatchers.IO) {
        val ordered = bookmarks.sortedBy { it.timestamp }
        val target = bookmarkFile(bookId)
        val directory = checkNotNull(target.parentFile)
        check(directory.isDirectory || directory.mkdirs())
        val bytes = json.encodeToString(BookmarkPayload(ordered, removed)).toByteArray(Charsets.UTF_8)
        val file = AtomicFile(target)
        val output = file.startWrite()
        try {
            output.write(bytes)
            file.finishWrite(output)
        } catch (error: Throwable) {
            file.failWrite(output)
            throw error
        }
    }

    private fun storageKey(book: Book): String {
        if (book.source == BookSource.LOCAL && book.connectionId == null) return book.id
        val identity = json.encodeToString(listOf(book.source.name, book.connectionId, book.id))
        return "scoped-" + MessageDigest.getInstance("SHA-256").digest(identity.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
    }

    private fun bookmarkFile(bookId: String): File {
        val safeBookId = bookId.replace(Regex("[^A-Za-z0-9._-]"), "_")
        return File(bookmarksDirectory, "$safeBookId.json")
    }
}

package com.enve.app.data.librarian

import android.util.AtomicFile
import com.enve.app.data.history.HistorySessionStore
import com.enve.core.data.model.AppMediaType
import com.enve.core.data.model.HistorySession
import java.io.IOException
import java.security.MessageDigest
import java.util.Base64
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json

internal enum class ReturnWindow { BRIEF, NORMAL, EXTENDED }

internal fun lastReadingSession(
    book: LibrarianBookRef, sessions: List<HistorySession>, progress: Double, now: Long,
): HistorySession? = sessions.asSequence().filter {
        it.source == book.source && it.connectionId == book.connectionId && it.bookId == book.bookId &&
            it.mediaType == AppMediaType.EBOOK && it.endTimeMs <= now &&
            (it.endProgress?.toDouble() ?: 0.0) <= progress + 0.000001
    }.maxByOrNull { it.endTimeMs }

internal fun returnWindow(session: HistorySession?, now: Long): ReturnWindow {
    val last = session?.endTimeMs ?: return ReturnWindow.NORMAL
    return when {
        now - last < 3_600_000L -> ReturnWindow.BRIEF
        now - last >= 72 * 3_600_000L -> ReturnWindow.EXTENDED
        else -> ReturnWindow.NORMAL
    }
}

@Serializable
internal data class ChapterMemory(
    val summary: Int?,
    val events: List<Int>,
    val characters: Map<String, Int>,
) {
    companion object {
        val motive = Regex("""(?i)\b(?:wanted|hoped|needed|meant to|trying to|intended|promised|afraid|determined|because|in order to|so that|to save|to protect|sister|brother|mother|father|daughter|son|wife|husband|friend|partner|enemy)\b""")
        private val action = Regex("""(?i)\b(?:told|brought|took|left|gave|asked|struck|opened|reached|lost|ran|sent|broke|saved|freed|followed|called|tried|stepped|fell|stopped|changed|finally|instead|no longer)\b""")

        fun read(paragraphs: List<ReadingPassage>): ChapterMemory {
            val people = mutableMapOf<String, Int>()
            val scores = mutableMapOf<Int, Int>()
            for ((i, passage) in paragraphs.withIndex()) {
                val text = passage.excerpt
                if (text.length < 30) continue
                val goal = motive.containsMatchIn(text)
                val change = LibrarianEvidence.change.containsMatchIn(text)
                val major = LibrarianEvidence.turningPoint.containsMatchIn(text)
                if (!goal && !major && !change && !action.containsMatchIn(text)) continue
                if (goal) {
                    for (sentence in StoryEncyclopedia.sentences(text).filter { motive.containsMatchIn(it.text) }) {
                        for (name in sentence.names) people[name.text] = i
                    }
                }
                scores[i] = (if (major) 4 else 0) + (if (change) 2 else 0) +
                    (if (LibrarianEvidence.reason.containsMatchIn(text)) 2 else 0) + (if (goal) 1 else 0)
            }
            val ranked = scores.keys.sortedWith(compareByDescending<Int> { scores[it] }.thenByDescending { it })
            return ChapterMemory(ranked.firstOrNull(), (ranked.take(5) + scores.keys.toList().takeLast(2)).distinct().sorted(), people)
        }
    }
}

@Singleton
class StoryMemory @Inject constructor(
    private val store: EbookContextStore,
    private val history: HistorySessionStore,
) {
    private val mutex = Mutex()

    internal suspend fun recap(
        ebook: EbookContext, book: LibrarianBookRef, anchor: LibrarianReadingAnchor?,
        progress: Double, scope: BookIntelligenceScope, question: String,
    ): StoryRecap? = withContext(Dispatchers.Default) {
        val parts = readingParts(ebook.chunks, anchor, progress) ?: return@withContext null
        val current = if (parts.onPage) 1 else 0
        val chapters = when (scope) {
            BookIntelligenceScope.PREVIOUS_CHAPTER -> listOf(parts.groups.previousChapter(parts.onPage)).filter { it.isNotEmpty() }
            BookIntelligenceScope.CURRENT_CHAPTER_SO_FAR -> parts.groups.takeLast(current)
            else -> parts.groups
        }
        if (chapters.isEmpty()) return@withContext null
        val now = System.currentTimeMillis()
        val session = lastReadingSession(book, history.sessions.value, progress, now)
        if (question.contains("last session", true) || question.contains("last time", true)) {
            val from = session?.startProgress?.toDouble() ?: return@withContext null
            val to = session.endProgress?.toDouble() ?: return@withContext null
            val bounded = chapters.map { group ->
                val chunk = group.first().chunk
                val start = BookContextRetriever.boundedText(chunk, 0.0, from).trim().length
                val end = BookContextRetriever.boundedText(chunk, 0.0, to).trim().length
                group.mapNotNull { it.clipped(start, end) }
            }.filter { it.isNotEmpty() }
            if (bounded.isEmpty()) return@withContext null
            return@withContext StoryRecap.build(bounded, emptyList(), ReturnWindow.EXTENDED)
        }
        if (scope != BookIntelligenceScope.RECENT_PAGES && chapters.sumOf { group -> group.sumOf { it.excerpt.length } } > 2100) {
            val events = StoryDigest.select(chapters)
            if (events.size >= 2) {
                val ending = StoryRecap.build(chapters.takeLast(1), emptyList(), ReturnWindow.NORMAL)
                if (ending != null) return@withContext ending.copy(events = events, background = emptyList())
            }
        }
        val window = if (question.contains("so far", true)) ReturnWindow.EXTENDED else returnWindow(session, now)
        val complete = chapters.dropLast(if (chapters.last().first().chunk == parts.current) 1 else 0)
        val file = AtomicFile(store.memoryFile(ebook.manifest.bookStableId))
        val memories = mutex.withLock {
            val cache = withContext(Dispatchers.IO) {
                try {
                    Json.decodeFromString<Map<String, ChapterMemory>>(file.readFully().decodeToString()).toMutableMap()
                } catch (_: IOException) {
                    mutableMapOf()
                } catch (_: SerializationException) {
                    mutableMapOf()
                }
            }
            val size = cache.size
            val digest = MessageDigest.getInstance("SHA-256")
            val result = complete.map { chapter ->
                ensureActive()
                for (part in chapter) {
                    digest.update(part.excerpt.toByteArray())
                    digest.update(0)
                }
                val key = Base64.getEncoder().encodeToString(digest.digest())
                cache.getOrPut(key) { ChapterMemory.read(chapter) }
            }
            if (size != cache.size) withContext(Dispatchers.IO) {
                val bytes = Json.encodeToString(cache).toByteArray()
                try {
                    val stream = file.startWrite()
                    try {
                        stream.write(bytes)
                        file.finishWrite(stream)
                    } catch (_: IOException) {
                        file.failWrite(stream)
                    }
                } catch (_: IOException) {
                    // A recap can still use the in-memory result when the cache is unavailable.
                }
            }
            result
        }
        StoryRecap.build(chapters, memories, window)
    }
}

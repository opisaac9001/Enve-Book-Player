package com.enve.app.ui.screens.reader

import com.enve.app.viewmodel.ChapterMark
import com.enve.app.viewmodel.PageMark
import com.enve.core.data.model.AnnotationKind
import com.enve.core.data.model.AnnotationMedia
import com.enve.core.data.model.ReaderAnnotation
import com.enve.core.data.model.VocabEntry
import com.enve.core.listeningposition.ListeningPositionLink
import com.enve.core.listeningposition.ListeningPositionPayload
import com.enve.core.listeningposition.SharedReadingLocation
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import java.util.Locale
import kotlin.math.roundToInt
import kotlin.math.roundToLong

@Serializable
internal enum class InkShape(val label: String) {
    CIRCLE("Circle"),
    SQUARE("Square"),
    TRIANGLE("Triangle"),
    DIAMOND("Diamond"),
}

@Serializable
internal data class InkMeaning(val hex: String, val label: String, val shape: InkShape)

@Serializable
internal data class VoiceNote(
    val id: String,
    val bookKey: String,
    val fileName: String,
    val durationMs: Long,
    val createdAt: Long,
    val position: Double? = null,
    val chapter: String? = null,
    val locatorJson: String? = null,
    val quote: String = "",
    val audioBookId: String? = null,
    val audioPositionMs: Long? = null,
)

@Serializable
internal data class TrailEnd(
    val bookId: String,
    val connectionId: String?,
    val bookTitle: String,
    val locatorJson: String?,
    val quote: String,
    val position: Double?,
) {
    val bookKey: String get() = notebookBookKey(bookId, connectionId)
}

@Serializable
internal data class PassageTrail(val id: String, val from: TrailEnd, val to: TrailEnd, val createdAt: Long) {
    fun touches(bookKey: String): Boolean = from.bookKey == bookKey || to.bookKey == bookKey
}

@Serializable
internal data class NotebookState(
    val meanings: List<InkMeaning> = ReaderNotebook.defaultMeanings,
    val recentInks: List<String> = emptyList(),
    val voiceNotes: List<VoiceNote> = emptyList(),
    val trails: List<PassageTrail> = emptyList(),
    val pendingTrail: TrailEnd? = null,
)

internal fun notebookBookKey(bookId: String, connectionId: String?): String = "${connectionId.orEmpty()}|$bookId"

internal enum class NotebookKind(val label: String) {
    BOOKMARK("Bookmarks"),
    HIGHLIGHT("Highlights"),
    NOTE("Notes"),
    WORD("Words"),
    CLIP("Clips"),
    VOICE("Voice notes"),
}

internal sealed interface NotebookSource {
    data class Mark(val annotation: ReaderAnnotation) : NotebookSource
    data class Word(val entry: VocabEntry) : NotebookSource
    data class Voice(val note: VoiceNote) : NotebookSource
}

internal data class NotebookItem(
    val id: String,
    val kind: NotebookKind,
    val position: Double?,
    val chapter: String?,
    val createdAt: Long,
    val quote: String,
    val note: String,
    val colorHex: String?,
    val locatorJson: String?,
    val source: NotebookSource,
) {
    fun matches(filter: NotebookKind?): Boolean = when (filter) {
        null -> true
        NotebookKind.NOTE -> kind == NotebookKind.NOTE || note.isNotBlank()
        else -> kind == filter
    }
}

internal object ReaderNotebook {
    const val AHEAD_TOLERANCE = 0.001
    const val MAX_RECENT_INKS = 6

    val defaultMeanings = listOf(
        InkMeaning("#FFF59D", "Key idea", InkShape.CIRCLE),
        InkMeaning("#A5D6A7", "Character", InkShape.SQUARE),
        InkMeaning("#90CAF9", "Research", InkShape.TRIANGLE),
        InkMeaning("#F8BBD0", "Question", InkShape.DIAMOND),
    )

    private val json = Json { ignoreUnknownKeys = true }

    private val readingOrder: Comparator<NotebookItem> =
        compareBy<NotebookItem, Double?>(nullsLast<Double>()) { it.position }.thenBy { it.createdAt }

    fun build(
        annotations: List<ReaderAnnotation>,
        words: List<VocabEntry>,
        voices: List<VoiceNote>,
        chapters: List<ChapterMark>,
    ): List<NotebookItem> {
        val marks = annotations.distinctBy(ReaderAnnotation::id).filter { it.deletedAt == null }.map { mark ->
            val kind = when {
                AnnotationMedia.parse(mark.media) == AnnotationMedia.AUDIOBOOK -> NotebookKind.CLIP
                else -> when (AnnotationKind.parse(mark.kind)) {
                    AnnotationKind.BOOKMARK -> NotebookKind.BOOKMARK
                    AnnotationKind.NOTE -> NotebookKind.NOTE
                    AnnotationKind.HIGHLIGHT -> NotebookKind.HIGHLIGHT
                }
            }
            NotebookItem(
                id = mark.id,
                kind = kind,
                position = mark.totalProgression ?: locatorProgression(mark.locatorJson) ?: chapterStart(mark.chapterId, chapters),
                chapter = mark.chapterId,
                createdAt = mark.createdAt,
                quote = if (kind == NotebookKind.BOOKMARK) "" else mark.selectedText,
                note = mark.note,
                colorHex = mark.colorHex.takeIf { kind == NotebookKind.HIGHLIGHT || kind == NotebookKind.NOTE },
                locatorJson = mark.locatorJson,
                source = NotebookSource.Mark(mark),
            )
        }
        val saved = words.map { word ->
            NotebookItem(
                id = word.id,
                kind = NotebookKind.WORD,
                position = locatorProgression(word.locator)
                    ?: word.position.takeIf { word.locator != null || it > 0.0 }
                    ?: chapterStart(word.chapterTitle, chapters),
                chapter = word.chapterTitle,
                createdAt = word.lookedUpAt,
                quote = word.word,
                note = word.userNote.orEmpty(),
                colorHex = null,
                locatorJson = word.locator,
                source = NotebookSource.Word(word),
            )
        }
        val recorded = voices.map { voice ->
            NotebookItem(
                id = voice.id,
                kind = NotebookKind.VOICE,
                position = voice.position ?: chapterStart(voice.chapter, chapters),
                chapter = voice.chapter,
                createdAt = voice.createdAt,
                quote = voice.quote,
                note = "",
                colorHex = null,
                locatorJson = voice.locatorJson,
                source = NotebookSource.Voice(voice),
            )
        }
        return (marks + saved + recorded).sortedWith(readingOrder)
    }

    fun isAhead(item: NotebookItem, reading: Double): Boolean =
        item.position != null && item.position > reading + AHEAD_TOLERANCE

    fun filter(items: List<NotebookItem>, kind: NotebookKind?, meaningHex: String?): List<NotebookItem> =
        items.filter { item ->
            item.matches(kind) && (meaningHex == null || item.colorHex.equals(meaningHex, ignoreCase = true))
        }

    fun meaningFor(hex: String?, meanings: List<InkMeaning>): InkMeaning? =
        hex?.let { color -> meanings.firstOrNull { it.hex.equals(color, ignoreCase = true) } }

    fun recentInks(recent: List<String>, meanings: List<InkMeaning>, count: Int = 4): List<String> =
        (recent + meanings.map(InkMeaning::hex)).map { it.uppercase(Locale.ROOT) }.distinct().take(count)

    fun rememberInk(recent: List<String>, hex: String): List<String> {
        val color = hex.uppercase(Locale.ROOT)
        return (listOf(color) + recent.filterNot { it.equals(color, ignoreCase = true) }).take(MAX_RECENT_INKS)
    }

    fun pageReference(position: Double?, pageMarks: List<PageMark>): String? {
        position ?: return null
        val page = pageMarks.lastOrNull { it.start <= position + AHEAD_TOLERANCE }
        return page?.let { "p. ${it.label}" } ?: "${(position * 100).roundToInt().coerceIn(0, 100)}%"
    }

    fun positionLink(title: String, author: String?, item: NotebookItem): String? {
        val position = item.position?.takeIf { it.isFinite() }?.coerceIn(0.0, 1.0) ?: return null
        val locator = item.locatorJson?.let(::parseObject)
        val href = (locator?.get("href") as? JsonPrimitive)?.takeIf { it.isString }?.content
            ?.takeIf(SharedReadingLocation::validHref)
        val offset = ((locator?.get("locations") as? JsonObject)?.get("progression") as? JsonPrimitive)?.doubleOrNull
            ?.takeIf { it.isFinite() && it in 0.0..1.0 }
        return try {
            val location = SharedReadingLocation(
                format = "epub",
                progressionUnits = (position * 1_000_000).roundToLong(),
                href = href?.takeIf { offset != null },
                resourceProgressionUnits = offset?.takeIf { href != null }?.let { (it * 1_000_000).roundToLong() },
            )
            val payload = ListeningPositionPayload(
                positionMilliseconds = 0,
                durationMilliseconds = 0,
                title = title.trim().take(160),
                authors = listOfNotNull(author?.trim()?.take(100)?.takeIf { it.isNotEmpty() }),
                readingLocation = location,
            )
            ListeningPositionLink.shareUrl(payload)
        } catch (_: IllegalArgumentException) {
            null
        }
    }

    fun studyPacket(
        title: String,
        author: String?,
        items: List<NotebookItem>,
        meanings: List<InkMeaning>,
        pageMarks: List<PageMark>,
        recordings: Map<String, String>,
    ): String = buildString {
        append(title)
        author?.takeIf { it.isNotBlank() }?.let { append("\n").append(it) }
        append("\n")
        val ordered = items.sortedWith(readingOrder)
        var chapter: String? = null
        var first = true
        ordered.forEach { item ->
            val heading = item.chapter?.takeIf { it.isNotBlank() } ?: "Unplaced"
            if (first || heading != chapter) {
                append("\n## ").append(heading).append("\n")
                chapter = heading
                first = false
            }
            append("\n- ")
            val tags = listOfNotNull(
                item.kind.label.removeSuffix("s"),
                meaningFor(item.colorHex, meanings)?.label,
                pageReference(item.position, pageMarks),
            )
            append(tags.joinToString(" · "))
            val source = item.source
            when {
                source is NotebookSource.Word -> {
                    append("\n  ").append(source.entry.word)
                    source.entry.definitionSnapshot?.takeIf { it.isNotBlank() }?.let { append(" — ").append(it.lineSequence().first().trim()) }
                    source.entry.sentence.takeIf { it.isNotBlank() }?.let { append("\n  “").append(it.trim()).append("”") }
                }
                item.quote.isNotBlank() -> append("\n  “").append(item.quote.trim()).append("”")
            }
            if (item.note.isNotBlank()) append("\n  Note: ").append(item.note.trim())
            recordings[item.id]?.let { append("\n  Recording: ").append(it) }
            positionLink(title, author, item)?.let { append("\n  Open in Enve: ").append(it) }
        }
        append("\n")
    }

    private fun locatorProgression(locatorJson: String?): Double? =
        locatorJson?.let(::parseObject)
            ?.let { it["locations"] as? JsonObject }
            ?.let { it["totalProgression"] as? JsonPrimitive }
            ?.doubleOrNull
            ?.takeIf { it.isFinite() && it in 0.0..1.0 }

    private fun chapterStart(title: String?, chapters: List<ChapterMark>): Double? =
        title?.takeIf { it.isNotBlank() }?.let { name -> chapters.firstOrNull { it.title == name }?.start?.toDouble() }

    private fun parseObject(text: String): JsonObject? = try {
        json.parseToJsonElement(text) as? JsonObject
    } catch (_: IllegalArgumentException) {
        null
    }
}

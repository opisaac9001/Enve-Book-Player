package com.enve.hearth.journal

import com.enve.core.data.model.AnnotationKind
import com.enve.core.data.model.AnnotationMedia
import com.enve.core.data.model.AudiobookBookmark
import com.enve.core.data.model.Book
import com.enve.core.data.model.ReaderAnnotation
import com.enve.core.data.model.VocabEntry
import java.time.ZoneId

enum class RecapMomentKind { PASSAGE, LISTENING, WORD }

data class RecapMoment(
    val kind: RecapMomentKind,
    val book: Book,
    val annotation: ReaderAnnotation? = null,
    val word: VocabEntry? = null,
) {
    val id: String get() = when (kind) {
        RecapMomentKind.WORD -> "word:${checkNotNull(word).id}"
        else -> checkNotNull(annotation).id
    }
}

internal object RecapMomentPolicy {
    private const val QUOTE_LENGTH = 160
    private const val DEFINITION_LENGTH = 120

    fun select(
        period: ReadingRecapPeriod,
        zone: ZoneId,
        annotations: List<Pair<Book, List<ReaderAnnotation>>>,
        words: List<Pair<Book, List<VocabEntry>>> = emptyList(),
    ): List<RecapMoment> {
        val inPeriod = annotations.flatMap { (book, entries) ->
            entries
                .filter { it.deletedAt == null && ReadingHistory.day(it.createdAt, zone) in period }
                .map { book to it }
        }
        val passage = inPeriod
            .filter { (_, annotation) ->
                AnnotationMedia.parse(annotation.media) != AnnotationMedia.AUDIOBOOK &&
                    AnnotationKind.parse(annotation.kind) != AnnotationKind.BOOKMARK &&
                    annotation.selectedText.isNotBlank()
            }
            .maxWithOrNull(compareBy<Pair<Book, ReaderAnnotation>>({ it.second.note.isNotBlank() }, { it.second.createdAt }))
        val listening = inPeriod
            .filter { (_, annotation) ->
                AnnotationMedia.parse(annotation.media) == AnnotationMedia.AUDIOBOOK || annotation.audioPositionMs != null
            }
            .maxByOrNull { it.second.createdAt }
        val word = words
            .flatMap { (book, entries) ->
                entries
                    .filter { it.word.isNotBlank() && ReadingHistory.day(it.lookedUpAt, zone) in period }
                    .map { book to it }
            }
            .maxWithOrNull(compareBy<Pair<Book, VocabEntry>>({ !it.second.userNote.isNullOrBlank() }, { it.second.lookedUpAt }))
        return listOfNotNull(
            passage?.let { RecapMoment(RecapMomentKind.PASSAGE, it.first, it.second) },
            listening?.let { RecapMoment(RecapMomentKind.LISTENING, it.first, it.second) },
            word?.let { RecapMoment(RecapMomentKind.WORD, it.first, word = it.second) },
        )
    }

    fun savedWordsFor(book: Book, entries: List<VocabEntry>): List<VocabEntry> =
        entries.filter { it.bookStableId == book.id || it.bookStableId == book.uniqueKey }

    fun label(moment: RecapMoment): String = when (moment.kind) {
        RecapMomentKind.PASSAGE -> "Favorite passage"
        RecapMomentKind.LISTENING -> "Listening bookmark"
        RecapMomentKind.WORD -> "Saved word"
    }

    fun text(moment: RecapMoment): String = when (moment.kind) {
        RecapMomentKind.PASSAGE -> {
            val selected = checkNotNull(moment.annotation).selectedText.trim()
            "“${selected.take(QUOTE_LENGTH).trimEnd()}${if (selected.length > QUOTE_LENGTH) "…" else ""}”"
        }
        RecapMomentKind.LISTENING -> {
            val annotation = checkNotNull(moment.annotation)
            annotation.note.trim().ifEmpty {
                annotation.audioPositionMs?.let { "Bookmark at ${AudiobookBookmark.formatTime(it / 1_000L)}" } ?: "Bookmark"
            }
        }
        RecapMomentKind.WORD -> {
            val entry = checkNotNull(moment.word)
            val definition = entry.definitionSnapshot?.lineSequence()?.map(String::trim)?.firstOrNull(String::isNotEmpty)
            val gloss = definition?.let { "${it.take(DEFINITION_LENGTH).trimEnd()}${if (it.length > DEFINITION_LENGTH) "…" else ""}" }
            listOfNotNull(entry.word.trim(), gloss).joinToString(" — ")
        }
    }

    fun shareLine(moment: RecapMoment): String = "${label(moment)}: ${text(moment)} (${moment.book.title})"
}

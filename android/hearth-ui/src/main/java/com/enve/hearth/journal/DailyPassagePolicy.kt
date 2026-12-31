package com.enve.hearth.journal

import com.enve.core.data.local.DailyPassagePreferences
import com.enve.core.data.local.DailyPassageSource
import com.enve.core.data.model.AnnotationKind
import com.enve.core.data.model.AnnotationMedia
import com.enve.core.data.model.Book
import com.enve.core.data.model.ReaderAnnotation
import java.time.LocalDate
import java.time.Month
import java.time.ZoneId

data class DailyPassage(
    val book: Book,
    val annotation: ReaderAnnotation,
    val yearsAgo: Int? = null,
) {
    val id: String get() = annotation.id
    val text: String get() = annotation.selectedText.trim()
    val exactLocation: Boolean get() = DailyPassagePolicy.hasExactLocation(annotation)
}

object DailyPassagePolicy {
    private const val FNV_OFFSET = -0x340d631b7bdddcdbL
    private const val FNV_PRIME = 0x100000001b3L

    fun eligible(annotation: ReaderAnnotation): Boolean =
        annotation.deletedAt == null &&
            annotation.audioPositionMs == null &&
            AnnotationMedia.parse(annotation.media) != AnnotationMedia.AUDIOBOOK &&
            AnnotationKind.parse(annotation.kind) != AnnotationKind.BOOKMARK &&
            annotation.selectedText.isNotBlank()

    fun hasExactLocation(annotation: ReaderAnnotation): Boolean = when (AnnotationMedia.parse(annotation.media)) {
        AnnotationMedia.EPUB -> !annotation.locatorJson.isNullOrBlank() || !annotation.cfi.isNullOrBlank()
        AnnotationMedia.PDF -> annotation.pdfPage != null
        AnnotationMedia.CBZ -> annotation.cbzPage != null
        AnnotationMedia.AUDIOBOOK -> annotation.audioPositionMs != null
    }

    fun select(
        preferences: DailyPassagePreferences,
        day: LocalDate,
        zone: ZoneId,
        entries: List<Pair<Book, List<ReaderAnnotation>>>,
    ): DailyPassage? {
        if (preferences.source == DailyPassageSource.QUOTES || preferences.dismissedOn(day)) return null
        return entries.asSequence()
            .filter { (book, _) -> book.uniqueKey !in preferences.excludedBookKeys }
            .flatMap { (book, annotations) -> annotations.asSequence().map { book to it } }
            .filter { (_, annotation) -> eligible(annotation) && annotation.id !in preferences.excludedPassageIds }
            .distinctBy { (_, annotation) -> annotation.id }
            .mapNotNull { (book, annotation) ->
                if (preferences.source == DailyPassageSource.ON_THIS_DAY) {
                    yearsAgo(ReadingHistory.day(annotation.createdAt, zone), day)?.let { DailyPassage(book, annotation, it) }
                } else {
                    DailyPassage(book, annotation)
                }
            }
            .minWithOrNull(compareBy<DailyPassage>({ rank(preferences.seed, day, it.id) }, { it.id }))
    }

    fun confirm(
        passage: DailyPassage,
        preferences: DailyPassagePreferences,
        book: Book?,
        annotations: List<ReaderAnnotation>,
    ): DailyPassage? {
        if (book == null || book.uniqueKey in preferences.excludedBookKeys) return null
        if (passage.id in preferences.excludedPassageIds) return null
        val current = annotations.firstOrNull { it.id == passage.id }?.takeIf(::eligible) ?: return null
        return passage.copy(book = book, annotation = current)
    }

    fun yearsAgo(created: LocalDate, today: LocalDate): Int? {
        val years = today.year - created.year
        if (years <= 0) return null
        val sameDay = created.month == today.month && created.dayOfMonth == today.dayOfMonth
        val leapDay = created.month == Month.FEBRUARY && created.dayOfMonth == 29 &&
            today.month == Month.FEBRUARY && today.dayOfMonth == 28 && !today.isLeapYear
        return years.takeIf { sameDay || leapDay }
    }

    fun rank(seed: String, day: LocalDate, id: String): Long =
        "$seed|$day|$id".fold(FNV_OFFSET) { hash, char -> (hash xor char.code.toLong()) * FNV_PRIME }
}

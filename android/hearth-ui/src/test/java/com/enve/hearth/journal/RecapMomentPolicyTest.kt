package com.enve.hearth.journal

import com.enve.core.data.model.AnnotationKind
import com.enve.core.data.model.AnnotationMedia
import com.enve.core.data.model.Book
import com.enve.core.data.model.BookSource
import com.enve.core.data.model.ReaderAnnotation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.YearMonth
import java.time.ZoneOffset

class RecapMomentPolicyTest {
    private val november = ReadingRecapPeriod.Month(YearMonth.of(2026, 11))
    private val ebook = Book(id = "e", title = "Piranesi", source = BookSource.LOCAL)
    private val audiobook = Book(id = "a", title = "Circe", source = BookSource.LOCAL)

    @Test
    fun favoritePassagePrefersAnnotatedHighlightsInsideThePeriod() {
        val moments = RecapMomentPolicy.select(
            november,
            ZoneOffset.UTC,
            listOf(
                ebook to listOf(
                    annotation("plain", "2026-11-20T10:00:00Z", text = "The Beauty of the House"),
                    annotation("noted", "2026-11-03T10:00:00Z", text = "is immeasurable", note = "Read aloud"),
                    annotation("october", "2026-10-31T23:00:00Z", text = "earlier", note = "old"),
                    annotation("deleted", "2026-11-25T10:00:00Z", text = "gone", note = "x", deletedAt = 1L),
                    annotation("mark", "2026-11-26T10:00:00Z", text = "page", note = "y", kind = AnnotationKind.BOOKMARK),
                ),
            ),
        )

        assertEquals(listOf(RecapMoment(RecapMomentKind.PASSAGE, ebook, moments.single().annotation)), moments)
        assertEquals("noted", moments.single().id)
        assertEquals("“is immeasurable”", RecapMomentPolicy.text(moments.single()))
    }

    @Test
    fun listeningBookmarkIsTheLatestAudioMomentAndReadsItsPosition() {
        val moments = RecapMomentPolicy.select(
            november,
            ZoneOffset.UTC,
            listOf(
                audiobook to listOf(
                    annotation("early", "2026-11-02T10:00:00Z", media = AnnotationMedia.AUDIOBOOK, kind = AnnotationKind.BOOKMARK, audioMs = 60_000L),
                    annotation("late", "2026-11-28T10:00:00Z", media = AnnotationMedia.AUDIOBOOK, kind = AnnotationKind.BOOKMARK, audioMs = 3_723_000L),
                ),
            ),
        )

        val moment = moments.single()
        assertEquals(RecapMomentKind.LISTENING, moment.kind)
        assertEquals("late", moment.id)
        assertTrue(RecapMomentPolicy.text(moment).startsWith("Bookmark at "))
        assertEquals("Listening bookmark: ${RecapMomentPolicy.text(moment)} (Circe)", RecapMomentPolicy.shareLine(moment))
    }

    @Test
    fun noMomentsWhenNothingWasSavedThatMonth() {
        assertTrue(RecapMomentPolicy.select(november, ZoneOffset.UTC, listOf(ebook to emptyList())).isEmpty())
    }

    private fun annotation(
        id: String,
        created: String,
        text: String = "",
        note: String = "",
        media: AnnotationMedia = AnnotationMedia.EPUB,
        kind: AnnotationKind = AnnotationKind.HIGHLIGHT,
        audioMs: Long? = null,
        deletedAt: Long? = null,
    ) = ReaderAnnotation(
        id = id,
        bookId = "book",
        kind = kind.name,
        media = media.name,
        audioPositionMs = audioMs,
        selectedText = text,
        note = note,
        createdAt = Instant.parse(created).toEpochMilli(),
        deletedAt = deletedAt,
    )
}

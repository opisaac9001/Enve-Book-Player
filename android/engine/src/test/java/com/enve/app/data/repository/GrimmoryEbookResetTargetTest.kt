package com.enve.app.data.repository

import com.enve.app.data.remote.dto.AudiobookProgressDto
import com.enve.app.data.remote.dto.BookDetailDto
import com.enve.app.data.remote.dto.BookFileDto
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GrimmoryEbookResetTargetTest {
    private fun file(id: String, type: String, primary: Boolean = false) =
        BookFileDto(id = id, bookType = type, isPrimary = primary)

    private fun detail(
        primary: BookFileDto?,
        alternates: List<BookFileDto> = emptyList(),
        lastReadTime: String? = null,
        audiobookProgress: AudiobookProgressDto? = null,
    ) = BookDetailDto(
        id = "42",
        title = "Fixture",
        primaryFile = primary,
        files = listOfNotNull(primary) + alternates,
        lastReadTime = lastReadTime,
        audiobookProgress = audiobookProgress,
    )

    @Test
    fun soleEbookFileResolvesWithServerBaseline() {
        val readAt = "2026-12-01T10:00:00Z"
        val target = detail(file("501", "EPUB", primary = true), lastReadTime = readAt)
            .assessEbookResetTarget(preferredFileId = null)

        val sole = target as GrimmoryEbookResetAssessment.SoleFile
        assertEquals("501", sole.fileId)
        assertEquals(readAt, sole.revision.lastReadTime)
    }

    @Test
    fun audiobookSiblingHoldsTheResetButKeepsTheLocalReset() {
        val held = detail(file("501", "EPUB", primary = true), listOf(file("502", "AUDIOBOOK")))
            .assessEbookResetTarget(preferredFileId = "501")

        assertTrue(held is GrimmoryEbookResetAssessment.Held)
    }

    @Test
    fun sameTypeSiblingAndOtherEbookSiblingAreHeldAsMixed() {
        val twins = detail(file("501", "EPUB", primary = true), listOf(file("502", "EPUB")))
            .assessEbookResetTarget(preferredFileId = "501")
        val formats = detail(file("501", "EPUB", primary = true), listOf(file("503", "PDF")))
            .assessEbookResetTarget(preferredFileId = "501")

        assertTrue(twins is GrimmoryEbookResetAssessment.Held)
        assertTrue(formats is GrimmoryEbookResetAssessment.Held)
    }

    @Test
    fun titleLevelAudiobookProgressHoldsTheReset() {
        val held = detail(
            file("501", "EPUB", primary = true),
            audiobookProgress = AudiobookProgressDto(positionMs = 120_000L),
        ).assessEbookResetTarget(preferredFileId = "501")

        assertTrue(held is GrimmoryEbookResetAssessment.Held)
    }

    @Test
    fun missingOrReplacedFileNeverFallsThroughToAnotherTarget() {
        val gone = detail(file("502", "AUDIOBOOK", primary = true))
            .assessEbookResetTarget(preferredFileId = "501")
        val replaced = detail(file("601", "EPUB", primary = true))
            .assessEbookResetTarget(preferredFileId = "501")

        assertTrue(gone is GrimmoryEbookResetAssessment.Held)
        assertTrue(replaced is GrimmoryEbookResetAssessment.Held)
    }

    @Test
    fun staleLocalFormatIsHeldInsteadOfRetargeted() {
        val held = detail(file("501", "EPUB", primary = true))
            .assessEbookResetTarget(preferredFileId = null, preferredType = "PDF")

        assertTrue(held is GrimmoryEbookResetAssessment.Held)
    }
}

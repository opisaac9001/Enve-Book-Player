package com.enve.envelibrary.history

import com.enve.core.data.model.AppMediaType
import com.enve.envelibrary.dto.EnveBookFileDto
import com.enve.envelibrary.dto.EnveMediaOverlayDto
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class EnveLibraryHistoryTest {
    private val audio = EnveBookFileDto(id = 1, format = "m4b", role = "content")
    private val extraAudio = EnveBookFileDto(id = 2, format = "mp3", role = "content")
    private val epub = EnveBookFileDto(id = 3, format = "epub", role = "primary")
    private val pdf = EnveBookFileDto(id = 4, format = "pdf", role = "content")
    private val narrated = EnveBookFileDto(id = 5, format = "epub", role = "content", mediaOverlay = EnveMediaOverlayDto(available = true))

    @Test
    fun plainBookCoversAudioAndPreferredEbookOnly() {
        assertEquals(
            mapOf(1 to AppMediaType.AUDIOBOOK, 2 to AppMediaType.AUDIOBOOK, 3 to AppMediaType.EBOOK),
            enveHistoryFiles("10", listOf(audio, extraAudio, epub, pdf)),
        )
    }

    @Test
    fun narratedEditionIsPreferredWhenAudioExists() {
        assertEquals(5, enveHistoryFiles("10", listOf(audio, epub, narrated)).entries.single { it.value == AppMediaType.EBOOK }.key)
    }

    @Test
    fun namedEbookEditionNeverIncludesOtherFormats() {
        assertEquals(mapOf(4 to AppMediaType.EBOOK), enveHistoryFiles("10_ebook_4", listOf(audio, epub, pdf)))
        assertEquals(emptyMap<Int, AppMediaType>(), enveHistoryFiles("10_ebook_1", listOf(audio, epub, pdf)))
    }

    @Test
    fun audioHistoryFilePrefersContentRoleAndIgnoresEbooks() {
        assertEquals(1, enveAudioHistoryFile(listOf(epub, audio, extraAudio))?.id)
        assertNull(enveAudioHistoryFile(listOf(epub, pdf)))
    }
}

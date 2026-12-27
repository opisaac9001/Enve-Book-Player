package com.enve.bookorbit

import com.enve.bookorbit.dto.BookOrbitFileDto
import com.enve.bookorbit.dto.BookOrbitMediaOverlayDto
import com.enve.core.reader.EpubBridgeCheckpoint
import com.enve.core.reader.EpubBridgeCheckpointCodec
import com.enve.core.reader.ReaderEngineKind
import org.junit.Assert.*
import org.junit.Test

class BookOrbitMixedFormatTest {
    private val audio = BookOrbitFileDto(410, "mp3", "primary")
    private val plain = BookOrbitFileDto(411, "epub", "content")
    private val narrated = BookOrbitFileDto(412, "epub", "content", mediaOverlay = BookOrbitMediaOverlayDto(true))

    @Test fun mixedFormatsPreferNarratedEpubRegardlessOfFileOrder() {
        for (files in listOf(listOf(audio, plain, narrated), listOf(narrated, audio, plain), listOf(plain, narrated, audio))) {
            assertEquals(narrated, preferredBookOrbitEbook(files))
        }
        assertEquals(narrated, preferredBookOrbitEbook(listOf(audio, plain.copy(role = "primary"), narrated)))
    }

    @Test fun supplementAndNonEpubOverlaysDoNotOverrideReadableContent() {
        assertEquals(plain, preferredBookOrbitEbook(listOf(audio, narrated.copy(role = "supplemental"), plain)))
        val primary = plain.copy(role = "primary")
        assertEquals(primary, preferredBookOrbitEbook(listOf(audio, primary, narrated.copy(format = "pdf"))))
        assertEquals(primary, preferredBookOrbitEbook(listOf(primary, narrated)))
        assertNull(preferredBookOrbitEbook(listOf(audio)))
        assertEquals(plain, preferredBookOrbitEbook(listOf(audio, plain)))
    }

    @Test fun readingWritesRemainPinnedToTheFileActuallyOpened() {
        val checkpoint = EpubBridgeCheckpoint(
            publicationSha256 = "plain-publication", providerFileId = "411", observedAt = 1L,
            sourceEngine = ReaderEngineKind.FOLIATE, epubCfi = "epubcfi(/6/8!/4/2:10)",
        )
        assertEquals(411, bookOrbitActiveEpubFileId(EpubBridgeCheckpointCodec.encode(checkpoint)))
        assertEquals(412, preferredBookOrbitEbook(listOf(audio, plain, narrated))?.id)
        assertNull(bookOrbitActiveEpubFileId(null))
    }

    @Test fun remoteReadingPositionRetainsItsFileIdentityAndObservationTime() {
        val snapshot = bookOrbitEbookSnapshot("epubcfi(/6/2!/4/2:10)", 42.0, 100L, 412)!!
        assertEquals(412, bookOrbitActiveEpubFileId(snapshot.locatorJson))
        assertEquals(100L, snapshot.updatedAt)
        assertEquals("epubcfi(/6/2!/4/2:10)", bookOrbitFoliateCfi(snapshot.locatorJson))
    }

    @Test fun untouchedServerProgressDoesNotResetAnExistingReaderPosition() {
        assertNull(bookOrbitEbookSnapshot(null, 0.0, null, 412))
        assertNull(bookOrbitEbookSnapshot(null, null, null, 412))
        assertEquals(0f, bookOrbitEbookSnapshot(null, 0.0, 100L, 412)!!.percentage)
        assertEquals(0.42f, bookOrbitEbookSnapshot(null, 42.0, null, 412)!!.percentage, 0.0001f)
        assertNotNull(bookOrbitEbookSnapshot("epubcfi(/6/8!/4/2:10)", 0.0, null, 412))
    }
}

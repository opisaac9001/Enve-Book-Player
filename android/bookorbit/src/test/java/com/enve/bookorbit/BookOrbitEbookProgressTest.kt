package com.enve.bookorbit

import com.enve.bookorbit.dto.BookOrbitEbookProgressRequest
import com.enve.bookorbit.dto.BookOrbitFileProgressDto
import com.enve.core.reader.EpubBridgeCheckpoint
import com.enve.core.reader.EpubBridgeCheckpointCodec
import com.enve.core.reader.ReaderEngineKind
import com.enve.core.reader.EpubNarrationPosition
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class BookOrbitEbookProgressTest {
    private val transportJson = Json {
        ignoreUnknownKeys = true
        isLenient = true
        coerceInputValues = true
        encodeDefaults = true
    }

    @Test
    fun mostRecentNarrationUsesItsOwnChapterAndTime() {
        val progress = BookOrbitFileProgressDto(
            cfi = "epubcfi(/6/6!/4/2:10)", percentage = 85.0, positionSeconds = 24.5,
            textUpdatedAt = "2026-12-04T12:00:00Z", narrationUpdatedAt = "2026-12-04T12:01:00Z",
            mediaOverlayFragment = "EPUB/one.xhtml#s3", mediaOverlaySectionIndex = 0,
        )
        val snapshot = progress.toEbookSnapshot(412)!!
        assertEquals(0.85f, snapshot.percentage, 0.0001f)
        assertEquals(bookOrbitDateMillis(progress.narrationUpdatedAt), snapshot.updatedAt)
        assertEquals(EpubNarrationPosition(0, "s3", 24500), EpubBridgeCheckpointCodec.narration(snapshot.locatorJson))
        val anchorOnly = progress.copy(positionSeconds = null)
            .toEbookSnapshot(412)!!
        assertEquals(EpubNarrationPosition(0, "s3"), EpubBridgeCheckpointCodec.narration(anchorOnly.locatorJson))
        val alignedText = progress.copy(positionSeconds = null, narrationUpdatedAt = progress.textUpdatedAt)
            .toEbookSnapshot(412)!!
        assertEquals(EpubNarrationPosition(0, "s3", prefersTextAnchor = true),
            EpubBridgeCheckpointCodec.narration(alignedText.locatorJson))
        val newerText = progress.copy(textUpdatedAt = "2026-12-04T12:02:00Z").toEbookSnapshot(412)!!
        assertNull(EpubBridgeCheckpointCodec.narration(newerText.locatorJson))
        assertEquals(progress.cfi, bookOrbitFoliateCfi(newerText.locatorJson))
    }

    @Test
    fun onlyNarrationWritesCarryBookOrbitNarrationFields() {
        val text = EpubBridgeCheckpoint(
            publicationSha256 = "fixture", providerFileId = "412", observedAt = 1L,
            sourceEngine = ReaderEngineKind.READIUM, href = "EPUB/two.xhtml",
        )
        fun body(checkpoint: EpubBridgeCheckpoint) = transportJson.parseToJsonElement(
            transportJson.encodeToString(bookOrbitEbookProgressRequest(0.85f, EpubBridgeCheckpointCodec.encode(checkpoint))),
        ).jsonObject
        val narrated = body(text.copy(narration = EpubNarrationPosition(1, "s5", 102500)))
        assertEquals("narration", narrated.getValue("source").jsonPrimitive.content)
        assertEquals("EPUB/two.xhtml#s5", narrated.getValue("mediaOverlayFragment").jsonPrimitive.content)
        assertEquals("1", narrated.getValue("mediaOverlaySectionIndex").jsonPrimitive.content)
        assertEquals("102.5", narrated.getValue("positionSeconds").jsonPrimitive.content)
        assertEquals(setOf("percentage"), body(text).keys)
    }

    @Test
    fun serverCfiSurvivesCacheRestoreAndUpload() {
        val cfi = "epubcfi(/6/8!/4/2:10)"
        val cached = bookOrbitEpubLocator(cfi, 0.42f)
        val checkpoint = EpubBridgeCheckpointCodec.fromReadiumLocator(
            cached, "publication", "34", 1L, 0L, 500L,
        )!!
        assertEquals(ReaderEngineKind.FOLIATE, checkpoint.sourceEngine)
        assertEquals(cfi, checkpoint.epubCfi)
        assertEquals(cfi, bookOrbitFoliateCfi(cached))
        assertEquals(cfi, bookOrbitFoliateCfi(EpubBridgeCheckpointCodec.encode(checkpoint)))
        assertNull(checkpoint.forPublication("different-publication", "34").epubCfi)
    }

    @Test
    fun missingOrPartialServerCfiDoesNotBecomeAnExactLocation() {
        for (cfi in listOf(null, "epubcfi(/4/2:10)", "invalid")) {
            assertNull(bookOrbitFoliateCfi(bookOrbitEpubLocator(cfi, 0.42f)))
        }
    }

    @Test
    fun foliateCheckpointWritesItsExactCfi() {
        val cfi = bookOrbitFoliateCfi(
            EpubBridgeCheckpointCodec.encode(
                EpubBridgeCheckpoint(
                    publicationSha256 = "hash",
                    providerFileId = "42",
                    observedAt = 1L,
                    sourceEngine = ReaderEngineKind.FOLIATE,
                    href = "Text/chapter.xhtml",
                    epubCfi = "epubcfi(/6/8!/4/2:10)",
                ),
            ),
        )
        val payload = Json.parseToJsonElement(
            Json.encodeToString(BookOrbitEbookProgressRequest(percentage = 42.0, cfi = cfi)),
        ).jsonObject

        assertEquals("epubcfi(/6/8!/4/2:10)", payload.getValue("cfi").jsonPrimitive.content)
    }

    @Test
    fun aPercentageOnlyWriteOmitsCfiInsteadOfErasingTheServerAnchor() {
        val payload = Json.parseToJsonElement(
            transportJson.encodeToString(
                BookOrbitEbookProgressRequest.serializer(),
                BookOrbitEbookProgressRequest(percentage = 42.0),
            ),
        ).jsonObject

        assertFalse(payload.containsKey("cfi"))
        assertEquals(42.0, payload.getValue("percentage").jsonPrimitive.content.toDouble(), 0.0001)
    }

    @Test
    fun anExactWriteStillCarriesItsCfi() {
        val payload = Json.parseToJsonElement(
            transportJson.encodeToString(
                BookOrbitEbookProgressRequest.serializer(),
                BookOrbitEbookProgressRequest(percentage = 42.0, cfi = "epubcfi(/6/8!/4/2:10)"),
            ),
        ).jsonObject

        assertEquals("epubcfi(/6/8!/4/2:10)", payload.getValue("cfi").jsonPrimitive.content)
    }

    @Test
    fun aPercentageOnlyPullDoesNotClaimAnExactPosition() {
        for (serverCfi in listOf(null, "", "epubcfi(/4/2:10)", "invalid")) {
            val snapshot = bookOrbitEbookSnapshot(serverCfi, 42.0, 500L, 42)!!
            assertNull(bookOrbitFoliateCfi(snapshot.locatorJson))
            assertNull(snapshot.epubCfi)
            assertEquals(0.42f, snapshot.percentage, 0.0001f)
            assertEquals(500L, snapshot.updatedAt!!)
        }
    }

    @Test
    fun percentageOnlyFileProgressRetainsTheEditionAndTimestampWithoutAnExactAnchor() {
        val saved = transportJson.decodeFromString<BookOrbitFileProgressDto>(
            """{"bookFileId":42,"percentage":22,"cfi":null,"textUpdatedAt":"2026-12-26T09:30:00Z"}""",
        ).toEbookSnapshot(42)!!

        assertEquals(0.22f, saved.percentage, 0.0001f)
        assertEquals(42, bookOrbitActiveEpubFileId(saved.locatorJson))
        assertEquals(saved.updatedAt, com.enve.core.data.local.readerLocatorTime(saved.locatorJson))
        assertNull(saved.epubCfi)
        assertNull(bookOrbitFoliateCfi(saved.locatorJson))
        val checkpoint = EpubBridgeCheckpointCodec.fromReadiumLocator(saved.locatorJson!!, "publication", "42", 1L, 0L, 0L)!!
        assertEquals(0.22, checkpoint.totalProgression!!, 0.0001)
    }

    @Test
    fun anExactServerCfiBecomesTheSnapshotLocator() {
        val snapshot = bookOrbitEbookSnapshot("epubcfi(/6/8!/4/2:10)", 42.0, 500L, 42)!!

        assertEquals("epubcfi(/6/8!/4/2:10)", snapshot.epubCfi)
        assertEquals("epubcfi(/6/8!/4/2:10)", bookOrbitFoliateCfi(snapshot.locatorJson))
    }

    @Test
    fun readiumAndRawCfisAreNotClaimedAsFoliateLocations() {
        val readium = EpubBridgeCheckpointCodec.encode(
            EpubBridgeCheckpoint(
                publicationSha256 = "hash",
                observedAt = 1L,
                sourceEngine = ReaderEngineKind.READIUM,
                epubCfi = "epubcfi(/6/8!/4/2:10)",
            ),
        )

        assertNull(bookOrbitFoliateCfi(readium))
        assertNull(bookOrbitFoliateCfi("epubcfi(/6/8!/4/2:10)"))
    }
}

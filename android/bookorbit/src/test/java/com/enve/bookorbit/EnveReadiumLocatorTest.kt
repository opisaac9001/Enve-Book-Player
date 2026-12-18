package com.enve.bookorbit

import com.enve.bookorbit.dto.BookOrbitFileDto
import com.enve.bookorbit.dto.EnveReadingNarration
import com.enve.bookorbit.dto.EnveReadingProgress
import com.enve.bookorbit.dto.EnveReadingProgressRequest
import com.enve.bookorbit.dto.EnveReadingText
import com.enve.bookorbit.sync.BookOrbitProgressDecision
import com.enve.bookorbit.sync.BookOrbitProgressResolver
import com.enve.core.reader.EpubBridgeCheckpoint
import com.enve.core.reader.EpubBridgeCheckpointCodec
import com.enve.core.reader.ReaderEngineKind
import com.enve.core.reader.ReaderTextQuote
import com.enve.core.reader.sanitizeReadiumLocator
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import org.junit.Assert.*
import org.junit.Test
import java.time.Instant

class EnveReadiumLocatorTest {
    private val now = "2026-12-12T17:00:00Z"
    private val timestamp = Instant.parse(now).toEpochMilli()
    private val epub = BookOrbitFileDto(42, "epub", "primary")
    private val pdf = BookOrbitFileDto(84, "pdf", "content")
    private val json = Json { encodeDefaults = true }
    private val serverLocator = Json.parseToJsonElement(
        """{"href":"OEBPS/chapter one.xhtml","type":"application/xhtml+xml","locations":{"totalProgression":0.65,"cssSelector":"#p12"},"text":{"highlight":"highlight"}}""",
    ).jsonObject

    @Test fun checkpointWritesShipSanitizedReadiumLocatorsWithoutEnginePrivateData() {
        val native = """{"href":"./OEBPS/chapter%20one.xhtml#top","type":"text/html","locations":{"progression":0.25,"totalProgression":0.65,"position":12,"cssSelector":"#p12","fragments":["f1","epubcfi(/6/4)","k=v",""],"domRange":{"start":{"cssSelector":"p","textNodeIndex":0}}},"text":{"before":"before","highlight":"highlight","after":"after"}}"""
        val checkpoint = EpubBridgeCheckpoint(
            publicationSha256 = "sha",
            providerFileId = "42",
            observedAt = timestamp,
            sourceEngine = ReaderEngineKind.READIUM,
            href = "OEBPS/chapter one.xhtml",
            cssSelector = "#p12",
            resourceProgression = 0.25,
            totalProgression = 0.65,
            textQuote = ReaderTextQuote("highlight", "before", "after"),
            nativeReadiumLocatorJson = native,
        )
        val write = epub.readingWrite(0.65f, EpubBridgeCheckpointCodec.encode(checkpoint), null, timestamp)
        assertEquals("text", write.kind)
        assertEquals(65.0, write.percentage, 0.0001)
        assertEquals(now, write.editedAt)
        val locator = requireNotNull(write.text?.locator)
        assertEquals("OEBPS/chapter one.xhtml", locator["href"]?.jsonPrimitive?.content)
        assertEquals("text/html", locator["type"]?.jsonPrimitive?.content)
        val locations = requireNotNull(locator["locations"]).jsonObject
        assertEquals(0.25, requireNotNull(locations["progression"]).jsonPrimitive.double, 0.0)
        assertEquals(0.65, requireNotNull(locations["totalProgression"]).jsonPrimitive.double, 0.0)
        assertEquals("12", locations["position"]?.jsonPrimitive?.content)
        assertEquals("#p12", locations["cssSelector"]?.jsonPrimitive?.content)
        assertEquals(listOf("f1"), requireNotNull(locations["fragments"]).jsonArray.map { it.jsonPrimitive.content })
        assertEquals("highlight", locator["text"]?.jsonObject?.get("highlight")?.jsonPrimitive?.content)
        val wire = json.encodeToString(EnveReadingProgressRequest(listOf(write)))
        for (leak in listOf("domRange", "epubcfi", "providerFileId", "observedAt", "publicationSha256", "enveNarration", "enveSourceEngine")) {
            assertFalse(leak, wire.contains(leak))
        }

        val derived = epub.readingWrite(
            0.65f,
            EpubBridgeCheckpointCodec.encode(checkpoint.copy(nativeReadiumLocatorJson = null)),
            null,
            timestamp,
        )
        val fallback = requireNotNull(derived.text?.locator)
        assertEquals("OEBPS/chapter one.xhtml", fallback["href"]?.jsonPrimitive?.content)
        assertEquals("application/xhtml+xml", fallback["type"]?.jsonPrimitive?.content)
        assertNull(fallback["locations"]?.jsonObject?.get("domRange"))
    }

    @Test fun serverLocatorsRoundTripThroughLocalSnapshotsWithoutStaleCfisWinning() {
        val saved = EnveReadingProgress(
            42, 65.0, now,
            EnveReadingText(locator = serverLocator),
            EnveReadingNarration(),
        )
        val snapshot = requireNotNull(saved.snapshot())
        assertNull(snapshot.epubCfi)
        assertEquals(0.65f, snapshot.percentage, 0.0001f)
        assertEquals(timestamp, snapshot.updatedAt)
        assertEquals(42, bookOrbitActiveEpubFileId(snapshot.locatorJson))
        val local = Json.parseToJsonElement(requireNotNull(snapshot.locatorJson)).jsonObject
        assertEquals("OEBPS/chapter one.xhtml", local["href"]?.jsonPrimitive?.content)
        assertEquals(timestamp, requireNotNull(local["observedAt"]).jsonPrimitive.long)
        val locations = requireNotNull(local["locations"]).jsonObject
        assertEquals(0.65, requireNotNull(locations["totalProgression"]).jsonPrimitive.double, 0.0)
        assertEquals("#p12", locations["cssSelector"]?.jsonPrimitive?.content)
        assertNull(locations["cfi"])

        val retry = epub.readingWrite(snapshot.percentage, snapshot.locatorJson, null, timestamp + 1_000)
        assertEquals(now, retry.editedAt)
        assertEquals(serverLocator, retry.text?.locator)

        val refreshed = requireNotNull(saved.copy(updatedAt = "2026-12-12T17:01:00Z").snapshot())
        assertEquals(BookOrbitProgressDecision.NONE, BookOrbitProgressResolver.resolve(
            localPercentage = snapshot.percentage, localUpdatedAt = snapshot.updatedAt,
            remotePercentage = refreshed.percentage, remoteUpdatedAt = refreshed.updatedAt,
            localLocator = snapshot.locatorJson, remoteLocator = refreshed.locatorJson, nativeLibrary = true,
        ))
        val movedLocator = JsonObject(serverLocator + ("locations" to buildJsonObject {
            put("totalProgression", 0.65)
            put("cssSelector", "#p99")
        }))
        val moved = requireNotNull(saved.copy(
            updatedAt = "2026-12-12T17:01:00Z",
            text = saved.text.copy(locator = movedLocator),
        ).snapshot())
        assertEquals(BookOrbitProgressDecision.PULL, BookOrbitProgressResolver.resolve(
            localPercentage = snapshot.percentage, localUpdatedAt = snapshot.updatedAt,
            remotePercentage = moved.percentage, remoteUpdatedAt = moved.updatedAt,
            localLocator = snapshot.locatorJson, remoteLocator = moved.locatorJson, nativeLibrary = true,
        ))
    }

    @Test fun narrationStaysIndependentOfTheReadiumTextAnchor() {
        val narrated = EnveReadingProgress(
            42, 65.0, now,
            EnveReadingText(locator = serverLocator, updatedAt = now),
            EnveReadingNarration(
                seconds = 12.5,
                fragment = "OEBPS/chapter one.xhtml#f1",
                sectionIndex = 3,
                percentage = 65.0,
                updatedAt = now,
            ),
        )
        val pulled = requireNotNull(narrated.snapshot())
        assertNull(pulled.epubCfi)
        val narration = requireNotNull(EpubBridgeCheckpointCodec.narration(pulled.locatorJson))
        assertEquals(3, narration.spineIndex)
        assertEquals("f1", narration.fragment)
        assertEquals(12_500L, narration.audioTimeMs)
        val local = Json.parseToJsonElement(requireNotNull(pulled.locatorJson)).jsonObject
        assertEquals("OEBPS/chapter one.xhtml", local["href"]?.jsonPrimitive?.content)

        val write = epub.readingWrite(pulled.percentage, pulled.locatorJson, null, timestamp + 1_000)
        assertEquals("narration", write.kind)
        assertEquals(12.5, requireNotNull(write.narration?.seconds), 0.0001)
        assertEquals("OEBPS/chapter one.xhtml#f1", write.narration.fragment)
        assertEquals(3, write.narration.sectionIndex)
        assertEquals(serverLocator, write.text?.locator)
        assertFalse(json.encodeToString(EnveReadingProgressRequest(listOf(write))).contains("enveNarration"))
    }

    @Test fun locatorLimitsDropOversizedOrForeignFieldsAtTheBoundary() {
        assertNull(sanitizeReadiumLocator(buildJsonObject { put("type", "text/html") }))
        assertNull(sanitizeReadiumLocator(buildJsonObject { put("href", " ") }))
        assertNull(sanitizeReadiumLocator(buildJsonObject { put("href", "x".repeat(2049)) }))

        val sanitized = requireNotNull(sanitizeReadiumLocator(buildJsonObject {
            put("href", "./OEBPS/chapter%20one.xhtml#top")
            put("type", "application/pdf")
            putJsonObject("locations") {
                put("progression", 1.5)
                put("position", 0)
                put("cssSelector", "s".repeat(513))
                putJsonArray("fragments") { (1..10).forEach { add("id$it") } }
            }
            putJsonObject("text") {
                put("before", "b".repeat(600))
                put("highlight", "highlight")
                put("after", "a".repeat(600))
            }
        }))
        assertEquals("OEBPS/chapter one.xhtml", sanitized["href"]?.jsonPrimitive?.content)
        assertEquals("application/xhtml+xml", sanitized["type"]?.jsonPrimitive?.content)
        val locations = requireNotNull(sanitized["locations"]).jsonObject
        assertEquals(1.0, requireNotNull(locations["progression"]).jsonPrimitive.double, 0.0)
        assertNull(locations["position"])
        assertNull(locations["cssSelector"])
        assertEquals(8, requireNotNull(locations["fragments"]).jsonArray.size)
        val text = requireNotNull(sanitized["text"]).jsonObject
        assertEquals(512, requireNotNull(text["before"]).jsonPrimitive.content.length)
        assertEquals(512, requireNotNull(text["after"]).jsonPrimitive.content.length)
        assertNull(sanitizeReadiumLocator(buildJsonObject {
            put("href", "ch1.xhtml")
            putJsonObject("text") { put("highlight", "h".repeat(2049)) }
        })?.get("text"))

        val paged = EnveReadingProgress(84, 25.0, now, EnveReadingText(page = 4, locator = serverLocator), EnveReadingNarration())
        val pageSnapshot = requireNotNull(paged.snapshot())
        assertEquals(84, bookOrbitActiveEpubFileId(pageSnapshot.locatorJson))
        assertTrue(requireNotNull(pageSnapshot.locatorJson).contains("\"page\":4"))
        assertFalse(requireNotNull(pageSnapshot.locatorJson).contains("href"))
        val write = pdf.readingWrite(pageSnapshot.percentage, pageSnapshot.locatorJson, null, timestamp)
        assertEquals(4, write.text?.page)
        assertNull(write.text?.locator)
    }
}

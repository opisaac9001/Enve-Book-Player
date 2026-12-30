package com.enve.local

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream

class OverDriveMediaMarkersTest {
    private val markersXml =
        "<Markers><Marker><Name>Opening Credits</Name><Time>0:00.000</Time></Marker>" +
            "<Marker><Name><![CDATA[Chapter 1 & More]]></Name><Time>1:05.500</Time></Marker>" +
            "<Marker><Name>Chapter 2 &amp; Beyond</Name><Time>1:02:03,250</Time></Marker></Markers>"

    @Test
    fun parse_readsNamesTimesCdataAndEntities() {
        assertEquals(
            listOf(
                MediaMarker("Opening Credits", 0L),
                MediaMarker("Chapter 1 & More", 65_500L),
                MediaMarker("Chapter 2 & Beyond", 3_723_250L),
            ),
            OverDriveMediaMarkers.parse(markersXml),
        )
    }

    @Test
    fun read_findsMarkersInId3v23TxxxAfterSkippedFrames() {
        val tag = id3Tag(
            major = 3,
            frame("TIT2", byteArrayOf(3) + "Part 1".toByteArray()),
            frame("APIC", ByteArray(4_096)),
            frame("TXXX", byteArrayOf(3) + "OverDrive MediaMarkers".toByteArray() + byteArrayOf(0) + markersXml.toByteArray()),
        )

        val hints = Id3ChapterHintReader.read(tag.reader())

        assertEquals(3, hints.mediaMarkers.size)
        assertFalse(hints.hasChapterFrames)
    }

    @Test
    fun read_decodesUtf16DescriptionAndReportsChapterFramesInId3v24() {
        val utf16 = Charsets.UTF_16
        val payload = byteArrayOf(1) + "OverDrive MediaMarkers".toByteArray(utf16) + byteArrayOf(0, 0) + markersXml.toByteArray(utf16)
        val tag = id3Tag(
            major = 4,
            frame("CHAP", ByteArray(32), syncsafe = true),
            frame("TXXX", payload, syncsafe = true),
        )

        val hints = Id3ChapterHintReader.read(tag.reader())

        assertEquals("Chapter 2 & Beyond", hints.mediaMarkers.last().title)
        assertTrue(hints.hasChapterFrames)
    }

    @Test
    fun read_ignoresFilesWithoutId3AndOtherUserText() {
        assertEquals(Id3ChapterHints(), Id3ChapterHintReader.read(ByteArray(64).reader()))
        val tag = id3Tag(major = 3, frame("TXXX", byteArrayOf(0) + "Other".toByteArray() + byteArrayOf(0) + markersXml.toByteArray()))
        assertEquals(Id3ChapterHints(), Id3ChapterHintReader.read(tag.reader()))
    }

    private fun ByteArray.reader(): (Long, Int) -> ByteArray = { offset, length ->
        if (offset >= size) ByteArray(0) else copyOfRange(offset.toInt(), minOf(size, offset.toInt() + length))
    }

    private fun frame(id: String, payload: ByteArray, syncsafe: Boolean = false): ByteArray =
        id.toByteArray(Charsets.ISO_8859_1) + size(payload.size, syncsafe) + byteArrayOf(0, 0) + payload

    private fun id3Tag(major: Int, vararg frames: ByteArray): ByteArray {
        val body = ByteArrayOutputStream().apply { frames.forEach(::write) }.toByteArray()
        return "ID3".toByteArray() + byteArrayOf(major.toByte(), 0, 0) + size(body.size, syncsafe = true) + body + ByteArray(16)
    }

    private fun size(value: Int, syncsafe: Boolean): ByteArray =
        if (syncsafe) {
            ByteArray(4) { index -> ((value shr (7 * (3 - index))) and 0x7f).toByte() }
        } else {
            ByteArray(4) { index -> ((value shr (8 * (3 - index))) and 0xff).toByte() }
        }
}

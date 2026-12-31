package com.enve.app.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.ByteArrayOutputStream

class NeroChapterListTest {
    private val titles = (1..6).map { "Chapter $it" }
    private val starts = (0 until 6).map { it * 12_000L }

    @Test
    fun parse_readsFfmpegLayoutForSixTwelveSecondChapters() {
        val payload = chpl(header = byteArrayOf(1, 0, 0, 0, 0, 0, 0, 0), count = byteArrayOf(6))

        val marks = NeroChapterList.parse(payload, 0, payload.size, durationMs = 72_000L)

        assertEquals(titles, marks?.map { it.title })
        assertEquals(starts, marks?.map { it.startMs })
    }

    @Test
    fun parse_readsMp4v2LayoutWithWideCount() {
        val payload = chpl(header = byteArrayOf(1, 0, 0, 0, 0), count = byteArrayOf(0, 0, 0, 6))

        assertEquals(starts, NeroChapterList.parse(payload, 0, payload.size, durationMs = 72_000L)?.map { it.startMs })
    }

    @Test
    fun parse_readsVersionZeroLayout() {
        val payload = chpl(header = byteArrayOf(0, 0, 0, 0), count = byteArrayOf(6))

        assertEquals(starts, NeroChapterList.parse(payload, 0, payload.size, durationMs = 72_000L)?.map { it.startMs })
    }

    @Test
    fun parse_respectsAtomBoundsInsideLargerBuffer() {
        val payload = chpl(header = byteArrayOf(1, 0, 0, 0, 0, 0, 0, 0), count = byteArrayOf(6))
        val buffer = ByteArray(7) + payload + ByteArray(9)

        assertEquals(titles, NeroChapterList.parse(buffer, 7, 7 + payload.size, durationMs = 72_000L)?.map { it.title })
    }

    @Test
    fun parse_rejectsTruncatedAtom() {
        val payload = chpl(header = byteArrayOf(1, 0, 0, 0, 0, 0, 0, 0), count = byteArrayOf(6))

        assertNull(NeroChapterList.parse(payload, 0, 20, durationMs = 72_000L))
    }

    private fun chpl(header: ByteArray, count: ByteArray): ByteArray {
        val output = ByteArrayOutputStream()
        output.write(header)
        output.write(count)
        starts.zip(titles).forEach { (startMs, title) ->
            val raw = startMs * 10_000L
            output.write(ByteArray(8) { index -> (raw shr (8 * (7 - index))).toByte() })
            val encoded = title.toByteArray(Charsets.UTF_8)
            output.write(encoded.size)
            output.write(encoded)
        }
        return output.toByteArray()
    }
}

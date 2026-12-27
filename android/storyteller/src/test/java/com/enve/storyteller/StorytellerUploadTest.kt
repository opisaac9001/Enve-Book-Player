package com.enve.storyteller

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.runBlocking
import java.net.URI
import java.util.Base64
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class StorytellerUploadTest {
    private val bookId = "9a5d38e8-9ca0-4f8a-a3cc-16aafe4aee8d"
    private val track = asset("Hélice 01.m4b", StorytellerUploadFormat.AUDIOBOOK)
    private val ebook = asset("Ebook.epub", StorytellerUploadFormat.EBOOK)
    private val narrated = asset("Read along.epub", StorytellerUploadFormat.READALOUD)

    private fun asset(filename: String, format: StorytellerUploadFormat, size: Long = 42) =
        StorytellerUploadAsset(filename, format, size) { error("Planning must not read the file") }

    private fun metadata(value: String) = value.split(',').associate {
        it.substringBefore(' ') to Base64.getDecoder().decode(it.substringAfter(' ')).decodeToString()
    }

    @Test
    fun newBookUsesSameUuidAndTotalFileCountForAllAssets() {
        val plan = StorytellerUploadPlan(listOf(ebook, track), null)
        val first = metadata(plan.metadata(ebook))
        val second = metadata(plan.metadata(track))
        assertEquals("api/v2/books/upload", plan.path)
        assertEquals(plan.bookId, first["bookUuid"])
        assertEquals(plan.bookId, second["bookUuid"])
        assertEquals("2", first["totalFiles"])
        assertEquals("1", second["totalAudioFiles"])
        assertEquals("audio/mp4", second["filetype"])
        assertEquals(track.filename, second["filename"])
        assertTrue("batchId" !in first)
        assertEquals(84L, plan.total)
    }

    @Test
    fun replacementPreservesMetadataAndGroupsAudioTracks() {
        val other = asset("02.mp3", StorytellerUploadFormat.AUDIOBOOK)
        val plan = StorytellerUploadPlan(listOf(track, other), bookId)
        assertEquals("api/v2/books/$bookId/replace-asset/upload", plan.path)
        val first = metadata(plan.metadata(track))
        val second = metadata(plan.metadata(other))
        assertEquals(bookId, first["bookUuid"])
        assertNotEquals(bookId, first["batchId"])
        assertEquals(first["batchId"], second["batchId"])
        assertEquals("2", second["totalAudioFiles"])
        assertEquals("audiobook", first["format"])
        assertTrue(first.getValue("metadataFieldOverrides").contains("\"title\":\"skip\""))
        val readaloud = StorytellerUploadPlan(listOf(narrated), bookId)
        assertEquals("readaloud", metadata(readaloud.metadata(narrated))["format"])
        assertEquals("application/epub+zip", metadata(readaloud.metadata(narrated))["filetype"])
    }

    @Test
    fun rejectsConflictingFormatsAndUnusableFilesBeforeOpening() {
        for (assets in listOf(
            listOf(ebook, narrated), listOf(narrated, track), listOf(track, track),
            listOf(asset("../bad.epub", StorytellerUploadFormat.EBOOK)),
            listOf(asset("empty.epub", StorytellerUploadFormat.EBOOK, 0)),
            listOf(asset("track.mp3", StorytellerUploadFormat.READALOUD)),
        )) assertThrows(StorytellerUploadError::class.java) { StorytellerUploadPlan(assets, null) }
        assertThrows(StorytellerUploadError::class.java) { StorytellerUploadPlan(listOf(track, ebook), bookId) }
        assertThrows(StorytellerUploadError::class.java) { StorytellerUploadPlan(listOf(narrated), "../invalid") }
    }

    @Test
    fun tusLocationIsBoundToTheValidatedRouteAndOrigin() {
        val plan = StorytellerUploadPlan(listOf(narrated), bookId)
        val endpoint = URI("https://library.test/base/${plan.path}")
        val id = "a".repeat(32) + ".epub"
        for (location in listOf(id, "/${plan.path}/$id", "$endpoint/$id")) {
            assertEquals("${plan.path}/$id", plan.resource(location, endpoint))
        }
        for (location in listOf(null, "//other.test/${plan.path}/$id", "https://other.test/${plan.path}/$id",
            "$endpoint/../$id", "$endpoint/$id?query", "/other/$id", "anything", "$endpoint/%2e%2e")) {
            assertThrows(StorytellerUploadError::class.java) { plan.resource(location, endpoint) }
        }
    }

    @Test
    fun validatesSeekableAndStreamedNarratedEpubsWithoutExtracting() = runBlocking {
        val bytes = ByteArrayOutputStream()
        ZipOutputStream(bytes).use { zip ->
            for (name in listOf("META-INF/container.xml", "content.opf", "chapter.smil", "audio.mp3")) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(byteArrayOf(1))
                zip.closeEntry()
            }
        }
        val valid = bytes.toByteArray()
        StorytellerUploadValidation.check(StorytellerUploadAsset("n.epub", StorytellerUploadFormat.READALOUD, valid.size.toLong()) {
            valid.inputStream()
        })
        val file = File.createTempFile("narrated", ".epub")
        try {
            file.writeBytes(valid)
            StorytellerUploadValidation.check(StorytellerUploadAsset(file, StorytellerUploadFormat.READALOUD))
            file.writeBytes(byteArrayOf(1, 2, 3))
            val error = runCatching { StorytellerUploadValidation.check(StorytellerUploadAsset(file, StorytellerUploadFormat.EBOOK)) }
            assertTrue(error.exceptionOrNull() is StorytellerUploadError)
        } finally {
            file.delete()
        }
    }

    @Test
    fun chunkReaderHandlesShortReadsAndRefusesChangedSizesBeforeCommit() {
        val stream = object : ByteArrayInputStream(byteArrayOf(1, 2, 3, 4)) {
            override fun read(b: ByteArray, off: Int, len: Int): Int = super.read(b, off, minOf(1, len))
        }
        val buffer = ByteArray(3)
        StorytellerUploader.fillChunk(stream, buffer, 3, false)
        assertArrayEquals(byteArrayOf(1, 2, 3), buffer)
        StorytellerUploader.fillChunk(stream, buffer, 1, true)
        assertEquals(4, buffer.first().toInt())
        for (size in listOf(1, 3)) {
            assertThrows(StorytellerUploadError::class.java) {
                StorytellerUploader.fillChunk(ByteArray(size).inputStream(), buffer, 2, true)
            }
        }
    }
}

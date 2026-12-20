package com.enve.app.data.metadata

import com.enve.app.data.offline.DownloadCalls
import com.enve.core.data.model.AppMediaType
import com.enve.core.data.model.Book
import com.enve.core.data.model.BookSource
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.random.Random

class RemoteBookMetadataTest {
    @get:Rule val folder = TemporaryFolder()
    private var transferred = 0

    private fun archive(vararg entries: Pair<String, String>, status: Int = 206, shift: Int = 0, change: Boolean = false): RemoteBookArchive {
        val buffer = ByteArrayOutputStream()
        ZipOutputStream(buffer).use { zip ->
            entries.forEach { (name, value) ->
                zip.putNextEntry(ZipEntry(name))
                zip.write(value.toByteArray())
                zip.closeEntry()
            }
            zip.putNextEntry(ZipEntry("unused.jpg"))
            zip.write(Random(1).nextBytes(256_000))
            zip.closeEntry()
        }
        val bytes = buffer.toByteArray()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val range = checkNotNull(request.header("Range")).removePrefix("bytes=")
            val suffix = range.startsWith("-")
            val start = if (suffix) bytes.size + range.toInt() else range.substringBefore('-').toInt()
            val end = if (suffix) bytes.lastIndex else range.substringAfter('-').toInt()
            if (!suffix) assertEquals("\"original\"", request.header("If-Range"))
            transferred += end - start + 1
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(status).message("fixture")
                .header("Content-Range", "bytes ${start + shift}-$end/${bytes.size}")
                .header("ETag", if (!suffix && change) "\"changed\"" else "\"original\"")
                .body(bytes.copyOfRange(start, end + 1).toResponseBody()).build()
        }.build()
        return RemoteBookArchive(DownloadCalls(client), "https://example.invalid/book")
    }

    @Test fun extractsOnlyMetadataAndMergesWithoutReplacingProgress() = runBlocking {
        val zip = archive(
            "META-INF/container.xml" to """<container><rootfile full-path="OEBPS/package.opf"/></container>""",
            "OEBPS/package.opf" to """
                <package xmlns:dc="http://purl.org/dc/elements/1.1/">
                  <metadata><dc:title>Title</dc:title><dc:creator>Ada</dc:creator><dc:description>Summary</dc:description></metadata>
                  <manifest><item href="../cover%20art.png" properties="cover-image" media-type="image/png"/></manifest>
                </package>
            """,
            "cover art.png" to "cover",
        )
        val cover = folder.newFile()
        val details = zip.details(false, zip.open(), cover, true)
        assertTrue(transferred < 70_000)
        assertArrayEquals("cover".toByteArray(), cover.readBytes())
        val book = Book("draft.epub", "draft", author = "Saved", source = BookSource.WEBDAV, mediaType = AppMediaType.EBOOK,
            epubLocator = "position", readProgress = .5f, coverUrl = "saved")
        assertEquals(book.copy(title = "Title", description = "Summary"), details.applyTo(book, cover))
        assertEquals("Ada", details.author)
    }

    @Test fun comicUsesNaturalPageOrderAndIgnoresHiddenFiles() = runBlocking {
        val zip = archive("folder/ComicInfo.xml" to "<ComicInfo><Writer>Ada</Writer><Number>7</Number></ComicInfo>",
            "__MACOSX/1.png" to "hidden", "10.png" to "late", "2.png" to "first")
        val cover = folder.newFile()
        val details = zip.details(true, zip.open(), cover, true)
        assertEquals("Ada", details.author)
        assertEquals("7", details.number)
        assertEquals("first", cover.readText())
        assertTrue(transferred < 70_000)
    }

    @Test fun refusesIgnoredShiftedAndChangedResponsesAndOversizedEntries() = runBlocking {
        assertTrue(runCatching { archive(status = 200).open() }.isFailure)
        assertTrue(runCatching { archive(shift = 1).open() }.isFailure)
        val changed = archive("metadata" to "test", change = true)
        changed.open()
        assertTrue(runCatching { changed.read("metadata") }.isFailure)
        val oversized = archive("metadata" to "x".repeat(1_048_577))
        oversized.open()
        assertNull(oversized.read("metadata"))
    }
}

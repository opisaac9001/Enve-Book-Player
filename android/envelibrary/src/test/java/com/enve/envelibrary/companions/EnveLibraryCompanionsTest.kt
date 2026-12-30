package com.enve.envelibrary.companions

import com.enve.envelibrary.api.EnveLibraryApi
import com.enve.envelibrary.dto.EnveCompanionDto
import com.enve.envelibrary.dto.EnveCompanionsDto
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import retrofit2.Retrofit
import retrofit2.converter.kotlinx.serialization.asConverterFactory
import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStream

class EnveLibraryCompanionsTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val requests = mutableListOf<Request>()

    private fun api(reply: (Request) -> Pair<String, ByteArray>): EnveLibraryApi {
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            requests += request
            val (type, body) = reply(request)
            Response.Builder()
                .request(request)
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("test")
                .body(body.toResponseBody(type.toMediaType()))
                .build()
        }.build()
        return Retrofit.Builder()
            .baseUrl("https://reader.invalid/library/")
            .client(client)
            .addConverterFactory(Json.asConverterFactory("application/json".toMediaType()))
            .build()
            .create(EnveLibraryApi::class.java)
    }

    @Test
    fun companionsAreRequestedForTheBookAndDecoded() = runBlocking {
        val api = api {
            "application/json" to """{"items":[{"bookId":42,"fileId":7,"title":"Maps","version":"2"}]}""".toByteArray()
        }

        val response = api.companions(42)

        assertEquals("/library/api/v1/enve/companions", requests.single().url.encodedPath)
        assertEquals("42", requests.single().url.queryParameter("book"))
        assertEquals(listOf(EnveCompanion(42, 7, "Maps", "2")), enveCompanions(requireNotNull(response.body())))
    }

    @Test
    fun companionContentUsesTheAuthenticatedBookFileRoute() = runBlocking {
        val api = api { "application/pdf" to PDF }

        val body = requireNotNull(api.bookFileContent(42, 7).body())
        val target = File(folder.root, "companions/doc.pdf")
        body.use { writeEnveCompanionPdf(it.contentLength(), it.byteStream(), target) }

        assertEquals("/library/api/v1/books/42/files/7/content", requests.single().url.encodedPath)
        assertNull(requests.single().url.query)
        assertTrue(target.readBytes().contentEquals(PDF))
    }

    @Test
    fun invalidDuplicateAndExcessCompanionsAreDropped() {
        val items = listOf(
            EnveCompanionDto(1, 1, "  Atlas\u0000 ", " v1 "),
            EnveCompanionDto(1, 1, "Atlas again", "v2"),
            EnveCompanionDto(0, 2, "No book", "v1"),
            EnveCompanionDto(1, -3, "No file", "v1"),
            EnveCompanionDto(1, 4, "   ", "v1"),
            EnveCompanionDto(1, 5, "No version", ""),
            EnveCompanionDto(1, 6, "x".repeat(500), "y".repeat(500)),
        ) + (100..200).map { EnveCompanionDto(1, it, "Extra $it", "1") }

        val companions = enveCompanions(EnveCompanionsDto(items))

        assertEquals(EnveCompanion(1, 1, "Atlas", "v1"), companions.first())
        assertEquals(200, companions[1].title.length)
        assertEquals(64, companions[1].version.length)
        assertEquals(ENVE_COMPANION_LIMIT, companions.size)
        assertFalse(companions.any { it.fileId in setOf(2, -3, 4, 5) })
    }

    @Test
    fun permissionAndMissingResponsesAreDistinguished() {
        assertNull(enveCompanionFailure(200))
        assertEquals(EnveCompanionError.DENIED, enveCompanionFailure(401))
        assertEquals(EnveCompanionError.DENIED, enveCompanionFailure(403))
        assertEquals(EnveCompanionError.MISSING, enveCompanionFailure(404))
        assertEquals(EnveCompanionError.FAILED, enveCompanionFailure(500))
    }

    @Test
    fun nonPdfContentIsRejectedAndRemoved() {
        val target = File(folder.root, "companions/doc.pdf")

        assertCompanionError(EnveCompanionError.NOT_PDF) {
            writeEnveCompanionPdf(-1, ByteArrayInputStream("<html>sign in</html>".toByteArray()), target)
        }

        assertFalse(target.exists())
        assertTrue(target.parentFile!!.listFiles()!!.isEmpty())
    }

    @Test
    fun oversizedContentIsRejectedBeforeAndDuringTheCopy() {
        val target = File(folder.root, "companions/doc.pdf")

        assertCompanionError(EnveCompanionError.TOO_LARGE) {
            writeEnveCompanionPdf(ENVE_COMPANION_MAX_BYTES + 1, ByteArrayInputStream(PDF), target)
        }
        assertCompanionError(EnveCompanionError.TOO_LARGE) {
            writeEnveCompanionPdf(-1, EndlessPdf(), target, maxBytes = 1024 * 1024)
        }

        assertFalse(target.exists())
        assertTrue(target.parentFile!!.listFiles()!!.isEmpty())
    }

    private fun assertCompanionError(expected: EnveCompanionError, block: () -> Unit) {
        try {
            block()
            fail("Expected $expected")
        } catch (e: EnveCompanionException) {
            assertEquals(expected, e.error)
        }
    }

    private class EndlessPdf : InputStream() {
        private var position = 0L
        override fun read(): Int = if (position < PDF.size) PDF[position++.toInt()].toInt() else 0.also { position++ }
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            for (i in 0 until len) b[off + i] = read().toByte()
            return len
        }
    }

    private companion object {
        val PDF = "%PDF-1.7\n1 0 obj\n<<>>\nendobj\ntrailer\n<<>>\n%%EOF\n".toByteArray()
    }
}

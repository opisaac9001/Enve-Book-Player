package com.enve.app.data.opds

import com.enve.core.data.model.BookSource
import com.enve.core.data.model.ProviderConnection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CalibreReadPositionTest {

    @Test
    fun `content server acquisition links resolve library book and format`() {
        val reference = calibreBookReference("http://192.168.1.5:8080/get/epub/42/Calibre_Library")

        assertNotNull(reference)
        reference!!
        assertEquals("Calibre_Library", reference.libraryId)
        assertEquals(42L, reference.bookId)
        assertEquals("EPUB", reference.format)
        assertEquals("42:EPUB", reference.positionKey)
        assertEquals(
            "http://192.168.1.5:8080/book-get-last-read-position/Calibre_Library/42-EPUB",
            reference.lastReadPositionsUrl(),
        )
        assertEquals(
            "http://192.168.1.5:8080/book-set-last-read-position/Calibre_Library/42/EPUB",
            reference.setLastReadPositionUrl(),
        )
    }

    @Test
    fun `url prefixes and encoded library ids are preserved`() {
        val reference = calibreBookReference("https://books.example.com/calibre/get/azw3/7/My%20Books/Title.azw3")!!

        assertEquals("My Books", reference.libraryId)
        assertEquals("AZW3", reference.format)
        assertFalse(reference.supportsLocators)
        assertEquals(
            "https://books.example.com/calibre/book-get-last-read-position/My%20Books/7-AZW3",
            reference.lastReadPositionsUrl(),
        )
    }

    @Test
    fun `calibre web and non book links are not calibre references`() {
        assertNull(calibreBookReference("http://host:8083/opds/download/42/epub/"))
        assertNull(calibreBookReference("http://host:8080/get/cover/42/Calibre_Library"))
        assertNull(calibreBookReference("http://host:8080/get/epub/abc/Calibre_Library"))
        assertNull(calibreBookReference("http://host:8080/get/epub/42"))
        assertNull(calibreBookReference("http://user:secret@host:8080/get/epub/42/Calibre_Library"))
    }

    @Test
    fun `standard and calibre cfis convert both ways`() {
        val standard = "epubcfi(/6/10[chapter3]!/4/2[p1]/1:23)"

        val calibre = calibreCfiFromEpubCfi(standard)

        assertEquals("epubcfi(/10/2/4/2[p1]/1:23)", calibre)
        assertEquals("epubcfi(/6/10!/4/2[p1]/1:23)", epubCfiFromCalibreCfi(calibre))
    }

    @Test
    fun `ranges odd spine steps and partial cfis are rejected`() {
        assertNull(calibreCfiFromEpubCfi("epubcfi(/6/4!/4/2,/1:0,/1:9)"))
        assertNull(epubCfiFromCalibreCfi("epubcfi(/5/4/2/1:0)"))
        assertNull(epubCfiFromCalibreCfi("epubcfi(/4)"))
        assertNull(calibreCfiFromEpubCfi(null))
    }

    @Test
    fun `newest position wins and becomes an epub snapshot`() {
        val reference = calibreBookReference("http://host:8080/get/epub/42/Calibre_Library")!!
        val payload = """
            {"42:EPUB": [
              {"device": "browser", "cfi": "epubcfi(/4/2/4/2/1:0)", "epoch": 1700000000.5, "pos_frac": 0.1},
              {"device": "phone", "cfi": "epubcfi(/8/2/4/6/1:12)", "epoch": 1700000100.25, "pos_frac": 0.42}
            ]}
        """.trimIndent()

        val position = parseCalibreReadPositions(payload, reference)!!
        val snapshot = position.toSnapshot(reference)

        assertEquals("phone", position.device)
        assertEquals(1_700_000_100_250L, snapshot.updatedAt)
        assertEquals(0.42f, snapshot.percentage, 0.0001f)
        assertEquals("epubcfi(/6/8!/4/6/1:12)", snapshot.epubCfi)
        assertTrue(snapshot.locatorJson!!.contains("epubcfi(/6/8!/4/6/1:12)"))
        assertEquals(CALIBRE_SOURCE_NAME, snapshot.source)
        assertFalse(snapshot.finished)
    }

    @Test
    fun `non epub positions carry percentage only`() {
        val reference = calibreBookReference("http://host:8080/get/mobi/9/Calibre_Library")!!
        val payload = """{"9:MOBI": [{"device": "x", "cfi": "epubcfi(/4/2/1:0)", "epoch": 1.0, "pos_frac": 0.99}]}"""

        val snapshot = parseCalibreReadPositions(payload, reference)!!.toSnapshot(reference)

        assertNull(snapshot.epubCfi)
        assertNull(snapshot.locatorJson)
        assertTrue(snapshot.finished)
    }

    @Test
    fun `empty or malformed payloads have no position`() {
        val reference = calibreBookReference("http://host:8080/get/epub/42/Calibre_Library")!!

        assertNull(parseCalibreReadPositions("""{"42:EPUB": []}""", reference))
        assertNull(parseCalibreReadPositions("""{"42:EPUB": [{"cfi": "epubcfi(/4/2)"}]}""", reference))
        assertNull(parseCalibreReadPositions("not json", reference))
        assertNull(parseCalibreReadPositions(null, reference))
    }

    @Test
    fun `set position body matches the content server contract`() {
        assertEquals(
            """{"device":"Enve abc123","cfi":"epubcfi(/10/2/4/2/1:0)","pos_frac":0.5}""",
            calibreSetPositionBody("Enve abc123", "epubcfi(/10/2/4/2/1:0)", 0.5f),
        )
    }

    @Test
    fun `opt in belongs to one signed in connection`() {
        val original = ProviderConnection("id", BookSource.OPDS, "Books", "https://books.example.com/opds", "Ada")
        assertFalse(original.calibreProgressEnabled)
        val enabled = original.withCalibreProgress(true)
        assertTrue(enabled.calibreProgressEnabled)
        assertFalse(enabled.copy(id = "other").calibreProgressEnabled)
        assertFalse(enabled.copy(username = "other").calibreProgressEnabled)
        assertFalse(enabled.copy(serverUrl = "https://books.example.com/other/opds").calibreProgressEnabled)
        assertFalse(enabled.copy(username = "").withCalibreProgress(true).calibreProgressEnabled)
    }

    @Test
    fun `invalid write and unrelated positions are rejected`() {
        assertTrue(runCatching { calibreSetPositionBody("Enve", "", 0.5f) }.isFailure)
        val reference = calibreBookReference("https://books.example.com/get/EPUB/42/Books")!!
        assertNull(parseCalibreReadPositions("""{"12:EPUB":[{"epoch":1,"pos_frac":0.5}]}""", reference))
    }
}

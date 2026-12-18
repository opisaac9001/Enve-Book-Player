package com.enve.app.data.fileimport

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.enve.app.data.local.ReaderDatabase
import com.enve.app.data.offline.ComicOfflineStorage
import com.enve.app.data.offline.OfflineAudioStorage
import com.enve.app.data.offline.offlineDownloadKey
import com.enve.app.data.reader.ReaderPlace
import com.enve.app.data.reader.ReaderPlacesStore
import com.enve.app.webimport.WebStoryEpubWriter
import com.enve.app.webimport.WebStoryMetadata
import com.enve.core.data.local.ProfileStorageLocations
import com.enve.core.data.model.AnnotationKind
import com.enve.core.data.model.BookSource
import com.enve.core.data.model.ReaderAnnotation
import com.enve.core.reader.EpubBridgeCheckpointCodec
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.time.Instant
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.ZipFile

@RunWith(AndroidJUnit4::class)
class WebStoryReplaceTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private lateinit var root: File
    private lateinit var database: ReaderDatabase
    private lateinit var locations: ProfileStorageLocations
    private lateinit var ebooks: ComicOfflineStorage
    private val scope = CoroutineScope(Dispatchers.IO)
    private val places by lazy { ReaderPlacesStore(locations, scope) }
    private val refreshes = AtomicInteger()
    private val packageId = UUID.randomUUID().toString()

    @Before
    fun setUp() {
        root = File(context.cacheDir, "web-story-replace-${UUID.randomUUID()}")
        check(root.mkdirs())
        database = Room.inMemoryDatabaseBuilder(context, ReaderDatabase::class.java).build()
        locations = ProfileStorageLocations.forProfile(
            profileId = "web-story-child",
            filesDirectory = File(root, "files"),
            cacheDirectory = File(root, "cache"),
            databaseDirectory = File(root, "databases"),
        )
        ebooks = ComicOfflineStorage(locations)
    }

    @After
    fun tearDown() {
        scope.cancel()
        database.close()
        root.deleteRecursively()
    }

    private fun importer() =
        CompletedFileImporter(OfflineAudioStorage(locations), ebooks, database, locations, places) { refreshes.incrementAndGet() }

    private fun story(name: String, chapters: Int): File {
        val file = File(root, name)
        WebStoryEpubWriter(file, 4L * 1024 * 1024, packageId).use { writer ->
            repeat(chapters) { index ->
                val id = 100 + index
                writer.addChapter(
                    "Chapter ${index + 1}",
                    "<p>Text of chapter ${index + 1}.</p>",
                    "en",
                    "https://www.royalroad.com/fiction/77/x/chapter/$id/c".toHttpUrl(),
                    id.toString(),
                )
            }
            writer.finish(
                WebStoryMetadata("The Long Road", "A. Writer", null, "en", "https://www.royalroad.com/fiction/77".toHttpUrl()),
                Instant.EPOCH,
                WebStoryFollowKind.ROYAL_ROAD,
            )
        }
        return file
    }

    private fun annotation(bookId: String, kind: AnnotationKind, href: String, note: String = "") = ReaderAnnotation(
        id = UUID.randomUUID().toString(),
        bookId = bookId,
        kind = kind.name,
        locatorJson = """{"href":"$href","type":"application/xhtml+xml","locations":{"progression":0.5,"totalProgression":0.4}}""",
        selectedText = "Text of chapter",
        note = note,
        createdAt = 1_000L,
        updatedAt = 1_000L,
    )

    private fun entries(file: File): Map<String, ByteArray> = ZipFile(file).use { zip ->
        zip.entries().asSequence().associate { it.name to zip.getInputStream(it).readBytes() }
    }

    @Test
    fun updatedStoryKeepsItsIdHrefsAndAnnotations() = runBlocking {
        val first = story("first.epub", chapters = 2)
        val book = importer().importFile(first)
        val annotations = listOf(
            annotation(book.id, AnnotationKind.HIGHLIGHT, "chapter-0002.xhtml"),
            annotation(book.id, AnnotationKind.BOOKMARK, "chapter-0001.xhtml"),
            annotation(book.id, AnnotationKind.NOTE, "chapter-0002.xhtml", note = "Remember the salt flats."),
        )
        database.annotationDao().upsertAll(annotations)
        val locator = annotations.first().locatorJson
        val dao = database.bookCacheDao()
        assertEquals(1, dao.updateUnifiedProgress(book.id, null, 0.4f, -1L, locator, 9000L))
        val before = entries(checkNotNull(ebooks.getDownloadedFile(book.id)))

        val updated = importer().replaceEbook(book.id, story("second.epub", chapters = 3))

        assertEquals(book.id, updated.id)
        val restored = checkNotNull(dao.getByCacheKey(book.uniqueKey))
        assertEquals(0.4f, restored.epubProgress)
        assertEquals(locator, restored.epubLocator)
        val rescanned = ComicOfflineStorage(locations)
        val manifest = checkNotNull(rescanned.getManifest(book.id))
        assertEquals("The Long Road", manifest.title)
        val after = entries(checkNotNull(rescanned.getDownloadedFile(book.id)))
        listOf("OEBPS/chapter-0001.xhtml", "OEBPS/chapter-0002.xhtml").forEach { name ->
            assertArrayEquals(name, before.getValue(name), after.getValue(name))
        }
        assertTrue(after.containsKey("OEBPS/chapter-0003.xhtml"))
        assertTrue(after.getValue("OEBPS/content.opf").toString(Charsets.UTF_8).contains("urn:uuid:$packageId<"))
        assertEquals(annotations.sortedBy { it.id }, database.annotationDao().getByBook(book.id, null).sortedBy { it.id })
        assertEquals(1, rescanned.listManifests().count { it.title == "The Long Road" })
        assertTrue(refreshes.get() >= 2)
    }

    @Test
    fun readerMarksAreReadAndRelocatedWithTheReplacement() = runBlocking {
        val book = importer().importFile(story("first.epub", chapters = 2))
        val highlight = annotation(book.id, AnnotationKind.HIGHLIGHT, "chapter-0002.xhtml").copy(cssSelector = "#p", progression = 0.5)
        database.annotationDao().upsertAll(listOf(highlight))
        val dao = database.bookCacheDao()
        assertEquals(1, dao.updateUnifiedProgress(book.id, null, 0.4f, -1L, highlight.locatorJson, 9000L))

        val key = offlineDownloadKey(BookSource.LOCAL, null, book.id)
        val recent = ReaderPlace(checkNotNull(highlight.locatorJson), 0.4, "Two", 8000L)
        val recentKey = CompletedFileImporter.RECENT_PREFIX + recent.savedAt
        places.save(key, listOf(recent))
        val marks = importer().readerMarks(book.id)
        assertEquals(setOf(highlight.id, CompletedFileImporter.PROGRESS_MARK, recentKey), marks.map { it.key }.toSet())
        assertEquals("Text of chapter", marks.single { it.key == highlight.id }.quote)

        val moved = """{"href":"chapter-0002.xhtml","type":"application/xhtml+xml","locations":{"progression":0.7}}"""
        importer().replaceEbook(
            book.id,
            story("second.epub", chapters = 3),
            listOf(ReaderMarkMove(highlight.id, moved, 0.7), ReaderMarkMove(CompletedFileImporter.PROGRESS_MARK, moved, null),
                ReaderMarkMove(recentKey, moved, 0.21)),
        )
        assertEquals(recent.copy(locatorJson = moved, progression = 0.21), places.places(key).single())

        val saved = checkNotNull(database.annotationDao().getById(highlight.id))
        assertEquals(moved, saved.locatorJson)
        assertNull(saved.cssSelector)
        assertEquals(0.7, checkNotNull(saved.progression), 1e-9)
        assertEquals(highlight.selectedText, saved.selectedText)
        val cached = checkNotNull(dao.getByCacheKey(book.uniqueKey))
        assertEquals(moved, cached.epubLocator)
        assertEquals(0.4f, cached.epubProgress)
    }

    @Test
    fun engineCheckpointSurvivesANewPublicationDigest() = runBlocking {
        val book = importer().importFile(story("first.epub", chapters = 2))
        val position = """{"href":"OEBPS/chapter-0002.xhtml","locations":{"progression":0.3},"text":{"highlight":"At the old river bridge"}}"""
        val saved = checkNotNull(EpubBridgeCheckpointCodec.fromReadiumLocator(position, "old", null, 1, 2, 9000))
        val cache = database.bookCacheDao()
        cache.updateUnifiedProgress(book.id, null, 0.65f, -1L, EpubBridgeCheckpointCodec.encode(saved), 9000)
        val portable = EpubBridgeCheckpointCodec.toReadiumLocatorJson(saved)
        assertEquals(portable, importer().readerMarks(book.id).single().locatorJson)
        val updated = importer().replaceEbook(book.id, story("longer.epub", chapters = 3))
        assertEquals(portable, updated.epubLocator)
        val row = checkNotNull(cache.getByCacheKey(book.uniqueKey))
        assertEquals(portable, row.epubLocator)
        assertEquals(0.65f, row.epubProgress)
        val reopened = checkNotNull(EpubBridgeCheckpointCodec.fromReadiumLocator(checkNotNull(row.epubLocator), "new", null, 2, 3, 10000))
        assertEquals(saved.href, reopened.href)
        assertEquals(saved.resourceProgression, reopened.resourceProgression)
        assertEquals(saved.textQuote, reopened.textQuote)
    }

    @Test
    fun openOrInvalidUpdatesLeaveTheSavedBookUntouched() = runBlocking {
        val book = importer().importFile(story("first.epub", chapters = 2))
        val saved = checkNotNull(ebooks.getDownloadedFile(book.id))
        val bytes = saved.readBytes()
        val update = story("second.epub", chapters = 3)

        OpenEbookGuard.hold(locations, book.id).use {
            val error = assertThrows(IllegalStateException::class.java) { runBlocking { importer().replaceEbook(book.id, update) } }
            assertEquals("Close the book before it is updated.", error.message)
        }
        assertArrayEquals(bytes, saved.readBytes())

        val broken = File(root, "broken.epub").apply { writeText("not a zip archive") }
        assertThrows(Exception::class.java) { runBlocking { importer().replaceEbook(book.id, broken) } }
        assertArrayEquals(bytes, saved.readBytes())
        assertEquals(book.title, checkNotNull(ComicOfflineStorage(locations).getManifest(book.id)).title)

        assertThrows(IllegalStateException::class.java) { runBlocking { importer().replaceEbook("missing-book", update) } }

        importer().replaceEbook(book.id, update)
        assertArrayEquals(update.readBytes(), checkNotNull(ebooks.getDownloadedFile(book.id)).readBytes())
        assertTrue(saved.parentFile!!.listFiles().orEmpty().none { it.name.startsWith(".") && it.name.contains("update") })
    }
}

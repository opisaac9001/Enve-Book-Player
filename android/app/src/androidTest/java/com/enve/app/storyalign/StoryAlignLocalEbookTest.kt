package com.enve.app.storyalign

import android.net.Uri
import androidx.core.content.FileProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import com.enve.app.MainActivity
import com.enve.app.data.offline.OfflineAudioManifest
import com.enve.app.data.offline.OfflineAudioTrackManifest
import com.enve.app.data.offline.offlineDownloadKey
import com.enve.app.profiles.ProfileActivityBinding
import com.enve.core.data.local.BookExtras
import com.enve.core.data.local.encodeAudioTracksJson
import com.enve.core.data.local.toCachedBook
import com.enve.core.data.model.AppMediaType
import com.enve.core.data.model.AudioTrack
import com.enve.core.data.model.Book
import com.enve.core.data.model.BookSource
import com.enve.engine.storyalign.StoryAlignEngine
import com.enve.engine.storyalign.StoryAlignSettings
import com.enve.engine.storyalign.StoryAlignStage
import dagger.hilt.android.EntryPointAccessors
import java.io.File
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class StoryAlignLocalEbookTest {
    private class Parsed : Exception()
    private class AudioReady : Exception()

    @Test
    fun importsAndLocalUrisReachTheEndOfEpubParsing() = runBlocking<Unit>(Dispatchers.IO) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val profiles = EntryPointAccessors.fromApplication(context, ProfileActivityBinding.DeviceEntryPoint::class.java).profiles()
        val component = ActivityScenario.launch(MainActivity::class.java).use {
            withTimeout(20_000) { profiles.activeRuntime.filterNotNull().first().component }
        }
        val id = UUID.randomUUID().toString()
        val directory = File(context.cacheDir, "profiles/storyalign-$id").apply { mkdirs() }
        val storage = component.comicStorage()
        val dao = component.bookCacheDao()
        val imported = Book("local-file-$id", "Sample", source = BookSource.LOCAL, mediaType = AppMediaType.EBOOK)
        val audio = Book("local-audio-$id", "Narration", source = BookSource.LOCAL, mediaType = AppMediaType.AUDIOBOOK)
        val file = File(directory, "sample.epub")
        val books = listOf(
            imported,
            imported.copy(id = Uri.fromFile(file).toString()),
            imported.copy(id = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file).toString()),
        )
        val job = job(id, directory, imported, audio)
        val generator = component.storyAlignGenerator()
        val settings = StoryAlignSettings(engine = StoryAlignEngine.QUARTZNET_CTC)
        suspend fun parse(book: Book) {
            try {
                generator.generate(job.copy(ebookKey = book.uniqueKey), settings) { stage, progress, _ ->
                    if (stage == StoryAlignStage.EPUB_PARSE && progress == 1f) throw Parsed()
                }
            } catch (_: Parsed) {
                return
            }
            error("Expected generation to stop after parsing")
        }

        try {
            context.assets.open("EnveSampleBook.epub").use { input -> file.outputStream().use { input.copyTo(it) } }
            val temp = storage.createTempFile(imported.offlineDownloadKey, "epub")
            file.copyTo(temp)
            val stored = storage.commit(temp)
            storage.saveManifest(imported)
            dao.upsert((books + audio).map { it.toCachedBook() })
            for (book in books) parse(book)
            check(stored.delete())
            val failure = runCatching { parse(imported) }.exceptionOrNull()
            assertEquals("Local ebook unavailable. Import the EPUB again and retry.", failure?.message)
        } finally {
            dao.deleteByCacheKeys((books + audio).map { it.uniqueKey })
            storage.removeDownload(imported.offlineDownloadKey)
            directory.deleteRecursively()
        }
    }

    @Test
    fun localAudioIsPreparedInOrderAndSurvivesFailuresAndRetries() = runBlocking<Unit>(Dispatchers.IO) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val profiles = EntryPointAccessors.fromApplication(context, ProfileActivityBinding.DeviceEntryPoint::class.java).profiles()
        val component = ActivityScenario.launch(MainActivity::class.java).use {
            withTimeout(20_000) { profiles.activeRuntime.filterNotNull().first().component }
        }
        val id = UUID.randomUUID().toString()
        val directory = File(context.cacheDir, "profiles/storyalign-$id").apply { mkdirs() }
        val file = File(directory, "sample.epub")
        val ebook = Book(Uri.fromFile(file).toString(), "Sample", source = BookSource.LOCAL, mediaType = AppMediaType.EBOOK)
        val audio = Book("local-file-$id", "Narration", source = BookSource.LOCAL, mediaType = AppMediaType.AUDIOBOOK)
        val first = File(directory, "first.mp3")
        val second = File(directory, "second.mp3")
        val fileBook = audio.copy(id = Uri.fromFile(first).toString())
        val contentBook = audio.copy(id = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", second).toString())
        val books = listOf(ebook, audio, fileBook, contentBook)
        val dao = component.bookCacheDao()
        val extras = component.database().bookExtrasDao()
        val storage = component.audioStorage()
        val staging = File(directory, "local-audio")
        val generator = component.storyAlignGenerator()

        suspend fun prepare(book: Book, vararg expected: File) {
            try {
                generator.generate(job(id, directory, ebook, book), StoryAlignSettings()) { stage, progress, _ ->
                    if (stage == StoryAlignStage.DOWNLOAD && progress >= 0.89f) {
                        assertEquals(expected.size, staging.listFiles().orEmpty().size)
                        expected.forEachIndexed { index, source ->
                            assertArrayEquals(source.readBytes(), File(staging, "track-$index.mp3").readBytes())
                        }
                        throw AudioReady()
                    }
                }
            } catch (_: AudioReady) {
                return
            } finally {
                check(!staging.exists())
            }
            error("Expected local audio before model preparation")
        }

        try {
            context.assets.open("EnveSampleBook.epub").use { input -> file.outputStream().use { input.copyTo(it) } }
            for ((name, target) in listOf("rainfall" to first, "fireplace" to second)) {
                context.assets.open("ambient/ambient-$name.mp3").use { input -> target.outputStream().use { input.copyTo(it) } }
            }
            dao.upsert(books.map { it.toCachedBook() })
            prepare(fileBook, first)
            prepare(contentBook, second)
            val tracks = listOf(
                AudioTrack(1, second.name, durationMs = 0, contentUrl = contentBook.id),
                AudioTrack(0, first.name, durationMs = 0, contentUrl = fileBook.id),
            )
            extras.upsert(BookExtras(fileBook.uniqueKey, audioTracksJson = encodeAudioTracksJson(tracks)))
            prepare(fileBook, first, second)
            check(second.delete())
            val missing = runCatching { prepare(fileBook) }.exceptionOrNull()
            check(missing?.message?.startsWith("Local audiobook unavailable") == true)
            check(first.isFile)
            first.copyTo(second)
            prepare(fileBook, first, second)

            val managed = storage.createTrackFinalFile(audio.offlineDownloadKey, 0, "mp3")
            first.copyTo(managed)
            storage.saveManifest(OfflineAudioManifest(
                bookId = audio.id, title = audio.title, source = audio.source.name, downloadedAtEpochMs = 0L,
                downloadKey = audio.offlineDownloadKey,
                tracks = listOf(OfflineAudioTrackManifest(0, relativePath = storage.relativePath(managed))),
            ))
            prepare(audio)
            managed.writeText("invalid audio")
            val corrupt = runCatching { prepare(audio) }.exceptionOrNull()
            assertEquals("Local audio track 1 is not playable.", corrupt?.message)
            check(managed.isFile)
        } finally {
            extras.delete(fileBook.uniqueKey)
            dao.deleteByCacheKeys(books.map { it.uniqueKey })
            storage.removeDownload(audio.offlineDownloadKey)
            directory.deleteRecursively()
        }
    }

    private fun job(id: String, directory: File, ebook: Book, audio: Book) = StoryAlignJobEntity(
        id = id, ebookKey = ebook.uniqueKey, audiobookKey = audio.uniqueKey,
        ebookTitle = ebook.title, audiobookTitle = audio.title, author = null, connectionId = null,
        status = "RUNNING", stage = "DOWNLOAD", stageProgress = 0f, overallProgress = 0f,
        settingsJson = "{}", sessionDir = directory.path, outputPath = null, outputBookId = null,
        reportJson = null, errorMessage = null, errorStage = null, createdAt = 0L, updatedAt = 0L,
    )
}

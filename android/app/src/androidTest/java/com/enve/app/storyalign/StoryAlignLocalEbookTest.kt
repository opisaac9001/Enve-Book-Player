package com.enve.app.storyalign

import android.net.Uri
import androidx.core.content.FileProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import com.enve.app.MainActivity
import com.enve.app.data.offline.offlineDownloadKey
import com.enve.app.profiles.ProfileActivityBinding
import com.enve.core.data.local.toCachedBook
import com.enve.core.data.model.AppMediaType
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
import org.junit.Assert.assertEquals
import org.junit.Test

class StoryAlignLocalEbookTest {
    private class Parsed : Exception()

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
        val job = StoryAlignJobEntity(
            id = id, ebookKey = imported.uniqueKey, audiobookKey = audio.uniqueKey,
            ebookTitle = imported.title, audiobookTitle = audio.title, author = null, connectionId = null,
            status = "RUNNING", stage = "DOWNLOAD", stageProgress = 0f, overallProgress = 0f,
            settingsJson = "{}", sessionDir = directory.path, outputPath = null, outputBookId = null,
            reportJson = null, errorMessage = null, errorStage = null, createdAt = 0L, updatedAt = 0L,
        )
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
}

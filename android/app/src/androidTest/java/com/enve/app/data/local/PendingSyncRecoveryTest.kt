package com.enve.app.data.local

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.enve.app.data.reader.EnveReadingProgressStore
import com.enve.core.data.local.PendingProgressPush
import com.enve.core.data.local.toCachedBook
import com.enve.core.data.model.AppMediaType
import com.enve.core.data.model.Book
import com.enve.core.data.model.BookSource
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class PendingSyncRecoveryTest {
    @Test
    fun firstOfflineReadingPositionSurvivesCatalogInvalidationAndProcessRestart() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val name = "enve-recovery-${UUID.randomUUID()}.db"
        fun open() = Room.databaseBuilder(context, ReaderDatabase::class.java, name).build()
        var db = open()
        try {
            val book = Book("42", "Winter Atlas", source = BookSource.ENVE_LIBRARY, connectionId = "home",
                mediaType = AppMediaType.EBOOK, hasEbook = true, isDownloaded = true)
            val locator = """{"providerFileId":"9","observedAt":120,"locations":{"cfi":"epubcfi(/6/2!/4/2:3)"}}"""
            db.bookCacheDao().upsert(listOf(book.toCachedBook()))
            EnveReadingProgressStore(db).stage(book, .4f, locator, 130L, queue = true)
            db.bookCacheDao().clearCatalogPreservingAudioCheckpoints()
            db.bookCacheDao().deleteCatalogForConnectionPreservingAudioCheckpoints("home")
            db.close()
            db = open()
            val retry = db.pendingProgressPushDao().getAll().single()
            assertEquals(PendingProgressPush("42", book.source.name, "home", "EBOOK", .4f, false, 130L), retry)
            assertEquals(locator, db.bookCacheDao().getByCacheKey(book.uniqueKey)?.epubLocator)
            EnveReadingProgressStore(db).acknowledge(book, .4f, locator, 130L)
            assertEquals(emptyList<PendingProgressPush>(), db.pendingProgressPushDao().getAll())
        } finally {
            db.close()
            context.deleteDatabase(name)
        }
    }

    @Test
    fun failureSurvivesReopenAndCapturedActionsCannotChangeANewerCheckpoint() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val name = "sync-recovery-${UUID.randomUUID()}.db"
        fun open() = Room.databaseBuilder(context, ReaderDatabase::class.java, name).build()
        var db = open()
        try {
            val original = PendingProgressPush("42", connectionKey = "server-a", mediaType = "EBOOK",
                percentage = 0.4f, isFinished = false, createdAt = 100L)
            val other = original.copy(connectionKey = "server-b")
            var dao = db.pendingProgressPushDao()
            dao.upsert(original)
            dao.upsert(other)
            assertEquals(1, dao.recordFailureIfUnchanged("42", original.source, "server-a", 100L, 0.4f, original.mediaType, original.isFinished, 200L, "Try again."))
            db.close()
            db = open()
            dao = db.pendingProgressPushDao()
            assertEquals("Try again.", dao.get("42", original.source, "server-a", original.mediaType)?.lastError)
            assertNull(dao.get("42", original.source, "server-b", original.mediaType)?.lastError)
            val newer = original.copy(createdAt = 300L, percentage = 0.2f)
            dao.upsert(newer)
            assertEquals(0, dao.deleteIfUnchanged("42", original.source, "server-a", 100L, 0.4f, original.mediaType, original.isFinished))
            assertEquals(0, dao.recordFailureIfUnchanged("42", original.source, "server-a", 100L, 0.4f, original.mediaType, original.isFinished, 400L, "Old failure"))
            assertEquals(newer, dao.get("42", original.source, "server-a", original.mediaType))
            val finished = newer.copy(isFinished = true)
            dao.upsert(finished)
            assertEquals(0, dao.deleteIfUnchanged("42", newer.source, "server-a", newer.createdAt, newer.percentage, newer.mediaType, false))
            assertEquals(0, dao.recordFailureIfUnchanged("42", newer.source, "server-a", newer.createdAt, newer.percentage,
                newer.mediaType, false, 500L, "Old failure"))
            assertEquals(finished, dao.get("42", original.source, "server-a", original.mediaType))
            assertEquals(1, dao.deleteIfUnchanged("42", original.source, "server-a", 300L, 0.2f, finished.mediaType, finished.isFinished))
            assertEquals(listOf(other), dao.observeAll().first())
        } finally {
            db.close()
            context.deleteDatabase(name)
        }
    }
}

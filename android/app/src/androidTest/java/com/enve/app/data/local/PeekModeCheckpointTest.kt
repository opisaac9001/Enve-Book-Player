package com.enve.app.data.local

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.enve.app.data.reader.EpubBridgeCheckpointStore
import com.enve.core.reader.EpubBridgeCheckpoint
import com.enve.core.reader.ReaderEngineKind
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PeekModeCheckpointTest {
    @Test
    fun previewCannotCommitOrDisplaceAnActiveWriter() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val database = Room.inMemoryDatabaseBuilder(context, ReaderDatabase::class.java).build()
        try {
            val store = EpubBridgeCheckpointStore(database, context)
            val writer = store.beginSession("book", "abc", "1", ReaderEngineKind.READIUM)
            val first = EpubBridgeCheckpoint(
                publicationSha256 = "abc", providerFileId = "1", revision = 0L, writerEpoch = writer.writerEpoch,
                observedAt = 100L, sourceEngine = ReaderEngineKind.READIUM, totalProgression = 0.25,
            )
            val saved = checkNotNull(store.commit(writer, first))
            val preview = store.beginSession("book", "abc", "1", ReaderEngineKind.READIUM, readOnly = true)
            val candidate = saved.copy(observedAt = 200L, totalProgression = 1.0)
            assertNull(store.commit(preview, candidate))
            assertEquals(saved, store.checkpoint("book"))
            assertNotNull(store.commit(writer, candidate))
            store.beginSession("unread", "xyz", "2", ReaderEngineKind.READIUM, readOnly = true)
            assertNull(store.checkpoint("unread"))
        } finally {
            database.close()
        }
    }
}

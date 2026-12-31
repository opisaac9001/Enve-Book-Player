package com.enve.core.data.local

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.nio.file.Files

class ComicReadingDirectionOverrideStoreTest {
    @Test
    fun overridesPersistPerBookWithoutBecomingADefaultForOtherBooks() = runBlocking {
        val directory = Files.createTempDirectory("comic-direction").toFile()
        val file = directory.resolve("settings.preferences_pb")
        var job = SupervisorJob()
        try {
            var dataStore = PreferenceDataStoreFactory.create(scope = CoroutineScope(job + Dispatchers.IO)) { file }
            var store = ComicReadingDirectionOverrideStore(dataStore)
            assertEquals("LEFT_TO_RIGHT", store.defaultDirection.first())
            store.saveDefaultDirection("RIGHT_TO_LEFT")
            assertNull(store.direction("komga:issue-1"))
            store.saveProviderDirection("komga:issue-1", "WEBTOON")
            store.save("komga:issue-1", "RIGHT_TO_LEFT")
            store.save("komga:issue-2", "LEFT_TO_RIGHT")
            job.cancelAndJoin()

            job = SupervisorJob()
            dataStore = PreferenceDataStoreFactory.create(scope = CoroutineScope(job + Dispatchers.IO)) { file }
            store = ComicReadingDirectionOverrideStore(dataStore)
            assertEquals("RIGHT_TO_LEFT", store.defaultDirection.first())
            assertEquals("RIGHT_TO_LEFT", store.direction("komga:issue-1"))
            assertEquals("WEBTOON", store.providerDirection("komga:issue-1"))
            assertNull(store.providerDirection("komga:issue-2"))
            assertEquals("LEFT_TO_RIGHT", store.direction("komga:issue-2"))
            assertNull(store.direction("komga:issue-3"))
            store.save("komga:issue-4", "RIGHT_TO_LEFT")
            assertNull(store.direction("komga:issue-5"))
        } finally {
            job.cancelAndJoin()
            directory.deleteRecursively()
        }
    }

    @Test
    fun continuationAndInspectionStartOffAndPersist() = runBlocking {
        val directory = Files.createTempDirectory("comic-inspection").toFile()
        val file = directory.resolve("settings.preferences_pb")
        var job = SupervisorJob()
        try {
            var store = ComicReadingDirectionOverrideStore(
                PreferenceDataStoreFactory.create(scope = CoroutineScope(job + Dispatchers.IO)) { file },
            )
            assertEquals(false, store.continueSeries.first())
            assertEquals(false, store.inspectContrast.first())
            assertEquals("X2", store.inspectPower.first())
            store.saveContinueSeries(true)
            store.saveInspectContrast(true)
            store.saveInspectPower("PIXEL")
            job.cancelAndJoin()

            job = SupervisorJob()
            store = ComicReadingDirectionOverrideStore(
                PreferenceDataStoreFactory.create(scope = CoroutineScope(job + Dispatchers.IO)) { file },
            )
            assertEquals(true, store.continueSeries.first())
            assertEquals(true, store.inspectContrast.first())
            assertEquals("PIXEL", store.inspectPower.first())
            store.saveInspectContrast(false)
            assertEquals(false, store.inspectContrast.first())
        } finally {
            job.cancelAndJoin()
            directory.deleteRecursively()
        }
    }

    @Test
    fun clearingAnOverrideReturnsTheBookToAutomaticDirection() = runBlocking {
        val directory = Files.createTempDirectory("comic-direction-clear").toFile()
        val job = SupervisorJob()
        try {
            val dataStore = PreferenceDataStoreFactory.create(scope = CoroutineScope(job + Dispatchers.IO)) {
                directory.resolve("settings.preferences_pb")
            }
            val store = ComicReadingDirectionOverrideStore(dataStore)
            store.saveProviderDirection("komga:issue-1", "WEBTOON")
            store.save("komga:issue-1", "RIGHT_TO_LEFT")
            store.save("komga:issue-2", "WEBTOON")
            store.clear("komga:issue-1")
            assertNull(store.direction("komga:issue-1"))
            assertEquals("WEBTOON", store.providerDirection("komga:issue-1"))
            assertEquals("WEBTOON", store.direction("komga:issue-2"))
            store.saveProviderDirection("komga:issue-1", null)
            assertNull(store.providerDirection("komga:issue-1"))
        } finally {
            job.cancelAndJoin()
            directory.deleteRecursively()
        }
    }
}

package com.enve.app.data.local

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.nio.file.Files
import java.util.UUID

class RoomDeliveryStoreTest {
    private val dune = RoomDeliveryItem(bookId = 42, fileId = 7)
    private val emma = RoomDeliveryItem(bookId = 43, fileId = 9)

    @Test
    fun requestKeysSurviveAReopenUntilTheServerAnswers() = runBlocking {
        val directory = Files.createTempDirectory("room-delivery").toFile()
        var job = SupervisorJob()
        try {
            fun open() = RoomDeliveryStore(
                PreferenceDataStoreFactory.create(scope = CoroutineScope(job + Dispatchers.IO)) {
                    directory.resolve("adult.preferences_pb")
                },
            )
            val keys = open().requestKeys("home", 3, listOf(dune, emma))
            assertEquals(keys[dune], UUID.fromString(keys.getValue(dune)).toString())
            assertNotEquals(keys[dune], keys[emma])
            job.cancelAndJoin()

            job = SupervisorJob()
            val store = open()
            assertEquals(keys, store.requestKeys("home", 3, listOf(dune, emma)))

            store.settle("home", 3, listOf(dune))
            val next = store.requestKeys("home", 3, listOf(dune, emma))
            assertNotEquals(keys[dune], next[dune])
            assertEquals(keys[emma], next[emma])
        } finally {
            job.cancelAndJoin()
            directory.deleteRecursively()
        }
    }

    @Test
    fun keysAndTheLastReaderStayWithTheirProfileConnectionAndDestination() = runBlocking {
        val directory = Files.createTempDirectory("room-delivery").toFile()
        val job = SupervisorJob()
        try {
            fun open(name: String) = RoomDeliveryStore(
                PreferenceDataStoreFactory.create(scope = CoroutineScope(job + Dispatchers.IO)) {
                    directory.resolve("$name.preferences_pb")
                },
            )
            val adult = open("adult")
            val child = open("child")
            val key = adult.requestKeys("home", 3, listOf(dune)).getValue(dune)
            adult.rememberDestination("home", 3)

            assertNotEquals(key, adult.requestKeys("work", 3, listOf(dune))[dune])
            assertNotEquals(key, adult.requestKeys("home", 4, listOf(dune))[dune])
            assertNotEquals(key, child.requestKeys("home", 3, listOf(dune))[dune])
            assertEquals(key, adult.requestKeys("home", 3, listOf(dune))[dune])
            assertEquals(3, adult.lastDestination("home"))
            assertNull(adult.lastDestination("work"))
            assertNull(child.lastDestination("home"))
        } finally {
            job.cancelAndJoin()
            directory.deleteRecursively()
        }
    }
}

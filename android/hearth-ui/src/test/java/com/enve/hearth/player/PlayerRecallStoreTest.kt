package com.enve.hearth.player

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class PlayerRecallStoreTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val recall = PlayerRecall(
        hiddenLandmarks = setOf(LandmarkKind.CLIP),
        books = mapOf(
            "book" to BookRecall(
                loop = PracticeLoop("book", 90_000, 1.5f, 0.75f, 60_000, 70_000, running = true),
                loopOwnsSpeed = true,
                sleepStarts = listOf(30_000, 90_000),
                sleepStop = PlayerRecovery.SleepStop("book", 30_000, 95_000),
                ownStops = listOf(StopPoint("own-120000", 120_000, "Here")),
                clubStops = listOf(StopPoint("club-c-p", 200_000, "Club · Part", ClubCheckpointRef("c", "r", "p"))),
                autoStop = false,
                releasedStopId = "own-120000",
            ),
        ),
    )

    @Test
    fun roundTripsEveryRecoverableField() = runBlocking {
        val file = File(folder.root, "player/recall.json")
        PlayerRecallStore(file).save(recall)
        assertEquals(recall, PlayerRecallStore(file).load())
        assertTrue(File(folder.root, "player").listFiles().orEmpty().none { it.name.endsWith(".tmp") })
    }

    @Test
    fun profilesKeepSeparateFiles() = runBlocking {
        val adult = PlayerRecallStore(File(folder.newFolder("adult"), "player/recall.json"))
        val child = PlayerRecallStore(File(folder.newFolder("child"), "player/recall.json"))
        adult.save(recall)
        assertEquals(PlayerRecall(), child.load())
        assertEquals(recall, adult.load())
    }

    @Test
    fun unreadableFilesStartFresh() = runBlocking {
        val file = File(folder.root, "player/recall.json")
        file.parentFile!!.mkdirs()
        file.writeText("{not json")
        assertEquals(PlayerRecall(), PlayerRecallStore(file).load())
        file.writeText("""{"books":{"book":{"autoStop":"maybe"}}}""")
        assertEquals(PlayerRecall(), PlayerRecallStore(file).load())
    }

    @Test
    fun emptyBooksAreDroppedAndOldestBooksPruned() {
        var pruned = PlayerRecall()
        repeat(PlayerRecall.MAX_BOOKS + 5) { pruned = pruned.with("book$it", BookRecall(sleepStarts = listOf(it.toLong()))) }
        assertEquals(PlayerRecall.MAX_BOOKS, pruned.books.size)
        assertEquals("book5", pruned.books.keys.first())
        pruned = pruned.with("book5", BookRecall())
        assertTrue("book5" !in pruned.books)
    }
}

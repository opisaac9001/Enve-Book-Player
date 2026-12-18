package com.enve.hearth.player

import com.enve.core.data.model.AudiobookBookmark
import com.enve.engine.playback.ReadAloudLyricLine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayerRecoveryChoicesTest {
    private val lines = listOf(
        ReadAloudLyricLine("a", "Alpha.", 0, 1_000_000, 1_004_000),
        ReadAloudLyricLine("b", "Beta.", 1, 1_004_000, 1_009_000),
        ReadAloudLyricLine("c", "Gamma.", 2, 1_009_000, 1_015_000),
    )

    @Test
    fun sleepStopOffersTimerStartStopAndEarlierBookmark() {
        val recovery = PlayerRecovery.SleepStop("book", 1_000_500, 1_010_000)
        val bookmarks = listOf(bookmark("before", 900), bookmark("after", 1_200))
        val choices = PlayerPracticePolicy.recoveryChoices(recovery, lines, bookmarks)
        assertEquals(listOf("Timer started", "Playback stopped", "Nearest bookmark"), choices.map { it.label })
        assertEquals(listOf(1_000_500L, 1_010_000L, 900_000L), choices.map { it.positionMs })
        assertEquals(listOf("Alpha.", "Gamma.", "before"), choices.map { it.detail })
    }

    @Test
    fun sleepStopWithoutTimedTextStillOffersTimes() {
        val recovery = PlayerRecovery.SleepStop("book", 5_000, 65_000)
        val choices = PlayerPracticePolicy.recoveryChoices(recovery, emptyList(), emptyList())
        assertEquals(listOf(5_000L, 65_000L), choices.map { it.positionMs })
        assertTrue(choices.all { it.detail == null })
    }

    @Test
    fun longBreakOffersRecapRewindAndStopWithoutDuplicates() {
        val recovery = PlayerRecovery.LongBreak("book", 1_015_000, PlayerPracticePolicy.LONG_BREAK_MS)
        val choices = PlayerPracticePolicy.recoveryChoices(recovery, lines, emptyList())
        assertEquals(listOf("Last lines", "A little earlier", "Where you stopped"), choices.map { it.label })
        assertEquals(listOf(1_000_000L, 985_000L, 1_015_000L), choices.map { it.positionMs })

        val early = PlayerRecovery.LongBreak("book", 0, PlayerPracticePolicy.LONG_BREAK_MS)
        assertEquals(listOf(0L), PlayerPracticePolicy.recoveryChoices(early, emptyList(), emptyList()).map { it.positionMs })
    }

    @Test
    fun auditionRestoresOnlyWhileTheSameRecoveryIsOpenOnTheSameBook() {
        val recovery = PlayerRecovery.SleepStop("book", 1_000, 60_000)
        assertTrue(PlayerPracticePolicy.restoresAfterAudition(recovery, recovery, "book"))
        assertFalse(PlayerPracticePolicy.restoresAfterAudition(recovery, null, "book"))
        assertFalse(PlayerPracticePolicy.restoresAfterAudition(recovery, recovery, "other"))
        assertFalse(PlayerPracticePolicy.restoresAfterAudition(recovery, recovery.copy(stoppedMs = 61_000), "book"))
    }

    private fun bookmark(id: String, seconds: Long) =
        AudiobookBookmark(id = id, bookId = "book", position = seconds, title = id)
}

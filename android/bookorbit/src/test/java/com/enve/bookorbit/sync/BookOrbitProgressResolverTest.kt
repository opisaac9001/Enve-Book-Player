package com.enve.bookorbit.sync

import com.enve.bookorbit.bookOrbitEpubLocator
import com.enve.core.reader.EpubNarrationPosition
import org.junit.Assert.assertEquals
import org.junit.Test

class BookOrbitProgressResolverTest {
    @Test
    fun nativePercentagesDoNotDiscardAnExactAnchorAtTheSamePosition() {
        val saved = bookOrbitEpubLocator("epubcfi(/6/4!/4/2:1)", .42f, 4, 1000L)
        val percent = bookOrbitEpubLocator(null, .42f, 4, 2000L)
        fun resolve(from: String, to: String, progress: Float = .42f) =
            BookOrbitProgressResolver.resolve(.42f, 1000L, progress, 2000L, from, to, nativeLibrary = true)
        assertEquals(BookOrbitProgressDecision.NONE, resolve(saved, percent))
        assertEquals(BookOrbitProgressDecision.NONE, resolve("""{"page":10}""", percent))
        assertEquals(BookOrbitProgressDecision.PULL, resolve(saved, percent, .16f))
        assertEquals(BookOrbitProgressDecision.PULL, resolve("""{"page":10}""", """{"page":11}"""))
        assertEquals(BookOrbitProgressDecision.PULL, resolve(percent, saved))
    }

    @Test
    fun nativeLibraryHonorsTheLastEditEvenWhenReopeningAFinishedBook() {
        fun resolve(local: Float, remote: Float, time: Long?) =
            BookOrbitProgressResolver.resolve(local, 1000L, remote, time, nativeLibrary = true)
        assertEquals(BookOrbitProgressDecision.PULL, resolve(1f, .16f, 2001L))
        assertEquals(BookOrbitProgressDecision.PULL, resolve(.42f, .419f, 1001L))
        assertEquals(BookOrbitProgressDecision.NONE, resolve(.42f, .64f, 1000L))
        assertEquals(BookOrbitProgressDecision.NONE, resolve(0f, .47f, 999L))
        assertEquals(BookOrbitProgressDecision.NONE, resolve(.42f, .64f, null))
        assertEquals(BookOrbitProgressDecision.PUSH, resolve(.16f, 1f, 999L))
        assertEquals(BookOrbitProgressDecision.CONFLICT, BookOrbitProgressResolver.resolve(1f, 1000L, .16f, 2001L))
    }

    @Test
    fun newerNarrationCanRewindToARepeatedFragmentInAnotherChapter() {
        val local = bookOrbitEpubLocator(null, 0.85f, narration = EpubNarrationPosition(1, "s3", 85000))
        val server = bookOrbitEpubLocator(null, 0.85f, narration = EpubNarrationPosition(0, "s3"))
        assertEquals(BookOrbitProgressDecision.PULL,
            BookOrbitProgressResolver.resolve(0.85f, 1000L, 0.85f, 1100L, local, server))
        assertEquals(BookOrbitProgressDecision.PUSH,
            BookOrbitProgressResolver.resolve(0.85f, 1200L, 0.85f, 1100L, local, server))
    }

    @Test
    fun newerExactPositionWinsEvenForSamePercentageBackwardAndZeroMoves() {
        val earlier = bookOrbitEpubLocator("epubcfi(/6/8!/4/2:10)", 0.5f)
        val later = bookOrbitEpubLocator("epubcfi(/6/8!/4/2:20)", 0.5f)
        for (percentage in listOf(0.5f, 0.499f, 0.2f, 0f)) {
            assertEquals(BookOrbitProgressDecision.PULL,
                BookOrbitProgressResolver.resolve(0.5f, 1000L, percentage, 1100L, earlier, later))
            assertEquals(BookOrbitProgressDecision.PUSH,
                BookOrbitProgressResolver.resolve(percentage, 1100L, 0.5f, 1000L, later, earlier))
        }
    }

    @Test
    fun equalOrUnknownTimestampsDoNotInventCfiOrdering() {
        val earlier = bookOrbitEpubLocator("epubcfi(/6/8!/4/2:10)", 0.5f)
        val later = bookOrbitEpubLocator("epubcfi(/6/8!/4/2:20)", 0.5f)
        for (time in listOf(null, 1000L)) {
            assertEquals(BookOrbitProgressDecision.NONE,
                BookOrbitProgressResolver.resolve(0.5f, time, 0.5f, 1000L, earlier, later))
        }
        assertEquals(BookOrbitProgressDecision.NONE,
            BookOrbitProgressResolver.resolve(0.5f, 1000L, 0.5f, 2000L, later, later))
    }

    @Test
    fun remoteNewerAndAheadPulls() {
        assertEquals(
            BookOrbitProgressDecision.PULL,
            BookOrbitProgressResolver.resolve(0.25f, 1_000L, 0.5f, 3_000L),
        )
    }

    @Test
    fun localNewerAndAheadPushes() {
        assertEquals(
            BookOrbitProgressDecision.PUSH,
            BookOrbitProgressResolver.resolve(0.5f, 3_000L, 0.25f, 1_000L),
        )
    }

    @Test
    fun newerSideBehindIsConflict() {
        assertEquals(
            BookOrbitProgressDecision.CONFLICT,
            BookOrbitProgressResolver.resolve(0.75f, 1_000L, 0.5f, 3_000L),
        )
    }

    @Test
    fun equalProgressDoesNothing() {
        assertEquals(
            BookOrbitProgressDecision.NONE,
            BookOrbitProgressResolver.resolve(0.5f, 1_000L, 0.502f, 5_000L),
        )
    }

    @Test
    fun undatedProgressDoesNotOverwriteEitherSideWhenTheRemoteIsAheadOfAnExactAnchor() {
        assertEquals(
            BookOrbitProgressDecision.PUSH,
            BookOrbitProgressResolver.resolve(0.45f, 5_000L, 0.6f, null),
        )
        assertEquals(
            BookOrbitProgressDecision.NONE,
            BookOrbitProgressResolver.resolve(
                localPercentage = 0.45f,
                localUpdatedAt = 5_000L,
                remotePercentage = 0.6f,
                remoteUpdatedAt = null,
                localLocator = bookOrbitEpubLocator("epubcfi(/6/8!/4/2:20)", 0.45f),
                remoteLocator = null,
            ),
        )
    }

    @Test
    fun newerPercentageOnlyRemoteProgressMovesPastAnOlderExactLocalAnchor() {
        val local = bookOrbitEpubLocator("epubcfi(/6/8!/4/2:20)", 0.07f)
        val remote = bookOrbitEpubLocator(null, 0.22f, 42, 8_000L)
        assertEquals(
            BookOrbitProgressDecision.PULL,
            BookOrbitProgressResolver.resolve(0.07f, 5_000L, 0.22f, 8_000L, local, remote),
        )
        assertEquals(
            BookOrbitProgressDecision.CONFLICT,
            BookOrbitProgressResolver.resolve(0.22f, 5_000L, 0.07f, 8_000L, local, remote),
        )
        assertEquals(
            BookOrbitProgressDecision.NONE,
            BookOrbitProgressResolver.resolve(0.07f, 5_000L, 0.07f, 8_000L, local, remote),
        )
    }

    @Test
    fun timestamplessSidesStillFallBackToTheFurtherPosition() {
        assertEquals(
            BookOrbitProgressDecision.PULL,
            BookOrbitProgressResolver.resolve(0.25f, null, 0.5f, null),
        )
        assertEquals(
            BookOrbitProgressDecision.PULL,
            BookOrbitProgressResolver.resolve(0.25f, null, 0.5f, 3_000L),
        )
        assertEquals(
            BookOrbitProgressDecision.PUSH,
            BookOrbitProgressResolver.resolve(0.5f, null, 0.25f, 3_000L),
        )
    }

    @Test
    fun aTimestamplessRemoteStillWinsWhenTheBookWasNeverOpenedLocally() {
        assertEquals(
            BookOrbitProgressDecision.PULL,
            BookOrbitProgressResolver.resolve(0f, 5_000L, 0.6f, null),
        )
    }
}

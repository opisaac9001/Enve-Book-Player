package com.enve.app.ui.screens.reader

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReaderPageCurlDragTest {
    @Test
    fun rightToLeftBooksMirrorTheCurlOriginAndSwipeDirection() {
        assertTrue(ReaderPageCurlGeometry.curlsFromRight(forward = true, rightToLeft = false))
        assertFalse(ReaderPageCurlGeometry.curlsFromRight(forward = true, rightToLeft = true))
        assertTrue(ReaderPageCurlGeometry.curlsFromRight(forward = false, rightToLeft = true))
        assertTrue(ReaderPageCurlGeometry.forwardForSwipe(dx = -40f, rightToLeft = false))
        assertFalse(ReaderPageCurlGeometry.forwardForSwipe(dx = -40f, rightToLeft = true))
        assertTrue(ReaderPageCurlGeometry.forwardForSwipe(dx = 40f, rightToLeft = true))
    }

    @Test
    fun onlyMostlyHorizontalMovementPastSlopIsATurn() {
        assertTrue(ReaderPageCurlGeometry.isTurnSwipe(dx = 30f, dy = 10f, slop = 16f))
        assertFalse(ReaderPageCurlGeometry.isTurnSwipe(dx = 12f, dy = 0f, slop = 16f))
        assertFalse(ReaderPageCurlGeometry.isTurnSwipe(dx = 30f, dy = 28f, slop = 16f))
    }

    @Test
    fun dragProgressFollowsTheFingerFromWhereThePageWasGrabbed() {
        val fromEdge = ReaderPageCurlGeometry.dragProgress(startX = 1000f, x = 500f, left = 0f, width = 1000f, fromRight = true)
        assertEquals(0.5f, fromEdge, 0.001f)
        val fromMiddle = ReaderPageCurlGeometry.dragProgress(startX = 500f, x = 0f, left = 0f, width = 1000f, fromRight = true)
        assertEquals(1f, fromMiddle, 0.001f)
        val mirrored = ReaderPageCurlGeometry.dragProgress(startX = 100f, x = 600f, left = 100f, width = 1000f, fromRight = false)
        assertEquals(0.5f, mirrored, 0.001f)
        assertEquals(0f, ReaderPageCurlGeometry.dragProgress(800f, 900f, 0f, 1000f, true), 0f)
        assertEquals(0f, ReaderPageCurlGeometry.dragProgress(800f, 100f, 0f, 0f, true), 0f)
    }

    @Test
    fun releaseCommitsOnDistanceOrAFlingAndAFlingBackRollsBack() {
        assertTrue(ReaderPageCurlGeometry.commits(progress = 0.4f, velocityDpPerSecond = 0f))
        assertFalse(ReaderPageCurlGeometry.commits(progress = 0.2f, velocityDpPerSecond = 0f))
        assertTrue(ReaderPageCurlGeometry.commits(progress = 0.05f, velocityDpPerSecond = 900f))
        assertFalse(ReaderPageCurlGeometry.commits(progress = 0.9f, velocityDpPerSecond = -900f))
        assertEquals(400f, ReaderPageCurlGeometry.towardTurn(-400f, fromRight = true), 0f)
        assertEquals(400f, ReaderPageCurlGeometry.towardTurn(400f, fromRight = false), 0f)
    }

    @Test
    fun liftTracksTheTouchedCorner() {
        assertEquals(-1f, ReaderPageCurlGeometry.lift(y = 100f, top = 100f, height = 800f), 0.001f)
        assertEquals(1f, ReaderPageCurlGeometry.lift(y = 900f, top = 100f, height = 800f), 0.001f)
        assertEquals(0f, ReaderPageCurlGeometry.lift(y = 500f, top = 100f, height = 800f), 0.001f)
    }

    @Test
    fun depthSoftensOnDarkPaperAndDisappearsInHighContrast() {
        assertEquals(1f, ReaderPageCurlGeometry.depth(0xFFFAF7F2.toInt(), highContrast = false), 0f)
        assertTrue(ReaderPageCurlGeometry.depth(0xFF000000.toInt(), highContrast = false) < 1f)
        assertEquals(0f, ReaderPageCurlGeometry.depth(0xFFFAF7F2.toInt(), highContrast = true), 0f)
    }

    @Test
    fun settleDurationScalesWithRemainingDistance() {
        assertTrue(ReaderPageCurlGeometry.settleDurationMs(0.9f, 1f) < ReaderPageCurlGeometry.settleDurationMs(0f, 1f))
        assertEquals(ReaderPageCurlGeometry.settleDurationMs(0f, 1f), ReaderPageCurlGeometry.settleDurationMs(1f, 0f))
    }

    @Test
    fun committedDragTurnsOnceTracksTheFingerAndFinishesTheCurl() = runBlocking {
        val events = mutableListOf<String>()
        val drag = runner(events).drag(true, awaitTurn = { { events += "settled" } }, perform = { events += "perform" }, revert = { events += "revert" })
        awaitEvent(events, "track:0.0")
        drag.follow(0.4f)
        drag.release(commit = true)
        awaitEvent(events, "release:snapshot")

        assertEquals(
            listOf("capture", "present:snapshot:true", "perform", "settled", "track:0.0", "track:0.4", "settle:0.4>1.0", "release:snapshot"),
            events,
        )
    }

    @Test
    fun rolledBackDragRestoresThePageBeforeRevealingIt() = runBlocking {
        val events = mutableListOf<String>()
        val drag = runner(events).drag(false, awaitTurn = { { events += "settled" } }, perform = { events += "perform" }, revert = { events += "revert" })
        awaitEvent(events, "track:0.0")
        drag.follow(0.2f)
        drag.release(commit = false)
        awaitEvent(events, "release:snapshot")

        assertEquals(
            listOf("capture", "present:snapshot:false", "perform", "settled", "track:0.0", "track:0.2", "settle:0.2>0.0", "revert", "settled", "release:snapshot"),
            events,
        )
    }

    @Test
    fun fingerMovesAfterReleaseAreIgnored() = runBlocking {
        val events = mutableListOf<String>()
        val gate = CompletableDeferred<Unit>()
        val drag = runner(events, settle = { from, to -> events += "settle:$from>$to"; gate.await() })
            .drag(true, awaitTurn = { { } }, perform = { events += "perform" }, revert = { })
        awaitEvent(events, "track:0.0")
        drag.release(commit = true)
        drag.follow(0.9f)
        gate.complete(Unit)
        awaitEvent(events, "release:snapshot")

        assertFalse("track:0.9" in events)
    }

    @Test
    fun failedCaptureStillTurnsOnACommittedRelease() = runBlocking {
        val events = mutableListOf<String>()
        val drag = runner(events, capture = { events += "capture"; null })
            .drag(true, awaitTurn = { { } }, perform = { events += "perform" }, revert = { events += "revert" })
        drag.release(commit = true)
        awaitEvent(events, "perform")

        assertEquals(listOf("capture", "perform"), events)
    }

    @Test
    fun failedCaptureWithRollbackNeverTurns() = runBlocking {
        val events = mutableListOf<String>()
        val runner = runner(events, capture = { events += "capture"; null })
        val drag = runner.drag(true, awaitTurn = { { } }, perform = { events += "perform" }, revert = { events += "revert" })
        drag.release(commit = false)
        withTimeout(2_000) { while (runner.active) yield() }

        assertEquals(listOf("capture"), events)
    }

    @Test
    fun aTapDuringADragDropsTheOverlayAndTurnsDirectly() = runBlocking {
        val events = mutableListOf<String>()
        val runner = runner(events)
        runner.drag(true, awaitTurn = { { } }, perform = { events += "dragged" }, revert = { events += "revert" })
        awaitEvent(events, "track:0.0")
        runner.turn(true, true, awaitTurn = { { } }, perform = { events += "tapped" })
        awaitEvent(events, "release:snapshot")
        delay(50)

        assertEquals(listOf("dragged", "tapped"), events.filter { it == "dragged" || it == "tapped" })
        assertFalse("revert" in events)
        assertFalse(runner.active)
    }

    @Test
    fun aRendererThatNeverSettlesHoldsTheOverlayUntilRelease() = runBlocking {
        val events = mutableListOf<String>()
        val drag = runner(events).drag(true, awaitTurn = { { awaitCancellation() } }, perform = { events += "perform" }, revert = { })
        awaitEvent(events, "perform")
        drag.follow(0.5f)
        delay(150)
        drag.release(commit = true)
        awaitEvent(events, "release:snapshot")

        assertFalse(events.any { it.startsWith("track") || it.startsWith("settle") })
    }

    @Test
    fun closedRunnerIgnoresDrags() = runBlocking {
        val events = mutableListOf<String>()
        val runner = runner(events)
        runner.close()
        runner.drag(true, awaitTurn = { { } }, perform = { events += "perform" }, revert = { })
        delay(50)

        assertTrue(events.isEmpty())
    }

    private fun CoroutineScope.runner(
        events: MutableList<String>,
        capture: suspend () -> String? = { events += "capture"; "snapshot" },
        settle: suspend (Float, Float) -> Unit = { from, to -> events += "settle:$from>$to" },
    ) = ReaderPageCurlRunner(
        scope = this,
        capture = capture,
        present = { snapshot, forward -> events += "present:$snapshot:$forward" },
        animate = { events += "animate" },
        dismiss = { events += "release:$it" },
        settleTimeoutMs = 100,
        track = { events += "track:$it" },
        settle = settle,
    )

    private suspend fun awaitEvent(events: List<String>, event: String) {
        withTimeout(2_000) { while (event !in events) yield() }
    }
}

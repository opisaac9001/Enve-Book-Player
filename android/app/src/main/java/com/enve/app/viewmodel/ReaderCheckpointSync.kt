package com.enve.app.viewmodel

import com.enve.core.data.sync.SupersededReadingProgress
import com.enve.core.reader.EpubBridgeCheckpoint
import org.readium.r2.shared.publication.Locator
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

internal data class CheckpointCandidate(
    val checkpoint: EpubBridgeCheckpoint,
    val observedAt: Long,
    val local: Boolean = false,
)

private fun checkpointPrecision(checkpoint: EpubBridgeCheckpoint): Int = when {
    !checkpoint.epubCfi.isNullOrBlank() -> 4
    !checkpoint.textQuote?.exact.isNullOrBlank() -> 3
    checkpoint.domRange != null || !checkpoint.cssSelector.isNullOrBlank() -> 2
    !checkpoint.href.isNullOrBlank() -> 1
    else -> 0
}

internal fun selectCheckpointCandidate(candidates: List<CheckpointCandidate>): EpubBridgeCheckpoint? {
    val newest = candidates.maxWithOrNull(
        compareBy<CheckpointCandidate> { it.observedAt }
            .thenBy { checkpointPrecision(it.checkpoint) },
    ) ?: return null
    val local = candidates.firstOrNull(CheckpointCandidate::local) ?: return newest.checkpoint
    if (newest === local || local.checkpoint.revision <= 0L) return newest.checkpoint
    val sameEpubCfi = local.checkpoint.epubCfi != null &&
        local.checkpoint.epubCfi == newest.checkpoint.epubCfi
    return if (sameEpubCfi) {
        local.checkpoint.copy(observedAt = newest.observedAt)
    } else {
        newest.checkpoint
    }
}

internal class ProgressPushWindow(private val debounceMs: Long, private val maxWaitMs: Long) {
    private var dueAtMs: Long? = null

    fun delayMs(nowMs: Long): Long {
        val dueAt = dueAtMs ?: (nowMs + maxWaitMs).also { dueAtMs = it }
        return minOf(debounceMs, dueAt - nowMs).coerceAtLeast(0L)
    }

    fun reset() {
        dueAtMs = null
    }
}

internal class ReaderPositionBaseline {
    private var confirmedLocatorJson: String? = null

    fun confirm(locatorJson: String?) {
        if (locatorJson != null) confirmedLocatorJson = locatorJson
    }

    fun isUnchanged(locatorJson: String?): Boolean =
        locatorJson != null && locatorJson == confirmedLocatorJson

    fun reset() {
        confirmedLocatorJson = null
    }
}

internal class FoliateCheckpointSync {
    private val mutex = Mutex()
    private var pending: EpubBridgeCheckpoint? = null

    val hasPending: Boolean get() = pending != null

    fun submit(checkpoint: EpubBridgeCheckpoint) {
        pending = checkpoint
    }

    fun reset() {
        pending = null
    }

    suspend fun flush(
        commit: suspend (EpubBridgeCheckpoint) -> EpubBridgeCheckpoint?,
        onCommitted: (EpubBridgeCheckpoint, EpubBridgeCheckpoint) -> Unit,
        push: suspend (EpubBridgeCheckpoint) -> Result<Unit>,
    ) = withContext(NonCancellable) {
        mutex.withLock {
            withTimeoutOrNull(15_000L) {
                val checkpoint = pending ?: return@withTimeoutOrNull
                val committed = commit(checkpoint) ?: return@withTimeoutOrNull
                pending = if (pending === checkpoint) committed
                else pending?.copy(revision = committed.revision)
                onCommitted(checkpoint, committed)
                val result = push(committed)
                (result.exceptionOrNull() as? CancellationException)?.let { throw it }
                if (pending === committed && (result.isSuccess || result.exceptionOrNull() is SupersededReadingProgress)) {
                    pending = null
                }
            }
        }
    }
}

internal data class ReadiumCheckpointCapture(val locator: Locator, val checkpoint: EpubBridgeCheckpoint)

internal class HeldReadingPosition {
    var generation = 0L
        private set
    private var observed: Locator? = null
    private var captured: ReadiumCheckpointCapture? = null

    fun observe(locator: Locator): Long {
        if (observed != locator) captured = null
        observed = locator
        return invalidate()
    }

    fun invalidate(): Long = ++generation

    fun hold(capture: ReadiumCheckpointCapture, since: Long): Boolean {
        if (since != generation) return false
        captured = capture
        generation++
        return true
    }

    fun current(): ReadiumCheckpointCapture? = captured
    fun locator(): Locator? = captured?.locator ?: observed

    fun retire() {
        observed = null
        captured = null
        invalidate()
    }
}

internal const val FINAL_READING_CAPTURE_TIMEOUT_MS = 400L

internal suspend fun awaitStartedReadingCapture(capture: Job?) {
    if (capture == null) return
    val completed = withTimeoutOrNull(FINAL_READING_CAPTURE_TIMEOUT_MS) {
        capture.join()
        true
    } == true
    if (!completed) capture.cancel()
}

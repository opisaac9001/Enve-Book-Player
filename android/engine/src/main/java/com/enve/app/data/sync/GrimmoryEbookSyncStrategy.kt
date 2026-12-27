package com.enve.app.data.sync

import com.enve.core.data.util.runSuspendCatching
import android.util.Log
import com.enve.core.data.local.BookCacheDao
import com.enve.core.data.local.toBook
import com.enve.core.data.model.AppMediaType
import com.enve.core.data.model.BookSource
import com.enve.app.data.repository.AggregatorRepository
import com.enve.core.data.sync.ProviderSyncStrategy
import com.enve.core.data.sync.ProviderSyncResult
import com.enve.core.reader.EpubBridgeCheckpointCodec
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class GrimmoryEbookSyncStrategy @Inject constructor(
    private val aggregatorRepository: AggregatorRepository,
    private val bookCacheDao: BookCacheDao,
    private val pending: com.enve.core.data.local.PendingProgressPushDao,
) : ProviderSyncStrategy {

    override val id: String = "grimmory-ebook"
    override val displayName: String = "Grimmory (Ebook)"

    private val minSyncIntervalMs = 60_000L
    @Volatile private var lastSyncAtMs: Long? = null

    override suspend fun sync(force: Boolean, launchOptimized: Boolean): ProviderSyncResult {
        val now = System.currentTimeMillis()
        if (!force) {
            val last = lastSyncAtMs
            if (last != null && now - last < minSyncIntervalMs) return ProviderSyncResult.ZERO
        }
        lastSyncAtMs = now

        val limit = if (launchOptimized) 12 else 40
        val cached = runSuspendCatching { bookCacheDao.getInProgressOnce(limit = limit) }
            .getOrDefault(emptyList())
            .filter { it.source == BookSource.GRIMMORY.name && it.mediaType == AppMediaType.EBOOK.name }

        if (cached.isEmpty()) return ProviderSyncResult.ZERO

        var pulled = 0
        var failed = false
        for (cachedBook in cached) {
            val book = cachedBook.toBook()
            val snapshot = aggregatorRepository.fetchEbookProgress(book)
                .onFailure { failed = true }.getOrNull() ?: continue
            val resetCutoff = aggregatorRepository.grimmoryLocalResetCutoff(book)
            if (resetCutoff != null && (snapshot.updatedAt ?: 0L) <= resetCutoff) continue

            val localWrite = pending.get(book.id, book.source.name, book.connectionId.orEmpty(), "EBOOK")
            if (localWrite != null && (snapshot.updatedAt ?: 0L) <= localWrite.createdAt) continue
            if (snapshot.updatedAt?.let { it < cachedBook.lastReadTime } == true) continue
            val localPercentage = cachedBook.epubProgress ?: cachedBook.readProgress
            val progressAdvanced = snapshot.percentage > localPercentage + 0.005f
            val exactPositionChanged = (snapshot.updatedAt ?: 0L) > cachedBook.lastReadTime &&
                kotlin.math.abs(snapshot.percentage - localPercentage) <= 0.005f &&
                snapshot.epubCfi != null && snapshot.epubCfi != EpubBridgeCheckpointCodec.cfi(cachedBook.epubLocator)
            if (!snapshot.finished && !progressAdvanced && !exactPositionChanged) continue

            runSuspendCatching {
                if (snapshot.finished) {
                    bookCacheDao.updateFinishedStatus(
                        bookId = book.id,
                        connectionId = book.connectionId,
                        finished = true,
                        nowMs = snapshot.updatedAt ?: System.currentTimeMillis(),
                    )
                } else {
                    val locator = snapshot.locatorJson ?: if (
                        snapshot.epubCfi != null || book.primaryFileType.equals("EPUB", ignoreCase = true) ||
                        book.primaryFileType.equals("KEPUB", ignoreCase = true)
                    ) {
                        buildJsonObject {
                            put("href", snapshot.href.orEmpty())
                            put("type", "application/xhtml+xml")
                            put("locations", buildJsonObject {
                                put("totalProgression", snapshot.percentage)
                                snapshot.epubCfi?.let {
                                    put("cfi", it)
                                    put("enveSourceEngine", "foliate")
                                }
                            })
                        }.toString()
                    } else null
                    bookCacheDao.updateUnifiedProgress(
                        bookId = book.id,
                        connectionId = book.connectionId,
                        progress = snapshot.percentage,
                        currentTimeSec = -1L,
                        locatorJson = locator,
                        nowMs = snapshot.updatedAt ?: cachedBook.lastReadTime,
                    )
                }
                pulled += 1
                Log.i(TAG, "Received reading progress")
            }.onFailure { failed = true }
        }

        return ProviderSyncResult(pulled = pulled, pushed = 0,
            failedBackends = if (failed) listOf(displayName) else emptyList())
    }

    private companion object { const val TAG = "GrimmoryEbookSyncStrategy" }
}

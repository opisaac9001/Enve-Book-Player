package com.enve.app.data.offline

import com.enve.app.data.NetworkStateProvider
import com.enve.app.data.links.BookLinkRepository
import com.enve.core.data.local.BookCacheDao
import com.enve.core.data.local.KeepNextOfflineSettings
import com.enve.core.data.local.KeepNextOfflineStore
import com.enve.core.data.local.PreferencesManager
import com.enve.core.data.local.toBook
import com.enve.core.data.model.AppMediaType
import com.enve.core.data.model.Book
import com.enve.core.data.model.KeepNextOfflinePolicy
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class KeepNextOfflineService @Inject constructor(
    private val store: KeepNextOfflineStore,
    private val preferences: PreferencesManager,
    private val bookCache: BookCacheDao,
    private val downloads: OfflineDownloadManager,
    private val ebookDownloads: ComicOfflineService,
    private val links: BookLinkRepository,
    private val network: NetworkStateProvider,
) {
    private val reconcileMutex = Mutex()

    suspend fun monitor(current: Book) = withContext(Dispatchers.IO) {
        if (current.mediaType != AppMediaType.AUDIOBOOK || current.seriesName.isNullOrBlank()) return@withContext
        val downloaded = downloads.downloadedKeys.map { current.offlineDownloadKey in it }.distinctUntilChanged()
        combine(store.settings, preferences.downloadOnCellular, downloaded) { settings, cellular, ready ->
            if (settings.enabled && ready) settings to cellular else null
        }.distinctUntilChanged().collectLatest { request ->
            val (settings, cellular) = request ?: return@collectLatest
            var initial = true
            network.downloadAvailability(cellular).collectLatest { available ->
                val queueForWifi = initial && !cellular
                initial = false
                if (available || queueForWifi) reconcile(current, settings, cellular, available)
            }
        }
    }

    private suspend fun reconcile(
        current: Book,
        preference: KeepNextOfflineSettings,
        allowCellular: Boolean,
        available: Boolean,
    ) {
        reconcileMutex.withLock {
            if (!downloads.isDownloaded(current.offlineDownloadKey)) return@withLock

            val series = current.seriesName?.trim()?.takeIf(String::isNotEmpty) ?: return@withLock
            val candidates = bookCache.audiobooksInSeries(
                seriesName = series,
                source = current.source.name,
                connectionId = current.connectionId,
                libraryId = current.libraryId,
            ).map { it.toBook() }
            val upcoming = KeepNextOfflinePolicy.seriesCandidates(current, candidates)
            val missing = KeepNextOfflinePolicy.downloadsNeeded(
                candidates = upcoming,
                targetCount = preference.count,
                isKeptOffline = ::isKeptOffline,
            )
            val missingEbooks = if (preference.includeEbookCompanions && available) {
                val linked = upcoming.take(preference.count).mapNotNull { audio ->
                    links.linkedEbook(audio)?.let { audio.uniqueKey to it }
                }.toMap()
                KeepNextOfflinePolicy.ebookCompanionsNeeded(
                    candidates = upcoming,
                    targetCount = preference.count,
                    linkedEbooks = linked,
                    isKeptOffline = ::isEbookKeptOffline,
                )
            } else {
                emptyList()
            }
            for (book in missing) {
                currentCoroutineContext().ensureActive()
                downloads.startAudiobookDownload(book, allowCellular)
            }
            for (book in missingEbooks) {
                currentCoroutineContext().ensureActive()
                if (!network.canDownload(allowCellular)) break
                ebookDownloads.startDownload(book)
            }
        }
    }

    private fun isEbookKeptOffline(book: Book): Boolean {
        val key = book.offlineDownloadKey
        val status = ebookDownloads.progressByDownloadKey.value[key]?.status
        return ebookDownloads.isDownloaded(key) ||
            status == ComicDownloadStatus.QUEUED ||
            status == ComicDownloadStatus.DOWNLOADING ||
            status == ComicDownloadStatus.CANCELLED
    }

    private fun isKeptOffline(book: Book): Boolean {
        val key = book.offlineDownloadKey
        val status = downloads.progressByDownloadKey.value[key]?.status
        return downloads.isDownloaded(key) ||
            status == OfflineDownloadStatus.QUEUED ||
            status == OfflineDownloadStatus.DOWNLOADING
    }
}

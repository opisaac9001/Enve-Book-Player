package com.enve.app.data.offline

import com.enve.app.data.NetworkStateProvider
import com.enve.app.data.links.BookLinkRepository
import com.enve.core.data.local.BookCacheDao
import com.enve.core.data.local.KeepNextOfflineSettings
import com.enve.core.data.local.KeepNextOfflineStore
import com.enve.core.data.local.PreferencesManager
import com.enve.core.data.local.toBook
import com.enve.core.data.local.toCachedBook
import com.enve.core.data.model.AppMediaType
import com.enve.core.data.model.Book
import com.enve.core.data.model.BookSource
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Test
import org.mockito.Mockito.doAnswer
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoInteractions
import org.mockito.Mockito.`when`

class KeepNextOfflineServiceTest {
    @Test
    fun wifiReturnQueuesOnlyTheMissingCompanionAndDisablingStopsObservation() = runBlocking {
        val store = mock(KeepNextOfflineStore::class.java)
        val preferences = mock(PreferencesManager::class.java)
        val cache = mock(BookCacheDao::class.java)
        val audio = mock(OfflineDownloadManager::class.java)
        val ebooks = mock(ComicOfflineService::class.java)
        val links = mock(BookLinkRepository::class.java)
        val network = mock(NetworkStateProvider::class.java)
        val current = Book("1", "One", seriesName = "Series", seriesNumber = "1", source = BookSource.BOOKORBIT)
        val next = current.copy(id = "2", title = "Two", seriesNumber = "2").toCachedBook()
        val linked = Book("ebook", "Two", mediaType = AppMediaType.EBOOK, connectionId = "other")
        val settings = MutableStateFlow(KeepNextOfflineSettings(enabled = true, includeEbookCompanions = true))
        val connected = MutableStateFlow(false)
        `when`(store.settings).thenReturn(settings)
        `when`(preferences.downloadOnCellular).thenReturn(MutableStateFlow(false))
        `when`(network.downloadAvailability(false)).thenReturn(connected)
        `when`(network.canDownload(false)).thenAnswer { connected.value }
        `when`(audio.downloadedKeys).thenReturn(MutableStateFlow(setOf(current.offlineDownloadKey, next.toBook().offlineDownloadKey)))
        val checkedAudio = CompletableDeferred<Unit>()
        val queuedEbook = CompletableDeferred<Unit>()
        `when`(audio.isDownloaded(current.offlineDownloadKey)).thenReturn(true)
        `when`(audio.isDownloaded(next.toBook().offlineDownloadKey)).thenAnswer {
            checkedAudio.complete(Unit)
            true
        }
        doAnswer { queuedEbook.complete(Unit); null }.`when`(ebooks).startDownload(linked)
        `when`(audio.progressByDownloadKey).thenReturn(MutableStateFlow(emptyMap()))
        `when`(ebooks.progressByDownloadKey).thenReturn(MutableStateFlow(emptyMap()))
        `when`(cache.audiobooksInSeries("Series", current.source.name, null, null)).thenReturn(listOf(next))
        `when`(links.linkedEbook(next.toBook())).thenReturn(linked)

        val service = KeepNextOfflineService(store, preferences, cache, audio, ebooks, links, network)
        val monitor = launch { service.monitor(current) }
        try {
            withTimeout(5000) { checkedAudio.await() }
            verifyNoInteractions(links)
            connected.value = true
            withTimeout(5000) { queuedEbook.await() }
            settings.value = settings.value.copy(enabled = false)
            withTimeout(5000) { connected.subscriptionCount.first { it == 0 } }
            verify(ebooks).startDownload(linked)
            verify(audio, never()).startAudiobookDownload(next.toBook(), false)
        } finally {
            monitor.cancelAndJoin()
        }
    }
}

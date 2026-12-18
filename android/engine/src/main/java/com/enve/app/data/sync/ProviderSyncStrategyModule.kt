package com.enve.app.data.sync

import com.enve.app.data.opds.OpdsProgressionSyncStrategy
import com.enve.app.data.reader.EnveReadingProgressStore
import com.enve.app.data.reader.EpubBridgeCheckpointStore
import com.enve.app.playback.AudioPlaybackManager
import com.enve.app.playback.AutoMediaBrowserHelper
import com.enve.bookorbit.EnveHearthProgressHandler
import com.enve.core.data.local.BookCacheDao
import com.enve.core.data.sync.AudiobookCheckpointOrder
import com.enve.core.data.sync.ProviderSyncStrategy
import dagger.Binds
import dagger.Lazy
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.IntoSet

@Module
@InstallIn(SingletonComponent::class)
abstract class ProviderSyncStrategyModule {

    @Binds
    @IntoSet
    abstract fun bindGrimmoryEbook(impl: GrimmoryEbookSyncStrategy): ProviderSyncStrategy

    @Binds
    @IntoSet
    abstract fun bindGrimmoryAudiobook(impl: GrimmoryAudiobookSyncStrategy): ProviderSyncStrategy

    @Binds
    @IntoSet
    abstract fun bindOpdsProgression(impl: OpdsProgressionSyncStrategy): ProviderSyncStrategy

    companion object {
        @Provides
        fun provideEnveHearthProgressHandler(
            books: BookCacheDao,
            reading: EnveReadingProgressStore,
            readers: EpubBridgeCheckpointStore,
            order: AudiobookCheckpointOrder,
            player: Lazy<AudioPlaybackManager>,
        ): EnveHearthProgressHandler = EnveHearthProgressStore(books, reading, readers, order) { book ->
            val playback = player.get()
            val pending = playback.pendingMediaId?.let { AutoMediaBrowserHelper.cacheKeyFrom(it) }
            val current = playback.nowPlayingMetadata.value?.mediaId?.let { AutoMediaBrowserHelper.cacheKeyFrom(it) }
            pending == book.cacheKey || current == book.cacheKey || (current == null && playback.currentBookId == book.id)
        }
    }
}

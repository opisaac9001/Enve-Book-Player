package com.enve.app.hearth

import com.enve.app.sleep.HealthConnectSleepDataFacade
import com.enve.engine.eink.EinkFacade
import com.enve.engine.discover.DiscoverFacade
import com.enve.engine.downloads.DownloadActivityFacade
import com.enve.engine.collections.CollectionsFacade
import com.enve.engine.annotations.AnnotationsFacade
import com.enve.engine.bookorbit.BookOrbitFacade
import com.enve.engine.library.LibraryFacade
import com.enve.engine.library.SavedBooksFacade
import com.enve.engine.matching.BatchMatchingFacade
import com.enve.engine.matching.DuplicateMatchingFacade
import com.enve.engine.opds.OpdsCatalogFacade
import com.enve.engine.playback.PlaybackFacade
import com.enve.engine.playback.PlayerSessionFacade
import com.enve.engine.podcasts.PodcastsFacade
import com.enve.engine.prefs.PreferencesFacade
import com.enve.engine.servertools.ServerToolsFacade
import com.enve.engine.sleep.SleepDataFacade
import com.enve.engine.sources.SourcesFacade
import com.enve.engine.storyalign.StoryAlignFacade
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
abstract class FacadeModule {
    @Binds @Singleton
    abstract fun bindReadwiseFacade(impl: com.enve.app.data.readwise.ReadwiseExportService): com.enve.engine.readwise.ReadwiseFacade

    @Binds @Singleton
    abstract fun bindListeningPositionFacade(impl: ListeningPositionFacadeImpl): com.enve.engine.listeningposition.ListeningPositionFacade

    @Binds @Singleton
    abstract fun bindPlaybackFacade(impl: PlaybackFacadeImpl): PlaybackFacade

    @Binds @Singleton
    abstract fun bindPreferencesFacade(impl: PreferencesFacadeImpl): PreferencesFacade

    @Binds @Singleton
    abstract fun bindHearthRoomFacade(impl: HearthRoomFacadeImpl): com.enve.engine.room.HearthRoomFacade

    @Binds @Singleton
    abstract fun bindEinkFacade(impl: EinkFacadeImpl): EinkFacade

    @Binds @Singleton
    abstract fun bindStorytellerCopy(impl: StorytellerBookCopyImpl): com.enve.engine.library.StorytellerBookCopy

    @Binds @Singleton
    abstract fun bindGrimmoryUpload(impl: GrimmoryUploadFacadeImpl): com.enve.engine.library.GrimmoryUploadFacade

    @Binds @Singleton
    abstract fun bindLibraryFacade(impl: LibraryFacadeImpl): LibraryFacade

    @Binds @Singleton
    abstract fun bindPendingBookMutationsFacade(impl: PendingBookMutationsFacadeImpl): com.enve.engine.library.PendingBookMutationsFacade

    @Binds
    abstract fun bindDiscoverFacade(impl: DiscoverFacadeImpl): DiscoverFacade

    @Binds
    abstract fun bindDownloadActivityFacade(impl: DownloadActivityFacadeImpl): DownloadActivityFacade

    @Binds
    abstract fun bindSavedBooksFacade(impl: SavedBooksFacadeImpl): SavedBooksFacade

    @Binds
    abstract fun bindCollectionsFacade(impl: CollectionsFacadeImpl): CollectionsFacade

    @Binds @Singleton
    abstract fun bindBatchMatchingFacade(impl: BatchMatchingFacadeImpl): BatchMatchingFacade

    @Binds
    abstract fun bindDuplicateMatchingFacade(impl: DuplicateMatchingFacadeImpl): DuplicateMatchingFacade

    @Binds @Singleton
    abstract fun bindPlayerSessionFacade(impl: PlayerSessionFacadeImpl): PlayerSessionFacade

    @Binds @Singleton
    abstract fun bindSessionHistoryFacade(impl: SessionHistoryFacadeImpl): com.enve.engine.sessionhistory.SessionHistoryFacade

    @Binds @Singleton
    abstract fun bindSourcesFacade(impl: SourcesFacadeImpl): SourcesFacade

    @Binds @Singleton
    abstract fun bindAnnotationsFacade(impl: AnnotationsFacadeImpl): AnnotationsFacade

    @Binds @Singleton
    abstract fun bindStoryAlignFacade(impl: StoryAlignFacadeImpl): StoryAlignFacade

    @Binds @Singleton
    abstract fun bindBookOrbitFacade(impl: BookOrbitFacadeImpl): BookOrbitFacade

    @Binds @Singleton
    abstract fun bindServerToolsFacade(impl: ServerToolsFacadeImpl): ServerToolsFacade

    @Binds @Singleton
    abstract fun bindSleepDataFacade(impl: HealthConnectSleepDataFacade): SleepDataFacade

    @Binds @Singleton
    abstract fun bindOpdsCatalogFacade(impl: OpdsCatalogFacadeImpl): OpdsCatalogFacade

    @Binds @Singleton
    abstract fun bindPodcastsFacade(impl: PodcastsFacadeImpl): PodcastsFacade

    @Binds @Singleton
    abstract fun bindSettingsBackupFacade(impl: com.enve.app.data.backup.SettingsBackupFacadeImpl): com.enve.engine.backup.SettingsBackupFacade

    @Binds @Singleton
    abstract fun bindSettingsTransferFacade(impl: com.enve.app.data.backup.SettingsTransferFacadeImpl): com.enve.engine.backup.SettingsTransferFacade

    @Binds @Singleton
    abstract fun bindPlayerExtrasFacade(impl: PlayerExtrasFacadeImpl): com.enve.engine.playback.PlayerExtrasFacade

    @Binds
    abstract fun bindCompanionFacade(impl: CompanionFacadeImpl): com.enve.engine.companions.CompanionFacade

    @Binds
    abstract fun bindRoomDeliveryFacade(impl: RoomDeliveryFacadeImpl): com.enve.engine.delivery.RoomDeliveryFacade

    @Binds @Singleton
    abstract fun bindFindNarrationFacade(impl: FindNarrationFacadeImpl): com.enve.engine.playback.FindNarrationFacade

    @Binds @Singleton
    abstract fun bindLiveCaptionsFacade(impl: com.enve.app.playback.captions.LiveCaptionService): com.enve.engine.playback.LiveCaptionsFacade
}

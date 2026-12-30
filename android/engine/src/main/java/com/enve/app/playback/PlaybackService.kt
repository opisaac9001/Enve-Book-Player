package com.enve.app.playback

import com.enve.core.data.model.BookSource
import android.app.PendingIntent
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.util.Log
import androidx.media3.cast.RemoteCastPlayer
import androidx.media3.cast.SessionAvailabilityListener
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSourceBitmapLoader
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.ResolvingDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import com.enve.app.playback.upnp.Speaker
import com.enve.app.playback.upnp.SpeakerClient
import com.enve.app.profiles.ProfileLifecycleRegistry
import com.enve.app.profiles.ProfileSwitchCoordinator
import com.enve.app.profiles.ActiveProfileRuntime
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.CacheBitmapLoader
import androidx.media3.session.CommandButton
import androidx.media3.session.DefaultMediaNotificationProvider
import androidx.media3.session.LibraryResult
import androidx.media3.session.MediaConstants
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaLibraryService.LibraryParams
import androidx.media3.session.MediaLibraryService.MediaLibrarySession
import androidx.media3.session.MediaSession
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionError
import androidx.media3.session.SessionResult
import com.enve.core.data.local.PreferencesManager
import com.enve.core.data.local.LastOpenedBookStore
import com.enve.engine.playback.PlaybackAutomationContract
import com.enve.engine.playback.PlayerSessionFacade
import com.enve.engine.impl.R
import com.enve.app.playback.smartrewind.SmartRewindStore
import com.enve.app.playback.smartrewind.SmartRewindTracker
import com.enve.app.readium.ReadAloudCheckpointRepository
import com.enve.app.readium.ReadAloudPlaybackCoordinator
import com.enve.app.readium.ReadAloudPlaybackRevocation
import com.google.android.gms.cast.MediaStatus
import com.google.android.gms.cast.framework.CastContext
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.SettableFuture
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import com.enve.core.data.playback.CastBlockedSignal
import com.enve.core.data.playback.CastCompatibility
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Credentials
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

internal suspend fun <T : Any> Deferred<T?>.awaitReady(timeoutMs: Long): T? =
    withTimeoutOrNull(timeoutMs) { await() }

internal fun knownAbsolutePositionMs(previousItemDurationsMs: List<Long>, currentPositionMs: Long): Long? =
    if (previousItemDurationsMs.all { it > 0L }) {
        (previousItemDurationsMs.sum() + currentPositionMs).coerceAtLeast(0L)
    } else {
        null
    }

internal class PlaybackRequestGate {
    private val latest = AtomicLong()
    private val adoption = Mutex()

    fun begin(): Long = latest.incrementAndGet()

    fun current(): Long = latest.get()

    fun isCurrent(request: Long): Boolean = latest.get() == request

    fun ensureCurrent(request: Long) {
        check(isCurrent(request)) { "Superseded by a newer playback request" }
    }

    suspend fun <T> adopt(request: Long, block: suspend () -> T): T = adoption.withLock {
        ensureCurrent(request)
        block()
    }
}

@Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
@androidx.annotation.OptIn(UnstableApi::class)
class PlaybackService : MediaLibraryService() {

    private val initializationScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var capturedRuntime: ActiveProfileRuntime? = null
    private var profileCoordinator: ProfileSwitchCoordinator? = null
    private var profileLifecycleRegistration: AutoCloseable? = null
    private var closedForProfileSwitch = false
    private var mediaSession: MediaLibrarySession? = null
    private var bootstrapPlayer: ExoPlayer? = null
    @Volatile private var artworkDataSourceFactory: DataSource.Factory? = null
    private var browserHelperReady = CompletableDeferred<AutoMediaBrowserHelper?>()
    private val playbackRequests = PlaybackRequestGate()
    private var audioEffectsManager: AudioEffectsManager? = null
    private var localPlayer: ExoPlayer? = null
    private var castPlayer: RemoteCastPlayer? = null
    private var speakers: SpeakerController? = null
    private var speakerOutput: SpeakerOutput? = null
    private var castContext: CastContext? = null
    private var pendingCastHandoff: PendingCastHandoff? = null
    private var castHandoffJob: Job? = null
    private var chapterStore: PlaybackChapterStore? = null
    private var audioPlaybackManager: AudioPlaybackManager? = null
    private var autoBrowserHelper: AutoMediaBrowserHelper? = null
    private var castStreamResolver: CastStreamResolver? = null
    private var localCastServer: LocalCastServer? = null
    private var progressService: PlayerProgressService? = null
    private var checkpointBuffer = PlaybackCheckpointBuffer()
    private var preferences: PreferencesManager? = null
    private var playerSessionService: PlayerSessionService? = null
    private var playerSessionFacade: PlayerSessionFacade? = null
    private var lastOpenedBookStore: LastOpenedBookStore? = null
    private var playbackQueueCoordinator: PlaybackQueueCoordinator? = null
    private var readAloudPlayback: ReadAloudPlaybackCoordinator? = null
    private var readAloudCheckpoints: ReadAloudCheckpointRepository? = null
    private var serviceScope: CoroutineScope? = null
    private var chapterWatchJob: Job? = null
    private var progressWatchJob: Job? = null
    private var wasServicePlaying = false
    private var lastHandledEndedMediaId: String? = null
    private var seekBackMs = 30_000L
    private var seekForwardMs = 30_000L
    private var smartRewindStore: SmartRewindStore? = null
    private val smartRewindTracker = SmartRewindTracker()

    private data class PendingCastHandoff(
        var localState: PlaybackHandoff,
        var castMediaItems: List<MediaItem>,
        val localSourcePreserved: Boolean,
        var targetUpdateObserved: Boolean = false,
        var targetSynchronizationIssued: Boolean = false,
        var targetSynchronizationRequired: Boolean = false,
        var positionConfirmationStartedAtElapsedRealtimeMs: Long = SystemClock.elapsedRealtime(),
        var lastReceiverPositionMs: Long? = null,
        var lastReceiverPositionObservedAtElapsedRealtimeMs: Long = 0L,
    )

    private data class CastReceiverMediaItem(
        val contentId: String,
        val contentUrl: String?,
    )

    private data class CastReceiverState(
        val mediaItems: List<CastReceiverMediaItem>,
        val currentMediaItemIndex: Int,
        val positionMs: Long,
        val playWhenReady: Boolean,
    )

    private val allowedControllerPackages = CarControllerPackages.HOSTS + setOf(
        "android",
        "android.media.session.MediaController",
        "com.android.bluetooth",
        "com.android.systemui",
        "com.google.android.gms",
        "com.google.android.carassistant",
        "com.google.android.googlequicksearchbox",
    )
    @EntryPoint
    @InstallIn(SingletonComponent::class)
    interface PlaybackServiceEntryPoint {
        fun profileCoordinator(): ProfileSwitchCoordinator
        fun profileLifecycle(): ProfileLifecycleRegistry
    }

    override fun onCreate() {
        super.onCreate()

        createSession()

        val device = EntryPointAccessors.fromApplication(applicationContext, PlaybackServiceEntryPoint::class.java)
        val coordinator = device.profileCoordinator()
        profileCoordinator = coordinator
        val runtime = coordinator.activeRuntime.value
        if (runtime != null) {
            initializeSession(runtime, device)
        } else {
            initializationScope.launch {
                try {
                    coordinator.initialize()
                    val initialized = coordinator.activeRuntime.value
                    if (initialized == null) abandonBootstrapSession() else initializeSession(initialized, device)
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Exception) {
                    Log.e(TAG, "Unable to initialize the playback profile: ${error.javaClass.simpleName}")
                    abandonBootstrapSession()
                } finally {
                    browserHelperReady.complete(null)
                }
            }
        }
    }

    private fun createSession(id: String = "") {
        val player = ExoPlayer.Builder(this).build().also { bootstrapPlayer = it }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main).also { serviceScope = it }
        val sessionBuilder = MediaLibrarySession.Builder(this, NoSkipTrackPlayer(player), LibraryCallback(scope))
            .setId(id)
            .setMediaButtonPreferences(mediaButtonPreferences(forNotification = true))
        packageManager.getLaunchIntentForPackage(packageName)?.let { launchIntent ->
            launchIntent.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            sessionBuilder.setSessionActivity(
                PendingIntent.getActivity(
                    this,
                    0,
                    launchIntent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                ),
            )
        }
        sessionBuilder.setBitmapLoader(
            CacheBitmapLoader(
                DataSourceBitmapLoader(
                    DataSourceBitmapLoader.DEFAULT_EXECUTOR_SERVICE.get(),
                    DataSource.Factory {
                        (artworkDataSourceFactory ?: DefaultDataSource.Factory(this)).createDataSource()
                    },
                ),
            ),
        )
        mediaSession = sessionBuilder.build()
        setMediaNotificationProvider(
            DefaultMediaNotificationProvider.Builder(this)
                .setChannelName(R.string.playback_notification_channel_name)
                .build()
                .apply { setSmallIcon(R.drawable.ic_notification) }
        )
        setShowNotificationForIdlePlayer(SHOW_NOTIFICATION_FOR_IDLE_PLAYER_NEVER)
    }

    private fun initializeSession(runtime: ActiveProfileRuntime, device: PlaybackServiceEntryPoint) {
        val coordinator = checkNotNull(profileCoordinator)
        if (coordinator.state.value.locked || coordinator.state.value.switching || coordinator.activeRuntime.value !== runtime) {
            abandonBootstrapSession()
            return
        }
        capturedRuntime = runtime
        val entryPoint = runtime.component
        profileLifecycleRegistration = device.profileLifecycle().register(runtime.profileId) {
            checkpointForProfileSwitch()
        }

        val siloRepository = entryPoint.siloRepository()
        val siloLoader = SiloStreamLoader(siloRepository)
        val dataSourceFactory = entryPoint.let { entry ->
            val playbackClient = entry.httpClient().newBuilder()
                .apply { interceptors().add(0, StreamConnectionInterceptor) }
                .addInterceptor { chain ->
                    val request = chain.request()
                    val url = request.url
                    if (url.username.isNotBlank() && url.password.isNotBlank()) {
                        chain.proceed(
                            request.newBuilder()
                                .header("Authorization", Credentials.basic(url.username, url.password))
                                .build()
                        )
                    } else {
                        chain.proceed(request)
                    }
                }
                .build()
            val userAgent = "Enve/1.0 (Android; SDK ${android.os.Build.VERSION.SDK_INT})"
            val authenticatedFactory = OkHttpDataSource.Factory(playbackClient).setUserAgent(userAgent)
            val publicFactory = OkHttpDataSource.Factory(entry.unauthenticatedHttpClient()).setUserAgent(userAgent)
            DefaultDataSource.Factory(this) {
                PublicStreamRoutingDataSource(authenticatedFactory.createDataSource(), publicFactory.createDataSource())
            }
        }
        artworkDataSourceFactory = ResolvingDataSource.Factory(dataSourceFactory) { spec ->
            if (spec.uri.scheme == "silo-part" || siloRepository.ownsStream(spec.uri.toString().substringBefore('#'))) {
                siloLoader.resolveDataSpec(spec)
            } else spec
        }
        val audioAttributes = AudioAttributes.Builder()
            .setContentType(C.AUDIO_CONTENT_TYPE_SPEECH)
            .setUsage(C.USAGE_MEDIA)
            .build()
        val playerBuilder = ExoPlayer.Builder(this)
            .setSeekBackIncrementMs(30_000)
            .setSeekForwardIncrementMs(30_000)
            .setHandleAudioBecomingNoisy(true)
            .setAudioAttributes(audioAttributes,  true)
        playerBuilder.setMediaSourceFactory(siloLoader.mediaSourceFactory(dataSourceFactory))

        val exoPlayer = playerBuilder.build()
        exoPlayer.addListener(autoPrepareListener(exoPlayer))
        exoPlayer.addListener(progressCheckpointListener(exoPlayer))
        exoPlayer.addListener(smartRewindListener(exoPlayer))
        localPlayer = exoPlayer

        val sharedCastContext = runCatching { CastContext.getSharedInstance(this) }.getOrNull()
        castContext = sharedCastContext
        val cast = sharedCastContext?.let {
            runCatching {
                RemoteCastPlayer.Builder(this)
                    .setMediaItemConverter(EnveMediaItemConverter())
                    .setSeekBackIncrementMs(30_000)
                    .setSeekForwardIncrementMs(30_000)
                    .build()
            }.getOrNull()
        }
        castPlayer = cast
        cast?.addListener(progressCheckpointListener(cast))
        cast?.addListener(smartRewindListener(cast))

        chapterStore = entryPoint.chapterStore()
        audioPlaybackManager = entryPoint.audioPlayback()
        smartRewindStore = audioPlaybackManager?.smartRewind
        autoBrowserHelper = entryPoint.autoBrowserHelper()
        castStreamResolver = entryPoint.castStreamResolver()
        localCastServer = entryPoint.localCastServer()
        progressService = entryPoint.progressService()
        preferences = entryPoint.preferences()
        playerSessionService = entryPoint.sessions()
        playerSessionFacade = entryPoint.playerSession()
        lastOpenedBookStore = entryPoint.lastOpenedBookStore()
        playbackQueueCoordinator = entryPoint.playbackQueue()
        readAloudPlayback = entryPoint.readAloud()
        readAloudCheckpoints = entryPoint.readAloudCheckpoints()

        val initialPlayer: Player = if (cast != null && cast.isCastSessionAvailable) cast else exoPlayer
        checkNotNull(mediaSession).setPlayer(NoSkipTrackPlayer(initialPlayer))
        speakers = SpeakerController(
            applicationContext,
            checkNotNull(serviceScope),
            ::startSpeakerPlayback,
            ::restorePhonePlayback,
        ).also {
            SpeakerCasting.controller = it
            it.googleSession(initialPlayer === cast)
        }
        bootstrapPlayer?.release()
        bootstrapPlayer = null
        refreshMediaButtons()
        browserHelperReady.complete(autoBrowserHelper)
        mediaSession?.notifyChildrenChanged(AutoMediaBrowserHelper.ROOT_ID, 4, null)

        startWatchingChapters()
        startWatchingProgress()
        preferences?.let(::startWatchingSkipIntervals)
        smartRewindStore?.let(::loadSmartRewindSettings)

        cast?.setSessionAvailabilityListener(object : SessionAvailabilityListener {
            override fun onCastSessionAvailable() {
                speakers?.googleSession(true)
                serviceScope?.launch {
                    if (isReadAloudQueue()) return@launch
                    if (!beginCastHandoff(cast)) {
                        Log.w(TAG, "Cast handoff failed; local playback remains active")
                    }
                }
            }

            override fun onCastSessionUnavailable() {
                speakers?.googleSession(false)
                returnPlaybackToLocal()
                localCastServer?.stop()
            }
        })
        cast?.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                confirmCastHandoff(cast)
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                if (isPlaying) confirmCastHandoff(cast)
            }

            override fun onTimelineChanged(timeline: Timeline, reason: Int) {
                pendingCastHandoff?.targetUpdateObserved = true
                confirmCastHandoff(cast)
            }

            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                pendingCastHandoff?.targetUpdateObserved = true
                confirmCastHandoff(cast)
            }

            override fun onPositionDiscontinuity(
                oldPosition: Player.PositionInfo,
                newPosition: Player.PositionInfo,
                reason: Int,
            ) {
                confirmCastHandoff(cast)
            }

            override fun onPlaybackParametersChanged(playbackParameters: PlaybackParameters) {
                refreshMediaButtons()
            }
        })

        audioEffectsManager = entryPoint.audioEffectsManager()
        audioEffectsManager?.let { effects ->
            exoPlayer.addListener(object : Player.Listener {
                override fun onAudioSessionIdChanged(audioSessionId: Int) {
                    if (audioSessionId > 0) effects.attachToSession(audioSessionId)
                }
            })
            if (exoPlayer.audioSessionId > 0) {
                effects.attachToSession(exoPlayer.audioSessionId)
            }
        }
    }

    private fun abandonBootstrapSession() {
        browserHelperReady.complete(null)
        releaseMediaSession()
        bootstrapPlayer?.release()
        bootstrapPlayer = null
        stopSelf()
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaLibrarySession? {
        reconcileActiveProfile()
        val awaitingProfile = capturedRuntime == null && !closedForProfileSwitch &&
            profileCoordinator?.state?.value?.locked == false
        if (!ownsActiveProfile() && !awaitingProfile) return null
        Log.i(
            "PlaybackService",
            "onGetSession pkg=${controllerInfo.packageName} uid=${controllerInfo.uid} trusted=${controllerInfo.isTrusted} sessionPresent=${mediaSession != null}",
        )
        return mediaSession
    }

    private fun reconcileActiveProfile() {
        val coordinator = profileCoordinator ?: return
        if (coordinator.state.value.locked || coordinator.state.value.switching) return
        val runtime = coordinator.activeRuntime.value ?: return
        val captured = capturedRuntime
        if (captured != null) {
            if (ownsActiveProfile() || !closedForProfileSwitch) return
        } else if (mediaSession != null) return
        releaseSessionResources()
        checkpointBuffer = PlaybackCheckpointBuffer()
        browserHelperReady = CompletableDeferred()
        closedForProfileSwitch = false
        createSession("profile-${runtime.generation}")
        initializeSession(runtime, EntryPointAccessors.fromApplication(applicationContext, PlaybackServiceEntryPoint::class.java))
    }

    private fun ownsActiveProfile(): Boolean {
        val coordinator = profileCoordinator ?: return false
        if (closedForProfileSwitch || coordinator.state.value.switching || coordinator.state.value.locked) return false
        val captured = capturedRuntime ?: return false
        val runtime = coordinator.activeRuntime.value ?: return false
        if (captured.component !== runtime.component) return false
        if (captured.generation != runtime.generation) capturedRuntime = runtime
        return capturedRuntime?.generation == runtime.generation
    }

    private suspend fun checkpointForProfileSwitch() = withContext(Dispatchers.Main.immediate) {
        if (closedForProfileSwitch) return@withContext
        speakers?.disconnect(resume = false)
        serviceScope?.coroutineContext?.get(Job)?.cancelAndJoin()
        val player = mediaSession?.player
        if (player != null) {
            player.pause()
            val positionMs = checkpointPositionMs(player)
            val durationMs = absoluteDurationMs(player)
            positionMs?.let { knownPositionMs ->
                progressService?.persistPlayback(player.currentMediaItem?.mediaId, null, knownPositionMs, durationMs, force = true)
            }
            playerSessionService?.closeLocally(positionMs?.div(1_000L), durationMs / 1_000L)
            player.stop()
            player.clearMediaItems()
        }
        flushCheckpointBuffer()
        closedForProfileSwitch = true
        releaseMediaSession()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        playbackQueueCoordinator?.cancelPendingStart()
        activePlaybackTarget()?.let(::checkpointPlayback)
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        initializationScope.cancel()
        browserHelperReady.complete(null)
        progressWatchJob?.cancel()
        progressWatchJob = null
        chapterWatchJob?.cancel()
        chapterWatchJob = null
        restorePendingHandoffForShutdown()
        if (!closedForProfileSwitch) runCatching {
            runBlocking {
                val player = mediaSession?.player
                val currentItemId = player?.currentMediaItem?.mediaId
                val shutdownCheckpoint = player?.let(::captureCheckpoint)
                    ?: checkpointBuffer.latestSnapshot()?.takeIf { it.mediaId == currentItemId }
                flushCheckpointBuffer()
                if (pendingCastHandoff == null &&
                    player != null &&
                    player.currentMediaItem?.let(::isReadAloudItem) != true
                ) {
                    playerSessionService?.closeLocally(
                        positionSec = (shutdownCheckpoint?.positionMs ?: checkpointPositionMs(player))?.div(1000L),
                        durationSec = (shutdownCheckpoint?.durationMs ?: absoluteDurationMs(player)) / 1000L,
                    )
                }
            }
        }
        releaseSessionResources()
        super.onDestroy()
    }

    private fun releaseSessionResources() {
        playbackRequests.begin()
        browserHelperReady.complete(null)
        profileLifecycleRegistration?.close()
        profileLifecycleRegistration = null
        serviceScope?.cancel()
        serviceScope = null
        progressWatchJob?.cancel()
        progressWatchJob = null
        chapterWatchJob?.cancel()
        chapterWatchJob = null
        castHandoffJob?.cancel()
        castHandoffJob = null
        audioEffectsManager?.release()
        audioEffectsManager = null
        castPlayer?.setSessionAvailabilityListener(null)
        localCastServer?.stop()
        localCastServer = null
        castStreamResolver = null
        progressService = null
        playerSessionService = null
        playerSessionFacade = null
        playbackQueueCoordinator = null
        chapterStore = null
        audioPlaybackManager = null
        smartRewindStore = null
        smartRewindTracker.clear()
        autoBrowserHelper = null
        preferences = null
        lastOpenedBookStore = null
        readAloudPlayback = null
        readAloudCheckpoints = null
        artworkDataSourceFactory = null
        releaseMediaSession()
        speakers?.release()
        speakers = null
        speakerOutput?.close()
        speakerOutput = null
        bootstrapPlayer?.release()
        bootstrapPlayer = null
        localPlayer?.release()
        localPlayer = null
        castPlayer?.release()
        castPlayer = null
        castContext = null
        pendingCastHandoff = null
        capturedRuntime = null
        wasServicePlaying = false
        lastHandledEndedMediaId = null
        seekBackMs = 30_000L
        seekForwardMs = 30_000L
    }

    private fun releaseMediaSession() {
        val session = mediaSession ?: return
        mediaSession = null
        if (isSessionAdded(session)) removeSession(session)
        session.release()
    }

    private fun restorePendingHandoffForShutdown() {
        val pending = pendingCastHandoff ?: return
        cancelPendingCastHandoff()
        val session = mediaSession ?: return
        val local = localPlayer ?: return
        clearCastPlayback()
        runCatching {
            pending.localState.copy(playWhenReady = false).applyTo(local)
            if (activePlaybackTarget() !== local) {
                session.setPlayer(NoSkipTrackPlayer(local))
            }
        }.onFailure {
            pendingCastHandoff = pending
            Log.e(TAG, "Unable to preserve pending Cast progress during shutdown", it)
        }
    }

    private fun startSpeakerPlayback(
        client: SpeakerClient,
        speaker: Speaker,
        failed: () -> Unit,
    ): LanSpeakerPlayer? {
        val local = localPlayer ?: return null
        val session = mediaSession ?: return null
        val scope = serviceScope ?: return null
        val factory = artworkDataSourceFactory ?: return null
        if (!ownsActiveProfile() || activePlaybackTarget() !== local || castPlayer?.isCastSessionAvailable == true ||
            local.mediaItemCount == 0 || isReadAloudQueue() || local.playbackState == Player.STATE_ENDED
        ) return null
        val handoff = PlaybackHandoff.capture(local)
        val output = SpeakerOutput(applicationContext, client, speaker, factory)
        val remote = LanSpeakerPlayer(scope, handoff, local.duration, output, failed)
        speakerOutput = output
        remote.addListener(progressCheckpointListener(remote))
        remote.addListener(smartRewindListener(remote))
        local.pause()
        session.setPlayer(NoSkipTrackPlayer(remote))
        local.stop()
        return remote
    }

    private fun restorePhonePlayback(remote: LanSpeakerPlayer, resume: Boolean) {
        val handoff = remote.snapshot()
        speakerOutput?.close()
        speakerOutput = null
        val local = localPlayer
        val session = mediaSession
        if (local != null && session != null && activePlaybackTarget() === remote) {
            handoff.copy(playWhenReady = false).applyTo(local)
            session.setPlayer(NoSkipTrackPlayer(local))
            checkpointPlayback(local)
            if (resume && handoff.playWhenReady && ownsActiveProfile()) local.play()
        }
        remote.release()
    }

    private suspend fun beginCastHandoff(target: RemoteCastPlayer): Boolean {
        val session = mediaSession ?: return false
        val current = session.player
        if (activePlaybackTarget() === target || current.mediaItemCount == 0) return true

        val captured = PlaybackHandoff.capture(current)
        val targetItems = withContext(Dispatchers.IO) {
            rewriteItemsForCast(captured.mediaItems)
        } ?: run {
            if (activePlaybackTarget() !== castPlayer) localCastServer?.stop()
            CastBlockedSignal.emit(current.currentMediaItem?.mediaMetadata?.albumTitle?.toString())
            return false
        }
        if (!target.isCastSessionAvailable) {
            localCastServer?.stop()
            return true
        }
        if (mediaSession?.player !== current) {
            if (activePlaybackTarget() !== castPlayer) localCastServer?.stop()
            return true
        }
        val latest = PlaybackHandoff.capture(current)
        if (latest.mediaItems != captured.mediaItems) {
            if (activePlaybackTarget() !== castPlayer) localCastServer?.stop()
            return true
        }

        current.playWhenReady = false
        startPendingCastHandoff(
            localState = latest,
            castMediaItems = targetItems,
            localSourcePreserved = true,
        )
        session.setPlayer(NoSkipTrackPlayer(target))
        try {
            latest.copy(mediaItems = targetItems).applyTo(target)
        } catch (e: Exception) {
            Log.e(TAG, "Player handoff failed", e)
            rollbackCastHandoff("receiver load could not be started")
            return false
        }
        confirmCastHandoff(target)
        return true
    }

    private fun returnPlaybackToLocal() {
        if (pendingCastHandoff != null) {
            rollbackCastHandoff("Cast session ended during handoff")
            return
        }
        val session = mediaSession ?: return
        val local = localPlayer ?: return
        val current = session.player
        if (activePlaybackTarget() !== castPlayer) return

        val captured = PlaybackHandoff.capture(current).copy(
            mediaItems = (0 until current.mediaItemCount)
                .map { index -> rewriteForLocal(current.getMediaItemAt(index)) },
        )
        val resumeLocalPlayback = captured.playWhenReady
        current.playWhenReady = false
        try {
            captured.copy(playWhenReady = false).applyTo(local)
        } catch (e: Exception) {
            Log.e(TAG, "Unable to restore local playback after Cast", e)
            return
        }
        session.setPlayer(NoSkipTrackPlayer(local))
        current.stop()
        current.clearMediaItems()
        local.playWhenReady = resumeLocalPlayback
        wasServicePlaying = local.isPlaying
    }

    private fun rewriteForCast(item: MediaItem): MediaItem? {
        val uri = item.localConfiguration?.uri ?: return item
        if (isReceiverReachableUri(uri)) {

            return if (CastCompatibility.receiverCanValidate(uri.toString())) item else null
        }
        val scheme = uri.scheme?.lowercase()
        if (scheme != "file" && scheme != "content") return null
        val server = localCastServer ?: return null
        if (!server.start()) return null
        val lanUrl = server.urlFor(uri) ?: return null
        val extras = Bundle(item.requestMetadata.extras ?: Bundle.EMPTY).apply {
            putString(CAST_ORIGINAL_URI_EXTRA, uri.toString())
        }
        val requestMeta = item.requestMetadata.buildUpon()
            .setExtras(extras)
            .build()
        return item.buildUpon()
            .setUri(lanUrl)
            .setRequestMetadata(requestMeta)
            .build()
    }

    private fun rewriteForLocal(item: MediaItem): MediaItem {
        val original = item.requestMetadata.extras?.getString(CAST_ORIGINAL_URI_EXTRA)
            ?: item.localConfiguration?.uri
                ?.let { uri -> localCastServer?.sourceUriFor(uri) }
                ?.toString()
            ?: return item
        return item.buildUpon().setUri(original).build()
    }

    private suspend fun rewriteItemsForCast(items: List<MediaItem>): List<MediaItem>? {
        castStreamResolver?.resolve(items)?.let { return it }
        val rewritten = ArrayList<MediaItem>(items.size)
        for (item in items) {
            val uri = item.localConfiguration?.uri
            if (uri?.scheme != "silo-part") {
                rewritten += rewriteForCast(item) ?: return null
                continue
            }
            val repository = capturedRuntime?.component?.siloRepository() ?: return null
            val url = try {
                repository.resolveStream(uri.toString())?.first ?: return null
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {
                return null
            }
            if (!isReceiverReachableUri(Uri.parse(url)) || !CastCompatibility.receiverCanValidate(url)) return null
            val extras = Bundle(item.requestMetadata.extras ?: Bundle.EMPTY).apply {
                putString(CAST_ORIGINAL_URI_EXTRA, uri.toString())
            }
            rewritten += item.buildUpon().setUri(url)
                .setRequestMetadata(item.requestMetadata.buildUpon().setExtras(extras).build()).build()
        }
        return rewritten
    }

    private fun isReceiverReachableUri(uri: Uri): Boolean {
        val scheme = uri.scheme?.lowercase()
        if (scheme != "http" && scheme != "https") return false
        val host = uri.host?.lowercase() ?: return false
        return host != "localhost" &&
            host != "0.0.0.0" &&
            host != "::1" &&
            !host.startsWith("127.")
    }

    private suspend fun preparePlaybackTargetForReplacement(
        request: Long,
        mediaItems: List<MediaItem>,
        startIndex: Int,
        startPositionMs: Long,
    ): List<MediaItem> {
        if (mediaItems.isEmpty()) {
            withContext(Dispatchers.Main.immediate) {
                playbackRequests.ensureCurrent(request)
                speakers?.disconnect(resume = false)
                cancelPendingCastHandoff()
                clearCastPlayback()
            }
            return mediaItems
        }
        val cast = withContext(Dispatchers.Main.immediate) {
            castPlayer
                ?.takeIf { it.isCastSessionAvailable }
                ?.takeUnless { mediaItems.any(::isReadAloudItem) }
        }
        val castItems = cast?.let {
            withContext(Dispatchers.IO) { rewriteItemsForCast(mediaItems) }
        }
        if (cast != null && castItems == null) {
            CastBlockedSignal.emit(mediaItems.firstOrNull()?.mediaMetadata?.albumTitle?.toString())
        }

        val persistedSpeed = if (mediaItems.any(::isReadAloudItem)) {
            null
        } else {
            preferences?.playbackSpeed?.first()
        }
        return withContext(Dispatchers.Main.immediate) {
            playbackRequests.ensureCurrent(request)
            val speaker = activePlaybackTarget() as? LanSpeakerPlayer
            if (speaker != null) {
                if (cast == null && mediaItems.none(::isReadAloudItem)) {
                    persistedSpeed?.let { speaker.setPlaybackSpeed(it) }
                    return@withContext mediaItems
                }
                speakers?.disconnect(resume = false)
            }
            if (cast != null &&
                cast === castPlayer &&
                cast.isCastSessionAvailable &&
                castItems != null
            ) {
                prepareCastReplacement(
                    cast = cast,
                    localItems = mediaItems,
                    castItems = castItems,
                    startIndex = startIndex,
                    startPositionMs = startPositionMs,
                    persistedSpeed = persistedSpeed,
                )
                castItems
            } else {
                if (cast != null && castItems == null) {
                    Log.w(TAG, "Media will remain local because it is not reachable from the Cast receiver")
                }
                prepareLocalReplacement(persistedSpeed)
                localCastServer?.stop()
                mediaItems
            }
        }
    }

    private fun prepareCastReplacement(
        cast: RemoteCastPlayer,
        localItems: List<MediaItem>,
        castItems: List<MediaItem>,
        startIndex: Int,
        startPositionMs: Long,
        persistedSpeed: Float?,
    ) {
        val session = mediaSession ?: return
        val current = session.player
        val playWhenReady = current.playWhenReady
        val localState = PlaybackHandoff(
            mediaItems = localItems,
            currentMediaItemIndex = startIndex.takeUnless { it == C.INDEX_UNSET } ?: 0,
            currentPositionMs = startPositionMs.takeUnless { it == C.TIME_UNSET } ?: 0L,
            playWhenReady = playWhenReady,
            repeatMode = current.repeatMode,
            shuffleModeEnabled = current.shuffleModeEnabled,
            playbackParameters = persistedSpeed?.let(::PlaybackParameters) ?: current.playbackParameters,
        )

        val activeTarget = activePlaybackTarget()
        cancelPendingCastHandoff()
        if (activeTarget !== cast) clearCastPlayback()
        startPendingCastHandoff(
            localState = localState,
            castMediaItems = castItems,
            localSourcePreserved = false,
        )
        cast.playWhenReady = playWhenReady
        cast.repeatMode = localState.repeatMode
        cast.shuffleModeEnabled = localState.shuffleModeEnabled
        cast.playbackParameters = localState.playbackParameters

        if (activeTarget !== cast) {
            current.playWhenReady = false
            session.setPlayer(NoSkipTrackPlayer(cast))
            current.stop()
            current.clearMediaItems()
        }
    }

    private fun prepareLocalReplacement(persistedSpeed: Float?) {
        val session = mediaSession ?: return
        val local = localPlayer ?: return
        val current = session.player
        val playWhenReady = current.playWhenReady
        val repeatMode = current.repeatMode
        val shuffleModeEnabled = current.shuffleModeEnabled
        val playbackParameters = persistedSpeed?.let(::PlaybackParameters) ?: current.playbackParameters

        cancelPendingCastHandoff()
        clearCastPlayback()
        current.playWhenReady = false
        current.stop()
        current.clearMediaItems()
        local.playWhenReady = playWhenReady
        local.repeatMode = repeatMode
        local.shuffleModeEnabled = shuffleModeEnabled
        local.playbackParameters = playbackParameters
        if (activePlaybackTarget() !== local) {
            session.setPlayer(NoSkipTrackPlayer(local))
        }
    }

    private fun startPendingCastHandoff(
        localState: PlaybackHandoff,
        castMediaItems: List<MediaItem>,
        localSourcePreserved: Boolean,
    ) {
        castHandoffJob?.cancel()
        pendingCastHandoff = PendingCastHandoff(
            localState = localState,
            castMediaItems = castMediaItems,
            localSourcePreserved = localSourcePreserved,
        )
        castHandoffJob = serviceScope?.launch {
            repeat(CAST_HANDOFF_TIMEOUT_MS.toInt() / CAST_HANDOFF_POLL_MS.toInt()) {
                delay(CAST_HANDOFF_POLL_MS)
                val cast = castPlayer ?: return@launch
                if (confirmCastHandoff(cast)) return@launch
            }
            rollbackCastHandoff("receiver did not load the requested position")
        }
    }

    private fun cancelPendingCastHandoff() {
        pendingCastHandoff = null
        castHandoffJob?.cancel()
        castHandoffJob = null
    }

    private fun clearCastPlayback() {
        castPlayer?.let { cast ->
            cast.playWhenReady = false
            cast.stop()
            cast.clearMediaItems()
        }
    }

    private fun rollbackCastHandoff(reason: String) {
        val pending = pendingCastHandoff ?: return
        cancelPendingCastHandoff()
        val session = mediaSession ?: return
        val local = localPlayer ?: return
        clearCastPlayback()
        localCastServer?.stop()
        try {
            val localItems = (0 until local.mediaItemCount).map(local::getMediaItemAt)
            if (pending.localSourcePreserved && localItems == pending.localState.mediaItems) {
                local.repeatMode = pending.localState.repeatMode
                local.shuffleModeEnabled = pending.localState.shuffleModeEnabled
                local.playbackParameters = pending.localState.playbackParameters
                local.seekTo(
                    pending.localState.currentMediaItemIndex.coerceIn(
                        0,
                        pending.localState.mediaItems.lastIndex,
                    ),
                    pending.localState.currentPositionMs,
                )
                local.playWhenReady = pending.localState.playWhenReady
            } else {
                pending.localState.applyTo(local)
            }
        } catch (e: Exception) {
            Log.e(TAG, "Unable to restore local playback after failed Cast handoff", e)
            return
        }
        if (activePlaybackTarget() !== local) {
            session.setPlayer(NoSkipTrackPlayer(local))
        }
        wasServicePlaying = local.isPlaying
        Log.w(TAG, "Cast handoff rolled back: $reason")
    }

    private fun synchronizePendingCastState(
        player: Player,
        pending: PendingCastHandoff,
        receiverState: CastReceiverState,
    ) {
        val targetState = pending.localState.copy(mediaItems = pending.castMediaItems)
        if (!targetState.hasExpectedQueueOn(player) ||
            !receiverState.hasExpectedQueue(pending)
        ) {
            targetState.applyTo(player)
            return
        }

        player.repeatMode = targetState.repeatMode
        val targetIndex =
            targetState.currentMediaItemIndex.coerceIn(0, targetState.mediaItems.lastIndex)
        if (receiverState.currentMediaItemIndex != targetIndex ||
            !targetState.isPositionEstablished(receiverState.positionMs)
        ) {
            player.seekTo(targetIndex, targetState.currentPositionMs)
        }
        player.playbackParameters = targetState.playbackParameters
        player.playWhenReady = targetState.playWhenReady
    }

    private fun castReceiverState(): CastReceiverState? {
        val client = castContext
            ?.sessionManager
            ?.currentCastSession
            ?.remoteMediaClient
            ?: return null
        val status = client.mediaStatus ?: return null
        val queueItems = status.queueItems
        val currentMediaItemIndex =
            queueItems.indexOfFirst { item -> item.itemId == status.currentItemId }
        if (currentMediaItemIndex == C.INDEX_UNSET) return null
        val mediaItems = queueItems.map { item ->
            val mediaInfo = item.media ?: return null
            CastReceiverMediaItem(
                contentId = mediaInfo.contentId,
                contentUrl = mediaInfo.contentUrl,
            )
        }
        val playWhenReady = when (status.playerState) {
            MediaStatus.PLAYER_STATE_PLAYING -> true
            MediaStatus.PLAYER_STATE_PAUSED -> false
            else -> return null
        }
        return CastReceiverState(
            mediaItems = mediaItems,
            currentMediaItemIndex = currentMediaItemIndex,
            positionMs = client.approximateStreamPosition.coerceAtLeast(0L),
            playWhenReady = playWhenReady,
        )
    }

    private fun MediaItem.castReceiverIdentity(): CastReceiverMediaItem? {
        val contentUrl = localConfiguration?.uri?.toString() ?: return null
        val contentId = if (mediaId == MediaItem.DEFAULT_MEDIA_ID) {
            contentUrl
        } else {
            mediaId
        }
        return CastReceiverMediaItem(contentId = contentId, contentUrl = contentUrl)
    }

    private fun CastReceiverState.hasExpectedItem(pending: PendingCastHandoff): Boolean {
        if (pending.castMediaItems.isEmpty()) return false
        val expectedIndex = pending.localState.currentMediaItemIndex
            .coerceIn(0, pending.castMediaItems.lastIndex)
        return currentMediaItemIndex == expectedIndex &&
            mediaItems.getOrNull(currentMediaItemIndex) ==
            pending.castMediaItems[expectedIndex].castReceiverIdentity()
    }

    private fun CastReceiverState.hasExpectedQueue(pending: PendingCastHandoff): Boolean {
        val expectedMediaItems = pending.castMediaItems.map { item ->
            item.castReceiverIdentity() ?: return false
        }
        return mediaItems == expectedMediaItems
    }

    private fun updatePendingReceiverPosition(
        player: Player,
        pending: PendingCastHandoff,
        receiverState: CastReceiverState,
    ) {
        if (!pending.localState.hasExpectedCurrentItemOn(player) ||
            !receiverState.hasExpectedItem(pending)
        ) {
            return
        }

        val now = SystemClock.elapsedRealtime()
        val previousPosition = pending.lastReceiverPositionMs
        val referencePosition = previousPosition ?: pending.localState.currentPositionMs
        val referenceTime = if (previousPosition == null) {
            pending.positionConfirmationStartedAtElapsedRealtimeMs
        } else {
            pending.lastReceiverPositionObservedAtElapsedRealtimeMs
        }
        val elapsedMs = (now - referenceTime).coerceAtLeast(0L)
        val playbackRate = if (pending.localState.playWhenReady) {
            pending.localState.playbackParameters.speed.coerceAtLeast(1f)
        } else {
            0f
        }
        val maximumPosition = referencePosition +
            (elapsedMs * playbackRate).toLong() +
            CAST_RECEIVER_FORWARD_TOLERANCE_MS
        val minimumPosition =
            (referencePosition - CAST_RECEIVER_BACKWARD_TOLERANCE_MS).coerceAtLeast(0L)
        if (receiverState.positionMs !in minimumPosition..maximumPosition) return

        pending.localState = pending.localState.copy(
            currentMediaItemIndex = player.currentMediaItemIndex,
            currentPositionMs = receiverState.positionMs,
        )
        pending.lastReceiverPositionMs = receiverState.positionMs
        pending.lastReceiverPositionObservedAtElapsedRealtimeMs = now
    }

    private fun confirmCastHandoff(player: Player): Boolean {
        val pending = pendingCastHandoff ?: return false
        if (!pending.targetUpdateObserved) {
            return false
        }
        val receiverState = castReceiverState() ?: return false
        val receiverHasExpectedItem = receiverState.hasExpectedItem(pending)
        if (receiverHasExpectedItem) {
            updatePendingReceiverPosition(player, pending, receiverState)
        }
        if (pending.targetSynchronizationRequired) {
            if (pending.targetSynchronizationIssued) {
                return false
            }
            pending.targetSynchronizationIssued = true
            pending.targetSynchronizationRequired = false
            try {
                synchronizePendingCastState(player, pending, receiverState)
            } catch (e: Exception) {
                Log.e(TAG, "Unable to synchronize pending Cast state", e)
                rollbackCastHandoff("receiver state could not be synchronized")
            }
            return false
        }
        if (!receiverHasExpectedItem) {
            return false
        }
        if (!receiverState.hasExpectedQueue(pending) ||
            !pending.localState.isEstablishedOn(
                player = player,
                confirmedPositionMs = receiverState.positionMs,
                confirmedPlayWhenReady = receiverState.playWhenReady,
            )
        ) {
            if (pending.targetSynchronizationIssued ||
                !pending.localState.hasExpectedCurrentItemOn(player)
            ) {
                return false
            }
            pending.targetSynchronizationIssued = true
            try {
                synchronizePendingCastState(player, pending, receiverState)
            } catch (e: Exception) {
                Log.e(TAG, "Unable to synchronize pending Cast state", e)
                rollbackCastHandoff("receiver state could not be synchronized")
            }
            return false
        }
        val cast = castPlayer ?: return false
        localPlayer?.let { local ->
            if (activePlaybackTarget() !== local) {
                local.stop()
                local.clearMediaItems()
            }
        }
        cast.repeatMode = pending.localState.repeatMode
        cast.shuffleModeEnabled = pending.localState.shuffleModeEnabled
        cast.playbackParameters = pending.localState.playbackParameters
        cancelPendingCastHandoff()
        wasServicePlaying = cast.isPlaying
        Log.i(TAG, "Cast handoff established")
        return true
    }

    private fun activePlaybackTarget(): Player? =
        (mediaSession?.player as? NoSkipTrackPlayer)?.underlying ?: mediaSession?.player

    private fun beginNormalPlaybackRequest(
        mediaItems: List<MediaItem>,
        emptyIsNormalPlayback: Boolean = false,
    ): ReadAloudPlaybackRevocation? {
        if (mediaItems.isEmpty() && !emptyIsNormalPlayback) return null
        if (mediaItems.isNotEmpty() && mediaItems.all(::isReadAloudItem)) return null
        val revocation = readAloudPlayback?.revokeForNormalPlayback() ?: return null
        if (revocation.activeSessionId != null && isReadAloudQueue()) {
            mediaSession?.player?.pause()
        }
        return revocation
    }

    private suspend fun finishNormalPlaybackRequest(revocation: ReadAloudPlaybackRevocation?) {
        if (revocation == null) return
        readAloudPlayback?.completeNormalPlaybackRevocation(
            revocation = revocation,
            stopActivePlayer = false,
        )
        readAloudCheckpoints?.flushPending()
    }

    private fun isReadAloudQueue(): Boolean {
        val player = mediaSession?.player ?: return false
        return (0 until player.mediaItemCount).any { index ->
            isReadAloudItem(player.getMediaItemAt(index))
        }
    }

    private fun isReadAloudItem(item: MediaItem): Boolean =
        item.mediaId.startsWith(ReadAloudPlaybackCoordinator.MEDIA_ID_PREFIX)

    companion object {
        private const val TAG = "PlaybackService"
        private const val BROWSER_HELPER_TIMEOUT_MS = 10_000L
        private const val CAST_HANDOFF_POLL_MS = 250L
        private const val CAST_HANDOFF_TIMEOUT_MS = 20_000L
        private const val CAST_RECEIVER_FORWARD_TOLERANCE_MS = 5_000L
        private const val CAST_RECEIVER_BACKWARD_TOLERANCE_MS = 2_000L
        private val PLAYBACK_SPEEDS = listOf(
            0.5f,
            0.75f,
            1f,
            1.25f,
            1.5f,
            1.75f,
            2f,
            2.5f,
            2.75f,
            3f,
        )
        private val NEXT_CHAPTER_COMMAND = SessionCommand(
            PlaybackAutomationContract.COMMAND_NEXT_CHAPTER,
            Bundle.EMPTY,
        )
        private val PREVIOUS_CHAPTER_COMMAND = SessionCommand(
            PlaybackAutomationContract.COMMAND_PREVIOUS_CHAPTER,
            Bundle.EMPTY,
        )
        private val CYCLE_PLAYBACK_SPEED_COMMAND = SessionCommand(
            PlaybackAutomationContract.COMMAND_CYCLE_PLAYBACK_SPEED,
            Bundle.EMPTY,
        )
        private val ADD_BOOKMARK_COMMAND = SessionCommand(
            PlaybackAutomationContract.COMMAND_ADD_BOOKMARK,
            Bundle.EMPTY,
        )
        private val SEEK_TO_COMMAND = SessionCommand(
            PlaybackAutomationContract.COMMAND_SEEK_TO,
            Bundle.EMPTY,
        )
        private val SEEK_BY_COMMAND = SessionCommand(
            PlaybackAutomationContract.COMMAND_SEEK_BY,
            Bundle.EMPTY,
        )
    }

    private fun autoPrepareListener(exoPlayer: ExoPlayer): Player.Listener =
        object : Player.Listener {
            override fun onTimelineChanged(timeline: Timeline, reason: Int) {
                if (!timeline.isEmpty &&
                    exoPlayer.playbackState == Player.STATE_IDLE &&
                    activePlaybackTarget() === exoPlayer
                ) {
                    exoPlayer.prepare()
                }
            }

            override fun onPlaybackParametersChanged(playbackParameters: PlaybackParameters) {
                refreshMediaButtons()
            }
        }

    private fun refreshMediaButtons(speedOverride: Float? = null) {
        val session = mediaSession ?: return
        for (controller in session.connectedControllers) {
            if (hasLibraryAccess(session, controller)) {
                session.setMediaButtonPreferences(
                    controller,
                    mediaButtonPreferences(session.isMediaNotificationController(controller), speedOverride),
                )
            }
        }
    }

    private fun mediaButtonPreferences(
        forNotification: Boolean,
        speedOverride: Float? = null,
    ): ImmutableList<CommandButton> {
        val hasChapters = chapterStore?.snapshot?.value?.chapters?.isNotEmpty() == true
        val buttons = mutableListOf<CommandButton>()
        if (forNotification) {
            buttons += CommandButton.Builder(CommandButton.ICON_SKIP_BACK)
                .setDisplayName(getString(R.string.media_skip_back_seconds, seekBackMs / 1000))
                .setPlayerCommand(Player.COMMAND_SEEK_BACK)
                .setSlots(CommandButton.SLOT_BACK)
                .build()
            buttons += CommandButton.Builder(CommandButton.ICON_SKIP_FORWARD)
                .setDisplayName(getString(R.string.media_skip_forward_seconds, seekForwardMs / 1000))
                .setPlayerCommand(Player.COMMAND_SEEK_FORWARD)
                .setSlots(CommandButton.SLOT_FORWARD)
                .build()
        } else if (hasChapters) {
            buttons += CommandButton.Builder(CommandButton.ICON_PREVIOUS)
                .setDisplayName(getString(R.string.android_auto_previous_chapter))
                .setSessionCommand(PREVIOUS_CHAPTER_COMMAND)
                .setSlots(CommandButton.SLOT_BACK, CommandButton.SLOT_BACK_SECONDARY)
                .build()
            buttons += CommandButton.Builder(CommandButton.ICON_NEXT)
                .setDisplayName(getString(R.string.android_auto_next_chapter))
                .setSessionCommand(NEXT_CHAPTER_COMMAND)
                .setSlots(CommandButton.SLOT_FORWARD, CommandButton.SLOT_FORWARD_SECONDARY)
                .build()
        }
        val playbackSpeed = speedOverride ?: mediaSession?.player?.playbackParameters?.speed ?: 1f
        buttons += CommandButton.Builder(playbackSpeedIcon(playbackSpeed))
            .setDisplayName(
                getString(
                    R.string.android_auto_playback_speed,
                    formatPlaybackSpeed(playbackSpeed),
                ),
            )
            .setSessionCommand(CYCLE_PLAYBACK_SPEED_COMMAND)
            .setSlots(CommandButton.SLOT_BACK_SECONDARY, CommandButton.SLOT_OVERFLOW)
            .build()
        buttons += CommandButton.Builder(CommandButton.ICON_BOOKMARK_UNFILLED)
            .setDisplayName(getString(R.string.android_auto_add_bookmark))
            .setSessionCommand(ADD_BOOKMARK_COMMAND)
            .setSlots(CommandButton.SLOT_FORWARD_SECONDARY, CommandButton.SLOT_OVERFLOW)
            .build()
        return ImmutableList.copyOf(buttons)
    }

    private fun nextPlaybackSpeed(current: Float): Float =
        PLAYBACK_SPEEDS.firstOrNull { it > current + 0.01f } ?: PLAYBACK_SPEEDS.first()

    private fun formatPlaybackSpeed(speed: Float): String =
        speed.toString().removeSuffix(".0")

    private fun playbackSpeedIcon(speed: Float): Int = when {
        speed < 0.625f -> CommandButton.ICON_PLAYBACK_SPEED_0_5
        speed < 0.9f -> CommandButton.ICON_PLAYBACK_SPEED_0_8
        speed < 1.125f -> CommandButton.ICON_PLAYBACK_SPEED_1_0
        speed < 1.375f -> CommandButton.ICON_PLAYBACK_SPEED_1_2
        speed < 1.625f -> CommandButton.ICON_PLAYBACK_SPEED_1_5
        speed < 1.9f -> CommandButton.ICON_PLAYBACK_SPEED_1_8
        speed < 2.25f -> CommandButton.ICON_PLAYBACK_SPEED_2_0
        else -> CommandButton.ICON_PLAYBACK_SPEED
    }

    private fun startWatchingSkipIntervals(preferences: PreferencesManager) {
        val scope = serviceScope ?: return
        scope.launch {
            combine(preferences.skipBackwardSeconds, preferences.skipForwardSeconds, ::Pair)
                .collect { (back, forward) ->
                    seekBackMs = back * 1000L
                    seekForwardMs = forward * 1000L
                    refreshMediaButtons()
                }
        }
    }

    private fun startWatchingChapters() {
        val store = chapterStore ?: return
        val scope = serviceScope ?: return
        chapterWatchJob?.cancel()
        chapterWatchJob = scope.launch {
            store.snapshot.collectLatest { snapshot ->
                refreshMediaButtons()
                if (snapshot.chapters.isEmpty()) return@collectLatest
                applyChapterMetadata(snapshot)
                coroutineScope {
                    while (isActive) {
                        delay(1000)
                        applyChapterMetadata(snapshot)
                    }
                }
            }
        }
    }

    private fun progressCheckpointListener(player: Player): Player.Listener = object : Player.Listener {
        override fun onIsPlayingChanged(isPlaying: Boolean) {
            if (activePlaybackTarget() !== player) return
            if (isPlaying) wasServicePlaying = true
            else if (wasServicePlaying) checkpointPlayback(player)
        }

        override fun onPositionDiscontinuity(oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int) {
            if (reason == Player.DISCONTINUITY_REASON_SEEK || reason == Player.DISCONTINUITY_REASON_SEEK_ADJUSTMENT) {
                checkpointPlayback(player)
            }
        }
    }

    private fun loadSmartRewindSettings(store: SmartRewindStore) {
        serviceScope?.launch {
            try {
                store.load()
            } catch (error: CancellationException) {
                throw error
            } catch (error: IOException) {
                Log.w(TAG, "Unable to load smart rewind settings", error)
            }
        }
    }

    private fun smartRewindListener(player: Player): Player.Listener = object : Player.Listener {
        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            if (activePlaybackTarget() !== player) return
            if (playWhenReady || reason == Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM) {
                smartRewindTracker.clear()
            } else {
                recordSmartRewindPause(player, interrupted = reason == Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_FOCUS_LOSS)
            }
        }

        override fun onPlaybackSuppressionReasonChanged(playbackSuppressionReason: Int) {
            if (activePlaybackTarget() !== player || !player.playWhenReady) return
            when (playbackSuppressionReason) {
                Player.PLAYBACK_SUPPRESSION_REASON_TRANSIENT_AUDIO_FOCUS_LOSS ->
                    recordSmartRewindPause(player, interrupted = true)
                Player.PLAYBACK_SUPPRESSION_REASON_NONE ->
                    (mediaSession?.player as? NoSkipTrackPlayer)?.applySmartRewind()
            }
        }
    }

    private fun recordSmartRewindPause(player: Player, interrupted: Boolean) {
        val bookKey = smartRewindBookKey(player)
        if (bookKey == null || pendingCastHandoff != null) {
            smartRewindTracker.clear()
            return
        }
        smartRewindTracker.paused(
            bookKey = bookKey,
            mediaItemIndex = player.currentMediaItemIndex,
            positionMs = player.currentPosition,
            nowMs = SystemClock.elapsedRealtime(),
            interrupted = interrupted,
        )
    }

    private fun smartRewindBookKey(player: Player): String? {
        val item = player.currentMediaItem ?: return null
        if (isReadAloudItem(item)) return null
        return (AutoMediaBrowserHelper.cacheKeyFrom(item.mediaId) ?: item.mediaId.substringBefore('#'))
            .takeIf { it.isNotBlank() }
    }

    private fun captureCheckpoint(player: Player): PlayerProgressService.Checkpoint? {
        val item = player.currentMediaItem ?: return null
        if (isReadAloudItem(item)) return null
        val positionMs = checkpointPositionMs(player) ?: return null
        val snapshot = progressService?.capturePlayback(item.mediaId, positionMs = positionMs, durationMs = absoluteDurationMs(player))
            ?: return null
        return checkpointBuffer.retain(snapshot)
    }

    private fun reportCheckpointRetry(result: PlayerProgressService.SaveResult) {
        if (result is PlayerProgressService.SaveResult.Retry && result.error != null) {
            Log.e(TAG, "Unable to save playback checkpoint", result.error)
        }
    }

    private suspend fun flushCheckpointBuffer() {
        val service = progressService ?: return
        checkpointBuffer.flush { snapshot ->
            service.persistCheckpoint(snapshot, force = true).also(::reportCheckpointRetry)
        }
    }

    private fun checkpointPlayback(player: Player, closeSiloSession: Boolean = false) {
        if (activePlaybackTarget() !== player || pendingCastHandoff != null) return
        val snapshot = captureCheckpoint(player) ?: return
        serviceScope?.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                val service = progressService ?: return@launch
                if (closeSiloSession) {
                    playerSessionService?.close(
                        positionSec = snapshot.positionMs / 1000L,
                        durationSec = snapshot.durationMs / 1000L,
                        sourceFilter = BookSource.SILO,
                    )
                }
                val result = checkpointBuffer.persistCaptured(snapshot) { service.persistCheckpoint(it, force = true) }
                reportCheckpointRetry(result)
                if (result is PlayerProgressService.SaveResult.Saved) {
                    val persisted = result.progress
                    service.syncImmediate(persisted.book, persisted.currentTimeSec, persisted.progressFraction)
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                Log.e(TAG, "Unable to save playback checkpoint", error)
            }
        }
    }

    private fun startWatchingProgress() {
        val scope = serviceScope ?: return
        if (progressService == null) return
        progressWatchJob?.cancel()
        progressWatchJob = scope.launch {
            while (isActive) {
                try {
                    persistServiceProgress(force = false)
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Exception) {
                    Log.e(TAG, "Unable to save playback progress", error)
                }
                delay(1_000)
            }
        }
    }

    private suspend fun persistServiceProgress(force: Boolean, handleCompletion: Boolean = true) {
        if (pendingCastHandoff != null && activePlaybackTarget() === castPlayer) return
        val service = progressService ?: return
        val player = mediaSession?.player ?: return
        val mediaItem = player.currentMediaItem ?: return
        if (isReadAloudItem(mediaItem)) return
        val positionMs = checkpointPositionMs(player)
        val isPlaying = player.isPlaying
        val ended = player.playbackState == Player.STATE_ENDED
        val justStopped = wasServicePlaying && !isPlaying
        wasServicePlaying = isPlaying
        val mediaId = mediaItem.mediaId.takeIf { it.isNotBlank() }
        val durationMs = absoluteDurationMs(player)

        if (!ended) lastHandledEndedMediaId = null
        val justEnded = ended && mediaId != lastHandledEndedMediaId
        val shouldPersist = force || isPlaying || justStopped || justEnded
        val checkpoint = if (shouldPersist && positionMs != null) {
            service.capturePlayback(mediaId, positionMs = positionMs, durationMs = durationMs)?.let(checkpointBuffer::retain)
        } else null
        val markPlayback = suspend {
            playerSessionService?.markPlaybackChanged(
                isPlaying = isPlaying,
                positionSec = positionMs?.div(1000L),
                durationSec = durationMs / 1000L,
                bookKey = checkpoint?.key ?: AutoMediaBrowserHelper.cacheKeyFrom(mediaItem.mediaId),
            )
            Unit
        }
        if (checkpoint == null) {
            markPlayback()
            return
        }
        val forced = force || justStopped || justEnded
        val result = checkpointBuffer.persistCaptured(checkpoint, beforePersist = markPlayback) {
            service.persistCheckpoint(it, force = forced)
        }
        reportCheckpointRetry(result)
        if (forced && result is PlayerProgressService.SaveResult.Saved) {
            val persisted = result.progress
            service.syncImmediate(persisted.book, persisted.currentTimeSec, persisted.progressFraction)
        }
        if (justEnded && handleCompletion && result is PlayerProgressService.SaveResult.Saved &&
            player.currentMediaItem?.mediaId == checkpoint.mediaId && player.playbackState == Player.STATE_ENDED
        ) {
            lastHandledEndedMediaId = checkpoint.mediaId
            playerSessionService?.close(
                positionSec = checkpoint.positionMs / 1000L,
                durationSec = checkpoint.durationMs / 1000L,
                finished = true,
            )
            playbackQueueCoordinator?.onPlaybackCompleted(checkpoint.mediaId)
        }
    }

    private fun usesChapterMediaItems(
        player: Player,
        snapshot: PlaybackChapterStore.Snapshot,
    ): Boolean = snapshot.usesMediaItemIndexes(player.mediaItemCount) ||
        player.currentMediaItem?.mediaId?.let(AutoMediaBrowserHelper::isChapterMediaId) == true

    private fun applyChapterMetadata(snapshot: PlaybackChapterStore.Snapshot) {

        if (activePlaybackTarget() === castPlayer || activePlaybackTarget() is LanSpeakerPlayer) return
        val session = mediaSession ?: return
        val player = session.player
        val current = player.currentMediaItem ?: return
        val currentCacheKey = AutoMediaBrowserHelper.cacheKeyFrom(current.mediaId) ?: return
        if (snapshot.cacheKey != currentCacheKey) return

        val chapterIndex = if (usesChapterMediaItems(player, snapshot)) {
            player.currentMediaItemIndex
        } else {
            snapshot.chapterIndexAt(absolutePositionSec(player))
        }
        val chapter = snapshot.chapters.getOrNull(chapterIndex) ?: return
        val chapterTitle = chapter.title
        val existingMeta = current.mediaMetadata
        if (existingMeta.title?.toString() == chapterTitle) return

        val bookTitle = snapshot.title.orEmpty()
        val authorLine = listOfNotNull(
            snapshot.author?.takeIf { it.isNotBlank() },
            bookTitle.takeIf { it.isNotBlank() },
        ).joinToString(" - ").ifBlank { snapshot.author }
        val updated = existingMeta.buildUpon()
            .setTitle(chapterTitle)
            .setSubtitle(bookTitle.ifBlank { null })
            .setArtist(authorLine)
            .setAlbumTitle(bookTitle.ifBlank { null })
            .setDescription(chapterTitle)
            .build()

        player.replaceMediaItem(
            player.currentMediaItemIndex,
            current.buildUpon().setMediaMetadata(updated).build(),
        )
    }

    private fun absolutePositionSec(player: Player): Long = absolutePositionMs(player) / 1000L

    private fun absolutePositionMs(player: Player): Long {
        val offsetMs = (0 until player.currentMediaItemIndex).sumOf { index ->
            mediaItemDurationMs(player, index)
        }
        return (offsetMs + player.currentPosition).coerceAtLeast(0L)
    }

    private fun checkpointPositionMs(player: Player): Long? {
        val remote = ((player as? NoSkipTrackPlayer)?.underlying ?: player) as? LanSpeakerPlayer
        val position = if (remote == null) player.currentPosition else remote.checkpointMs ?: return null
        return knownAbsolutePositionMs(
            previousItemDurationsMs = (0 until player.currentMediaItemIndex).map { mediaItemDurationMs(player, it) },
            currentPositionMs = position,
        )
    }

    private fun absoluteDurationMs(player: Player): Long {
        val itemDurations = (0 until player.mediaItemCount).sumOf { index ->
            mediaItemDurationMs(player, index)
        }
        return itemDurations.takeIf { it > 0L } ?: player.duration.coerceAtLeast(0L)
    }

    private fun mediaItemDurationMs(player: Player, index: Int): Long {
        player.getMediaItemAt(index).mediaMetadata.durationMs
            ?.takeIf { it > 0L }
            ?.let { return it }
        val timeline = player.currentTimeline
        if (index < timeline.windowCount) {
            timeline.getWindow(index, Timeline.Window()).durationMs
                .takeIf { it != C.TIME_UNSET && it > 0L }
                ?.let { return it }
        }
        return if (index == player.currentMediaItemIndex) {
            player.duration.takeIf { it != C.TIME_UNSET && it > 0L } ?: 0L
        } else {
            0L
        }
    }

    private fun isCarController(
        session: MediaSession,
        controllerInfo: MediaSession.ControllerInfo,
    ): Boolean {
        if (session.isAutoCompanionController(controllerInfo)) return true
        val controllerPackage = controllerInfo.packageName
        if (controllerPackage in CarControllerPackages.HOSTS) return true
        return controllerPackage == CarControllerPackages.MEDIA_SIMULATOR &&
            applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0
    }

    private fun hasLibraryAccess(
        session: MediaSession,
        controllerInfo: MediaSession.ControllerInfo,
    ): Boolean {
        if (controllerInfo.isTrusted) return true
        if (isCarController(session, controllerInfo)) return true
        if (controllerInfo.uid == applicationInfo.uid) return true
        val controllerPackage = controllerInfo.packageName
        if (controllerPackage == packageName) return true
        return controllerPackage in allowedControllerPackages
    }

    private data class Resolved(
        val items: List<MediaItem>,
        val startIndex: Int,
        val startPositionMs: Long,
        val primary: AutoMediaBrowserHelper.ResolvedPlayback?,
    )

    private suspend fun adoptResolvedPlayback(
        request: Long,
        resolved: AutoMediaBrowserHelper.ResolvedPlayback,
    ) {
        playbackRequests.adopt(request) {
            withContext(Dispatchers.Main.immediate) {
                playbackRequests.ensureCurrent(request)
                audioPlaybackManager?.adoptExternalPlayback(resolved.book.id)
                chapterStore?.set(
                    cacheKey = resolved.book.uniqueKey,
                    bookId = resolved.book.id,
                    chapters = resolved.chapters,
                    title = resolved.book.title,
                    author = resolved.book.author,
                    coverUrl = resolved.book.coverUrl,
                )
            }
            playbackRequests.ensureCurrent(request)
            playerSessionService?.start(
                book = resolved.book,
                positionSec = resolved.absoluteStartPositionMs / 1000L,
                durationSec = resolved.durationSec,
                providerSessionId = resolved.providerSessionId,
            )
            playbackRequests.ensureCurrent(request)
            lastOpenedBookStore?.record(resolved.book)
        }
    }

    private inner class LibraryCallback(
        private val scope: CoroutineScope,
    ) : MediaLibrarySession.Callback {
        private val artworkRefreshParents = ConcurrentHashMap.newKeySet<String>()

        override fun onDisconnected(session: MediaSession, controller: MediaSession.ControllerInfo) {
            activePlaybackTarget()?.let(::checkpointPlayback)
            super.onDisconnected(session, controller)
        }


        override fun onConnect(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
        ): MediaSession.ConnectionResult {
            val libraryAccess = hasLibraryAccess(session, controller)
            Log.i(
                "PlaybackService",
                "onConnect pkg=${controller.packageName} uid=${controller.uid} trusted=${controller.isTrusted} libraryAccess=$libraryAccess",
            )
            val sessionCommands = if (libraryAccess) {
                MediaSession.ConnectionResult.DEFAULT_SESSION_AND_LIBRARY_COMMANDS
                    .buildUpon()
                    .add(NEXT_CHAPTER_COMMAND)
                    .add(PREVIOUS_CHAPTER_COMMAND)
                    .add(CYCLE_PLAYBACK_SPEED_COMMAND)
                    .add(ADD_BOOKMARK_COMMAND)
                    .add(SEEK_TO_COMMAND)
                    .add(SEEK_BY_COMMAND)
                    .build()
            } else {
                MediaSession.ConnectionResult.DEFAULT_SESSION_COMMANDS
            }
            val resultBuilder = MediaSession.ConnectionResult.AcceptedResultBuilder(session)
                .setAvailableSessionCommands(sessionCommands)
                .setMediaButtonPreferences(
                    if (libraryAccess) {
                        mediaButtonPreferences(session.isMediaNotificationController(controller))
                    } else {
                        ImmutableList.of()
                    },
                )
            val playerCommands = MediaSession.ConnectionResult.DEFAULT_PLAYER_COMMANDS.buildUpon()
            if (isCarController(session, controller)) {
                playerCommands
                    .remove(Player.COMMAND_SEEK_BACK)
                    .remove(Player.COMMAND_SEEK_FORWARD)
                    .remove(Player.COMMAND_SEEK_TO_PREVIOUS)
                    .remove(Player.COMMAND_SEEK_TO_NEXT)
                    .remove(Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM)
                    .remove(Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM)
            }
            if (!libraryAccess) {
                playerCommands
                    .remove(Player.COMMAND_SET_MEDIA_ITEM)
                    .remove(Player.COMMAND_CHANGE_MEDIA_ITEMS)
                    .remove(Player.COMMAND_SET_PLAYLIST_METADATA)
                    .remove(Player.COMMAND_SET_MEDIA_ITEMS_METADATA)
                    .remove(Player.COMMAND_RELEASE)
            }
            resultBuilder.setAvailablePlayerCommands(playerCommands.build())
            return resultBuilder.build()
        }

        override fun onCustomCommand(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
            customCommand: SessionCommand,
            args: Bundle,
        ): ListenableFuture<SessionResult> {
            if (customCommand == CYCLE_PLAYBACK_SPEED_COMMAND) {
                val speed = nextPlaybackSpeed(session.player.playbackParameters.speed)
                session.player.setPlaybackSpeed(speed)
                scope.launch { preferences?.setPlaybackSpeed(speed) }
                refreshMediaButtons(speed)
                return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
            }
            if (customCommand == ADD_BOOKMARK_COMMAND) {
                if (audioPlaybackManager?.currentBookId == null) {
                    return Futures.immediateFuture(
                        SessionResult(SessionResult.RESULT_ERROR_INVALID_STATE),
                    )
                }
                playerSessionFacade?.addBookmark()
                    ?: return Futures.immediateFuture(
                        SessionResult(SessionResult.RESULT_ERROR_INVALID_STATE),
                    )
                return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
            }
            if (customCommand == NEXT_CHAPTER_COMMAND || customCommand == PREVIOUS_CHAPTER_COMMAND) {
                val success = seekToChapter(
                    player = session.player,
                    next = customCommand == NEXT_CHAPTER_COMMAND,
                )
                return Futures.immediateFuture(
                    SessionResult(
                        if (success) {
                            SessionResult.RESULT_SUCCESS
                        } else {
                            SessionResult.RESULT_ERROR_INVALID_STATE
                        },
                    ),
                )
            }
            val targetMs = when (customCommand) {
                SEEK_TO_COMMAND -> args
                    .takeIf { it.containsKey(PlaybackAutomationContract.EXTRA_POSITION_MS) }
                    ?.getLong(PlaybackAutomationContract.EXTRA_POSITION_MS)
                    ?.coerceAtLeast(0L)
                SEEK_BY_COMMAND -> args
                    .takeIf { it.containsKey(PlaybackAutomationContract.EXTRA_OFFSET_MS) }
                    ?.getLong(PlaybackAutomationContract.EXTRA_OFFSET_MS)
                    ?.let { offsetMs -> addSeekOffset(absolutePositionMs(session.player), offsetMs) }
                else -> return Futures.immediateFuture(
                    SessionResult(SessionResult.RESULT_ERROR_NOT_SUPPORTED),
                )
            } ?: return Futures.immediateFuture(
                SessionResult(SessionResult.RESULT_ERROR_INVALID_STATE),
            )
            (session.player as? NoSkipTrackPlayer)?.seekToAbsolute(targetMs)
                ?: session.player.seekTo(targetMs)
            return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
        }

        private fun seekToChapter(player: Player, next: Boolean): Boolean {
            val snapshot = chapterStore?.snapshot?.value ?: return false
            if (snapshot.chapters.isEmpty()) return false
            if (usesChapterMediaItems(player, snapshot)) {
                val currentIndex = player.currentMediaItemIndex
                    .coerceIn(0, snapshot.chapters.lastIndex)
                val targetIndex = if (next) {
                    currentIndex + 1
                } else if (player.currentPosition > 3_000L) {
                    currentIndex
                } else {
                    (currentIndex - 1).coerceAtLeast(0)
                }
                if (targetIndex !in snapshot.chapters.indices) return false
                player.seekTo(targetIndex, 0L)
                return true
            }
            val targetMs = if (next) {
                snapshot.nextChapterStart(absolutePositionSec(player))
            } else {
                snapshot.previousChapterStart(absolutePositionSec(player))
            }?.times(1000L) ?: return false
            (player as? NoSkipTrackPlayer)?.seekToAbsolute(targetMs) ?: player.seekTo(targetMs)
            return true
        }

        private fun addSeekOffset(positionMs: Long, offsetMs: Long): Long = when {
            offsetMs > 0L && positionMs > Long.MAX_VALUE - offsetMs -> Long.MAX_VALUE
            offsetMs == Long.MIN_VALUE -> 0L
            offsetMs < 0L && positionMs < -offsetMs -> 0L
            else -> (positionMs + offsetMs).coerceAtLeast(0L)
        }

        override fun onGetLibraryRoot(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            params: LibraryParams?,
        ): ListenableFuture<LibraryResult<MediaItem>> {
            Log.i("PlaybackService", "onGetLibraryRoot pkg=${browser.packageName}")
            val rootExtras = Bundle().apply {
                putInt(
                    MediaConstants.EXTRAS_KEY_CONTENT_STYLE_BROWSABLE,
                    MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_CATEGORY_LIST_ITEM,
                )
                putInt(
                    MediaConstants.EXTRAS_KEY_CONTENT_STYLE_PLAYABLE,
                    MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_LIST_ITEM,
                )
            }
            val rootParams = LibraryParams.Builder()
                .setExtras(rootExtras)
                .build()
            return Futures.immediateFuture(LibraryResult.ofItem(AutoMediaBrowserHelper.buildRoot(), rootParams))
        }

        override fun onGetChildren(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            parentId: String,
            page: Int,
            pageSize: Int,
            params: LibraryParams?,
        ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> {
            Log.i("PlaybackService", "onGetChildren pkg=${browser.packageName} parent=$parentId")
            return launchToListenableFuture {
                val helper = browserHelperReady.awaitReady(BROWSER_HELPER_TIMEOUT_MS)
                    ?: return@launchToListenableFuture LibraryResult.ofError(SessionError.ERROR_INVALID_STATE)
                val allItems = helper.getChildren(parentId)
                val items = AutoMediaBrowserHelper.paginate(allItems, page, pageSize)
                if (allItems.any { AutoMediaBrowserHelper.cacheKeyFrom(it.mediaId) != null } &&
                    artworkRefreshParents.add(parentId)
                ) {
                    scope.launch(Dispatchers.IO) {
                        try {
                            if (helper.prefetchArtwork(allItems)) {
                                withContext(Dispatchers.Main.immediate) {
                                    if (ownsActiveProfile()) session.notifyChildrenChanged(parentId, allItems.size, null)
                                }
                            }
                        } catch (error: CancellationException) {
                            throw error
                        } catch (error: Exception) {
                            Log.w(TAG, "Artwork prefetch failed: ${error.javaClass.simpleName}")
                        } finally {
                            artworkRefreshParents.remove(parentId)
                        }
                    }
                }
                Log.i("PlaybackService", "onGetChildren parent=$parentId page=$page returning ${items.size} items")
                LibraryResult.ofItemList(ImmutableList.copyOf(items), params)
            }
        }

        override fun onGetItem(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            mediaId: String,
        ): ListenableFuture<LibraryResult<MediaItem>> {
            return launchToListenableFuture {
                val helper = browserHelperReady.awaitReady(BROWSER_HELPER_TIMEOUT_MS)
                    ?: return@launchToListenableFuture LibraryResult.ofError(SessionError.ERROR_INVALID_STATE)
                val item = helper.getItem(mediaId)
                if (item == null) {
                    LibraryResult.ofError(SessionError.ERROR_BAD_VALUE)
                } else {
                    LibraryResult.ofItem(item, null)
                }
            }
        }

        override fun onSearch(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            query: String,
            params: LibraryParams?,
        ): ListenableFuture<LibraryResult<Void>> {
            return launchToListenableFuture {
                val helper = browserHelperReady.awaitReady(BROWSER_HELPER_TIMEOUT_MS)
                    ?: return@launchToListenableFuture LibraryResult.ofError(SessionError.ERROR_INVALID_STATE)
                val count = helper.audiobookSearchCount(query)
                withContext(Dispatchers.Main.immediate) {
                    session.notifySearchResultChanged(browser, query, count, params)
                }
                LibraryResult.ofVoid(params)
            }
        }

        override fun onGetSearchResult(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            query: String,
            page: Int,
            pageSize: Int,
            params: LibraryParams?,
        ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> {
            return launchToListenableFuture {
                val helper = browserHelperReady.awaitReady(BROWSER_HELPER_TIMEOUT_MS)
                    ?: return@launchToListenableFuture LibraryResult.ofError(SessionError.ERROR_INVALID_STATE)
                val items = helper.searchAudiobooks(query, page, pageSize)
                LibraryResult.ofItemList(ImmutableList.copyOf(items), params)
            }
        }

        override fun onAddMediaItems(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
            mediaItems: MutableList<MediaItem>,
        ): ListenableFuture<List<MediaItem>> {
            Log.i("PlaybackService", "onAddMediaItems pkg=${controller.packageName} count=${mediaItems.size}")
            val revocation = beginNormalPlaybackRequest(mediaItems)
            val request = if (mediaItems.any { it.localConfiguration?.uri == null }) {
                playbackRequests.begin()
            } else {
                playbackRequests.current()
            }
            return launchToListenableFuture {
                finishNormalPlaybackRequest(revocation)
                val helper = checkNotNull(browserHelperReady.awaitReady(BROWSER_HELPER_TIMEOUT_MS)) {
                    "Playback is not ready"
                }
                val resolved = resolveQueue(helper, mediaItems)
                resolved.primary?.let { adoptResolvedPlayback(request, it) }
                val resolvedItems = resolved.items
                val target = withContext(Dispatchers.Main.immediate) {
                    activePlaybackTarget()
                }
                val targetedItems = if (target === castPlayer) {
                    checkNotNull(withContext(Dispatchers.IO) { rewriteItemsForCast(resolvedItems) }) {
                        "Downloaded media is not reachable from the Cast receiver"
                    }
                } else {
                    resolvedItems
                }
                withContext(Dispatchers.Main.immediate) {
                    playbackRequests.ensureCurrent(request)
                    check(activePlaybackTarget() === target) {
                        "Playback target changed while media was being resolved"
                    }
                    val pending = pendingCastHandoff
                        ?.takeIf { target === castPlayer }
                    if (pending == null) {
                        targetedItems
                    } else {
                        pending.localState = pending.localState.copy(
                            mediaItems = pending.localState.mediaItems + resolvedItems,
                        )
                        pending.castMediaItems += targetedItems
                        pending.targetSynchronizationIssued = false
                        pending.targetSynchronizationRequired = true
                        castPlayer?.let(::confirmCastHandoff)
                        emptyList()
                    }
                }
            }
        }

        override fun onSetMediaItems(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            mediaItems: MutableList<MediaItem>,
            startIndex: Int,
            startPositionMs: Long,
        ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
            Log.i("PlaybackService", "onSetMediaItems pkg=${controller.packageName} count=${mediaItems.size} startIndex=$startIndex startMs=$startPositionMs")
            val revocation = beginNormalPlaybackRequest(mediaItems)
            val request = playbackRequests.begin()
            return launchToListenableFuture {
                finishNormalPlaybackRequest(revocation)
                val helper = checkNotNull(browserHelperReady.awaitReady(BROWSER_HELPER_TIMEOUT_MS)) {
                    "Playback is not ready"
                }
                withContext(Dispatchers.Main.immediate) { persistServiceProgress(force = true, handleCompletion = false) }
                val resolved = resolveQueue(helper, mediaItems)
                resolved.primary?.let { adoptResolvedPlayback(request, it) }
                val callerSpecifiedPosition = resolved.primary == null || (startPositionMs != C.TIME_UNSET && startPositionMs > 0L)
                val effectiveIndex = if (callerSpecifiedPosition) {
                    if (resolved.items.isEmpty()) 0 else startIndex.coerceIn(0, resolved.items.lastIndex)
                } else {
                    resolved.startIndex
                }
                val effectiveMs = if (callerSpecifiedPosition) {
                    startPositionMs.coerceAtLeast(0L)
                } else {
                    resolved.startPositionMs
                }
                Log.i("PlaybackService", "onSetMediaItems resolved count=${resolved.items.size} startIndex=$effectiveIndex startMs=$effectiveMs")
                val targetedItems =
                    preparePlaybackTargetForReplacement(request, resolved.items, effectiveIndex, effectiveMs)
                playbackRequests.ensureCurrent(request)
                MediaSession.MediaItemsWithStartPosition(
                    targetedItems,
                    effectiveIndex,
                    effectiveMs,
                )
            }
        }

        override fun onPlaybackResumption(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            isForPlayback: Boolean,
        ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
            Log.i("PlaybackService", "onPlaybackResumption pkg=${controller.packageName} forPlayback=$isForPlayback")
            val revocation = if (isForPlayback) {
                beginNormalPlaybackRequest(emptyList(), emptyIsNormalPlayback = true)
            } else {
                null
            }
            val request = if (isForPlayback) playbackRequests.begin() else playbackRequests.current()
            return launchToListenableFuture {
                finishNormalPlaybackRequest(revocation)
                val helper = browserHelperReady.awaitReady(BROWSER_HELPER_TIMEOUT_MS)
                    ?: throw UnsupportedOperationException("No media browser helper")
                val resolved = helper.resolvePlaybackResumption(isForPlayback)
                    ?: throw UnsupportedOperationException("No resumable audiobook")
                if (isForPlayback) adoptResolvedPlayback(request, resolved)
                val targetedItems = preparePlaybackTargetForReplacement(
                    request,
                    resolved.items,
                    resolved.startIndex,
                    resolved.startPositionMs,
                )
                playbackRequests.ensureCurrent(request)
                MediaSession.MediaItemsWithStartPosition(
                    targetedItems,
                    resolved.startIndex,
                    resolved.startPositionMs,
                )
            }
        }

        private suspend fun resolveQueue(
            helper: AutoMediaBrowserHelper,
            mediaItems: List<MediaItem>,
        ): Resolved {
            val out = mutableListOf<MediaItem>()
            var firstStartIndex = 0
            var firstStartMs = 0L
            var seededFromResolve = false
            var primary: AutoMediaBrowserHelper.ResolvedPlayback? = null
            mediaItems.forEach { item ->
                if (item.localConfiguration?.uri != null) {
                    out += item
                } else {
                    val resolved = helper.resolveSessionRequest(item)
                    if (resolved != null) {
                        if (!seededFromResolve) {
                            firstStartIndex = out.size + resolved.startIndex
                            firstStartMs = resolved.startPositionMs
                            seededFromResolve = true
                            primary = resolved
                        }
                        out += resolved.items
                    }
                }
            }
            return Resolved(out, firstStartIndex, firstStartMs, primary)
        }

        private fun <T> launchToListenableFuture(block: suspend () -> T): ListenableFuture<T> {
            val future = SettableFuture.create<T>()
            scope.launch(Dispatchers.IO) {
                try {
                    future.set(block())
                } catch (e: CancellationException) {
                    future.cancel(false)
                    throw e
                } catch (t: Throwable) {
                    Log.e("PlaybackService", "library callback failed", t)
                    future.setException(t)
                }
            }
            return future
        }
    }

    private inner class NoSkipTrackPlayer(val underlying: Player) : ForwardingPlayer(underlying) {

        private fun updatePendingCastState(
            positionChanged: Boolean = false,
            update: (PlaybackHandoff) -> PlaybackHandoff,
        ): Boolean {
            if (underlying !== castPlayer) return false
            val pending = pendingCastHandoff ?: return false
            if (!positionChanged) {
                castReceiverState()?.let { receiverState ->
                    updatePendingReceiverPosition(underlying, pending, receiverState)
                }
            }
            pending.localState = update(pending.localState)
            if (positionChanged) {
                pending.positionConfirmationStartedAtElapsedRealtimeMs = SystemClock.elapsedRealtime()
                pending.lastReceiverPositionMs = null
                pending.lastReceiverPositionObservedAtElapsedRealtimeMs = 0L
            }
            pending.targetSynchronizationIssued = false
            pending.targetSynchronizationRequired = true
            confirmCastHandoff(underlying)
            return true
        }

        private fun filtered(source: Player.Commands): Player.Commands =
            source.buildUpon()
                .remove(Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM)
                .remove(Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM)
                .apply {
                    if (source.contains(Player.COMMAND_SEEK_BACK)) {
                        add(Player.COMMAND_SEEK_TO_PREVIOUS)
                    }
                    if (source.contains(Player.COMMAND_SEEK_FORWARD)) {
                        add(Player.COMMAND_SEEK_TO_NEXT)
                    }
                }
                .build()

        override fun getAvailableCommands(): Player.Commands =
            filtered(super.getAvailableCommands())

        override fun isCommandAvailable(command: Int): Boolean = when (command) {
            Player.COMMAND_SEEK_TO_PREVIOUS -> super.isCommandAvailable(Player.COMMAND_SEEK_BACK)
            Player.COMMAND_SEEK_TO_NEXT -> super.isCommandAvailable(Player.COMMAND_SEEK_FORWARD)
            Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM,
            Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM -> false
            else -> super.isCommandAvailable(command)
        }

        override fun stop() {
            checkpointPlayback(underlying, closeSiloSession = true)
            if (underlying === castPlayer) {
                pendingCastHandoff?.let { pending ->
                    castReceiverState()?.let { receiverState ->
                        updatePendingReceiverPosition(underlying, pending, receiverState)
                    }
                    pending.localState = pending.localState.copy(playWhenReady = false)
                    pending.targetSynchronizationRequired = false
                    pending.targetSynchronizationIssued = true
                }
            }
            super.stop()
        }

        override fun clearMediaItems() {
            checkpointPlayback(underlying)
            if (underlying === castPlayer && pendingCastHandoff != null) {
                cancelPendingCastHandoff()
                localCastServer?.stop()
                localPlayer?.let { local ->
                    local.playWhenReady = false
                    local.stop()
                    local.clearMediaItems()
                }
            }
            super.clearMediaItems()
        }

        override fun play() {
            if (!updatePendingCastState { it.copy(playWhenReady = true) }) {
                if (!playWhenReady) applySmartRewind()
                super.play()
            }
        }

        override fun pause() {
            if (!updatePendingCastState { it.copy(playWhenReady = false) }) {
                super.pause()
            }
        }

        override fun setPlayWhenReady(playWhenReady: Boolean) {
            if (!updatePendingCastState { it.copy(playWhenReady = playWhenReady) }) {
                if (playWhenReady && !this.playWhenReady) applySmartRewind()
                super.setPlayWhenReady(playWhenReady)
            }
        }

        override fun setRepeatMode(repeatMode: Int) {
            if (!updatePendingCastState { it.copy(repeatMode = repeatMode) }) {
                super.setRepeatMode(repeatMode)
            }
        }

        override fun setShuffleModeEnabled(shuffleModeEnabled: Boolean) {
            if (!updatePendingCastState { it.copy(shuffleModeEnabled = shuffleModeEnabled) }) {
                super.setShuffleModeEnabled(shuffleModeEnabled)
            }
        }

        override fun setPlaybackParameters(playbackParameters: PlaybackParameters) {
            if (!updatePendingCastState { it.copy(playbackParameters = playbackParameters) }) {
                super.setPlaybackParameters(playbackParameters)
            }
        }

        override fun setPlaybackSpeed(speed: Float) {
            if (!updatePendingCastState {
                    it.copy(
                        playbackParameters = PlaybackParameters(speed, it.playbackParameters.pitch),
                    )
                }
            ) {
                super.setPlaybackSpeed(speed)
            }
        }

        override fun seekTo(positionMs: Long) {
            if (!updatePendingCastState(positionChanged = true, update = {
                    it.copy(
                        currentMediaItemIndex = currentMediaItemIndex,
                        currentPositionMs = positionMs.coerceAtLeast(0L),
                    )
                })
            ) {
                super.seekTo(positionMs)
            }
        }

        override fun seekTo(mediaItemIndex: Int, positionMs: Long) {
            if (!updatePendingCastState(positionChanged = true, update = {
                    it.copy(
                        currentMediaItemIndex = mediaItemIndex,
                        currentPositionMs = positionMs.coerceAtLeast(0L),
                    )
                })
            ) {
                super.seekTo(mediaItemIndex, positionMs)
            }
        }

        override fun seekBack() {
            seekBy(-getSeekBackIncrement())
        }

        override fun seekForward() {
            seekBy(getSeekForwardIncrement())
        }

        override fun seekToPrevious() {
            seekBack()
        }

        override fun seekToNext() {
            seekForward()
        }

        fun applySmartRewind() {
            val settings = smartRewindStore?.settings?.value
            val bookKey = smartRewindBookKey(underlying)
            if (settings == null || bookKey == null || pendingCastHandoff != null) {
                smartRewindTracker.clear()
                return
            }
            val rewindMs = smartRewindTracker.resumed(
                settings = settings,
                bookKey = bookKey,
                mediaItemIndex = currentMediaItemIndex,
                positionMs = currentPosition,
                nowMs = SystemClock.elapsedRealtime(),
            )
            if (rewindMs > 0L && absolutePositionMs() > 0L) seekBy(-rewindMs)
        }

        override fun getSeekBackIncrement(): Long = seekBackMs

        override fun getSeekForwardIncrement(): Long = seekForwardMs

        private fun seekBy(deltaMs: Long) {
            if (mediaItemCount <= 1) {
                seekTo(
                    currentMediaItemIndex,
                    (currentPosition + deltaMs).coerceIn(
                        0L,
                        duration.takeIf { it > 0L } ?: Long.MAX_VALUE,
                    ),
                )
                return
            }

            val target = absolutePositionMs()
                .plus(deltaMs)
                .coerceIn(0L, totalDurationMs().takeIf { it > 0L } ?: Long.MAX_VALUE)
            seekToAbsolute(target)
        }

        private fun absolutePositionMs(): Long {
            val offset = (0 until currentMediaItemIndex).sumOf { index ->
                mediaItemDurationMs(this, index)
            }
            return (offset + currentPosition).coerceAtLeast(0L)
        }

        private fun totalDurationMs(): Long =
            (0 until mediaItemCount).sumOf { index ->
                mediaItemDurationMs(this, index)
            }

        fun seekToAbsolute(positionMs: Long) {
            var running = 0L
            for (index in 0 until mediaItemCount) {
                val duration = mediaItemDurationMs(this, index)
                if (duration <= 0L) continue
                if (positionMs < running + duration || index == mediaItemCount - 1) {
                    seekTo(index, (positionMs - running).coerceIn(0L, duration))
                    return
                }
                running += duration
            }
            seekTo(positionMs.coerceAtLeast(0L))
        }
    }
}

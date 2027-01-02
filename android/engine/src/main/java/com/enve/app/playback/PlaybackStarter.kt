package com.enve.app.playback

import android.util.Log
import com.enve.app.data.NetworkStateProvider
import com.enve.app.data.offline.OfflineDownloadManager
import com.enve.app.data.offline.OfflineTrackInfo
import com.enve.app.data.offline.offlineDownloadKey
import com.enve.app.data.repository.AggregatorRepository
import com.enve.app.data.repository.GrimmoryRepository
import com.enve.app.readium.AlignedAudioChapters
import com.enve.app.readium.ReadAloudCheckpointRepository
import com.enve.app.readium.ReadAloudPlaybackCoordinator
import com.enve.app.readium.PlayerReadAloudService
import com.enve.audiobookshelf.AudiobookshelfRepository
import com.enve.core.data.local.BookCacheDao
import com.enve.core.data.local.BookExtras
import com.enve.core.data.local.BookExtrasDao
import com.enve.core.data.local.LastOpenedBookStore
import com.enve.core.data.local.decodeChapters
import com.enve.core.data.local.encodeChaptersJson
import com.enve.core.data.local.toBook
import com.enve.core.data.model.AudioTrack
import com.enve.core.data.model.Book
import com.enve.core.data.model.BookSource
import com.enve.core.data.model.Chapter
import com.enve.core.data.provider.synthesizeChaptersFromTracks
import com.enve.core.data.remote.ConnectionScope
import com.enve.core.data.remote.NetworkErrorMapper
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.coroutineContext
import kotlin.math.abs

class PlaybackStartException(message: String, cause: Throwable?) : Exception(message, cause)

@Singleton
class PlaybackStarter @Inject constructor(
    private val grimmory: GrimmoryRepository,
    private val aggregator: AggregatorRepository,
    private val offline: OfflineDownloadManager,
    private val bookCache: BookCacheDao,
    private val audioManager: AudioPlaybackManager,
    private val sessionService: PlayerSessionService,
    private val chapterStore: PlaybackChapterStore,
    private val absRepository: AudiobookshelfRepository,
    private val bookExtras: BookExtrasDao,
    private val lastOpenedBookStore: LastOpenedBookStore,
    private val readAloudCheckpoints: ReadAloudCheckpointRepository,
    private val readAloudPlayback: ReadAloudPlaybackCoordinator,
    private val openProgress: PlaybackOpenProgressResolver,
    private val embeddedChapterExtractor: EmbeddedChapterExtractor,
    private val playerReadAloud: PlayerReadAloudService,
    private val network: NetworkStateProvider,
) {

    suspend fun start(book: Book, startPositionMs: Long? = null): Boolean {
        val scoped = book.connectionId?.let { ConnectionScope.asContextElement(it) } ?: EmptyCoroutineContext
        return withContext(scoped) {
            readAloudPlayback.stopActiveAndAwait()
            readAloudCheckpoints.flushPending()
            val cached = withContext(Dispatchers.IO) { bookCache.getByCacheKey(book.uniqueKey)?.toBook() }
            val original = (cached ?: book).copy(
                mediaType = book.mediaType,
                readAlongAvailable = book.readAlongAvailable || cached?.readAlongAvailable == true,
                hasEbook = book.hasEbook || cached?.hasEbook == true,
                hasAudio = book.hasAudio || cached?.hasAudio == true,
            )
            val embedded = playerReadAloud.embeddedAudio(original)
            if (embedded != null) {
                val durationMs = embedded.tracks.sumOf { it.durationMs }
                val resolved = original.forAudioPlayback().copy(duration = durationMs / 1000L)
                val startMs = playbackStartMs(startPositionMs) { openProgress.resolveStartSeconds(resolved, hasLocalAudio = true) }
                val chapters = AlignedAudioChapters.build(embedded.document.timeline, embedded.document.navigation)
                    .ifEmpty { synthesize(embedded.tracks.map { it.title }, embedded.tracks.map { it.durationMs }) }
                storeChapters(resolved, chapters)
                coroutineContext.ensureActive()
                submitPlayback { requestJob ->
                    audioManager.playMultiTrack(
                        tracks = embedded.tracks, bookId = resolved.id, title = resolved.title,
                        author = resolved.author, coverUrl = resolved.coverUrl, startPositionMs = startMs,
                        mediaId = AutoMediaBrowserHelper.mediaIdForCacheKey(resolved.uniqueKey),
                        requestJob = requestJob,
                    )
                }
                sessionService.start(resolved, startMs / 1000L, resolved.duration)
                lastOpenedBookStore.record(resolved)
                return@withContext true
            }
            val base = withCachedChapters(
                (cached ?: book).copy(hasEbook = book.hasEbook || cached?.hasEbook == true).forAudioPlayback(),
            )

            val downloadKey = base.offlineDownloadKey
            val localTracks = offline.localTracks(downloadKey)
            val offlineOnly = !localTracks.isNullOrEmpty() && !network.hasActiveNetwork()

            val offlineCover = offline.localCoverUri(downloadKey) ?: offline.getManifest(downloadKey)?.coverUrl
            val resolved = if (offlineCover != null) base.copy(coverUrl = offlineCover) else base

            val mediaId = AutoMediaBrowserHelper.mediaIdForCacheKey(resolved.uniqueKey)
            val feedEnclosureUrl = resolved.podcastEnclosureUrl
            val startMs = playbackStartMs(startPositionMs) {
                when {
                    offlineOnly -> audioLocalStartSeconds(resolved)
                    feedEnclosureUrl == null -> openProgress.resolveStartSeconds(resolved, hasLocalAudio = !localTracks.isNullOrEmpty())
                    else -> localStartSeconds(resolved)
                }
            }

            coroutineContext.ensureActive()
            val started = when {
                !localTracks.isNullOrEmpty() -> {
                    startOffline(resolved, localTracks, startMs, mediaId)
                    true
                }
                feedEnclosureUrl != null -> {
                    startFeedEpisode(resolved, feedEnclosureUrl, startMs, mediaId)
                    true
                }
                resolved.source != BookSource.GRIMMORY -> startProvider(resolved, startMs, mediaId)
                else -> {
                    startGrimmory(resolved, startMs, mediaId)
                    true
                }
            }
            if (started) lastOpenedBookStore.record(resolved)
            started
        }
    }

    private suspend fun submitPlayback(block: (Job?) -> Unit) {
        val requestJob = coroutineContext[Job]
        withContext(Dispatchers.Main.immediate) {
            coroutineContext.ensureActive()
            block(requestJob)
        }
    }

    private suspend fun withCachedChapters(book: Book): Book {
        if (book.chapters.isNotEmpty()) return book
        val chapters = withContext(Dispatchers.IO) {
            bookExtras.get(book.uniqueKey)?.decodeChapters()?.takeIf { it.isNotEmpty() }
        } ?: return book
        return book.copy(chapters = chapters)
    }

    private suspend fun startOffline(book: Book, tracks: List<OfflineTrackInfo>, startMs: Long, mediaId: String) {
        withContext(Dispatchers.IO) {
            bookCache.updateDownloadedStatus(book.id, book.connectionId, true, System.currentTimeMillis())
        }
        val durationSec = when {
            book.source == BookSource.TORBOX && tracks.all { it.durationMs > 0L } -> tracks.sumOf { it.durationMs } / 1000L
            book.duration > 0L -> book.duration
            tracks.sumOf { it.durationMs } > 0L -> tracks.sumOf { it.durationMs } / 1000L
            else -> 0L
        }
        storeChapters(book, book.chapters.ifEmpty { synthesize(tracks.map { it.title }, tracks.map { it.durationMs }) })
        if (tracks.size > 1) {
            submitPlayback { requestJob ->
                audioManager.playMultiTrack(
                    tracks = tracks.map { AudioPlaybackManager.TrackInfo(it.uri, it.title, it.durationMs) },
                    bookId = book.id, title = book.title, author = book.author, coverUrl = book.coverUrl,
                    startPositionMs = startMs, mediaId = mediaId,
                    requestJob = requestJob,
                )
            }
        } else {
            submitPlayback { requestJob ->
                audioManager.play(
                    streamUrl = tracks.first().uri, bookId = book.id, title = book.title, author = book.author,
                    coverUrl = book.coverUrl, startPositionMs = startMs, mediaId = mediaId,
                    requestJob = requestJob,
                )
            }
        }
        sessionService.start(book.copy(duration = durationSec), startMs / 1000L, durationSec)
        if (tracks.size == 1 && book.chapters.isEmpty() && book.podcastEnclosureUrl == null) {
            probeEmbeddedChapters(book, tracks.single().uri, durationSec)
        }
        if (book.audioTracks.size == tracks.size && tracks.indices.all { abs(book.audioTracks[it].durationMs - tracks[it].durationMs) <= 1000 }) {
            enrichLinkedChapters(book, book.audioTracks)
        }
    }

    private suspend fun startGrimmory(book: Book, startMs: Long, mediaId: String) {
        val info = grimmory.getAudiobookInfo(book.id).getOrNull()
        val durationSec = (info?.durationMs ?: (book.duration * 1000)) / 1000
        val tracks = info?.tracks
        val audioTracks = tracks?.mapIndexed { i, t ->
            com.enve.core.data.model.AudioTrack(
                index = t.index.takeIf { it >= 0 } ?: i,
                fileName = t.fileName ?: t.title ?: "Track ${i + 1}",
                title = t.title ?: t.fileName,
                durationMs = t.durationMs ?: 0L,
                fileSizeBytes = t.fileSizeBytes ?: 0L,
                cumulativeStartMs = t.cumulativeStartMs ?: 0L,
            )
        }.orEmpty()
        val chapters = info?.chapters?.mapIndexed { i, ch ->
            Chapter(
                index = ch.index.takeIf { it >= 0 } ?: i,
                title = ch.title ?: "Chapter ${i + 1}",
                startTime = ch.startTimeMs / 1000, endTime = ch.endTimeMs / 1000,
            )
        }?.ifEmpty { synthesizeChaptersFromTracks(audioTracks, durationSec) } ?: book.chapters
        storeChapters(book, chapters)
        coroutineContext.ensureActive()
        if (tracks != null && tracks.size > 1) {
            val playbackTracks = tracks.mapIndexed { i, t ->
                AudioPlaybackManager.TrackInfo(
                    url = grimmory.getTrackStreamUrl(book.id, t.index.takeIf { it >= 0 } ?: i),
                    title = t.title ?: t.fileName, durationMs = t.durationMs ?: 0L,
                )
            }
            submitPlayback { requestJob ->
                audioManager.playMultiTrack(
                    tracks = playbackTracks,
                    bookId = book.id, title = book.title, author = book.author, coverUrl = book.coverUrl,
                    startPositionMs = startMs, mediaId = mediaId,
                    requestJob = requestJob,
                )
            }
        } else {
            val streamUrl = grimmory.getStreamUrl(book.id)
            submitPlayback { requestJob ->
                audioManager.play(
                    streamUrl = streamUrl, bookId = book.id, title = book.title,
                    author = book.author, coverUrl = book.coverUrl, startPositionMs = startMs, mediaId = mediaId,
                    requestJob = requestJob,
                )
            }
        }
        sessionService.start(book.copy(duration = durationSec), startMs / 1000L, durationSec)
        enrichLinkedChapters(book, audioTracks)
    }

    private suspend fun startProvider(book: Book, startMs: Long, mediaId: String): Boolean {
        val sessionResult = aggregator.startPlaybackSession(book)
        val session = sessionResult.getOrNull()
        val tracks = (session?.audioTracks?.takeIf { it.isNotEmpty() }
            ?: aggregator.getAudioTracks(book).getOrElse { book.audioTracks })
            .filter { !it.contentUrl.isNullOrBlank() }
            .sortedBy { it.index }
        if (tracks.isEmpty()) {
            val failure = sessionResult.exceptionOrNull() ?: return false
            throw PlaybackStartException("Couldn't start \"${book.title}\": ${NetworkErrorMapper.mapForUser(failure.message)}", failure)
        }

        val durationSec = when {
            book.source == BookSource.TORBOX && tracks.all { it.durationMs > 0L } -> tracks.sumOf { it.durationMs } / 1000L
            book.duration > 0 -> book.duration
            tracks.sumOf { it.durationMs } > 0L -> tracks.sumOf { it.durationMs } / 1000L
            else -> 0L
        }
        val knownChapters = session?.chapters?.takeIf { it.isNotEmpty() } ?: book.chapters.takeIf { it.size > 1 }
        storeChapters(
            book,
            knownChapters ?: book.chapters.ifEmpty { synthesize(tracks.map { it.title ?: it.fileName }, tracks.map { it.durationMs }) },
        )

        val castToken = if (book.source == BookSource.AUDIOBOOKSHELF) absRepository.currentAccessToken() else null

        coroutineContext.ensureActive()
        if (tracks.size > 1) {
            submitPlayback { requestJob ->
                audioManager.playMultiTrack(
                    tracks = tracks.map {
                        AudioPlaybackManager.TrackInfo(it.contentUrl.orEmpty(), it.title ?: it.fileName, it.durationMs, it.format)
                    },
                    bookId = book.id, title = book.title, author = book.author, coverUrl = book.coverUrl,
                    startPositionMs = startMs, mediaId = mediaId, authToken = castToken,
                    connectionId = book.connectionId,
                    requestJob = requestJob,
                )
            }
        } else {
            submitPlayback { requestJob ->
                audioManager.play(
                    streamUrl = tracks.first().contentUrl.orEmpty(), bookId = book.id, title = book.title,
                    author = book.author, coverUrl = book.coverUrl, startPositionMs = startMs,
                    mediaId = mediaId, authToken = castToken, format = tracks.first().format,
                    connectionId = book.connectionId,
                    requestJob = requestJob,
                )
            }
        }
        sessionService.start(book.copy(duration = durationSec), startMs / 1000L, durationSec, session?.sessionId)
        if (knownChapters == null && tracks.size == 1) probeEmbeddedChapters(book, tracks.single().contentUrl.orEmpty(), durationSec)
        enrichLinkedChapters(book, tracks)
        return true
    }

    private suspend fun enrichLinkedChapters(book: Book, tracks: List<AudioTrack>) {
        val aligned = playerReadAloud.linkedChapters(book, tracks)
        coroutineContext.ensureActive()
        if (aligned.isEmpty()) return
        val active = chapterStore.snapshot.value
        if (active.cacheKey != book.uniqueKey) return
        val chapters = AlignedAudioChapters.merge(active.chapters, aligned)
        if (chapters != active.chapters) chapterStore.set(book.uniqueKey, book.id, chapters, book.title, book.author, book.coverUrl)
    }

    private suspend fun probeEmbeddedChapters(book: Book, url: String, durationSec: Long) {
        if (url.isBlank()) return
        val embedded = try {
            embeddedChapterExtractor.fetchEmbeddedChapters(url, durationSec)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w("PlaybackStarter", "Embedded chapter probe failed for ${book.uniqueKey}", e)
            return
        }
        if (embedded.isNotEmpty()) storeChapters(book, embedded)
    }

    private suspend fun startFeedEpisode(book: Book, enclosureUrl: String, startMs: Long, mediaId: String) {
        storeChapters(book, emptyList())
        submitPlayback { requestJob ->
            audioManager.play(
                streamUrl = publicStreamUrl(enclosureUrl), bookId = book.id, title = book.title, author = book.author,
                coverUrl = book.coverUrl, startPositionMs = startMs, mediaId = mediaId,
                requestJob = requestJob,
            )
        }
        sessionService.start(book, startMs / 1000L, book.duration)
    }

    private suspend fun storeChapters(book: Book, chapters: List<Chapter>) {
        chapterStore.set(book.uniqueKey, book.id, chapters, book.title, book.author, book.coverUrl)
        if (chapters.isEmpty()) return
        withContext(Dispatchers.IO) {
            val existing = bookExtras.get(book.uniqueKey)
            bookExtras.upsert(
                BookExtras(
                    cacheKey = book.uniqueKey,
                    chaptersJson = encodeChaptersJson(chapters),
                    audioTracksJson = existing?.audioTracksJson ?: "[]",
                    updatedAt = System.currentTimeMillis(),
                ),
            )
        }
    }

    private fun synthesize(titles: List<String?>, durationsMs: List<Long>): List<Chapter> {
        if (durationsMs.size <= 1) return emptyList()
        var offsetMs = 0L
        return durationsMs.mapIndexed { i, durMs ->
            val startSec = offsetMs / 1000
            offsetMs += durMs
            Chapter(
                index = i,
                title = titles.getOrNull(i)?.ifBlank { null } ?: "Chapter ${i + 1}",
                startTime = startSec, endTime = offsetMs / 1000,
            )
        }
    }

    private fun localStartSeconds(book: Book): Long = when {
        book.currentTime > 0L -> book.currentTime
        book.duration > 0L && book.readProgress > 0f -> (book.readProgress * book.duration).toLong()
        else -> 0L
    }
}

internal inline fun playbackStartMs(requestedMs: Long?, resumeSeconds: () -> Long): Long =
    (requestedMs ?: (resumeSeconds() * 1000L)).coerceAtLeast(0L)

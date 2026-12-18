package com.enve.app.data.offline.resolvers

import com.enve.app.data.offline.AudiobookTrackResolver
import com.enve.app.data.offline.ResolvedTrack
import com.enve.app.data.provider.EmbyProviderAdapter
import com.enve.app.data.provider.JellyfinProviderAdapter
import com.enve.app.data.provider.MediaBrowserProviderAdapter
import com.enve.core.data.model.Book
import com.enve.core.data.util.runSuspendCatching
import javax.inject.Inject

class EmbyTrackResolver @Inject constructor(
    private val provider: EmbyProviderAdapter,
) : AudiobookTrackResolver {
    override suspend fun resolveTracks(book: Book) = provider.downloadTracks(book)
}

class JellyfinTrackResolver @Inject constructor(
    private val provider: JellyfinProviderAdapter,
) : AudiobookTrackResolver {
    override suspend fun resolveTracks(book: Book) = provider.downloadTracks(book)
}

private suspend fun MediaBrowserProviderAdapter.downloadTracks(book: Book): Result<List<ResolvedTrack>> = runSuspendCatching {
    val tracks = getAudioTracks(book).getOrThrow()
    check(tracks.isNotEmpty()) { "${source.displayName} returned no audio tracks" }
    tracks.map { track ->
        val url = track.contentUrl?.takeIf { it.isNotBlank() }
            ?: error("${source.displayName} track ${track.index} has no download URL")
        ResolvedTrack(
            index = track.index,
            title = track.title ?: track.fileName,
            durationMs = track.durationMs,
            url = url,
            sizeBytes = track.fileSizeBytes,
            assetId = track.fileId,
        )
    }
}

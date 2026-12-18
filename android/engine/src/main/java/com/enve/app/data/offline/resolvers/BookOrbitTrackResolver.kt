package com.enve.app.data.offline.resolvers

import com.enve.app.data.offline.AudiobookTrackResolver
import com.enve.app.data.offline.ResolvedTrack
import com.enve.bookorbit.BookOrbitRepository
import com.enve.core.data.model.AudioTrack
import com.enve.core.data.model.Book
import com.enve.core.data.util.runSuspendCatching
import com.enve.envelibrary.playback.EnveLibraryPlayback
import javax.inject.Inject

class BookOrbitTrackResolver @Inject constructor(
    private val repository: BookOrbitRepository,
) : AudiobookTrackResolver {
    override suspend fun resolveTracks(book: Book): Result<List<ResolvedTrack>> = runSuspendCatching {
        repository.getAudioTracks(book).getOrThrow().asDownloadTracks()
    }
}

class EnveLibraryTrackResolver @Inject constructor(
    private val playback: EnveLibraryPlayback,
) : AudiobookTrackResolver {
    override suspend fun resolveTracks(book: Book): Result<List<ResolvedTrack>> = runSuspendCatching {
        playback.session(book).getOrThrow().audioTracks.asDownloadTracks()
    }
}

private fun List<AudioTrack>.asDownloadTracks(): List<ResolvedTrack> {
    require(isNotEmpty()) { "No downloadable tracks" }
    return map { track ->
        ResolvedTrack(
            index = track.index,
            title = track.title ?: track.fileName,
            durationMs = track.durationMs,
            url = requireNotNull(track.contentUrl?.takeIf(String::isNotBlank)) { "The track has no download URL" },
            sizeBytes = track.fileSizeBytes,
            assetId = track.fileId,
        )
    }
}

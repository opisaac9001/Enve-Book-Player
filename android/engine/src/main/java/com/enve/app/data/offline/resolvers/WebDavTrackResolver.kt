package com.enve.app.data.offline.resolvers

import com.enve.app.data.offline.AudiobookTrackResolver
import com.enve.app.data.offline.ResolvedTrack
import com.enve.core.data.model.Book
import com.enve.core.data.provider.ProviderAdapter
import com.enve.core.data.remote.ConnectionScope
import com.enve.core.data.util.runSuspendCatching
import kotlinx.coroutines.withContext
import javax.inject.Inject

class WebDavTrackResolver @Inject constructor(
    private val providers: Set<@JvmSuppressWildcards ProviderAdapter>,
) : AudiobookTrackResolver {
    override suspend fun resolveTracks(book: Book): Result<List<ResolvedTrack>> = runSuspendCatching {
        withContext(ConnectionScope.asContextElement(book.connectionId)) {
            val provider = providers.first { it.source == book.source }
            val tracks = provider.getAudioTracks(book.copy(libraryId = book.libraryId?.substringAfter("::"))).getOrThrow()
            check(tracks.isNotEmpty()) { "No audio tracks available. Refresh the library and try again." }
            tracks.map { track ->
                val url = track.contentUrl?.takeIf { it.isNotBlank() }
                    ?: error("The audio track has no download link.")
                ResolvedTrack(track.index, track.title ?: track.fileName, track.durationMs, url,
                    sizeBytes = track.fileSizeBytes, assetId = track.fileId)
            }
        }
    }
}

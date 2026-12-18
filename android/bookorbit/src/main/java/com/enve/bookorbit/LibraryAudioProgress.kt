package com.enve.bookorbit

import com.enve.bookorbit.dto.BookOrbitAudiobookManifestDto
import com.enve.bookorbit.dto.BookOrbitAudiobookPlaybackStateDto
import com.enve.core.data.model.AudioTrack
import com.enve.core.data.model.BookSource
import com.enve.core.data.sync.SyncSnapshot

internal data class LibraryAudioPosition(val assetId: String, val positionMs: Long)

internal fun BookOrbitAudiobookManifestDto.withKnownDurations(tracks: List<AudioTrack>): BookOrbitAudiobookManifestDto {
    if (tracks.isEmpty() || assets.all { (it.durationMs ?: 0L) > 0L }) return this
    val durations = tracks.filter { it.durationMs > 0L }.associate { it.fileId to it.durationMs }
    return copy(assets = assets.map { asset ->
        val duration = durations[asset.assetId] ?: asset.fileId?.let { durations[it.toString()] }
        if ((asset.durationMs ?: 0L) > 0L || duration == null) asset else asset.copy(durationMs = duration)
    })
}

internal fun BookOrbitAudiobookManifestDto.assetAt(globalPositionMs: Long): LibraryAudioPosition {
    var remaining = globalPositionMs.coerceAtLeast(0L)
    val ordered = assets.sortedBy { it.sequence }
    for ((index, asset) in ordered.withIndex()) {
        val duration = asset.durationMs?.takeIf { it > 0 }
        if (remaining == 0L || index == ordered.lastIndex) {
            return LibraryAudioPosition(asset.assetId, remaining.coerceAtMost(duration ?: Long.MAX_VALUE))
        }
        checkNotNull(duration) { "Audio track duration unavailable" }
        if (remaining < duration) return LibraryAudioPosition(asset.assetId, remaining)
        remaining -= duration
    }
    error("No audio tracks available")
}

internal fun BookOrbitAudiobookManifestDto.snapshot(
    state: BookOrbitAudiobookPlaybackStateDto,
    source: BookSource,
): SyncSnapshot? {
    val ordered = assets.sortedBy { it.sequence }
    val index = ordered.indexOfFirst { it.assetId == state.assetId }
    if (index < 0) return null
    var offsetMs = 0L
    for (asset in ordered.take(index)) offsetMs += asset.durationMs?.takeIf { it > 0L } ?: return null
    val duration = ordered[index].durationMs?.takeIf { it > 0L } ?: Long.MAX_VALUE
    val globalMs = offsetMs + state.positionMs.coerceIn(0L, duration)
    val totalMs = totalDurationMs.takeIf { it > 0L } ?: ordered.sumOf { it.durationMs ?: 0L }
    val percentage = state.percentage?.takeIf { it > 0.0 }?.div(100.0)?.toFloat()
        ?: if (totalMs > 0L) globalMs.toFloat() / totalMs else 0f
    return SyncSnapshot(
        percentage = percentage.coerceIn(0f, 1f),
        positionMs = globalMs,
        updatedAt = bookOrbitDateMillis(state.capturedAt),
        source = source.displayName,
        finished = state.completed,
    )
}

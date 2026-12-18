package com.enve.envelibrary.playback

import kotlinx.serialization.Serializable
import retrofit2.Response
import retrofit2.http.Body
import retrofit2.http.GET
import retrofit2.http.PUT
import retrofit2.http.Path

internal interface EnveAudioApi {
    @GET("api/v1/audiobooks/{bookId}/manifest")
    suspend fun audiobookManifest(@Path("bookId") bookId: Int): Response<AudiobookManifest>

    @GET("api/v1/audiobooks/{bookId}/playback-state")
    suspend fun audiobookPlaybackState(@Path("bookId") bookId: Int): Response<PlaybackState>

    @PUT("api/v1/audiobooks/{bookId}/playback-state")
    suspend fun updateAudiobookPlaybackState(@Path("bookId") bookId: Int, @Body request: PlaybackWrite): Response<PlaybackState>
}

@Serializable
internal data class ManifestChapter(val title: String, val startMs: Double)

@Serializable
internal data class AudiobookManifest(
    val revision: String,
    val assets: List<AudiobookAsset> = emptyList(),
    val chapters: List<ManifestChapter> = emptyList(),
    val totalDurationMs: Long = 0,
)

@Serializable
internal data class AudiobookAsset(
    val assetId: String,
    val sequence: Int,
    val format: String,
    val durationMs: Long? = null,
    val sizeBytes: Long? = null,
    val etag: String? = null,
    val fileId: Int? = null,
)

@Serializable
internal data class PlaybackState(
    val assetId: String,
    val positionMs: Long = 0,
    val percentage: Double? = null,
    val revision: Int = 0,
    val manifestRevision: String = "",
    val capturedAt: String? = null,
    val completed: Boolean = false,
)

@Serializable
internal data class PlaybackWrite(
    val assetId: String,
    val positionMs: Long,
    val capturedAt: String,
    val operationId: String,
    val baseRevision: Int,
    val manifestRevision: String,
)

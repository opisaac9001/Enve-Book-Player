package com.enve.audiobookshelf.dto

import com.enve.core.data.remote.dto.AbsUserDto
import com.enve.core.data.util.FINISHED_PROGRESS_THRESHOLD
import com.enve.core.data.util.reachesFinishedThreshold
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable

@Serializable
data class AbsLibrariesResponse(
    val libraries: List<AbsLibraryDto> = emptyList(),
)

@Serializable
data class AbsLibraryDto(
    val id: String,
    val name: String,
    val icon: String? = null,
    val mediaType: String? = null,
)

@Serializable
data class AbsLibraryItemsResponse(
    val results: List<AbsLibraryItemDto> = emptyList(),
    val libraryItems: List<AbsLibraryItemDto> = emptyList(),
    val total: Int? = null,
    val limit: Int? = null,
    val page: Int? = null,
) {
    val items: List<AbsLibraryItemDto>
        get() = if (results.isNotEmpty()) results else libraryItems
}

@Serializable
data class AbsLibraryItemDto(
    val id: String,
    val libraryId: String? = null,
    val addedAt: Long? = null,
    val mediaType: String? = null,
    val media: AbsMediaDto? = null,
    val mediaProgress: AbsMediaProgressDto? = null,
)

@Serializable
data class AbsMediaDto(
    val metadata: AbsMetadataDto? = null,
    val coverPath: String? = null,
    val duration: Double? = null,
    val numTracks: Int? = null,
    val numAudioFiles: Int? = null,
    val ebookFormat: String? = null,
    val audioFiles: List<AbsAudioFileDto>? = null,
    val ebookFile: AbsEbookFileDto? = null,

    val chapters: List<AbsChapter>? = null,
    val episodes: List<AbsPodcastEpisodeDto>? = null,
    val tags: List<String>? = null,
)

@Serializable
data class AbsPodcastEpisodeDto(
    val id: String,
    val title: String? = null,
    val description: String? = null,
    val publishedAt: Long? = null,
    val addedAt: Long? = null,
    val duration: Double? = null,
    val audioFile: AbsAudioFileDto? = null,
    val guid: String? = null,
    val enclosure: AbsPodcastEnclosureDto? = null,
)

@Serializable
data class AbsPodcastEnclosureDto(
    val url: String? = null,
)

@Serializable
data class AbsFileMetadataDto(
    val filename: String? = null,
    val ext: String? = null,
    val size: Long? = null,
)

@Serializable
data class AbsAudioFileDto(
    val index: Int? = null,
    val ino: String? = null,
    val metadata: AbsFileMetadataDto? = null,
    val duration: Double? = null,
    val mimeType: String? = null,
    val codec: String? = null,
    val bitRate: Int? = null,
    val channels: Int? = null,
)

@Serializable
data class AbsEbookFileDto(
    val ino: String? = null,
    val ebookFormat: String? = null,
    val metadata: AbsFileMetadataDto? = null,
)

@Serializable
data class AbsMetadataDto(
    val title: String? = null,
    val subtitle: String? = null,
    val authors: List<AbsAuthorDto>? = null,
    val authorName: String? = null,
    val author: String? = null,
    val genres: List<String>? = null,
    val feedUrl: String? = null,
    val narratorName: String? = null,
    val narrators: List<String>? = null,
    val seriesName: String? = null,
    val description: String? = null,
)

@Serializable
data class AbsAuthorDto(
    val id: String? = null,
    val name: String? = null,
)

@Serializable
data class AbsMetadataUpdateRequest(
    val metadata: AbsMetadataUpdatePayload,
)

@Serializable
data class AbsMetadataUpdatePayload(
    val title: String? = null,
    val subtitle: String? = null,
    val authors: List<AbsAuthorPayload>? = null,
    val narrators: List<String>? = null,
    val series: List<AbsSeriesPayload>? = null,
    val genres: List<String>? = null,
    val publishedYear: String? = null,
    val publishedDate: String? = null,
    val publisher: String? = null,
    val description: String? = null,
    val isbn: String? = null,
    val language: String? = null,
)

@Serializable
data class AbsAuthorPayload(
    val id: String? = null,
    val name: String,
)

@Serializable
data class AbsSeriesPayload(
    val id: String? = null,
    val name: String,
    val sequence: String? = null,
)

@Serializable
data class AbsMediaProgressDto(
    val id: String? = null,
    val libraryItemId: String? = null,
    val episodeId: String? = null,
    val duration: Double? = null,
    val progress: Float? = null,
    val currentTime: Double? = null,
    val isFinished: Boolean? = null,
    val finishedAt: Long? = null,
    val lastUpdate: Long? = null,
    val ebookLocation: String? = null,
    val ebookProgress: Float? = null,
) {
    val resolvedIsFinished: Boolean
        get() {
            if (isFinished == true || finishedAt != null || (progress ?: 0f) >= FINISHED_PROGRESS_THRESHOLD) return true
            val total = duration ?: return false
            val position = currentTime ?: return false
            return total > 0.0 && (position / total).reachesFinishedThreshold()
        }
}

@Serializable
data class AbsChaptersResponse(
    val chapters: List<AbsChapter>? = null,
)

@Serializable
data class AbsChapter(
    val id: kotlinx.serialization.json.JsonElement? = null,
    val title: String? = null,
    val start: Double? = null,
    val end: Double? = null,
    val startOffset: Double? = null,
)

@Serializable
data class AbsAuthorsResponse(
    val authors: List<AbsAuthorSummaryDto> = emptyList(),
)

@Serializable
data class AbsAuthorSummaryDto(
    val id: String,
    val name: String,
    val description: String? = null,
    val imagePath: String? = null,
    val numBooks: Int? = null,
)

@Serializable
data class AbsSeriesResponse(
    val series: List<AbsSeriesSummaryDto> = emptyList(),
)

@Serializable
data class AbsSeriesSummaryDto(
    val id: String,
    val name: String,
    val description: String? = null,
    val books: List<AbsLibraryItemDto>? = null,
)

@Serializable
data class AbsPlaybackSessionDto(
    val id: String,
    val userId: String? = null,
    val libraryItemId: String? = null,
    val duration: Double? = null,
    val currentTime: Double? = null,
    val audioTracks: List<AbsPlaybackTrackDto> = emptyList(),
    val chapters: List<AbsChapter> = emptyList(),
)

@Serializable
data class AbsPlaybackTrackDto(
    val index: Int? = null,
    val startOffset: Double? = null,
    val duration: Double? = null,
    val title: String? = null,
    val contentUrl: String? = null,
    val mimeType: String? = null,
    val codec: String? = null,
    val metadata: AbsFileMetadataDto? = null,
)

@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class AbsProgressUpdateRequest(
    val currentTime: Double,
    val duration: Double?,
    val progress: Float,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val isFinished: Boolean? = null,
)

@Serializable
data class AbsPlaybackSessionUpdateRequest(
    val currentTime: Double,
    val timeListened: Double,
    val duration: Double,
)

@Serializable
data class AbsPlaybackStartRequest(
    val deviceInfo: AbsPlaybackDeviceInfo,
    val supportedMimeTypes: List<String> = listOf(
        "audio/mpeg",
        "audio/mp4",
        "audio/x-m4a",
        "audio/aac",
        "audio/flac",
        "audio/ogg",
        "audio/webm",
    ),
    val mediaPlayer: String = "Enve Android",
    val forceDirectPlay: Boolean = true,
)

@Serializable
data class AbsPlaybackDeviceInfo(
    val deviceId: String,
    val clientName: String = "Enve",
    val manufacturer: String = "",
    val model: String = "",
    val sdkVersion: Int = 0,
)

@Serializable
data class AbsLocalSessionDto(
    val id: String,
    val libraryItemId: String,
    val episodeId: String? = null,
    val mediaType: String,
    val displayTitle: String,
    val displayAuthor: String? = null,
    val duration: Double,
    val playMethod: Int = 3,
    val mediaPlayer: String = "Enve Android",
    val date: String,
    val dayOfWeek: String,
    val timeListening: Double,
    val currentTime: Double,
    val startedAt: Long,
    val updatedAt: Long,
)

@Serializable
data class AbsLocalSessionsRequest(
    val sessions: List<AbsLocalSessionDto>,
    val deviceInfo: AbsPlaybackDeviceInfo,
)

@Serializable
data class AbsLocalSessionsResponse(
    val results: List<AbsLocalSessionResult> = emptyList(),
)

@Serializable
data class AbsLocalSessionResult(
    val id: String,
    val success: Boolean = false,
    val error: String? = null,
    val statusCode: Int? = null,
) {
    val permanentlyRejected: Boolean
        get() = !success && statusCode != 403 && error != null
}

@Serializable
data class AbsBookmarkDto(
    val libraryItemId: String? = null,
    val title: String = "",
    val time: Double = 0.0,
    val createdAt: Long? = null,
)

@Serializable
data class AbsBookmarkRequest(
    val title: String,
    val time: Double,
)

@Serializable
data class AbsMeResponse(
    val id: String? = null,
    val bookmarks: List<AbsBookmarkDto> = emptyList(),
    val mediaProgress: List<AbsMediaProgressDto> = emptyList(),
)

@Serializable
data class AbsItemListeningSessionsResponse(
    val sessions: List<AbsListeningSessionDto> = emptyList(),
)

@Serializable
data class AbsListeningSessionDto(
    val id: String? = null,
    val libraryItemId: String? = null,
    val episodeId: String? = null,
    val startTime: Double = 0.0,
    val currentTime: Double = 0.0,
    val startedAt: Long? = null,
    val updatedAt: Long? = null,
    val deviceInfo: AbsListeningSessionDeviceDto? = null,
)

@Serializable
data class AbsListeningSessionDeviceDto(
    val deviceName: String? = null,
    val clientName: String? = null,
)

@Serializable
data class AbsListeningStatsDto(
    val totalTime: Double = 0.0,
    val today: Double = 0.0,
    val days: Map<String, Double> = emptyMap(),
    val dayOfWeek: Map<String, Double> = emptyMap(),
)

@file:OptIn(ExperimentalSerializationApi::class)

package com.enve.silo.dto

import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

@Serializable
data class SiloPageInfo(
    @SerialName("next_cursor") val nextCursor: String? = null,
    @SerialName("has_more") val hasMore: Boolean = false,
)

@Serializable
data class SiloCollection<T>(
    val items: List<T> = emptyList(),
    val page: SiloPageInfo? = null,
)

@Serializable
data class SiloCatalogCountDto(
    val total: Int,
    @SerialName("total_exact") val totalExact: Boolean? = null,
)

@Serializable
data class SiloProblem(
    val type: String = "",
    val status: Int = 0,
    val detail: String = "",
) {
    val id: String get() = type.substringAfterLast('/')
}

@Serializable
data class SiloLoginRequest(
    val username: String,
    val password: String,
)

@Serializable
data class SiloLoginResponse(
    @SerialName("access_token") val accessToken: String,
    @SerialName("refresh_token") val refreshToken: String,
    val user: SiloUserDto,
)

@Serializable
data class SiloRefreshRequest(
    @SerialName("refresh_token") val refreshToken: String,
)

@Serializable
data class SiloRefreshResponse(
    @SerialName("access_token") val accessToken: String,
    @SerialName("refresh_token") val refreshToken: String,
)

@Serializable
data class SiloUserDto(
    val id: String,
    val username: String,
    val email: String? = null,
    val role: String? = null,
    val permissions: List<String> = emptyList(),
)

@Serializable
data class SiloAdminStatsDto(
    @SerialName("total_items") val totalItems: Int = 0,
    @SerialName("total_files") val totalFiles: Int = 0,
    @SerialName("total_users") val totalUsers: Int = 0,
    @SerialName("total_movies") val totalMovies: Int = 0,
    @SerialName("total_movie_files") val totalMovieFiles: Int = 0,
    @SerialName("total_shows") val totalShows: Int = 0,
    @SerialName("total_show_files") val totalShowFiles: Int = 0,
    @SerialName("active_streams") val activeStreams: Int = 0,
    @SerialName("total_storage_bytes") val totalStorageBytes: Long = 0,
)

@Serializable
data class SiloAdminServerStatusDto(
    @SerialName("started_at") val startedAt: String? = null,
    @SerialName("restart_required") val restartRequired: Boolean = false,
    @SerialName("restart_required_at") val restartRequiredAt: String? = null,
    @SerialName("restart_required_reason") val restartRequiredReason: String? = null,
    @SerialName("restart_requested") val restartRequested: Boolean = false,
    @SerialName("restart_requested_at") val restartRequestedAt: String? = null,
)

@Serializable
data class SiloAdminUserDto(
    val id: String,
    val username: String,
    val email: String = "",
    val role: String = "user",
    val enabled: Boolean = true,
    @SerialName("last_active_at") val lastActiveAt: String? = null,
)

@Serializable
data class SiloProfileDto(
    val id: String,
    val name: String,
    @SerialName("is_primary") val isPrimary: Boolean = false,
    @SerialName("has_pin") val hasPin: Boolean = false,
)

@Serializable
data class SiloLibraryDto(
    val id: String,
    val name: String,
    val type: String,
)

@Serializable
data class SiloCatalogItemDto(
    @SerialName("content_id") val contentId: String,
    val type: String,
    @SerialName("poster_url") val posterUrl: String? = null,
    val title: String = "",
    val overview: String? = null,
    val runtime: Int? = null,
    @SerialName("duration_seconds") val durationSeconds: Double? = null,
    val genres: List<String> = emptyList(),
    @SerialName("original_language") val originalLanguage: String? = null,
    @SerialName("added_at") val addedAt: String? = null,
    @SerialName("user_state") val userState: SiloProgressStateDto? = null,
    @SerialName("sort_metrics") val sortMetrics: SiloCatalogSortMetrics? = null,
    val authors: List<String>? = null,
)

@Serializable
data class SiloCatalogSortMetrics(
    val author: String? = null,
    val narrator: String? = null,
    @SerialName("series_name") val seriesName: String? = null,
    @SerialName("progress_ratio") val progressRatio: Float? = null,
)

@Serializable
data class SiloCatalogQueryRequest(
    @SerialName("library_id") val libraryId: String,
    val type: String?,
    val q: String?,
    val sort: String,
    val order: String,
    val limit: Int,
    val cursor: String?,
    val groups: List<SiloCatalogQueryGroup>,
    val source: String = "query",
    @SerialName("skip_total") val skipTotal: Boolean = true,
    val match: String = "all",
)

@Serializable
data class SiloCatalogQueryGroup(val rules: List<SiloCatalogQueryRule>, val match: String = "any")

@Serializable
data class SiloCatalogQueryRule(val field: String, val value: JsonElement, val op: String = "is")

@Serializable
data class SiloCatalogFilterVocabulary(
    val authors: List<String> = emptyList(),
    val narrators: List<String> = emptyList(),
    val series: List<String> = emptyList(),
)

@Serializable
data class SiloAudiobookGroupDto(val name: String)

@Serializable
data class SiloCatalogSearchCapabilities(@SerialName("facet_value_search") val facetValueSearch: Boolean = false)

@Serializable
data class SiloFacetValuesResponse(
    val values: List<SiloFacetValue> = emptyList(),
    @SerialName("values_has_more") val valuesHasMore: Boolean = false,
)

@Serializable
data class SiloFacetValue(val value: String, val count: Long = 0)


@Serializable
data class SiloItemDetailDto(
    @SerialName("content_id") val contentId: String,
    val type: String,
    val title: String,
    val year: Int? = null,
    val overview: String? = null,
    @SerialName("runtime") val runtimeMinutes: Int? = null,
    val genres: List<String>? = null,
    @SerialName("original_language") val originalLanguage: String? = null,
    @SerialName("poster_url") val posterUrl: String? = null,
    @SerialName("series_title") val seriesTitle: String? = null,
    @SerialName("user_data") val userData: SiloProgressStateDto? = null,
    val versions: List<SiloFileVersionDto> = emptyList(),
    @SerialName("playback_variants") val playbackVariants: List<SiloPlaybackVariantDto>? = null,
    val audiobook: SiloAudiobookExtensionDto? = null,
    val ebook: SiloEbookExtensionDto? = null,
)

@Serializable
data class SiloPlaybackVariantDto(
    val parts: List<SiloPlaybackVariantPartDto> = emptyList(),
)

@Serializable
data class SiloPlaybackVariantPartDto(
    @SerialName("part_index") val partIndex: Int = 0,
    @SerialName("default_file_id") val defaultFileId: String? = null,
    val versions: List<SiloFileVersionDto> = emptyList(),
)

@Serializable
data class SiloProgressStateDto(
    @SerialName("position_seconds") val positionSeconds: Double? = null,
    @SerialName("duration_seconds") val durationSeconds: Double? = null,
    val played: Boolean? = null,
)

@Serializable
data class SiloProgressEntryDto(
    @SerialName("media_item_id") val mediaItemId: String,
    @SerialName("updated_at") val updatedAt: String? = null,
)

@Serializable
data class SiloAudiobookExtensionDto(
    val authors: List<SiloPersonDto> = emptyList(),
    val narrators: List<SiloPersonDto> = emptyList(),
    val publisher: String? = null,
    @SerialName("total_duration_seconds") val totalDurationSeconds: Int? = null,
    val series: SiloSeriesGroupDto? = null,
)

@Serializable
data class SiloEbookExtensionDto(
    val authors: List<SiloPersonDto> = emptyList(),
    val publisher: String? = null,
    val series: SiloSeriesGroupDto? = null,
)

@Serializable
data class SiloPersonDto(
    val name: String,
)

@Serializable
data class SiloSeriesGroupDto(
    val name: String? = null,
    val entries: List<SiloSeriesEntryDto> = emptyList(),
)

@Serializable
data class SiloSeriesEntryDto(
    @SerialName("content_id") val contentId: String = "",
    @SerialName("series_index") val seriesIndex: JsonPrimitive? = null,
) {
    val seriesNumber: String?
        get() = seriesIndex?.contentOrNull?.trim()?.takeIf { it.length <= 32 }
            ?.toBigDecimalOrNull()?.takeIf { it.scale() in -16..16 }?.stripTrailingZeros()?.toPlainString()
}

@Serializable
data class SiloFileVersionDto(
    @SerialName("file_id") val fileId: String,
    @SerialName("file_name") val fileName: String? = null,
    @SerialName("file_path") val filePath: String? = null,
    val container: String? = null,
    @SerialName("file_size") val fileSize: Long? = null,
    val duration: Int? = null,
    val bitrate: Int? = null,
    val chapters: List<SiloChapterDto>? = null,
)

@Serializable
data class SiloChapterDto(
    val index: Int,
    val title: String,
    @SerialName("start_seconds") val startSeconds: Double,
    @SerialName("end_seconds") val endSeconds: Double,
)

@Serializable
data class SiloPlaybackCapabilitiesDto(
    val state: String = "",
    val allowed: Boolean? = null,
    @SerialName("installation_id") val installationId: String? = null,
    @SerialName("protocol_versions") val protocolVersions: List<Int> = emptyList(),
    val features: List<String> = emptyList(),
)

@Serializable
data class SiloPlaybackStartRequest(
    @SerialName("installation_id") val installationId: String,
    @SerialName("protocol_version") val protocolVersion: Int = 3,
    @SerialName("client_features") val clientFeatures: List<String> = emptyList(),
    @SerialName("file_id") val fileId: String,
    @SerialName("profile_id") val profileId: String,
    @SerialName("playback_attempt_id") val playbackAttemptId: String,
    @SerialName("quality_preference") val qualityPreference: String = "original",
    @SerialName("subtitle_fidelity_preference") val subtitleFidelityPreference: String = "compatible",
    @SerialName("progress_persistence") val progressPersistence: String = "server",
    @EncodeDefault(EncodeDefault.Mode.NEVER) @SerialName("start_position") val startPosition: Double? = null,
    @SerialName("client_capabilities") val clientCapabilities: SiloAudioCapabilities = SiloAudioCapabilities(),
    @SerialName("client_playback_context") val playbackContext: SiloPlaybackContext = SiloPlaybackContext(),
)

@Serializable
data class SiloAudioCapabilities(
    @SerialName("codecs_video") val videoCodecs: List<String> = emptyList(),
    @SerialName("codecs_video_hardware") val hardwareVideoCodecs: List<String> = emptyList(),
    @SerialName("video_evidence") val videoEvidence: String = "declared",
    @SerialName("audio_evidence") val audioEvidence: String = "declared",
    @SerialName("codecs_audio") val audioCodecs: List<String> = listOf("aac", "mp3"),
    val containers: List<String> = listOf("mp3", "m4a", "m4b", "aac", "mp4"),
    val hdr: Boolean = false,
)

@Serializable
data class SiloPlaybackContext(
    @SerialName("app_version") val appVersion: String = "",
    val output: Map<String, String> = emptyMap(),
    @SerialName("protocol_version") val protocolVersion: Int = 3,
    @SerialName("form_factor") val formFactor: String = "phone",
    val device: SiloPlaybackDevice = SiloPlaybackDevice(),
    val deliveries: Map<String, SiloAudioDelivery> = mapOf("original_http" to SiloAudioDelivery()),
)

@Serializable
data class SiloPlaybackDevice(val platform: String = "android")

@Serializable
data class SiloAudioDelivery(
    @SerialName("video_codecs") val videoCodecs: List<String> = emptyList(),
    val enabled: Boolean = true,
    @SerialName("supported_on_device") val supportedOnDevice: Boolean = true,
    val containers: List<String> = listOf("mp3", "m4a", "m4b", "aac", "mp4"),
    @SerialName("audio_decode_codecs") val audioDecodeCodecs: List<String> = listOf("aac", "mp3"),
    @SerialName("audio_passthrough_codecs") val audioPassthroughCodecs: List<String> = emptyList(),
    val subtitles: SiloSubtitleCapabilities = SiloSubtitleCapabilities(),
    val features: List<String> = emptyList(),
    @SerialName("auth_header_refresh") val authHeaderRefresh: Boolean = false,
    @SerialName("validated_claims") val validatedClaims: List<String> = emptyList(),
    val transformations: List<String> = emptyList(),
)

@Serializable
data class SiloSubtitleCapabilities(
    @SerialName("embedded_text") val embeddedText: Boolean = false,
    @SerialName("sidecar_text") val sidecarText: Boolean = false,
    @SerialName("ass_styling") val assStyling: Boolean = false,
    @SerialName("embedded_bitmap") val embeddedBitmap: Boolean = false,
    @SerialName("sidecar_bitmap") val sidecarBitmap: Boolean = false,
    @SerialName("font_attachments") val fontAttachments: Boolean = false,
)

@Serializable
data class SiloPlaybackStartResponse(
    @SerialName("protocol_version") val protocolVersion: Int,
    val outcome: String,
    @SerialName("session_id") val sessionId: String? = null,
    @SerialName("playback_plan") val playbackPlan: SiloPlaybackPlan? = null,
    val terminal: SiloPlaybackTerminal? = null,
)

@Serializable
data class SiloPlaybackPlan(
    @SerialName("protocol_version") val protocolVersion: Int,
    val delivery: String,
    val stream: SiloPlaybackStream,
    val timeline: SiloPlaybackTimeline,
    val source: SiloPlaybackSource,
    @SerialName("plan_id") val planId: String? = null,
    @SerialName("plan_attempt_key") val attemptKey: String? = null,
    @SerialName("selected_tracks") val selectedTracks: JsonElement? = null,
)

@Serializable
data class SiloPlaybackStream(val url: String, val protocol: String)

@Serializable
data class SiloPlaybackTimeline(
    @SerialName("source_start_seconds") val sourceStartSeconds: Double,
    @SerialName("player_start_seconds") val playerStartSeconds: Double,
    @SerialName("timeline_offset_seconds") val timelineOffsetSeconds: Double,
)

@Serializable
data class SiloPlaybackSource(@SerialName("duration_seconds") val durationSeconds: Double? = null)

@Serializable
data class SiloPlaybackTerminal(val reason: String)

@Serializable
data class SiloReplanRequest(
    @SerialName("installation_id") val installationId: String,
    @SerialName("playback_attempt_id") val playbackAttemptId: String,
    @SerialName("replan_request_id") val requestId: String,
    @SerialName("failed_plan_id") val planId: String,
    @SerialName("plan_attempt_id") val planAttemptId: String,
    @SerialName("plan_attempt_key") val attemptKey: String,
    @SerialName("attempted_plan_keys") val attemptedKeys: List<String>,
    @SerialName("attempt_count") val attemptCount: Int,
    @SerialName("position_seconds") val position: Double,
    @SerialName("selected_tracks") val tracks: JsonElement,
    val failure: Map<String, String>,
    @SerialName("protocol_version") val protocolVersion: Int = 3,
    @SerialName("client_features") val clientFeatures: List<String> = emptyList(),
    val operation: String = "failure_recovery",
    @SerialName("quality_preference") val qualityPreference: String = "original",
    @SerialName("client_capabilities") val capabilities: SiloAudioCapabilities = SiloAudioCapabilities(),
    @SerialName("client_playback_context") val context: SiloPlaybackContext = SiloPlaybackContext(),
)

@Serializable
data class SiloPlaybackProgressRequest(
    @SerialName("installation_id") val installationId: String,
    val sequence: Long,
    val position: Double,
    @SerialName("is_paused") val isPaused: Boolean,
)

@Serializable
data class SiloPlaybackStopRequest(
    @SerialName("installation_id") val installationId: String,
    @SerialName("stop_id") val stopId: String,
)

@Serializable
data class SiloPlaybackAcceptedDto(
    val sequence: Long,
    val position: Double,
    @SerialName("is_paused") val isPaused: Boolean = false,
)

@Serializable
data class SiloPlaybackMutationDto(
    val outcome: String,
    val accepted: SiloPlaybackAcceptedDto? = null,
)

@Serializable
data class SiloProgressSyncRequest(
    val items: List<SiloProgressSyncItem>,
)

@Serializable
data class SiloProgressSyncItem(
    @SerialName("media_item_id") val mediaItemId: String,
    @SerialName("position_ms") val positionMs: Long,
    @SerialName("duration_ms") val durationMs: Long,
    @EncodeDefault(EncodeDefault.Mode.NEVER) @SerialName("updated_at") val updatedAt: String? = null,
)

@Serializable
data class SiloProgressSyncResponse(
    val items: List<SiloProgressSyncResult> = emptyList(),
)

@Serializable
data class SiloProgressSyncResult(
    @SerialName("media_item_id") val mediaItemId: String,
    val status: String = "",
    val failure: SiloProblem? = null,
)

@Serializable
data class SiloEbookProgressRequest(
    @SerialName("file_id") val fileId: String,
    val location: String,
    val progress: Double,
    @SerialName("updated_at") val updatedAt: String,
)

@Serializable
data class SiloEbookProgressEnvelope(
    val progress: SiloEbookProgressDto? = null,
)

@Serializable
data class SiloEbookProgressDto(
    @SerialName("file_id") val fileId: String,
    val location: String,
    val progress: Double,
    @SerialName("updated_at") val updatedAt: String,
)

@Serializable
data class SiloReaderAnnotationRecord(
    val id: String,
    @SerialName("content_id") val contentId: String,
    val kind: String,
    @SerialName("cfi_range") val cfiRange: String? = null,
    val location: String? = null,
    @SerialName("selected_text") val selectedText: String = "",
    val note: String = "",
    val style: String = "",
    val color: String = "",
    val metadata: Map<String, JsonElement> = emptyMap(),
    @SerialName("created_at") val createdAt: String? = null,
    @SerialName("updated_at") val updatedAt: String? = null,
    val etag: String,
)

@Serializable
data class SiloReaderAnnotationCreateRequest(
    val id: String,
    val kind: String,
    @EncodeDefault(EncodeDefault.Mode.NEVER) @SerialName("cfi_range") val cfiRange: String? = null,
    val location: String,
    @SerialName("selected_text") val selectedText: String,
    val note: String,
    val style: String,
    val color: String,
    val metadata: Map<String, String>,
)

@Serializable
data class SiloReaderAnnotationPatchRequest(
    val kind: String,
    @SerialName("cfi_range") val cfiRange: String?,
    val location: String,
    @SerialName("selected_text") val selectedText: String,
    val note: String,
    val style: String,
    val color: String,
    val metadata: Map<String, String>,
)

@Serializable
data class SiloHistoryCardDto(
    @SerialName("content_id") val contentId: String,
    val type: String = "",
    val title: String = "",
    @SerialName("series_title") val seriesTitle: String? = null,
    @SerialName("runtime") val runtimeMinutes: Int = 0,
    val watch: SiloHistoryWatchDto? = null,
)

@Serializable
data class SiloHistoryWatchDto(
    @SerialName("duration_seconds") val durationSeconds: Double = 0.0,
)

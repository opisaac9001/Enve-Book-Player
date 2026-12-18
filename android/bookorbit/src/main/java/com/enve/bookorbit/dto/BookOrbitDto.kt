package com.enve.bookorbit.dto

import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.KSerializer
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.JsonDecoder
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive

object BookOrbitSeriesIndexSerializer : KSerializer<String?> {
    override val descriptor: SerialDescriptor =
        PrimitiveSerialDescriptor("BookOrbitSeriesIndex", PrimitiveKind.STRING)

    override fun deserialize(decoder: Decoder): String? {
        val json = decoder as? JsonDecoder ?: return decoder.decodeString()
        val value = json.decodeJsonElement()
        if (value is JsonNull) return null
        val primitive = value.jsonPrimitive
        return if (primitive.isString) primitive.content else primitive.content.toDoubleOrNull()?.let { number ->
            if (number % 1.0 == 0.0) number.toLong().toString() else number.toString()
        } ?: primitive.content
    }

    @OptIn(ExperimentalSerializationApi::class)
    override fun serialize(encoder: Encoder, value: String?) {
        if (value == null) encoder.encodeNull() else encoder.encodeString(value)
    }
}

@Serializable
data class BookOrbitLoginRequest(
    val username: String,
    val password: String,
)

@Serializable
data class BookOrbitLoginResponse(
    val accessToken: String,
)

@Serializable
data class BookOrbitOidcProviderDto(
    val slug: String,
    val displayName: String? = null,
    val enabled: Boolean = false,
    val clientId: String,
    val scopes: String,
)

@Serializable
data class BookOrbitOidcStateDto(
    val state: String,
    val authorizationEndpoint: String,
)

@Serializable
data class BookOrbitOidcCallbackRequest(
    val code: String,
    val codeVerifier: String,
    val redirectUri: String,
    val nonce: String,
    val state: String,
)

@Serializable
data class BookOrbitOidcTokenDto(
    val mode: String? = null,
    val accessToken: String,
    val user: BookOrbitUserDto,
)

@Serializable
data class BookOrbitUserDto(
    val id: Int,
    val username: String,
    val isSuperuser: Boolean = false,
    val permissions: List<String> = emptyList(),
)

@Serializable
data class BookOrbitCollectionDto(
    val id: Int,
    val name: String,
    val icon: String? = null,
    val description: String? = null,
    val syncToKobo: Boolean = false,
    val displayOrder: Int = 0,
    val bookCount: Int = 0,
    val memberCount: Int? = null,
    val isOwner: Boolean = false,
)

@Serializable
data class BookOrbitCollectionRequest(
    val name: String,
    val icon: String,
    val description: String? = null,
    val syncToKobo: Boolean = false,
)

@Serializable
data class BookOrbitCollectionBooksRequest(val bookIds: List<Int>)

@Serializable
data class BookOrbitCollectionOrderItem(val id: Int, val displayOrder: Int)

@Serializable
data class BookOrbitCollectionOrderRequest(val order: List<BookOrbitCollectionOrderItem>)

@Serializable
data class BookOrbitLibraryDto(
    val id: Int,
    val name: String,
    val folders: List<BookOrbitLibraryFolderDto> = emptyList(),
    val allowedFormats: List<String> = emptyList(),
)

@Serializable
data class BookOrbitPaginationRequest(
    val page: Int,
    val size: Int,
)

@Serializable
data class BookOrbitBooksPageRequest(
    val pagination: BookOrbitPaginationRequest,
    val sort: List<BookOrbitSort> = emptyList(),
)

@Serializable
data class BookOrbitSort(val field: String, val dir: String)

@Serializable
data class BookOrbitBooksPageDto(
    val items: List<BookOrbitBookCardDto> = emptyList(),
    val total: Int = 0,
    val page: Int = 0,
    val size: Int = 0,
)

@Serializable
data class BookOrbitFileDto(
    val id: Int,
    val format: String? = null,
    val role: String? = null,
    val durationSeconds: Double? = null,
    val filename: String? = null,
    val mediaOverlay: BookOrbitMediaOverlayDto? = null,
) {
    val isAudio: Boolean get() = format?.lowercase() in setOf("m4b", "mp3", "m4a", "opus", "ogg", "flac")
    val isReadable: Boolean get() = format?.lowercase() in setOf("epub", "kepub", "pdf", "cbz", "cbr", "cb7", "mobi", "azw3", "azw", "fb2", "djvu")
    val isContent: Boolean get() = role in setOf("primary", "content") && (isAudio || isReadable)
}

@Serializable
data class BookOrbitMediaOverlayDto(val available: Boolean = false, val durationSeconds: Double? = null)

@Serializable
data class BookOrbitBookCardDto(
    val id: Int,
    val title: String? = null,
    val subtitle: String? = null,
    val authors: List<String> = emptyList(),
    val narrators: List<String> = emptyList(),
    val seriesName: String? = null,
    @Serializable(with = BookOrbitSeriesIndexSerializer::class)
    val seriesIndex: String? = null,
    val publishedYear: Int? = null,
    val language: String? = null,
    val genres: List<String> = emptyList(),
    val tags: List<String> = emptyList(),
    val rating: Float? = null,
    val publisher: String? = null,
    val isbn13: String? = null,
    val pageCount: Int? = null,
    val hasCover: Boolean? = null,
    val addedAt: String? = null,
    val readStatus: BookOrbitReadStatusDto? = null,
    val files: List<BookOrbitFileDto> = emptyList(),
)

@Serializable
data class BookOrbitAuthorDto(
    val name: String,
)

@Serializable
data class BookOrbitNarratorDto(
    val name: String,
)

@Serializable
data class BookOrbitChapterDto(
    val title: String,
    val startMs: Double,
)

@Serializable
data class BookOrbitAudioMetadataDto(
    val narrators: List<BookOrbitNarratorDto> = emptyList(),
    val durationSeconds: Double? = null,
    val chapters: List<BookOrbitChapterDto> = emptyList(),
)

@Serializable
data class BookOrbitReadStatusDto(
    val status: String? = null,
)

@Serializable
data class BookOrbitBookDetailDto(
    val id: Int,
    val libraryId: Int? = null,
    val libraryName: String? = null,
    val title: String? = null,
    val subtitle: String? = null,
    val description: String? = null,
    val isbn13: String? = null,
    val publisher: String? = null,
    val publishedYear: Int? = null,
    val pageCount: Int? = null,
    val language: String? = null,
    val seriesName: String? = null,
    @Serializable(with = BookOrbitSeriesIndexSerializer::class)
    val seriesIndex: String? = null,
    val authors: List<BookOrbitAuthorDto> = emptyList(),
    val genres: List<String> = emptyList(),
    val tags: List<String> = emptyList(),
    val rating: Float? = null,
    val addedAt: String? = null,
    val hasCover: Boolean? = null,
    val coverSource: String? = null,
    val files: List<BookOrbitFileDto> = emptyList(),
    val audioMetadata: BookOrbitAudioMetadataDto? = null,
    val readStatus: BookOrbitReadStatusDto? = null,
)

@Serializable
data class BookOrbitRatingRequest(
    val rating: Int,
)

@Serializable
data class EnveHearthDto(
    val currentlyReading: BookOrbitCurrentlyReadingWidgetDto? = null,
)

@Serializable
data class EnveAudioPositionDto(
    val globalPositionMs: Long? = null,
    val percentage: Double? = null,
    val updatedAt: String? = null,
    val currentFileId: Int? = null,
)

@Serializable
data class BookOrbitCurrentlyReadingWidgetDto(
    val books: List<BookOrbitCurrentlyReadingBookDto> = emptyList(),
    val resets: JsonElement? = null,
)

@Serializable
data class BookOrbitCurrentlyReadingBookDto(
    val bookId: Int,
    val progress: Double? = null,
    val fileFormat: String? = null,
    val fileId: Int? = null,
    val positions: List<BookOrbitFileProgressDto> = emptyList(),
    val audioPosition: EnveAudioPositionDto? = null,
    val audioFile: BookOrbitFileDto? = null,
)

@Serializable
data class BookOrbitFileProgressDto(
    val cfi: String? = null,
    val percentage: Double? = null,
    val positionSeconds: Double? = null,
    val updatedAt: String? = null,
    val textUpdatedAt: String? = null,
    val narrationUpdatedAt: String? = null,
    val mediaOverlayFragment: String? = null,
    val mediaOverlaySectionIndex: Int? = null,
    val fileId: Int? = null,
    val narrationPercentage: Double? = null,
    val pageNumber: Int? = null,
    val locator: JsonObject? = null,
) {
    val textPositionUpdatedAt: String? get() = textUpdatedAt ?: updatedAt.takeIf { narrationUpdatedAt == null }
}

@Serializable
data class BookOrbitAudiobookManifestDto(
    val revision: String,
    val assets: List<BookOrbitAudiobookAssetDto> = emptyList(),
    val chapters: List<BookOrbitChapterDto> = emptyList(),
    val totalDurationMs: Long = 0,
)

@Serializable
data class BookOrbitAudiobookAssetDto(
    val assetId: String,
    val sequence: Int,
    val format: String,
    val durationMs: Long? = null,
    val sizeBytes: Long? = null,
    val etag: String? = null,
    val fileId: Int? = null,
)

@Serializable
data class BookOrbitAudiobookPlaybackStateDto(
    val assetId: String,
    val positionMs: Long = 0,
    val percentage: Double? = null,
    val revision: Int = 0,
    val manifestRevision: String = "",
    val capturedAt: String? = null,
    val completed: Boolean = false,
)

@Serializable
data class BookOrbitAudiobookPlaybackStateRequest(
    val assetId: String,
    val positionMs: Long,
    val capturedAt: String,
    val operationId: String,
    val baseRevision: Int,
    val manifestRevision: String,
)

@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class BookOrbitEbookProgressRequest(
    val percentage: Double,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val cfi: String? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val source: String? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val positionSeconds: Double? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val mediaOverlayFragment: String? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val mediaOverlaySectionIndex: Int? = null,
)

@Serializable
data class BookOrbitStatusRequest(
    val status: String,
)

@Serializable
data class BookOrbitAnnotationDto(
    val id: Int,
    val bookId: Int? = null,
    val cfi: String? = null,
    val pageno: Int? = null,
    val text: String = "",
    val color: String = "",
    val style: String = "",
    val note: String? = null,
    val chapterTitle: String? = null,
    val createdAt: String? = null,
    val updatedAt: String? = null,
    val locator: JsonObject? = null,
)

@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class BookOrbitCreateAnnotationRequest(
    @EncodeDefault(EncodeDefault.Mode.NEVER) val cfi: String? = null,
    val text: String,
    val color: String,
    val style: String,
    val note: String? = null,
    val chapterTitle: String? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val bookFileId: Int? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val locator: JsonObject? = null,
)

@Serializable
data class BookOrbitUpdateAnnotationRequest(
    val note: String? = null,
    val color: String,
    val style: String,
)

@Serializable
data class BookOrbitBookmarkDto(
    val id: Int,
    val bookId: Int? = null,
    val cfi: String? = null,
    val title: String = "",
    val positionSeconds: Double? = null,
    val createdAt: String? = null,
    val updatedAt: String? = null,
    val note: String? = null,
    val locator: JsonObject? = null,
)

@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class BookOrbitBookmarkRequest(
    @EncodeDefault(EncodeDefault.Mode.NEVER) val cfi: String? = null,
    val title: String,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val positionSeconds: Double? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val bookFileId: Int? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val locator: JsonObject? = null,
)

@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class BookOrbitReadingSessionRequest(
    val sessionId: String,
    val startedAt: String,
    val endedAt: String,
    val durationSeconds: Int,
    val progressDelta: Double? = null,
    val endProgress: Double? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val source: String? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val sessionType: String? = null,
)

@Serializable
data class BookOrbitReadingSessionDto(
    val id: Int,
    val startedAt: String,
    val endedAt: String,
    val durationSeconds: Int,
    val progressDelta: Double? = null,
    val endProgress: Double? = null,
    val format: String? = null,
    val source: String? = null,
)

@Serializable
data class BookOrbitReadingSessionsPageDto(
    val items: List<BookOrbitReadingSessionDto> = emptyList(),
    val total: Int = 0,
    val page: Int = 1,
    val pageSize: Int = 100,
)

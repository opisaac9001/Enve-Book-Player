package com.enve.envelibrary.dto

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.JsonDecoder
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.jsonPrimitive

object EnveSeriesIndexSerializer : KSerializer<String?> {
    override val descriptor: SerialDescriptor =
        PrimitiveSerialDescriptor("EnveSeriesIndex", PrimitiveKind.STRING)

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
data class EnveUserDto(
    val id: Int,
    val username: String,
    val settings: EnveGoalSettingsDto = EnveGoalSettingsDto(emptyMap()),
)

@Serializable
data class EnveGoalSettingsDto(val yearlyReadingGoals: Map<String, Int>)

@Serializable
data class EnveReadingGoalDto(val year: Int, val goalBooks: Int?, val completedBooks: Int)

@Serializable
data class EnveReadingGoalUpdate(
    val accountId: Int,
    val expectedYearlyGoals: Map<String, Int>,
    val settings: EnveGoalSettingsDto,
)

@Serializable
data class EnveLibraryDto(
    val id: Int,
    val name: String,
)

@Serializable
data class EnvePaginationRequest(
    val page: Int,
    val size: Int,
)

@Serializable
data class EnveSort(val field: String, val dir: String)

@Serializable
data class EnveBooksPageRequest(
    val pagination: EnvePaginationRequest,
    val sort: List<EnveSort> = emptyList(),
)

@Serializable
data class EnveBooksPageDto(
    val items: List<EnveBookCardDto> = emptyList(),
    val total: Int = 0,
    val page: Int = 0,
    val size: Int = 0,
)

@Serializable
data class EnveMediaOverlayDto(val available: Boolean = false, val durationSeconds: Double? = null)

@Serializable
data class EnveBookFileDto(
    val id: Int,
    val format: String? = null,
    val role: String? = null,
    val durationSeconds: Double? = null,
    val filename: String? = null,
    val mediaOverlay: EnveMediaOverlayDto? = null,
) {
    val isAudio: Boolean get() = format?.lowercase() in setOf("m4b", "mp3", "m4a", "opus", "ogg", "flac")
    val isReadable: Boolean get() = format?.lowercase() in setOf("epub", "kepub", "pdf", "cbz", "cbr", "cb7", "mobi", "azw3", "azw", "fb2", "djvu")
    val isContent: Boolean get() = role in setOf("primary", "content") && (isAudio || isReadable)
}

@Serializable
data class EnveReadStatusDto(
    val status: String? = null,
)

@Serializable
data class EnveBookCardDto(
    val id: Int,
    val title: String? = null,
    val subtitle: String? = null,
    val authors: List<String> = emptyList(),
    val narrators: List<String> = emptyList(),
    val seriesName: String? = null,
    @Serializable(with = EnveSeriesIndexSerializer::class)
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
    val readStatus: EnveReadStatusDto? = null,
    val files: List<EnveBookFileDto> = emptyList(),
)

@Serializable
data class EnveAuthorDto(
    val name: String,
)

@Serializable
data class EnveNarratorDto(
    val name: String,
)

@Serializable
data class EnveChapterDto(
    val title: String,
    val startMs: Double,
)

@Serializable
data class EnveAudioMetadataDto(
    val narrators: List<EnveNarratorDto> = emptyList(),
    val durationSeconds: Double? = null,
    val chapters: List<EnveChapterDto> = emptyList(),
)

@Serializable
data class EnveBookDetailDto(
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
    @Serializable(with = EnveSeriesIndexSerializer::class)
    val seriesIndex: String? = null,
    val authors: List<EnveAuthorDto> = emptyList(),
    val genres: List<String> = emptyList(),
    val tags: List<String> = emptyList(),
    val rating: Float? = null,
    val addedAt: String? = null,
    val hasCover: Boolean? = null,
    val coverSource: String? = null,
    val files: List<EnveBookFileDto> = emptyList(),
    val audioMetadata: EnveAudioMetadataDto? = null,
    val readStatus: EnveReadStatusDto? = null,
)

@Serializable
data class EnveRatingRequest(
    val rating: Int,
)

@Serializable
data class EnveStatusRequest(
    val status: String,
)

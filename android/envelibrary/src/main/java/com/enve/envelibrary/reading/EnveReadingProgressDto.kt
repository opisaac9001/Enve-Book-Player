package com.enve.envelibrary.reading

import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject

@Serializable
internal data class EnveReadingProgressList(val items: List<EnveReadingProgress>)

@Serializable
internal data class EnveReadingProgress(
    val fileId: Int,
    val percentage: Double,
    val updatedAt: String? = null,
    val text: EnveReadingText,
    val narration: EnveReadingNarration,
    val resetAt: String? = null,
)

@OptIn(ExperimentalSerializationApi::class)
@Serializable
internal data class EnveReadingText(
    @EncodeDefault(EncodeDefault.Mode.NEVER) val page: Int? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val updatedAt: String? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val locator: JsonObject? = null,
)

@OptIn(ExperimentalSerializationApi::class)
@Serializable
internal data class EnveReadingNarration(
    @EncodeDefault(EncodeDefault.Mode.NEVER) val seconds: Double? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val fragment: String? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val sectionIndex: Int? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val percentage: Double? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val updatedAt: String? = null,
)

@Serializable
internal data class EnveReadingProgressRequest(val writes: List<EnveReadingProgressWrite>)

@OptIn(ExperimentalSerializationApi::class)
@Serializable
internal data class EnveReadingProgressWrite(
    val fileId: Int,
    val kind: String,
    val percentage: Double,
    val editedAt: String,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val text: EnveReadingText? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val narration: EnveReadingNarration? = null,
)

@Serializable
internal data class EnveReadingProgressResponse(val results: List<EnveReadingProgressResult>)

@Serializable
internal data class EnveReadingProgressResult(
    val fileId: Int,
    val status: String,
    val progress: EnveReadingProgress,
)

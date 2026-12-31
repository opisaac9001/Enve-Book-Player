package com.enve.envelibrary.dto

import kotlinx.serialization.Serializable

@Serializable
data class EnveFeaturesDto(val features: List<String> = emptyList())

@Serializable
data class EnveRoomDestinationsDto(
    val canSend: Boolean = false,
    val items: List<EnveRoomDestinationDto> = emptyList(),
    val limits: EnveRoomLimitsDto = EnveRoomLimitsDto(),
)

@Serializable
data class EnveRoomDestinationDto(
    val id: Int,
    val label: String = "",
    val kind: String = "",
    val active: Int = 0,
)

@Serializable
data class EnveRoomLimitsDto(
    val items: Int = 0,
    val formats: List<String> = emptyList(),
)

@Serializable
data class EnveRoomSendRequest(val deviceId: Int, val items: List<EnveRoomSendItem>)

@Serializable
data class EnveRoomSendItem(val key: String, val bookId: Int, val fileId: Int)

@Serializable
data class EnveRoomReceiptsDto(val items: List<EnveRoomReceiptDto> = emptyList())

@Serializable
data class EnveRoomReceiptDto(
    val key: String = "",
    val status: String = "",
    val reason: String? = null,
)

@Serializable
data class EnveRoomRequestsDto(
    val items: List<EnveRoomRequestDto> = emptyList(),
    val next: Int? = null,
)

@Serializable
data class EnveRoomRequestDto(
    val id: Int,
    val device: String? = null,
    val bookId: Int = 0,
    val title: String? = null,
    val filename: String? = null,
    val state: String = "",
    val reason: String? = null,
    val available: Boolean = false,
    val format: String = "",
)

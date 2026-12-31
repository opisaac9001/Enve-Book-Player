package com.enve.envelibrary.dto

import kotlinx.serialization.Serializable

@Serializable
data class EnveCompanionsDto(val items: List<EnveCompanionDto> = emptyList())

@Serializable
data class EnveCompanionDto(
    val bookId: Int,
    val fileId: Int,
    val title: String,
    val version: String,
)

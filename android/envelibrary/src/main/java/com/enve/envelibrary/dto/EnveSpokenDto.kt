package com.enve.envelibrary.dto

import kotlinx.serialization.Serializable

@Serializable
data class EnveSpokenItemDto(
    val id: Long,
    val book: Int,
    val title: String,
    val media: String,
    val version: String,
    val text: String,
    val startMs: Long,
    val endMs: Long,
)

@Serializable
data class EnveSpokenPageDto(
    val items: List<EnveSpokenItemDto> = emptyList(),
    val next: Long? = null,
)

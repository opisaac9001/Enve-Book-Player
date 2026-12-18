package com.enve.bookorbit.dto

import kotlinx.serialization.Serializable

@Serializable
data class EnveAudioBookmark(
    val id: String,
    val bookId: Int,
    val positionMs: Long,
    val title: String,
    val note: String? = null,
    val chapterId: String? = null,
    val createdAt: String,
    val updatedAt: String,
)

@Serializable
data class EnveAudioBookmarkRequest(
    val clientId: String,
    val positionMs: Long,
    val title: String,
    val note: String?,
)

@Serializable
data class EnveBookmarkEdit(val title: String, val note: String?)

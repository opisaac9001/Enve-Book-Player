package com.enve.engine.playback

import com.enve.core.data.model.Book

data class NarrationMatch(
    val id: Long,
    val title: String,
    val text: String,
    val startMs: Long,
    val endMs: Long,
)

data class NarrationPage(
    val matches: List<NarrationMatch>,
    val next: Long?,
    val version: String?,
)

interface FindNarrationFacade {
    fun searchesLibrary(book: Book): Boolean
    suspend fun search(book: Book, phrase: String, untilMs: Long?, after: Long?): Result<NarrationPage>
}

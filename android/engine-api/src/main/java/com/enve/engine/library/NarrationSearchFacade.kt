package com.enve.engine.library

import com.enve.core.data.model.Book
import kotlinx.coroutines.flow.Flow

data class NarrationSearchServer(val connectionId: String, val label: String)

data class NarrationSearchHit(
    val connectionId: String,
    val id: Long,
    val bookId: String,
    val title: String,
    val media: String,
    val version: String,
    val text: String,
    val startMs: Long,
    val endMs: Long,
) {
    val bookKey: String get() = "$connectionId:$bookId"
}

enum class NarrationSearchFailure { DENIED, UNSUPPORTED, INVALID, UNAVAILABLE }

data class NarrationSearchPage(
    val hits: List<NarrationSearchHit> = emptyList(),
    val next: Long? = null,
    val failure: NarrationSearchFailure? = null,
)

interface NarrationSearchFacade {
    val servers: Flow<List<NarrationSearchServer>>
    suspend fun search(connectionId: String, query: String, after: Long?): NarrationSearchPage
    suspend fun isCurrent(hit: NarrationSearchHit): Boolean
    suspend fun book(hit: NarrationSearchHit): Book?
}

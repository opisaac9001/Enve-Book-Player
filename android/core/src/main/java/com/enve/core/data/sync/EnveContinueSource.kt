package com.enve.core.data.sync

import com.enve.core.data.model.Book

data class EnveContinueFeed(
    val books: List<Book>,
    val updates: List<EnveProgressUpdate>,
)

data class EnveProgressUpdate(val bookId: String, val snapshot: SyncSnapshot)

interface EnveContinueSource {
    suspend fun current(): Result<EnveContinueFeed>
    suspend fun detail(id: String, libraryId: String?): Result<Book>
}

package com.enve.engine.library

import com.enve.core.data.model.Book
import kotlinx.coroutines.flow.Flow

data class CopyDestination(val connectionId: String?, val title: String)

class BookCopyFailure(message: String) : Exception(message)

interface StorytellerBookCopy {
    fun destinations(book: Book): Flow<List<CopyDestination>>
    suspend fun copy(book: Book, destination: CopyDestination, includePlaces: Boolean): String
}

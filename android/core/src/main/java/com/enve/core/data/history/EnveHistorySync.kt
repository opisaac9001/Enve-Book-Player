package com.enve.core.data.history

import com.enve.core.data.model.Book
import com.enve.core.data.model.HistorySession

interface EnveHistorySync {
    suspend fun submit(book: Book, session: HistorySession): Boolean
    suspend fun retry(connectionId: String, booksByKey: Map<String, Book>): Int
    suspend fun pull(connectionId: String, book: Book): Int
}

package com.enve.engine.companions

import com.enve.core.data.model.Book

data class CompanionPdf(
    val bookId: Int,
    val fileId: Int,
    val title: String,
    val version: String,
)

data class CompanionDocument(val companion: CompanionPdf, val path: String)

enum class CompanionFailure { DENIED, MISSING, TOO_LARGE, NOT_PDF, FAILED }

class CompanionException(val failure: CompanionFailure) : Exception(failure.name)

interface CompanionFacade {
    suspend fun companions(book: Book): List<CompanionPdf>
    suspend fun open(book: Book, companion: CompanionPdf): CompanionDocument
    suspend fun close(document: CompanionDocument)
}

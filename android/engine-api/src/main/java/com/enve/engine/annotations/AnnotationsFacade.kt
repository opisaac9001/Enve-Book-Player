package com.enve.engine.annotations

import com.enve.core.data.model.AnnotationStyle
import com.enve.core.data.model.Book
import com.enve.core.data.model.ReaderAnnotation
import com.enve.core.data.model.VocabEntry
import kotlinx.coroutines.flow.Flow

interface AnnotationsFacade {
    val knownTags: Flow<List<String>>
    val savedWords: Flow<List<VocabEntry>>

    fun annotationsForBook(book: Book): Flow<List<ReaderAnnotation>>
    fun tagsFor(annotation: ReaderAnnotation): List<String>

    suspend fun refresh(book: Book)
    suspend fun update(
        book: Book,
        annotation: ReaderAnnotation,
        style: AnnotationStyle? = null,
        colorHex: String? = null,
        note: String? = null,
        tags: List<String>? = null,
    ): ReaderAnnotation

    suspend fun delete(book: Book, annotation: ReaderAnnotation)
}

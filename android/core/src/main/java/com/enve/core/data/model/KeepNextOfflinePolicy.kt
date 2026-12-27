package com.enve.core.data.model

object KeepNextOfflinePolicy {
    fun seriesCandidates(current: Book, books: List<Book>): List<Book> =
        SeriesAutoAdvancePolicy.candidates(current, books, allowUnnumbered = true)

    fun downloadsNeeded(
        candidates: List<Book>,
        targetCount: Int,
        isKeptOffline: (Book) -> Boolean,
    ): List<Book> = window(candidates, targetCount).filterNot(isKeptOffline)

    fun ebookCompanionsNeeded(
        candidates: List<Book>,
        targetCount: Int,
        linkedEbooks: Map<String, Book> = emptyMap(),
        isKeptOffline: (Book) -> Boolean,
    ): List<Book> = window(candidates, targetCount)
        .mapNotNull { audio ->
            linkedEbooks[audio.uniqueKey]?.takeIf { it.mediaType == AppMediaType.EBOOK }
                ?: audio.takeIf { it.hasEbook && !it.readAlongAvailable }
                    ?.copy(mediaType = AppMediaType.EBOOK, primaryFileType = null)
        }
        .filterNot { it.source == BookSource.LOCAL }
        .distinctBy { it.uniqueKey }
        .filterNot(isKeptOffline)

    private fun window(candidates: List<Book>, targetCount: Int): List<Book> =
        candidates.take(targetCount.coerceAtLeast(1))
}

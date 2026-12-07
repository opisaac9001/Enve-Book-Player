package com.enve.engine.library

import com.enve.core.data.model.Book

data class KavitaShelfPage<T>(
    val items: List<T> = emptyList(),
    val nextPage: Int? = null,
)

data class KavitaWantToReadSeries(
    val connectionId: String,
    val seriesId: Int,
    val name: String,
    val coverUrl: String?,
    val books: List<Book>,
)

data class KavitaReadingList(
    val connectionId: String,
    val id: Int,
    val title: String,
    val itemCount: Int,
    val summary: String? = null,
)

data class KavitaReadingListEntry(
    val id: Int,
    val title: String,
    val book: Book?,
)

class KavitaShelfUnsupportedException : Exception("This Kavita server does not provide this shelf.")

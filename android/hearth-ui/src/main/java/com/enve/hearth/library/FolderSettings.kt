package com.enve.hearth.library

import com.enve.core.data.model.Book
import com.enve.engine.library.LibraryFacade
import com.enve.engine.library.LibraryOfflineReadiness
import com.enve.engine.prefs.PreferencesFacade
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

internal data class FolderOptions(
    val status: StatusFilter = StatusFilter.ALL,
    val sort: List<SortDescriptor> = emptyList(),
) {
    val activeCount: Int get() = sort.size + if (status == StatusFilter.ALL) 0 else 1

    fun encode(): String = status.name + "|" + encodeSortStack(sort)

    companion object {
        fun decode(raw: String): FolderOptions {
            val status = StatusFilter.entries.firstOrNull { it.name == raw.substringBefore('|') } ?: return FolderOptions()
            return FolderOptions(status, decodeSortStack(raw.substringAfter('|', "[]")))
        }
    }
}

internal class FolderSettings(private val prefs: PreferencesFacade, private val scope: CoroutineScope) {
    val values = prefs.folderSettings.map { saved ->
        BookFilterKind.entries.associateWith { kind -> FolderOptions.decode(saved[kind.name].orEmpty()) }
    }.stateIn(scope, SharingStarted.WhileSubscribed(5000), emptyMap())

    fun save(kind: BookFilterKind, options: FolderOptions) {
        scope.launch { prefs.setFolderSettings(kind.name, options.encode()) }
    }
}

internal suspend fun LibraryFacade.folderBooks(
    source: List<Book>,
    options: FolderOptions,
    readiness: Map<String, LibraryOfflineReadiness>,
    readingEnabled: Boolean,
): List<Book> {
    val books = source.filter { matchesStatus(it, options.status, readiness, readingEnabled) }
    if (options.sort.isEmpty()) return books
    val dates = if (options.sort.any { it.field == LibrarySort.DOWNLOAD }) downloadDates(books) else emptyMap()
    return books.sortedWith(comparatorFor(options.sort, dates))
}

package com.enve.hearth.library

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.enve.core.data.model.Book
import com.enve.core.data.provider.RemoteCatalogRequest
import com.enve.engine.library.LibraryDownloadState
import com.enve.engine.library.LibraryDownloadStatus
import com.enve.engine.library.RemoteLibraryPage
import com.enve.engine.library.RemoteLibraryRequest
import com.enve.hearth.design.Hearth
import com.enve.hearth.design.HearthText

internal const val SERIES_DOWNLOAD_PAGE_LIMIT = 200

data class SeriesDownloadScope(
    val title: String,
    val books: List<Book>,
    val partial: Boolean = false,
    val remote: RemoteLibraryRequest? = null,
) {
    val identity: Pair<String, RemoteLibraryRequest?> get() = title to remote
}

data class SeriesDownloadSummary(
    val total: Int = 0,
    val downloaded: Int = 0,
    val active: Int = 0,
    val failed: Int = 0,
    val partial: Boolean = false,
    val gathering: Boolean = false,
) {
    val remaining: Int get() = total - downloaded - active

    val actionEnabled: Boolean get() = !gathering && (remaining > 0 || partial)

    val actionLabel: String
        get() = when {
            gathering -> "Loading…"
            remaining > 0 && remaining == failed -> "Try again"
            remaining > 0 || partial -> "Download series"
            active > 0 -> "Downloading $active"
            else -> "Downloaded"
        }

    val caption: String
        get() = listOfNotNull(
            "$downloaded of $total${if (partial) "+" else ""} downloaded",
            "$active downloading".takeIf { active > 0 },
            "$failed failed".takeIf { failed > 0 },
        ).joinToString(" · ")
}

internal data class RemoteSeriesResult(val books: List<Book>, val complete: Boolean)

internal fun seriesDownloaded(book: Book, state: LibraryDownloadState?): Boolean =
    book.isDownloaded || state?.status == LibraryDownloadStatus.COMPLETED

internal fun seriesDownloadSummary(
    scope: SeriesDownloadScope,
    states: Map<String, LibraryDownloadState>,
    gathering: Boolean,
    supported: (Book) -> Boolean,
): SeriesDownloadSummary {
    val eligible = scope.books.filter(supported)
    return SeriesDownloadSummary(
        total = eligible.size,
        downloaded = eligible.count { seriesDownloaded(it, states[it.uniqueKey]) },
        active = eligible.count { !seriesDownloaded(it, states[it.uniqueKey]) && states[it.uniqueKey]?.isActive == true },
        failed = eligible.count {
            !it.isDownloaded && states[it.uniqueKey]?.status in setOf(LibraryDownloadStatus.FAILED, LibraryDownloadStatus.CANCELLED)
        },
        partial = scope.partial,
        gathering = gathering,
    )
}

internal fun seriesDownloadQueue(
    books: List<Book>,
    states: Map<String, LibraryDownloadState>,
    supported: (Book) -> Boolean,
): List<Book> = books.distinctBy(Book::uniqueKey).filter { book ->
    val state = states[book.uniqueKey]
    supported(book) && !seriesDownloaded(book, state) && state?.isActive != true
}

internal fun seriesCatalogRequest(request: RemoteLibraryRequest, name: String): RemoteLibraryRequest =
    request.copy(
        catalog = RemoteCatalogRequest(
            mediaType = request.catalog.mediaType,
            sort = request.catalog.sort,
            seriesNames = setOf(name),
        ),
    )

internal fun seriesDownloadNotice(title: String, queued: Int, failed: Int, unsupported: Int, complete: Boolean): String =
    listOfNotNull(
        when {
            queued > 0 -> "Downloading $queued ${if (queued == 1) "book" else "books"} from \"$title\"."
            failed == 0 && complete -> "Everything in \"$title\" is already downloaded or queued."
            else -> null
        },
        "Couldn't prepare $failed ${if (failed == 1) "download" else "downloads"}. Check the server connection and try again."
            .takeIf { failed > 0 },
        "$unsupported can't be downloaded.".takeIf { unsupported > 0 },
        "Couldn't load the whole series. Try again to add the rest.".takeIf { !complete },
    ).joinToString(" ")

internal suspend fun collectRemoteSeries(
    request: RemoteLibraryRequest,
    pageLimit: Int = SERIES_DOWNLOAD_PAGE_LIMIT,
    load: suspend (RemoteLibraryRequest, Map<String, String>?) -> RemoteLibraryPage,
): RemoteSeriesResult {
    val books = LinkedHashMap<String, Book>()
    val seenCursors = mutableMapOf<String, MutableSet<String>>()
    val restarts = mutableMapOf<String, Int>()
    var cursors: Map<String, String>? = null
    var complete = true
    repeat(pageLimit) {
        val page = load(request, cursors)
        if (page.error != null || page.offline || page.failedLibraryIds.isNotEmpty()) complete = false
        if (!page.offline) {
            page.books.filterNot { it.libraryId in page.failedLibraryIds }.forEach { books.putIfAbsent(it.uniqueKey, it) }
        }
        val next = page.nextCursors.filter { (libraryId, cursor) ->
            if (libraryId in page.failedLibraryIds) return@filter false
            if (libraryId in page.restartedLibraryIds) {
                val count = (restarts[libraryId] ?: 0) + 1
                restarts[libraryId] = count
                if (count > REMOTE_LANE_RESTART_LIMIT) return@filter false
                seenCursors.remove(libraryId)
            }
            seenCursors.getOrPut(libraryId) { mutableSetOf() }.add(cursor)
        }
        if (next.size < page.nextCursors.size) complete = false
        if (next.isEmpty()) return RemoteSeriesResult(books.values.toList(), complete)
        cursors = next
    }
    return RemoteSeriesResult(books.values.toList(), complete = false)
}

@Composable
internal fun SeriesDownloadRow(vm: HearthLibraryViewModel, scope: SeriesDownloadScope, modifier: Modifier = Modifier) {
    val summary by remember(vm, scope) { vm.seriesDownloadSummary(scope) }
        .collectAsStateWithLifecycle(SeriesDownloadSummary(partial = scope.partial))
    if (summary.total == 0 && !summary.partial) return
    val palette = Hearth.palette
    Row(
        modifier.fillMaxWidth().testTag("library-series-download"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            summary.caption,
            style = HearthText.Caption,
            color = if (summary.failed > 0) palette.statusError else palette.textSecondary,
            modifier = Modifier.weight(1f),
        )
        TextButton(
            onClick = { vm.downloadSeries(scope) },
            enabled = summary.actionEnabled,
            modifier = Modifier
                .heightIn(min = 48.dp)
                .padding(start = Hearth.Spacing.S)
                .semantics { contentDescription = "${summary.actionLabel}, ${scope.title}, ${summary.caption}" },
        ) {
            Text(
                summary.actionLabel,
                style = HearthText.Label,
                color = if (summary.actionEnabled) palette.ember else palette.textTertiary,
            )
        }
    }
}

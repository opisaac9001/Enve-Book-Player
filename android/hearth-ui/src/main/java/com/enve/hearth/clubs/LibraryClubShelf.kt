package com.enve.hearth.clubs

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.enve.core.data.model.Book
import com.enve.core.data.model.BookSource
import com.enve.core.data.model.LibraryClubAgenda
import com.enve.engine.clubs.LibraryClubAccount
import com.enve.engine.clubs.LibraryClubsFacade
import com.enve.hearth.design.CoverTile
import com.enve.hearth.design.Hearth
import com.enve.hearth.design.HearthText
import com.enve.hearth.design.ShelfHeader
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll

internal data class ClubShelfRead(val account: LibraryClubAccount, val read: LibraryClubAgenda) {
    val bookKey: String get() = "${account.id}:${read.bookId}"
}

@Composable
internal fun rememberClubReads(
    library: LibraryClubsFacade?,
    accounts: List<LibraryClubAccount>,
    ready: Boolean,
): List<ClubShelfRead> {
    var reads by remember(library, accounts) { mutableStateOf(emptyList<ClubShelfRead>()) }
    LaunchedEffect(library, accounts, ready) {
        if (library == null || !ready) return@LaunchedEffect
        val result = mutableListOf<ClubShelfRead>()
        for (batch in accounts.chunked(3)) {
            val rows = batch.map { account ->
                async {
                    try {
                        library.session(account).agenda().map { ClubShelfRead(account, it) }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        emptyList()
                    }
                }
            }.awaitAll()
            result.addAll(rows.flatten())
            reads = result.sortedWith(compareBy(nullsLast<String>()) { it.read.startsAt ?: it.read.finishBy }).take(12)
        }
    }
    return reads
}

@Composable
internal fun LibraryClubShelf(
    reads: List<ClubShelfRead>,
    books: List<Book>,
    onOpen: (ClubThreadTarget?) -> Unit,
) {
    val covers = remember(books, reads) {
        val wanted = reads.mapTo(mutableSetOf()) { it.bookKey }
        books.asSequence().filter { it.source == BookSource.ENVE_LIBRARY && it.uniqueKey in wanted }
            .take(wanted.size).associateBy { it.uniqueKey }
    }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.S)) {
        ShelfHeader("Book Clubs", Modifier.fillMaxWidth().padding(horizontal = Hearth.Spacing.XL), "See all") { onOpen(null) }
        LazyRow(
            contentPadding = PaddingValues(horizontal = Hearth.Spacing.XL),
            horizontalArrangement = Arrangement.spacedBy(Hearth.Spacing.M),
        ) {
            items(reads, key = { "${it.account.id}:${it.read.clubId}" }) { item ->
                val read = item.read
                val book = covers[item.bookKey]
                val meeting = read.startsAt
                val deadline = read.finishBy
                Column(Modifier.width(272.dp).clickable(role = Role.Button, onClickLabel = "Open club") {
                    onOpen(ClubThreadTarget(read.clubId.toString(), null, null, item.account))
                }) {
                    ClubPanel {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Hearth.Spacing.M)) {
                            if (book != null) CoverTile(book.coverUrl, Modifier.width(52.dp), mediaType = book.mediaType)
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.XS)) {
                                Text(read.name.ifBlank { item.account.name }, style = HearthText.Caption, color = Hearth.palette.ember,
                                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(read.title, style = HearthText.Label, color = Hearth.palette.text,
                                    maxLines = 2, overflow = TextOverflow.Ellipsis)
                                when {
                                    meeting != null -> ClubCaption("Meet ${clubDate(meeting, true)}")
                                    deadline != null -> ClubCaption("Finish by ${clubDate(deadline)}")
                                    else -> ClubCaption("Open discussion")
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

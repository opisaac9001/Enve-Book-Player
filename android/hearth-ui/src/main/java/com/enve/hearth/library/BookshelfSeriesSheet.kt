package com.enve.hearth.library

import androidx.compose.foundation.clickable
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.ui.Alignment
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import com.enve.hearth.design.CoverTile
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.enve.core.data.model.Book
import com.enve.core.data.model.ComicSection
import com.enve.hearth.design.Hearth
import com.enve.hearth.design.HearthText
import com.enve.hearth.design.QuietButton
import com.enve.hearth.detail.SeriesBoxSpine
import com.enve.hearth.detail.SeriesCover
import com.enve.hearth.detail.SeriesSlot

private enum class BoxStyle(val title: String) { SPINES("Spines"), COVERS("Covers"), LIST("List") }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun BookshelfSeriesSheet(box: BookshelfSeries, close: () -> Unit, open: (Book) -> Unit) {
    var style by rememberSaveable { mutableStateOf(BoxStyle.SPINES) }
    val palette = Hearth.palette
    ModalBottomSheet(onDismissRequest = close, containerColor = palette.bg, contentColor = palette.text) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(box.title, style = HearthText.BookTitle)
            Text("${box.finished} of ${box.volumes.size} finished", style = HearthText.Caption)
            Row {
                BoxStyle.entries.forEach { choice ->
                    TextButton(onClick = { style = choice }) {
                        Text(choice.title, color = if (choice == style) palette.ember else palette.text)
                    }
                }
            }
            box.next?.let { next -> QuietButton("Next up · ${next.title}", onClick = { open(next) }) }
            key(style) {
                val start = box.volumes.indexOfFirst { it.uniqueKey == box.next?.uniqueKey }
                val state = rememberLazyListState(initialFirstVisibleItemIndex = (start - 1).coerceAtLeast(0))
                if (style == BoxStyle.LIST) {
                    LazyColumn(Modifier.heightIn(max = 420.dp), state = state) {
                        items(box.volumes, key = Book::uniqueKey) { book ->
                            val label = listOfNotNull(
                                book.comic?.issueLabel ?: book.seriesNumber, book.title,
                                book.primaryFileType ?: book.mediaType.name,
                                "Finished".takeIf { book.isFinished },
                                "Special".takeIf { book.comic?.section == ComicSection.SPECIALS },
                            ).joinToString(" · ")
                            Text(label, Modifier.fillMaxWidth().clickable { open(book) }.padding(vertical = 14.dp))
                        }
                    }
                } else {
                    LazyRow(state = state, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        items(box.volumes, key = Book::uniqueKey) { book ->
                            val slot = SeriesSlot.Installment(book.comic?.issueOrder ?: seriesOrdinal(book.seriesNumber), listOf(book))
                            val next = book.uniqueKey == box.next?.uniqueKey
                            if (style == BoxStyle.SPINES) SeriesBoxSpine(slot, book, false, next, open)
                            else SeriesCover(slot, book, false, next, open)
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun BookshelfSlipcase(box: BookshelfSeries, faceOut: Boolean, width: Dp, height: Dp, onOpen: () -> Unit) {
    val palette = Hearth.palette
    Column(
        modifier = Modifier.width(width).height(height)
            .background(palette.bgElevated, RoundedCornerShape(4.dp))
            .clickable(onClick = onOpen)
            .semantics(mergeDescendants = true) {
                contentDescription = "${box.title}, series, ${box.finished} of ${box.volumes.size} finished"
            }.padding(3.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
            if (faceOut) {
                val book = box.next ?: box.volumes.first()
                CoverTile(
                    model = book.coverUrl, title = book.title, mediaType = book.mediaType,
                    isFinished = book.isFinished, author = book.author, modifier = Modifier.width(width * 0.72f),
                )
            } else {
                Text(box.title, Modifier.quarterTurn(), style = HearthText.Caption, color = palette.text, maxLines = 1)
            }
        }
        if (faceOut) Text(box.title, style = HearthText.Caption, color = palette.text, maxLines = 1)
        Text(box.volumes.size.toString(), style = HearthText.Caption, color = palette.ember, maxLines = 1)
        LinearProgressIndicator(progress = { box.finished.toFloat() / box.volumes.size }, modifier = Modifier.fillMaxWidth(), color = palette.ember)
    }
}

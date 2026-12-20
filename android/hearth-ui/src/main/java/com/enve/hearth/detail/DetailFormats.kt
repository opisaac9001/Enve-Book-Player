package com.enve.hearth.detail

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.MenuBook
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.outlined.Subtitles
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.enve.core.data.model.AppMediaType
import com.enve.core.data.model.Book
import com.enve.core.data.model.BookSource
import com.enve.engine.library.LibraryDownloadState
import com.enve.engine.library.LibraryDownloadStatus
import com.enve.engine.library.LibraryOfflineReadiness
import com.enve.hearth.design.Hearth
import com.enve.hearth.design.HearthText
import com.enve.hearth.design.Overline
import com.enve.hearth.design.hearthUI
import com.enve.hearth.library.EditionFormat
import com.enve.hearth.library.editionFormats
import kotlin.math.roundToInt

internal data class FormatRow(val format: EditionFormat, val book: Book)

internal fun detailFormatRows(book: Book, linkedAudiobook: Book?, linkedEbook: Book?, readingEnabled: Boolean): List<FormatRow> {
    val listenTarget = detailListenTarget(book, linkedAudiobook)
    val readTarget = detailReadTarget(book, linkedEbook)?.takeIf { readingEnabled }
    val listen = listenTarget?.takeIf { EditionFormat.LISTEN in editionFormats(it) }?.let { FormatRow(EditionFormat.LISTEN, it) }
    val read = readTarget?.let { FormatRow(EditionFormat.READ, it) }
    val readAlong = listOfNotNull(listenTarget, readTarget).firstOrNull { readingEnabled && it.readAlongAvailable }
        ?.let { FormatRow(EditionFormat.READ_ALONG, it) }
    val ordered = if (book.mediaType == AppMediaType.EBOOK) listOf(read, listen, readAlong) else listOf(listen, readAlong, read)
    return ordered.filterNotNull()
}

internal fun formatSourceLine(book: Book): String =
    listOfNotNull(book.source.displayName, book.libraryName?.takeIf { it.isNotBlank() }).joinToString(" · ")

internal fun formatResumeLine(book: Book, format: EditionFormat): String {
    if (book.isFinished) return "Finished"
    if (format == EditionFormat.READ) {
        val progress = maxOf(book.epubProgress ?: 0f, if (book.mediaType == AppMediaType.EBOOK) book.readProgress else 0f)
        val percent = (progress.coerceIn(0f, 1f) * 100).roundToInt()
        return if (percent > 0) "$percent% read" else "Not started"
    }
    return when {
        book.currentTime > 0L && book.duration > 0L ->
            "At ${Book.formatDuration(book.currentTime)} · ${book.displayRemainingTime} left"
        book.progress > 0f -> "${(book.progress * 100).roundToInt()}% listened"
        else -> "Not started"
    }
}

internal enum class FormatDownloadAction { NONE, START, CANCEL, REMOVE, RETRY }

internal data class FormatDownload(val label: String, val action: FormatDownloadAction)

internal fun formatDownload(book: Book, state: LibraryDownloadState, canDownload: Boolean): FormatDownload? = when {
    book.source == BookSource.LOCAL -> FormatDownload("On this device", FormatDownloadAction.NONE)
    book.isDownloaded || state.status == LibraryDownloadStatus.COMPLETED -> FormatDownload("Downloaded", FormatDownloadAction.REMOVE)
    state.isActive -> FormatDownload(
        if (state.status == LibraryDownloadStatus.QUEUED) "Queued" else "Downloading ${(state.progress.coerceIn(0f, 1f) * 100).roundToInt()}%",
        FormatDownloadAction.CANCEL,
    )
    !canDownload -> null
    state.status == LibraryDownloadStatus.FAILED -> FormatDownload("Download failed", FormatDownloadAction.RETRY)
    else -> FormatDownload("Not downloaded", FormatDownloadAction.START)
}

@Composable
internal fun DetailFormatRows(
    rows: List<FormatRow>,
    downloadStates: Map<String, LibraryDownloadState>,
    readiness: Map<String, LibraryOfflineReadiness>,
    onListen: (Book) -> Unit,
    onRead: (Book) -> Unit,
    onReadAlong: (Book) -> Unit,
    onToggleDownload: (Book) -> Unit,
    onRemoveDownload: (Book) -> Unit,
) {
    var confirmRemove by remember { mutableStateOf<Book?>(null) }
    Column(
        Modifier.fillMaxWidth().padding(top = Hearth.Spacing.L),
        verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.S),
    ) {
        Overline("Formats", color = Hearth.palette.textTertiary)
        rows.forEach { row ->
            val state = downloadStates[row.book.uniqueKey] ?: LibraryDownloadState()
            val gates = detailActionGates(row.book, readiness[row.book.uniqueKey])
            FormatRowCard(
                row = row,
                download = formatDownload(row.book, state, gates.download),
                onOpen = {
                    when (row.format) {
                        EditionFormat.READ -> onRead(row.book)
                        EditionFormat.READ_ALONG -> onReadAlong(row.book)
                        EditionFormat.LISTEN -> onListen(row.book)
                    }
                },
                onDownload = { action ->
                    if (action == FormatDownloadAction.REMOVE) confirmRemove = row.book else onToggleDownload(row.book)
                },
            )
        }
    }
    confirmRemove?.let { book ->
        AlertDialog(
            onDismissRequest = { confirmRemove = null },
            title = { Text("Remove download?") },
            text = { Text("This removes the downloaded files for \"${book.title}\" from this device. Progress, notes, and bookmarks stay.") },
            confirmButton = {
                TextButton(onClick = { confirmRemove = null; onRemoveDownload(book) }) {
                    Text("Remove", color = Hearth.palette.statusError)
                }
            },
            dismissButton = { TextButton(onClick = { confirmRemove = null }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun FormatRowCard(
    row: FormatRow,
    download: FormatDownload?,
    onOpen: () -> Unit,
    onDownload: (FormatDownloadAction) -> Unit,
) {
    val palette = Hearth.palette
    val eink = Hearth.eink
    val shape = RoundedCornerShape(if (eink.sharpCorners) 0.dp else Hearth.Radius.Inner)
    val (verb, icon) = formatVerb(row.format)
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .clip(shape)
            .background(palette.bgElevated)
            .border(if (eink.active) 1.5.dp else 1.dp, if (eink.active) palette.text else palette.hairline, shape)
            .clickable(role = Role.Button, onClickLabel = "$verb ${row.book.title}", onClick = onOpen)
            .padding(horizontal = Hearth.Spacing.M, vertical = Hearth.Spacing.S),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Hearth.Spacing.M),
    ) {
        Icon(icon, contentDescription = null, tint = palette.ember, modifier = Modifier.size(22.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(verb, style = hearthUI(14.sp, FontWeight.SemiBold), color = palette.text)
            Text(
                formatSourceLine(row.book),
                style = HearthText.Caption,
                color = palette.textSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                listOfNotNull(formatResumeLine(row.book, row.format), download?.label).joinToString(" · "),
                style = HearthText.Caption,
                color = palette.textTertiary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        download?.takeIf { it.action != FormatDownloadAction.NONE }?.let { status ->
            Text(
                when (status.action) {
                    FormatDownloadAction.START -> "Download"
                    FormatDownloadAction.CANCEL -> "Cancel"
                    FormatDownloadAction.REMOVE -> "Remove"
                    FormatDownloadAction.RETRY -> "Retry"
                    FormatDownloadAction.NONE -> ""
                },
                style = HearthText.Caption.copy(fontWeight = FontWeight.SemiBold),
                color = if (status.action == FormatDownloadAction.REMOVE) palette.textSecondary else palette.ember,
                modifier = Modifier
                    .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                    .clip(RoundedCornerShape(50))
                    .clickable(role = Role.Button, onClickLabel = "${status.label}, ${row.book.title}") { onDownload(status.action) }
                    .padding(horizontal = Hearth.Spacing.S, vertical = 14.dp),
            )
        }
    }
}

private fun formatVerb(format: EditionFormat): Pair<String, ImageVector> = when (format) {
    EditionFormat.LISTEN -> "Listen" to Icons.Filled.PlayArrow
    EditionFormat.READ -> "Read" to Icons.AutoMirrored.Outlined.MenuBook
    EditionFormat.READ_ALONG -> "Read along" to Icons.Outlined.Subtitles
}

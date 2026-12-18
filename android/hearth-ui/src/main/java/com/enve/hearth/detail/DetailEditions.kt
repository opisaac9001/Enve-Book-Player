package com.enve.hearth.detail

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.enve.core.data.model.AppMediaType
import com.enve.core.data.model.Book
import com.enve.core.data.model.BookSource
import com.enve.hearth.design.CoverTile
import com.enve.hearth.design.Hearth
import com.enve.hearth.design.HearthText
import com.enve.hearth.design.Overline
import com.enve.hearth.design.hearthUI
import kotlin.math.roundToInt

internal data class EditionFact(val label: String, val value: String)

internal fun editionCounterpart(book: Book, linkedAudiobook: Book?, linkedEbook: Book?, readingEnabled: Boolean): Book? =
    when (book.mediaType) {
        AppMediaType.EBOOK -> linkedAudiobook
        AppMediaType.AUDIOBOOK -> linkedEbook?.takeIf { readingEnabled }
        else -> null
    }?.takeIf { it.uniqueKey != book.uniqueKey }

internal fun editionFormat(book: Book): String = when (book.mediaType) {
    AppMediaType.AUDIOBOOK -> "Audiobook"
    AppMediaType.EBOOK -> listOfNotNull(
        "Ebook",
        book.primaryFileType?.removePrefix(".")?.takeIf { it.isNotBlank() }?.uppercase(),
    ).joinToString(" · ")
    else -> book.mediaType.name.lowercase().replaceFirstChar { it.uppercase() }
}

internal fun editionFacts(book: Book): List<EditionFact> = buildList {
    add(EditionFact("Format", editionFormat(book)))
    if (book.mediaType == AppMediaType.AUDIOBOOK) {
        book.narrator?.takeIf { it.isNotBlank() }?.let { add(EditionFact("Narrator", it)) }
    }
    book.language?.takeIf { it.isNotBlank() }?.let { add(EditionFact("Language", it.uppercase())) }
    add(
        EditionFact(
            "Source",
            listOfNotNull(book.source.displayName, book.libraryName?.takeIf { it.isNotBlank() }).joinToString(" · "),
        ),
    )
    add(
        EditionFact(
            "Offline",
            if (book.source == BookSource.LOCAL || book.isDownloaded) "Available offline" else "Needs a connection",
        ),
    )
    add(
        EditionFact(
            "Position",
            when {
                book.isFinished -> "Finished"
                book.progress > 0f -> "${(book.progress * 100).roundToInt()}% complete"
                else -> "Not started"
            },
        ),
    )
}

private val FanCoverWidth = 56.dp

@Composable
internal fun EditionFan(
    current: Book,
    counterpart: Book,
    onListen: (Book) -> Unit,
    onRead: (Book) -> Unit,
) {
    val palette = Hearth.palette
    val eink = Hearth.eink
    val shape = RoundedCornerShape(if (eink.sharpCorners) 0.dp else Hearth.Radius.Inner)
    var confirming by rememberSaveable(counterpart.uniqueKey) { mutableStateOf(false) }
    val opensReader = counterpart.mediaType == AppMediaType.EBOOK
    val tilt = if (eink.active) 0f else 5f

    Column(
        Modifier.fillMaxWidth().padding(top = Hearth.Spacing.L),
        verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.S),
    ) {
        Overline("Editions", color = palette.textTertiary)
        Row(
            Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .clip(shape)
                .background(palette.bgElevated)
                .border(if (eink.active) 1.5.dp else 1.dp, if (eink.active) palette.text else palette.hairline, shape)
                .clickable(role = Role.Button, onClickLabel = "Compare editions") { confirming = true }
                .padding(Hearth.Spacing.M),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Hearth.Spacing.L),
        ) {
            Box(Modifier.width(FanCoverWidth * 1.6f)) {
                CoverTile(
                    model = current.coverUrl,
                    mediaType = current.mediaType,
                    title = current.title,
                    author = current.author,
                    modifier = Modifier.width(FanCoverWidth).rotate(-tilt),
                )
                CoverTile(
                    model = counterpart.coverUrl,
                    mediaType = counterpart.mediaType,
                    title = counterpart.title,
                    author = counterpart.author,
                    modifier = Modifier
                        .width(FanCoverWidth)
                        .offset(x = FanCoverWidth * 0.6f, y = 4.dp)
                        .rotate(tilt),
                )
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.XS)) {
                Text(
                    if (opensReader) "Also as an ebook" else "Also as an audiobook",
                    style = hearthUI(14.sp, FontWeight.SemiBold),
                    color = palette.text,
                )
                Text(
                    editionFacts(counterpart).filter { it.label != "Format" && it.label != "Position" }.joinToString(" · ") { it.value },
                    style = HearthText.Caption,
                    color = palette.textSecondary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }

    if (confirming) {
        AlertDialog(
            onDismissRequest = { confirming = false },
            title = { Text(if (opensReader) "Switch to the ebook?" else "Switch to the audiobook?") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.S)) {
                    Text(counterpart.title, style = hearthUI(15.sp, FontWeight.SemiBold), color = palette.text)
                    editionFacts(counterpart).forEach { fact ->
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Hearth.Spacing.M)) {
                            Text(fact.label, style = HearthText.Caption, color = palette.textTertiary, modifier = Modifier.width(72.dp))
                            Text(fact.value, style = HearthText.Caption, color = palette.text, modifier = Modifier.weight(1f))
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    confirming = false
                    if (opensReader) onRead(counterpart) else onListen(counterpart)
                }) { Text(if (opensReader) "Read" else "Listen") }
            },
            dismissButton = { TextButton(onClick = { confirming = false }) { Text("Cancel") } },
        )
    }
}

package com.enve.hearth.detail

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.enve.core.data.model.Book
import com.enve.hearth.design.CoverTile
import com.enve.hearth.design.Hearth
import com.enve.hearth.design.HearthText
import com.enve.hearth.design.ShelfHeader
import com.enve.hearth.design.hearthUI

internal sealed interface SeriesSlot {
    val number: Double?

    data class Installment(override val number: Double?, val books: List<Book>) : SeriesSlot

    data class Missing(val whole: Int) : SeriesSlot {
        override val number: Double get() = whole.toDouble()
    }
}

internal data class SeriesRun(val slots: List<SeriesSlot>, val currentIndex: Int, val nextUnreadIndex: Int?) {
    val hasNumbers: Boolean get() = slots.any { it.number != null }
}

private const val MAX_GAP_SPAN = 60
private val SeriesNumberPattern = Regex("\\d+(?:\\.\\d+)?")

internal fun seriesNumber(raw: String?): Double? =
    raw?.let { SeriesNumberPattern.find(it)?.value?.toDoubleOrNull() }

internal fun seriesNumberLabel(number: Double): String =
    if (number % 1.0 == 0.0) number.toLong().toString() else number.toString()

internal fun SeriesSlot.Installment.representative(current: Book): Book =
    books.firstOrNull { it.uniqueKey == current.uniqueKey }
        ?: books.firstOrNull { it.mediaType == current.mediaType }
        ?: books.first()

internal fun SeriesSlot.Installment.isFinished(): Boolean = books.any { it.isFinished }

internal fun seriesRun(current: Book, others: List<Book>): SeriesRun {
    val all = (listOf(current) + others).distinctBy { it.uniqueKey }
    val byNumber = all.groupBy { seriesNumber(it.seriesNumber) }
    val numbers = byNumber.keys.filterNotNull().sorted()
    val wholes = numbers.filter { it % 1.0 == 0.0 }.mapTo(LinkedHashSet()) { it.toInt() }
    val missing = if (wholes.isEmpty()) {
        emptyList()
    } else {
        val low = minOf(1, wholes.first())
        val high = wholes.last()
        if (high - low > MAX_GAP_SPAN) emptyList()
        else (low..high).filter { it !in wholes }.map { SeriesSlot.Missing(it) }
    }
    val numbered = (numbers.map { SeriesSlot.Installment(it, byNumber.getValue(it)) } + missing)
        .sortedBy { it.number }
    val unnumbered = byNumber[null].orEmpty().map { SeriesSlot.Installment(null, listOf(it)) }
    val slots = numbered + unnumbered
    val currentIndex = slots.indexOfFirst { slot ->
        slot is SeriesSlot.Installment && slot.books.any { it.uniqueKey == current.uniqueKey }
    }
    val unread = slots.indices.filter { index ->
        val slot = slots[index]
        index != currentIndex && slot is SeriesSlot.Installment && !slot.isFinished()
    }
    val next = unread.firstOrNull { it > currentIndex } ?: unread.firstOrNull()
    return SeriesRun(slots, currentIndex, next)
}

private val SpineWidth = 32.dp
private val SpineSlotWidth = 48.dp
private val SpineHeight = 104.dp
private val ExpandedCoverWidth = 96.dp

@Composable
internal fun DetailSeriesShelf(current: Book, books: List<Book>, onOpen: (Book) -> Unit) {
    val run = remember(current, books) { seriesRun(current, books) }
    var expanded by rememberSaveable(current.uniqueKey) { mutableStateOf(!run.hasNumbers) }
    val anchor = run.nextUnreadIndex ?: run.currentIndex.coerceAtLeast(0)
    Column(Modifier.fillMaxWidth().padding(top = Hearth.Spacing.XL), verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.M)) {
        ShelfHeader(
            current.seriesName?.takeIf { it.isNotBlank() } ?: "In this series",
            modifier = Modifier.fillMaxWidth().padding(horizontal = Hearth.Spacing.XL),
            actionLabel = if (!run.hasNumbers) null else if (expanded) "Show spines" else "Show covers",
            onAction = if (run.hasNumbers) ({ expanded = !expanded }) else null,
        )
        if (expanded) {
            val installments = run.slots.withIndex().filter { it.value is SeriesSlot.Installment }
            val state = rememberLazyListState(
                initialFirstVisibleItemIndex = installments.indexOfFirst { it.index == anchor }.coerceAtLeast(0),
            )
            LazyRow(
                state = state,
                contentPadding = PaddingValues(horizontal = Hearth.Spacing.XL),
                horizontalArrangement = Arrangement.spacedBy(Hearth.Spacing.M),
            ) {
                itemsIndexed(installments, key = { _, slot -> slot.index }) { _, indexed ->
                    val slot = indexed.value as SeriesSlot.Installment
                    SeriesCover(slot, slot.representative(current), indexed.index == run.currentIndex, indexed.index == run.nextUnreadIndex, onOpen)
                }
            }
        } else {
            val state = rememberLazyListState(initialFirstVisibleItemIndex = (anchor - 2).coerceAtLeast(0))
            LazyRow(
                state = state,
                contentPadding = PaddingValues(horizontal = Hearth.Spacing.XL),
                verticalAlignment = Alignment.Bottom,
            ) {
                itemsIndexed(run.slots, key = { index, _ -> index }) { index, slot ->
                    when (slot) {
                        is SeriesSlot.Missing -> MissingSpine(slot.whole)
                        is SeriesSlot.Installment -> Spine(
                            slot = slot,
                            book = slot.representative(current),
                            isCurrent = index == run.currentIndex,
                            isNext = index == run.nextUnreadIndex,
                            onOpen = onOpen,
                        )
                    }
                }
            }
        }
    }
}

private fun spineDescription(slot: SeriesSlot.Installment, book: Book, isCurrent: Boolean, isNext: Boolean): String =
    listOfNotNull(
        slot.number?.let { "Book ${seriesNumberLabel(it)}" },
        book.title,
        "this book".takeIf { isCurrent },
        "next unread".takeIf { isNext },
        "finished".takeIf { slot.isFinished() },
    ).joinToString(", ")

@Composable
private fun Spine(slot: SeriesSlot.Installment, book: Book, isCurrent: Boolean, isNext: Boolean, onOpen: (Book) -> Unit) {
    val palette = Hearth.palette
    val eink = Hearth.eink
    val shape = RoundedCornerShape(if (eink.sharpCorners) 0.dp else 3.dp)
    val finished = slot.isFinished()
    val fill = when {
        eink.active -> if (isCurrent) palette.text else palette.bg
        isCurrent -> palette.ember
        finished -> palette.hairline
        else -> palette.bgElevated
    }
    val ink = when {
        eink.active && isCurrent -> palette.bg
        !eink.active && isCurrent -> palette.onEmber
        finished -> palette.textTertiary
        else -> palette.text
    }
    Column(
        Modifier
            .width(SpineSlotWidth)
            .clickable(role = Role.Button, onClick = { onOpen(book) })
            .semantics(mergeDescendants = true) { contentDescription = spineDescription(slot, book, isCurrent, isNext) },
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.XS),
    ) {
        Box(
            Modifier.size(6.dp).clip(CircleShape)
                .then(if (isNext) Modifier.background(if (eink.monochrome) palette.text else palette.ember) else Modifier),
        )
        Box(
            Modifier
                .width(SpineWidth)
                .height(SpineHeight)
                .clip(shape)
                .background(fill)
                .border(if (eink.active) 1.5.dp else 1.dp, if (eink.active) palette.text else palette.hairline, shape),
            contentAlignment = Alignment.BottomCenter,
        ) {
            Text(
                slot.number?.let(::seriesNumberLabel) ?: "·",
                style = hearthUI(11.sp, FontWeight.SemiBold),
                color = ink,
                maxLines = 1,
                overflow = TextOverflow.Clip,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(bottom = Hearth.Spacing.S),
            )
        }
    }
}

@Composable
private fun MissingSpine(number: Int) {
    val palette = Hearth.palette
    val eink = Hearth.eink
    val dash = if (eink.active) palette.text else palette.textTertiary
    Column(
        Modifier
            .width(SpineSlotWidth)
            .semantics(mergeDescendants = true) { contentDescription = "Book $number is not in your library" },
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.XS),
    ) {
        Box(Modifier.size(6.dp))
        Box(
            Modifier
                .width(SpineWidth)
                .height(SpineHeight)
                .drawBehind {
                    val stroke = 1.dp.toPx()
                    drawRoundRect(
                        color = dash,
                        topLeft = Offset(stroke / 2, stroke / 2),
                        size = Size(size.width - stroke, size.height - stroke),
                        cornerRadius = CornerRadius(if (eink.sharpCorners) 0f else 3.dp.toPx()),
                        style = Stroke(width = stroke, pathEffect = PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx(), 4.dp.toPx()))),
                    )
                },
            contentAlignment = Alignment.BottomCenter,
        ) {
            Text(
                number.toString(),
                style = hearthUI(11.sp, FontWeight.Medium),
                color = palette.textTertiary,
                maxLines = 1,
                modifier = Modifier.padding(bottom = Hearth.Spacing.S),
            )
        }
    }
}

@Composable
private fun SeriesCover(slot: SeriesSlot.Installment, book: Book, isCurrent: Boolean, isNext: Boolean, onOpen: (Book) -> Unit) {
    val palette = Hearth.palette
    val tag = when {
        isCurrent -> "This book"
        isNext -> "Next"
        slot.isFinished() -> "Finished"
        else -> null
    }
    Column(
        Modifier
            .width(ExpandedCoverWidth)
            .clickable(role = Role.Button, onClick = { onOpen(book) })
            .semantics(mergeDescendants = true) { contentDescription = spineDescription(slot, book, isCurrent, isNext) },
        verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.XS),
    ) {
        CoverTile(
            model = book.coverUrl,
            mediaType = book.mediaType,
            isFinished = slot.isFinished(),
            title = book.title,
            author = book.author,
            modifier = Modifier.width(ExpandedCoverWidth),
        )
        Text(
            listOfNotNull(slot.number?.let { "#${seriesNumberLabel(it)}" }, tag).joinToString(" · "),
            style = hearthUI(11.sp, FontWeight.SemiBold),
            color = if (isNext && !Hearth.eink.monochrome) palette.ember else palette.textSecondary,
            maxLines = 1,
        )
        Text(book.title, style = HearthText.Caption, color = palette.text, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

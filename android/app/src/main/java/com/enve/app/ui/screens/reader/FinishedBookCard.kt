package com.enve.app.ui.screens.reader

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.slideInVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.StarOutline
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.enve.core.data.local.FinishedBookReflection
import com.enve.hearth.design.EmberButton
import com.enve.hearth.design.Hearth
import com.enve.hearth.design.HearthText
import com.enve.hearth.design.QuietButton
import com.enve.hearth.design.hearthDisplay
import kotlinx.coroutines.launch

internal data class FinishArrival(
    val lastPosition: Float? = null,
    val atEnd: Boolean = false,
    val deliberate: Boolean = false,
) {
    fun advance(atEnd: Boolean, position: Float, tolerance: Float): FinishArrival = when {
        !atEnd -> FinishArrival(lastPosition = position)
        this.atEnd -> copy(lastPosition = position)
        else -> FinishArrival(position, true, lastPosition != null && position - lastPosition <= tolerance)
    }

    companion object {
        fun position(currentPage: Int, totalPages: Int, progressPct: Int): Float =
            if (totalPages > 0) currentPage.toFloat() / totalPages else progressPct / 100f

        fun tolerance(totalPages: Int): Float = if (totalPages > 0) maxOf(2f / totalPages, 0.02f) else 0.03f
    }
}

private class FinishArrivalHolder(var arrival: FinishArrival = FinishArrival())

@Composable
internal fun rememberDeliberateFinish(atEnd: Boolean, currentPage: Int, totalPages: Int, progressPct: Int): Boolean {
    val holder = remember { FinishArrivalHolder() }
    val position = FinishArrival.position(currentPage, totalPages, progressPct)
    return remember(atEnd, position, totalPages) {
        holder.arrival = holder.arrival.advance(atEnd, position, FinishArrival.tolerance(totalPages))
        holder.arrival.deliberate
    }
}

@Composable
internal fun FinishedBookCard(
    title: String,
    onMarkFinished: suspend () -> Boolean,
    onDismiss: () -> Unit,
    onLeave: () -> Unit,
    modifier: Modifier = Modifier,
    reflection: FinishedBookReflection? = null,
    onSaveReflection: (suspend (FinishedBookReflection) -> Unit)? = null,
    nextInSeriesTitle: String? = null,
    onOpenNextInSeries: (() -> Unit)? = null,
) {
    val palette = Hearth.palette
    val eink = Hearth.eink
    val still = Hearth.reduceMotion || eink.suppressAnimations
    val haptics = rememberReaderHaptics()
    val scope = rememberCoroutineScope()
    var visible by remember { mutableStateOf(still) }
    var marked by rememberSaveable { mutableStateOf(false) }
    var working by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { visible = true }
    val shape = RoundedCornerShape(if (eink.sharpCorners) 0.dp else 20.dp)
    AnimatedVisibility(
        visible = visible,
        enter = if (still) EnterTransition.None else fadeIn(tween(240)) + slideInVertically(tween(300)) { it / 2 },
        modifier = modifier,
    ) {
        Surface(
            shape = shape,
            color = palette.bgElevated,
            shadowElevation = if (eink.active) 0.dp else 12.dp,
            modifier = Modifier
                .widthIn(max = 360.dp)
                .border(1.dp, if (eink.active) palette.text else palette.ember.copy(alpha = 0.55f), shape),
        ) {
            Column(
                Modifier.padding(horizontal = 20.dp, vertical = 18.dp),
                verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.S),
            ) {
                Text("THE END", style = HearthText.Overline, color = if (eink.active) palette.text else palette.ember)
                Text(
                    title,
                    style = hearthDisplay(20.sp, FontWeight.SemiBold),
                    color = palette.text,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                if (marked) {
                    FinishedShelf(animate = !still)
                } else {
                    Text("You've reached the last page.", style = HearthText.Caption, color = palette.textSecondary)
                }
                if (marked && onSaveReflection != null) {
                    PrivateReflection(reflection ?: FinishedBookReflection(), onSaveReflection)
                }
                if (marked && nextInSeriesTitle != null && onOpenNextInSeries != null) {
                    EmberButton("Next in series: $nextInSeriesTitle", onClick = onOpenNextInSeries, modifier = Modifier.fillMaxWidth())
                }
                Row(
                    Modifier.fillMaxWidth().padding(top = Hearth.Spacing.XS),
                    horizontalArrangement = Arrangement.spacedBy(Hearth.Spacing.S),
                ) {
                    if (!marked) {
                        EmberButton(
                            if (working) "Marking…" else "Mark as finished",
                            onClick = {
                                if (working) return@EmberButton
                                working = true
                                scope.launch {
                                    marked = onMarkFinished()
                                    working = false
                                    if (marked) haptics.confirm()
                                }
                            },
                            modifier = Modifier.weight(1f),
                        )
                    }
                    QuietButton(
                        if (marked) "Back to library" else "Not yet",
                        onClick = if (marked) onLeave else onDismiss,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }
    }
}

@Composable
private fun FinishedShelf(animate: Boolean) {
    val palette = Hearth.palette
    val eink = Hearth.eink
    val drop = remember { Animatable(if (animate) 1f else 0f) }
    LaunchedEffect(animate) { if (animate) drop.animateTo(0f, tween(520)) }
    Column(
        Modifier.clearAndSetSemantics {
            contentDescription = "Marked as finished and placed on your finished shelf"
            liveRegion = LiveRegionMode.Polite
        },
        verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.XS),
    ) {
        Box(Modifier.fillMaxWidth().height(34.dp)) {
            Box(
                Modifier
                    .align(Alignment.BottomStart)
                    .padding(start = Hearth.Spacing.M, bottom = 2.dp)
                    .offset { IntOffset(0, (-22 * drop.value).dp.roundToPx()) }
                    .alpha(1f - drop.value * 0.6f)
                    .size(width = 14.dp, height = 28.dp)
                    .background(if (eink.active) palette.text else palette.ember, RoundedCornerShape(if (eink.sharpCorners) 0.dp else 2.dp)),
            )
            Box(
                Modifier
                    .align(Alignment.BottomStart)
                    .fillMaxWidth()
                    .height(2.dp)
                    .background(if (eink.active) palette.text else palette.hairline),
            )
        }
        Text("On your finished shelf. Nicely done.", style = HearthText.Caption, color = palette.textSecondary)
    }
}

@Composable
private fun PrivateReflection(
    saved: FinishedBookReflection,
    onSave: suspend (FinishedBookReflection) -> Unit,
) {
    val palette = Hearth.palette
    val eink = Hearth.eink
    val scope = rememberCoroutineScope()
    var rating by rememberSaveable(saved.rating) { mutableStateOf(saved.rating) }
    var note by rememberSaveable(saved.note) { mutableStateOf(saved.note) }
    var writing by rememberSaveable { mutableStateOf(false) }
    var noteSaved by remember { mutableStateOf(false) }
    val accent = if (eink.active) palette.text else palette.ember

    Text("Only you can see your rating and note.", style = HearthText.Caption, color = palette.textTertiary)
    Row(Modifier.selectableGroup(), horizontalArrangement = Arrangement.spacedBy(Hearth.Spacing.XXS)) {
        (1..FinishedBookReflection.MAX_RATING).forEach { stars ->
            val filled = (rating ?: 0) >= stars
            Box(
                Modifier
                    .size(44.dp)
                    .selectable(selected = rating == stars, role = Role.RadioButton) {
                        val next = if (rating == stars) null else stars
                        rating = next
                        scope.launch { onSave(FinishedBookReflection(next, note)) }
                    }
                    .semantics { contentDescription = if (stars == 1) "1 star" else "$stars stars" },
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    if (filled) Icons.Filled.Star else Icons.Outlined.StarOutline,
                    contentDescription = null,
                    tint = if (filled) accent else palette.textTertiary,
                    modifier = Modifier.size(26.dp),
                )
            }
        }
    }
    if (writing) {
        OutlinedTextField(
            value = note,
            onValueChange = {
                note = it.take(FinishedBookReflection.MAX_NOTE_LENGTH)
                noteSaved = false
            },
            label = { Text("Private note", style = HearthText.Caption) },
            minLines = 2,
            maxLines = 5,
            textStyle = HearthText.Body.copy(color = palette.text),
            colors = OutlinedTextFieldDefaults.colors(
                focusedBorderColor = accent,
                unfocusedBorderColor = palette.outline,
                cursorColor = accent,
                focusedLabelColor = accent,
                unfocusedLabelColor = palette.textSecondary,
            ),
            modifier = Modifier.fillMaxWidth(),
        )
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (noteSaved) {
                Text(
                    "Saved privately.",
                    style = HearthText.Caption,
                    color = palette.textSecondary,
                    modifier = Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite },
                )
            } else {
                Box(Modifier.weight(1f))
            }
            TextButton(onClick = {
                scope.launch {
                    onSave(FinishedBookReflection(rating, note))
                    noteSaved = true
                }
            }) {
                Text("Save note", style = HearthText.Label.copy(fontWeight = FontWeight.SemiBold), color = accent)
            }
        }
    } else {
        TextButton(onClick = { writing = true }) {
            Text(
                if (saved.note.isBlank()) "Add a private note" else "Edit your private note",
                style = HearthText.Label.copy(fontWeight = FontWeight.SemiBold),
                color = accent,
            )
        }
    }
}

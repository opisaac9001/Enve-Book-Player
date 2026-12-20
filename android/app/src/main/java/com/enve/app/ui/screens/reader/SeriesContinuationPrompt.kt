package com.enve.app.ui.screens.reader

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.slideInVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.enve.app.data.reader.SeriesContinuation
import com.enve.app.data.reader.readerSeries
import com.enve.app.profiles.ProfileRuntimeComponent
import com.enve.core.data.model.Book
import com.enve.engine.prefs.ReadNextPosition
import com.enve.hearth.design.CoverTile
import com.enve.hearth.design.EmberButton
import com.enve.hearth.design.Hearth
import com.enve.hearth.design.HearthText
import com.enve.hearth.design.QuietButton
import com.enve.hearth.design.hearthDisplay
import com.enve.hearth.design.hearthUI

@Composable
internal fun rememberSeriesContinuation(
    component: ProfileRuntimeComponent,
    bookId: String,
    connectionId: String?,
    enabled: Boolean,
): SeriesContinuation? {
    if (!enabled) return null
    val plan by produceState<SeriesContinuation?>(null, component, bookId, connectionId) {
        component.readerSeries(bookId, connectionId).collect { value = it }
    }
    return plan
}

@Composable
internal fun BoxScope.SeriesEndActions(
    continuation: SeriesContinuation?,
    position: ReadNextPosition,
    onContinue: (Book) -> Unit,
    showFinish: Boolean = false,
    finish: @Composable (() -> Unit) -> Unit = {},
) {
    val next = continuation?.next
    var confirming by remember(continuation) { mutableStateOf(false) }
    var dismissed by remember(continuation) { mutableStateOf(false) }
    val open: () -> Unit = {
        if (continuation != null && (continuation.needsConfirmation || continuation.hasIssues)) {
            confirming = true
        } else if (next != null) {
            onContinue(next)
        }
    }
    if (continuation != null && (confirming || next == null && !dismissed && !showFinish)) {
        val close = {
            confirming = false
            dismissed = true
        }
        BackHandler(onBack = close)
        SeriesContinuationPrompt(
            continuation = continuation,
            onContinue = onContinue,
            onDismiss = close,
            modifier = Modifier.align(Alignment.BottomCenter).navigationBarsPadding()
                .padding(bottom = 24.dp, start = Hearth.Spacing.XL, end = Hearth.Spacing.XL),
        )
    } else if (showFinish) {
        finish(open)
    } else if (next != null) {
        val top = position == ReadNextPosition.TOP
        HearthReadNextButton(
            book = next,
            onClick = open,
            modifier = Modifier.align(if (top) Alignment.TopCenter else Alignment.BottomCenter)
                .padding(
                    top = if (top) 108.dp else 0.dp,
                    bottom = if (top) 0.dp else 108.dp,
                    start = Hearth.Spacing.XL,
                    end = Hearth.Spacing.XL,
                ),
        )
    }
}

@Composable
internal fun SeriesContinuationPrompt(
    continuation: SeriesContinuation,
    onContinue: (Book) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = Hearth.palette
    val eink = Hearth.eink
    val still = Hearth.reduceMotion || eink.suppressAnimations
    var visible by remember { mutableStateOf(still) }
    LaunchedEffect(Unit) { visible = true }
    val shape = RoundedCornerShape(if (eink.sharpCorners) 0.dp else Hearth.Radius.Card)
    val accent = if (eink.active) palette.text else palette.ember
    val next = continuation.next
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
                .widthIn(max = 380.dp)
                .border(1.dp, if (eink.active) palette.text else palette.ember.copy(alpha = 0.55f), shape)
                .semantics { liveRegion = LiveRegionMode.Polite },
        ) {
            Column(
                Modifier.verticalScroll(rememberScrollState()).padding(horizontal = Hearth.Spacing.XL, vertical = 18.dp),
                verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.M),
            ) {
                Text("FINISHED", style = HearthText.Overline, color = accent)
                Text(
                    continuation.current.title,
                    style = hearthDisplay(19.sp, FontWeight.SemiBold),
                    color = palette.text,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                if (next != null) {
                    UpNext(next)
                } else {
                    Text("Nothing else from this series is ready to read.", style = HearthText.Caption, color = palette.textSecondary)
                }
                if (continuation.notes.isNotEmpty()) {
                    Column(verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.XS)) {
                        continuation.notes.forEach { note -> SeriesNote(note) }
                    }
                }
                Row(
                    Modifier.fillMaxWidth().padding(top = Hearth.Spacing.XS),
                    horizontalArrangement = Arrangement.spacedBy(Hearth.Spacing.S),
                ) {
                    QuietButton(if (next == null) "Close" else "Not now", onClick = onDismiss, modifier = Modifier.weight(1f))
                    if (next != null) {
                        EmberButton(continuation.continueLabel, onClick = { onContinue(next) }, modifier = Modifier.weight(1.4f))
                    }
                }
            }
        }
    }
}

@Composable
private fun UpNext(book: Book) {
    val palette = Hearth.palette
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Hearth.Spacing.M)) {
        CoverTile(
            model = book.coverUrl,
            mediaType = book.mediaType,
            title = book.title,
            author = book.author,
            modifier = Modifier.width(52.dp),
        )
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                listOfNotNull("Up next", book.seriesNumber?.takeIf { it.isNotBlank() }?.let { "#$it" }).joinToString(" · "),
                style = hearthUI(11.sp, FontWeight.SemiBold),
                color = if (Hearth.eink.monochrome) palette.text else palette.ember,
            )
            Text(book.title, style = hearthUI(15.sp, FontWeight.SemiBold), color = palette.text, maxLines = 2, overflow = TextOverflow.Ellipsis)
            book.author?.takeIf { it.isNotBlank() }?.let {
                Text(it, style = HearthText.Caption, color = palette.textSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

@Composable
private fun SeriesNote(text: String) {
    val palette = Hearth.palette
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Hearth.Spacing.S)) {
        Box(Modifier.size(5.dp).clip(CircleShape).background(if (Hearth.eink.active) palette.text else palette.textTertiary))
        Text(text, style = HearthText.Caption, color = palette.textSecondary)
    }
}

package com.enve.app.ui.screens.reader

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.enve.app.data.reader.ReaderPlace
import com.enve.core.data.model.ReaderAnnotation
import com.enve.hearth.design.Hearth
import com.enve.hearth.design.HearthPalette
import com.enve.hearth.design.HearthText
import com.enve.hearth.design.parseHexColor
import kotlin.math.roundToInt

internal val ReaderPlaceSaver = listSaver<ReaderPlace?, Any>(
    save = { place -> place?.let { listOf(it.locatorJson, it.progression, it.label, it.savedAt) }.orEmpty() },
    restore = { values ->
        if (values.size == 4) ReaderPlace(values[0] as String, values[1] as Double, values[2] as String, values[3] as Long) else null
    },
)

internal fun pinTitle(place: ReaderPlace): String =
    place.label.trim().ifBlank { "${(place.progression * 100).roundToInt()}%" }

internal fun ReaderAnnotation.ribbonColor(palette: HearthPalette, monochrome: Boolean): Color =
    if (monochrome) palette.text else parseHexColor(colorHex) ?: palette.ember

private fun silkRibbonPath(left: Float, ribbonWidth: Float, ribbonHeight: Float): Path {
    val notch = ribbonWidth * 0.45f
    return Path().apply {
        moveTo(left, 0f)
        lineTo(left + ribbonWidth, 0f)
        lineTo(left + ribbonWidth, ribbonHeight)
        lineTo(left + ribbonWidth / 2f, ribbonHeight - notch)
        lineTo(left, ribbonHeight)
        close()
    }
}

internal fun DrawScope.drawSilkRibbon(color: Color, outline: Color, left: Float, ribbonWidth: Float, ribbonHeight: Float) {
    val path = silkRibbonPath(left, ribbonWidth, ribbonHeight)
    drawPath(path, color)
    drawPath(path, outline, style = Stroke(1.dp.toPx()))
}

internal object ReaderSilkPull {
    fun reach(pullPx: Float, thresholdPx: Float): Float =
        if (thresholdPx <= 0f) 0f else (pullPx / thresholdPx).coerceIn(0f, 1f)

    fun commits(pullPx: Float, thresholdPx: Float): Boolean = thresholdPx > 0f && pullPx >= thresholdPx
}

@Composable
internal fun ReaderSilkBookmark(
    mark: ReaderAnnotation?,
    currentPage: Int,
    onRemove: (ReaderAnnotation) -> Unit,
    modifier: Modifier = Modifier,
    offerAdd: Boolean = false,
    onAdd: (() -> Unit)? = null,
) {
    val palette = Hearth.palette
    val eink = Hearth.eink
    val reduceMotion = Hearth.reduceMotion
    val previousPage = remember { mutableIntStateOf(currentPage) }
    val turnedForward = currentPage >= previousPage.intValue
    val lastMark = remember { mutableStateOf(mark) }
    SideEffect {
        previousPage.intValue = currentPage
        if (mark != null) lastMark.value = mark
    }
    Box(modifier) {
        AnimatedVisibility(
            visible = mark != null,
            enter = when {
                eink.suppressAnimations -> EnterTransition.None
                reduceMotion -> fadeIn()
                else -> slideInVertically(tween(Hearth.Motion.Smooth)) { -it } + fadeIn(tween(Hearth.Motion.Snappy))
            },
            exit = when {
                eink.suppressAnimations -> ExitTransition.None
                reduceMotion -> fadeOut()
                else -> slideOutHorizontally(tween(Hearth.Motion.Smooth)) { if (turnedForward) -it * SILK_EXIT_SPAN else it * SILK_EXIT_SPAN } +
                    fadeOut(tween(Hearth.Motion.Smooth))
            },
        ) {
            val ribbon = mark ?: lastMark.value ?: return@AnimatedVisibility
            val color = ribbon.ribbonColor(palette, eink.monochrome)
            Box(
                Modifier
                    .clickable(role = Role.Button, onClickLabel = "Remove bookmark") { onRemove(ribbon) }
                    .semantics { contentDescription = "Bookmarked page" }
                    .drawBehind {
                        val width = SILK_WIDTH.toPx()
                        drawSilkRibbon(color, palette.hairline, (size.width - width) / 2f, width, size.height - SILK_TAIL_GAP.toPx())
                    }
                    .statusBarsPadding()
                    .size(width = SILK_TOUCH_WIDTH, height = SILK_HEIGHT),
            )
        }
        if (onAdd != null) {
            AnimatedVisibility(
                visible = mark == null && offerAdd,
                enter = if (eink.suppressAnimations) EnterTransition.None else fadeIn(tween(Hearth.Motion.Snappy)),
                exit = if (eink.suppressAnimations) ExitTransition.None else fadeOut(tween(Hearth.Motion.Snappy)),
            ) {
                ReaderSilkPullTab(onAdd)
            }
        }
    }
}

@Composable
private fun ReaderSilkPullTab(onAdd: () -> Unit) {
    val palette = Hearth.palette
    val eink = Hearth.eink
    val haptics = rememberReaderHaptics()
    val latestAdd by rememberUpdatedState(onAdd)
    var pull by remember { mutableFloatStateOf(0f) }
    var armed by remember { mutableStateOf(false) }
    val tint = if (eink.monochrome) palette.text else palette.ember
    val add = {
        haptics.bookmark()
        latestAdd()
    }
    Box(
        Modifier
            .clickable(role = Role.Button, onClickLabel = "Bookmark this page", onClick = add)
            .semantics { contentDescription = "Add bookmark. Tap, or pull the ribbon down." }
            .pointerInput(Unit) {
                val threshold = SILK_PULL_DISTANCE.toPx()
                detectVerticalDragGestures(
                    onDragStart = { pull = 0f; armed = false },
                    onDragEnd = {
                        if (ReaderSilkPull.commits(pull, threshold)) add()
                        pull = 0f
                        armed = false
                    },
                    onDragCancel = { pull = 0f; armed = false },
                ) { change, dragAmount ->
                    change.consume()
                    pull = (pull + dragAmount).coerceIn(0f, threshold * SILK_PULL_OVERSHOOT)
                    val reached = ReaderSilkPull.commits(pull, threshold)
                    if (reached != armed) {
                        armed = reached
                        if (reached) haptics.tick()
                    }
                }
            }
            .drawBehind {
                val width = SILK_WIDTH.toPx()
                val rest = size.height - SILK_TAIL_GAP.toPx()
                val reach = ReaderSilkPull.reach(pull, SILK_PULL_DISTANCE.toPx())
                val length = rest * SILK_GHOST_LENGTH + rest * (1f - SILK_GHOST_LENGTH) * reach + pull * SILK_PULL_STRETCH
                val path = silkRibbonPath((size.width - width) / 2f, width, length)
                if (armed) drawPath(path, tint)
                drawPath(
                    path,
                    tint,
                    style = Stroke(
                        width = 1.5.dp.toPx(),
                        pathEffect = if (armed) null else PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 3.dp.toPx())),
                    ),
                )
            }
            .statusBarsPadding()
            .size(width = SILK_TOUCH_WIDTH, height = SILK_HEIGHT),
    )
}

@Composable
internal fun ReaderHoldPin(
    place: ReaderPlace,
    onReturn: () -> Unit,
    onClear: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = Hearth.palette
    val eink = Hearth.eink
    val shape = RoundedCornerShape(if (eink.sharpCorners) 0.dp else Hearth.Radius.Bar)
    Row(
        modifier
            .then(if (eink.borderInsteadOfShadow) Modifier else Modifier.shadow(6.dp, shape, clip = false))
            .background(palette.bgElevated, shape)
            .border(1.dp, palette.hairline, shape)
            .clip(shape),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            Modifier
                .clickable(role = Role.Button, onClick = onReturn)
                .heightIn(min = 48.dp)
                .padding(start = Hearth.Spacing.M, end = Hearth.Spacing.S),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Hearth.Spacing.S),
        ) {
            Icon(
                Icons.Outlined.PushPin,
                contentDescription = null,
                tint = if (eink.monochrome) palette.text else palette.ember,
                modifier = Modifier.size(18.dp),
            )
            Text(
                "Back to ${pinTitle(place)}",
                style = HearthText.Label,
                color = palette.text,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.widthIn(max = 220.dp),
            )
        }
        Box(
            Modifier.size(48.dp).clickable(role = Role.Button, onClick = onClear),
            contentAlignment = Alignment.Center,
        ) {
            Icon(Icons.Outlined.Close, "Clear saved place", tint = palette.textSecondary, modifier = Modifier.size(18.dp))
        }
    }
}

private const val SILK_EXIT_SPAN = 16
private val SILK_WIDTH = 18.dp
private val SILK_TOUCH_WIDTH = 48.dp
private val SILK_HEIGHT = 40.dp
private val SILK_TAIL_GAP = 4.dp
private val SILK_PULL_DISTANCE = 48.dp
private const val SILK_PULL_OVERSHOOT = 1.4f
private const val SILK_PULL_STRETCH = 0.5f
private const val SILK_GHOST_LENGTH = 0.55f

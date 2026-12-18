package com.enve.app.ui.screens.reader

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import com.enve.core.data.local.ReaderPageTurnStyle
import com.enve.hearth.design.Hearth
import com.enve.hearth.design.HearthChip
import com.enve.hearth.design.HearthText
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

internal enum class ReaderTurnSample(val label: String) {
    SLIDE("Slide"),
    CURL("Curl"),
    SCROLL("Scroll"),
    ;

    companion object {
        fun of(style: ReaderPageTurnStyle, scroll: Boolean): ReaderTurnSample = when {
            scroll -> SCROLL
            style == ReaderPageTurnStyle.CURL -> CURL
            else -> SLIDE
        }
    }
}

internal object ReaderTurnSamplerMath {
    fun target(page: Int, forward: Boolean, pageCount: Int): Int? =
        (if (forward) page + 1 else page - 1).takeIf { it in 0 until pageCount }

    fun dragProgress(dragged: Float, width: Float): Float = if (width <= 0f) 0f else (abs(dragged) / width).coerceIn(0f, 1f)

    fun commits(progress: Float): Boolean = progress >= COMMIT_PROGRESS

    fun foldTop(width: Float, progress: Float): Float = width * (1f - progress) + width * TILT * sin(PI.toFloat() * progress)

    fun foldBottom(width: Float, progress: Float): Float = width * (1f - progress) - width * TILT * sin(PI.toFloat() * progress)

    private const val COMMIT_PROGRESS = 0.3f
    private const val TILT = 0.12f
}

@Composable
internal fun ReaderTurnSampler(
    style: ReaderPageTurnStyle,
    scroll: Boolean,
    onApply: (ReaderTurnSample) -> Unit,
) {
    val palette = Hearth.palette
    val eink = Hearth.eink
    val quiet = eink.suppressAnimations || Hearth.reduceMotion
    val applied = ReaderTurnSample.of(style, scroll)
    var sample by remember(applied) { mutableStateOf(applied) }
    val shape = RoundedCornerShape(if (eink.sharpCorners) 0.dp else Hearth.Radius.Inner)
    Column(verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.S)) {
        Text("Try a turn", style = HearthText.Label, color = palette.text)
        Row(horizontalArrangement = Arrangement.spacedBy(Hearth.Spacing.S)) {
            ReaderTurnSample.entries.forEach { option ->
                HearthChip(option.label, selected = sample == option, onClick = { sample = option })
            }
        }
        Box(
            Modifier
                .fillMaxWidth()
                .height(SAMPLER_HEIGHT)
                .clip(shape)
                .border(1.dp, palette.hairline, shape)
                .background(palette.bg),
        ) {
            if (sample == ReaderTurnSample.SCROLL) ScrollSample(quiet) else PagedSample(sample == ReaderTurnSample.CURL, quiet)
        }
        Row {
            Text(
                if (quiet) "Turns are instant with reduced motion or e-ink." else "Tap a side or drag the page.",
                style = HearthText.Caption,
                color = palette.textSecondary,
                modifier = Modifier.weight(1f).padding(top = Hearth.Spacing.S),
            )
            if (sample != applied) {
                TextButton(onClick = { onApply(sample) }) {
                    Text("Use ${sample.label.lowercase()}", style = HearthText.Label, color = if (eink.monochrome) palette.text else palette.ember)
                }
            }
        }
    }
}

@Composable
private fun PagedSample(curl: Boolean, quiet: Boolean) {
    val palette = Hearth.palette
    val scope = rememberCoroutineScope()
    var page by remember { mutableIntStateOf(0) }
    var forward by remember { mutableStateOf(true) }
    val turn = remember { Animatable(0f) }
    val target = ReaderTurnSamplerMath.target(page, forward, SAMPLE_PAGES.size)

    fun finish(commit: Boolean) {
        scope.launch {
            if (commit && quiet) {
                turn.snapTo(0f)
                ReaderTurnSamplerMath.target(page, forward, SAMPLE_PAGES.size)?.let { page = it }
                return@launch
            }
            turn.animateTo(if (commit) 1f else 0f, tween(Hearth.Motion.Smooth))
            if (commit) {
                ReaderTurnSamplerMath.target(page, forward, SAMPLE_PAGES.size)?.let { page = it }
                turn.snapTo(0f)
            }
        }
    }

    fun turnTo(next: Boolean) {
        if (turn.isRunning) return
        forward = next
        if (ReaderTurnSamplerMath.target(page, next, SAMPLE_PAGES.size) != null) finish(commit = true)
    }

    BoxWithConstraints(
        Modifier
            .fillMaxSize()
            .semantics {
                contentDescription = if (curl) "Page curl sample" else "Slide sample"
                stateDescription = "Page ${page + 1} of ${SAMPLE_PAGES.size}"
                customActions = listOf(
                    CustomAccessibilityAction("Next page") { turnTo(true); true },
                    CustomAccessibilityAction("Previous page") { turnTo(false); true },
                )
            }
            .pointerInput(quiet) {
                detectTapGestures { offset -> turnTo(offset.x > size.width / 2f) }
            }
            .pointerInput(quiet) {
                var dragged = 0f
                detectHorizontalDragGestures(
                    onDragStart = { dragged = 0f },
                    onDragEnd = {
                        val progress = ReaderTurnSamplerMath.dragProgress(dragged, size.width.toFloat())
                        finish(ReaderTurnSamplerMath.target(page, forward, SAMPLE_PAGES.size) != null && ReaderTurnSamplerMath.commits(progress))
                    },
                    onDragCancel = { finish(commit = false) },
                ) { change, amount ->
                    if (turn.isRunning) return@detectHorizontalDragGestures
                    change.consume()
                    dragged += amount
                    forward = dragged < 0f
                    if (quiet || ReaderTurnSamplerMath.target(page, forward, SAMPLE_PAGES.size) == null) return@detectHorizontalDragGestures
                    val progress = ReaderTurnSamplerMath.dragProgress(dragged, size.width.toFloat())
                    scope.launch { turn.snapTo(progress) }
                }
            },
    ) {
        val width = constraints.maxWidth.toFloat()
        if (turn.value > 0f && target != null) SamplePage(target)
        Box(
            Modifier
                .fillMaxSize()
                .then(
                    if (curl) {
                        Modifier.drawWithContent { drawCurl(turn.value, forward, palette.bgElevated) }
                    } else {
                        Modifier.graphicsLayer { translationX = (if (forward) -1f else 1f) * turn.value * width }
                    },
                ),
        ) {
            SamplePage(page)
        }
    }
}

private fun ContentDrawScope.drawCurl(progress: Float, forward: Boolean, paper: Color) {
    if (progress <= 0f) {
        drawContent()
        return
    }
    val width = size.width
    val height = size.height
    fun x(value: Float) = if (forward) value else width - value
    val top = ReaderTurnSamplerMath.foldTop(width, progress)
    val bottom = ReaderTurnSamplerMath.foldBottom(width, progress)
    val front = Path().apply {
        moveTo(x(0f), 0f)
        lineTo(x(top), 0f)
        lineTo(x(bottom), height)
        lineTo(x(0f), height)
        close()
    }
    val flap = Path().apply {
        moveTo(x(top), 0f)
        lineTo(x(bottom), height)
        lineTo(x(2f * bottom - width), height)
        lineTo(x(2f * top - width), 0f)
        close()
    }
    val fold = (top + bottom) / 2f
    val shadow = SHADOW_WIDTH.toPx()
    drawRect(
        Brush.horizontalGradient(
            listOf(Color.Black.copy(alpha = SHADOW_ALPHA), Color.Transparent),
            startX = x(fold),
            endX = x(fold + shadow),
        ),
    )
    clipPath(front) { this@drawCurl.drawContent() }
    drawPath(flap, paper)
    drawPath(
        flap,
        Brush.horizontalGradient(
            listOf(Color.Black.copy(alpha = FLAP_SHADE_ALPHA), Color.Transparent),
            startX = x(fold),
            endX = x(fold - shadow * 2f),
        ),
    )
    drawLine(Color.Black.copy(alpha = FLAP_SHADE_ALPHA), Offset(x(top), 0f), Offset(x(bottom), height), 1.dp.toPx())
}

@Composable
private fun ScrollSample(quiet: Boolean) {
    val palette = Hearth.palette
    val scope = rememberCoroutineScope()
    val scroll = rememberScrollState()
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val step = constraints.maxHeight * SCROLL_STEP
        Column(
            Modifier
                .fillMaxSize()
                .semantics { contentDescription = "Scrolling sample" }
                .pointerInput(quiet) {
                    detectTapGestures { offset ->
                        val distance = if (offset.y > size.height / 2f) step else -step
                        scope.launch { if (quiet) scroll.scrollBy(distance) else scroll.animateScrollBy(distance) }
                    }
                }
                .verticalScroll(scroll)
                .padding(Hearth.Spacing.M),
            verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.S),
        ) {
            SAMPLE_PAGES.forEach { text -> Text(text, style = HearthText.Body, color = palette.text) }
        }
    }
}

@Composable
private fun SamplePage(index: Int) {
    val palette = Hearth.palette
    Column(
        Modifier
            .fillMaxSize()
            .background(palette.bg)
            .padding(Hearth.Spacing.M),
    ) {
        Text(SAMPLE_PAGES[index], style = HearthText.Body, color = palette.text, maxLines = SAMPLE_LINES)
        Spacer(Modifier.weight(1f))
        Text("${index + 1}", style = HearthText.Caption, color = palette.textTertiary, modifier = Modifier.align(Alignment.CenterHorizontally))
    }
}

private val SAMPLE_PAGES = listOf(
    "The lamp hissed once and settled. Mara turned the map toward the window, where the harbour lights were coming on one by one.",
    "Somewhere below, a bell marked the hour. She traced the coastline with one finger and stopped at the inlet nobody had charted.",
    "By morning the tide had gone out further than anyone remembered, and the path across the sand lay open to the island.",
)
private val SAMPLER_HEIGHT = 140.dp
private val SHADOW_WIDTH = 18.dp
private const val SHADOW_ALPHA = 0.18f
private const val FLAP_SHADE_ALPHA = 0.12f
private const val SCROLL_STEP = 0.8f
private const val SAMPLE_LINES = 4

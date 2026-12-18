package com.enve.hearth.design

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

enum class CoverBinding { Flat, Standard, Featured }

@Immutable
internal class CoverPressLift(val amount: State<Float>, val origin: State<Offset?>)

@Composable
internal fun rememberCoverPressLift(source: InteractionSource?): CoverPressLift? {
    if (source == null || Hearth.eink.suppressAnimations || Hearth.reduceMotion) return null
    var pressed by remember(source) { mutableStateOf(false) }
    var cancelled by remember(source) { mutableStateOf(false) }
    val origin = remember(source) { mutableStateOf<Offset?>(null) }
    LaunchedEffect(source) {
        source.interactions.collect { interaction ->
            when (interaction) {
                is PressInteraction.Press -> {
                    origin.value = interaction.pressPosition
                    cancelled = false
                    pressed = true
                }
                is PressInteraction.Release -> pressed = false
                is PressInteraction.Cancel -> {
                    cancelled = true
                    pressed = false
                }
            }
        }
    }
    val amount = animateFloatAsState(
        targetValue = if (pressed) 1f else 0f,
        animationSpec = when {
            pressed -> spring(dampingRatio = 0.75f, stiffness = Spring.StiffnessMediumLow)
            cancelled -> tween(durationMillis = 90)
            else -> spring(dampingRatio = 0.6f, stiffness = Spring.StiffnessMedium)
        },
        label = "coverPressLift",
    )
    return remember(source, amount) { CoverPressLift(amount, origin) }
}

internal fun Modifier.coverPressLift(lift: CoverPressLift?): Modifier =
    if (lift == null) this else graphicsLayer {
        val amount = lift.amount.value
        if (amount == 0f) return@graphicsLayer
        val origin = lift.origin.value
        val towardX = origin?.let { (it.x / size.width).coerceIn(0f, 1f) - 0.5f } ?: 0f
        val towardY = origin?.let { (it.y / size.height).coerceIn(0f, 1f) - 0.5f } ?: 0f
        rotationY = towardX * PRESS_TILT_DEGREES * amount
        rotationX = -towardY * PRESS_TILT_DEGREES * amount
        val scale = 1f + PRESS_LIFT_SCALE * amount
        scaleX = scale
        scaleY = scale
        translationY = -4.dp.toPx() * amount
        cameraDistance = 14f * density
    }

internal fun Modifier.coverBindingBehind(
    binding: CoverBinding,
    bound: Boolean,
    palette: HearthPalette,
    eink: HearthEink,
): Modifier {
    if (binding != CoverBinding.Featured || eink.active) return this
    return drawBehind {
        val corner = CornerRadius(Hearth.Radius.Cover.toPx())
        if (bound && !palette.decorated) {
            val edge = (size.width * 0.02f).coerceIn(1.dp.toPx(), 2.5.dp.toPx())
            listOf(edge * 2f, edge).forEach { offset ->
                val topLeft = Offset(offset, offset * 0.6f)
                drawRoundRect(palette.bgElevated, topLeft = topLeft, size = size, cornerRadius = corner)
                drawRoundRect(palette.hairline, topLeft = topLeft, size = size, cornerRadius = corner, style = Stroke(0.75.dp.toPx()))
            }
        }
        if (!eink.suppressGradients) {
            val center = Offset(size.width / 2f, size.height + 2.dp.toPx())
            val radius = size.width * 0.55f
            scale(scaleX = 1f, scaleY = 0.16f, pivot = center) {
                drawCircle(
                    Brush.radialGradient(
                        0f to Color.Black.copy(alpha = 0.34f),
                        1f to Color.Transparent,
                        center = center,
                        radius = radius,
                    ),
                    radius = radius,
                    center = center,
                )
            }
        }
    }
}

internal fun Modifier.coverSpine(binding: CoverBinding, bound: Boolean, eink: HearthEink): Modifier {
    if (binding == CoverBinding.Flat || !bound || eink.suppressGradients) return this
    val strength = if (binding == CoverBinding.Featured) 1f else 0.7f
    return drawWithContent {
        drawContent()
        val band = (size.width * 0.075f).coerceAtLeast(3.dp.toPx())
        drawRect(
            Brush.horizontalGradient(
                0f to Color.Black.copy(alpha = 0.16f * strength),
                0.3f to Color.White.copy(alpha = 0.18f * strength),
                0.48f to Color.Black.copy(alpha = 0.24f * strength),
                0.62f to Color.White.copy(alpha = 0.1f * strength),
                1f to Color.Transparent,
                endX = band,
            ),
            size = Size(band, size.height),
        )
    }
}

@Composable
fun DesignedCover(title: String, author: String?, modifier: Modifier = Modifier) {
    val palette = Hearth.palette
    val eink = Hearth.eink
    val colors = remember(title, author, eink.active, palette) {
        if (eink.active) DesignedCoverColors(palette.bgElevated, palette.text, palette.text, palette.text.copy(alpha = 0.12f))
        else designedCoverColors(title, author)
    }
    BoxWithConstraints(modifier.fillMaxSize().background(colors.ground).clearAndSetSemantics { }) {
        val width = maxWidth.value
        Box(
            Modifier
                .fillMaxHeight()
                .width(maxWidth * 0.07f)
                .background(colors.spine),
        )
        if (maxWidth < 64.dp) {
            Text(
                title.trim().firstOrNull()?.uppercase() ?: "",
                style = hearthDisplay((width * 0.46f).sp, FontWeight.Bold),
                color = colors.ink,
                modifier = Modifier.align(Alignment.Center),
            )
        } else Column(
            Modifier
                .fillMaxSize()
                .padding(start = maxWidth * 0.14f, end = maxWidth * 0.09f, top = maxHeight * 0.1f, bottom = maxHeight * 0.08f),
            verticalArrangement = Arrangement.spacedBy(maxHeight * 0.035f),
        ) {
            Text(
                title,
                style = hearthDisplay((width * 0.115f).coerceIn(9f, 24f).sp, FontWeight.Bold),
                color = colors.ink,
                maxLines = 4,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Start,
            )
            Box(
                Modifier
                    .width((width * 0.18f).dp)
                    .height(if (width < 110f) 1.dp else 1.5.dp)
                    .background(colors.rule),
            )
            Spacer(Modifier.weight(1f))
            author?.takeIf(String::isNotBlank)?.let {
                Text(
                    it.uppercase(),
                    style = hearthUI((width * 0.06f).coerceIn(7f, 12f).sp, FontWeight.SemiBold),
                    color = colors.ink.copy(alpha = 0.82f),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}

@Immutable
private data class DesignedCoverColors(val ground: Color, val ink: Color, val rule: Color, val spine: Color)

private fun designedCoverColors(title: String, author: String?): DesignedCoverColors {
    val seed = "${title.trim().lowercase()}|${author?.trim()?.lowercase().orEmpty()}".hashCode()
    val hue = Math.floorMod(seed, 360).toFloat()
    val saturation = 0.28f + Math.floorMod(seed shr 9, 18) / 100f
    val lightness = 0.24f + Math.floorMod(seed shr 17, 10) / 100f
    return DesignedCoverColors(
        ground = Color.hsl(hue, saturation, lightness),
        ink = Color.hsl(hue, 0.3f, 0.93f),
        rule = Color.hsl((hue + 32f) % 360f, 0.6f, 0.64f),
        spine = Color.hsl(hue, saturation, (lightness - 0.08f).coerceAtLeast(0.08f)),
    )
}

private const val PRESS_TILT_DEGREES = 8f
private const val PRESS_LIFT_SCALE = 0.035f

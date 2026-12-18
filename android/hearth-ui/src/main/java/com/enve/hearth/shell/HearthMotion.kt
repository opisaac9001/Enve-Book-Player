package com.enve.hearth.shell

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import com.enve.hearth.design.Hearth

internal enum class HearthMotion {
    Full,
    Fades,
    Instant,
    ;

    val carriesCovers: Boolean get() = this == Full

    fun fadeEnter(): EnterTransition = if (this == Instant) EnterTransition.None else fadeIn(tween(FADE_IN_MS))

    fun fadeExit(): ExitTransition = if (this == Instant) ExitTransition.None else fadeOut(tween(FADE_OUT_MS))

    fun deeperEnter(rtl: Boolean): EnterTransition = when (this) {
        Full -> slideInHorizontally(tween(SLIDE_MS)) { width -> deeperShift(width, rtl) } + fadeIn(tween(FADE_IN_MS))
        Fades -> fadeIn(tween(FADE_IN_MS))
        Instant -> EnterTransition.None
    }

    fun deeperExit(rtl: Boolean): ExitTransition = when (this) {
        Full -> slideOutHorizontally(tween(SLIDE_MS)) { width -> deeperShift(width, rtl) } + fadeOut(tween(FADE_OUT_MS))
        Fades -> fadeOut(tween(FADE_OUT_MS))
        Instant -> ExitTransition.None
    }

    fun playerEnter(): EnterTransition = when (this) {
        Full -> fadeIn(tween(FADE_IN_MS)) + slideInVertically(tween(SLIDE_MS)) { it / PLAYER_RISE_FRACTION }
        Fades -> fadeIn(tween(FADE_IN_MS))
        Instant -> EnterTransition.None
    }

    fun playerExit(): ExitTransition = when (this) {
        Full -> fadeOut(tween(FADE_OUT_MS)) + slideOutVertically(tween(SLIDE_MS)) { it / PLAYER_RISE_FRACTION }
        Fades -> fadeOut(tween(FADE_OUT_MS))
        Instant -> ExitTransition.None
    }

    fun calmEnter(raisePx: Int): EnterTransition = when (this) {
        Full -> fadeIn(tween(CALM_IN_MS)) + slideInVertically(tween(CALM_IN_MS)) { raisePx }
        Fades -> fadeIn(tween(CALM_IN_MS))
        Instant -> EnterTransition.None
    }

    fun calmExit(raisePx: Int): ExitTransition = when (this) {
        Full -> fadeOut(tween(CALM_OUT_MS)) + slideOutVertically(tween(CALM_OUT_MS)) { raisePx / 2 }
        Fades -> fadeOut(tween(CALM_OUT_MS))
        Instant -> ExitTransition.None
    }

    companion object {
        fun of(suppressAnimations: Boolean, reduceMotion: Boolean): HearthMotion = when {
            suppressAnimations -> Instant
            reduceMotion -> Fades
            else -> Full
        }
    }
}

internal fun deeperShift(width: Int, rtl: Boolean): Int = (if (rtl) -width else width) / DEEPER_SHIFT_FRACTION

@Composable
internal fun rememberHearthMotion(): HearthMotion = HearthMotion.of(Hearth.eink.suppressAnimations, Hearth.reduceMotion)

@Composable
internal fun <T : Any> CalmEntrance(value: T?, modifier: Modifier = Modifier, content: @Composable (T) -> Unit) {
    val motion = rememberHearthMotion()
    val raisePx = with(LocalDensity.current) { 10.dp.roundToPx() }
    val sizeTransform = SizeTransform(clip = false).takeIf { motion == HearthMotion.Full }
    AnimatedContent(
        targetState = value,
        modifier = modifier,
        transitionSpec = { motion.calmEnter(raisePx) togetherWith motion.calmExit(raisePx) using sizeTransform },
        contentAlignment = Alignment.BottomCenter,
        label = "calmEntrance",
    ) { current ->
        if (current != null) content(current)
    }
}

private const val FADE_IN_MS = 220
private const val FADE_OUT_MS = 160
private const val SLIDE_MS = 280
private const val CALM_IN_MS = 200
private const val CALM_OUT_MS = 140
private const val DEEPER_SHIFT_FRACTION = 3
private const val PLAYER_RISE_FRACTION = 8

package com.enve.app.ui.screens.reader

import android.os.SystemClock
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.enve.app.data.reader.ReaderStudioProfile
import com.enve.app.viewmodel.ReaderUiState
import com.enve.app.viewmodel.ReaderViewModel
import com.enve.hearth.design.EmberButton
import com.enve.hearth.design.Hearth
import com.enve.hearth.design.HearthText
import com.enve.hearth.design.Overline
import com.enve.hearth.design.QuietButton
import dagger.hilt.android.EntryPointAccessors
import kotlinx.coroutines.delay
import java.time.LocalDateTime
import kotlin.math.PI
import kotlin.math.min
import kotlin.math.sin
import kotlin.random.Random

private const val GLIMPSE_MS = 2_600
private const val GLIMPSE_PARTICLES = 36

internal val LocalReaderSceneAudio = staticCompositionLocalOf<ReaderSceneAudio?> { null }

@Composable
internal fun ReaderSceneHost(
    vm: ReaderViewModel,
    state: ReaderUiState,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val context = LocalContext.current.applicationContext
    val audio = remember(context) {
        ReaderSceneAudio(context, EntryPointAccessors.fromApplication(context, ReaderSceneSoundEntryPoint::class.java).readerSceneSoundStore())
    }
    DisposableEffect(audio) {
        audio.start()
        onDispose(audio::release)
    }
    LifecycleStartEffect(audio) {
        audio.onForeground(true)
        onStopOrDispose { audio.onForeground(false) }
    }
    val speaking = state.ttsPlayback.playing || state.readAlongPlaying || state.liveReadAlongPlaying
    LaunchedEffect(audio, speaking) { audio.onSpeaking(speaking) }

    val tracker = remember { ReaderPageTurnTracker() }
    val tracking = state.isReady && !state.prefs.scroll
    val audible = !state.autoScrollActive && !state.sliderDragging
    LaunchedEffect(audio, state.currentPage, state.totalPages, state.prefs, tracking, audible) {
        tracker.observe(state.currentPage, state.totalPages, state.prefs, tracking, audible, SystemClock.elapsedRealtime())
            ?.let(audio::onPageTurn)
    }

    val profiles by vm.studioProfiles.collectAsStateWithLifecycle()
    val latestPrefs by rememberUpdatedState(state.prefs)
    LaunchedEffect(audio, audio.settings.suggestion, profiles, state.showAppearanceSheet) {
        if (state.showAppearanceSheet) return@LaunchedEffect
        while (true) {
            audio.checkSuggestion(LocalDateTime.now()) { sceneKey -> readerSceneTitle(sceneKey, profiles) }
            delay(60_000L - System.currentTimeMillis() % 60_000L)
        }
    }

    Box(modifier.fillMaxSize()) {
        CompositionLocalProvider(LocalReaderSceneAudio provides audio, content = content)
        audio.glimpse?.let { glimpse ->
            key(glimpse.id) { ReaderWeatherGlimpseOverlay(glimpse, onFinished = { audio.glimpseFinished(glimpse.id) }) }
        }
        ReaderSceneOfferCard(
            offer = audio.offer,
            onAccept = {
                val offer = audio.takeOffer() ?: return@ReaderSceneOfferCard
                ReaderSceneKeys.starterOf(offer.sceneKey)?.let { vm.updatePreferences(it.applied(latestPrefs)) }
                ReaderSceneKeys.profileIdOf(offer.sceneKey)?.let { id -> profiles.firstOrNull { it.id == id } }?.let(vm::applyStudioProfile)
                audio.applyScene(offer.sceneKey)
            },
            onDismiss = audio::dismissOffer,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .padding(horizontal = Hearth.Spacing.XL, vertical = Hearth.Spacing.XL),
        )
    }
}

internal fun readerSceneTitle(sceneKey: String, profiles: List<ReaderStudioProfile>): String? =
    ReaderSceneKeys.starterOf(sceneKey)?.title
        ?: ReaderSceneKeys.profileIdOf(sceneKey)?.let { id -> profiles.firstOrNull { it.id == id }?.name }

@Composable
private fun ReaderSceneOfferCard(
    offer: ReaderSceneOffer?,
    onAccept: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier,
) {
    val palette = Hearth.palette
    val eink = Hearth.eink
    val instant = eink.suppressAnimations || Hearth.reduceMotion
    val shape = RoundedCornerShape(if (eink.sharpCorners) 0.dp else 20.dp)
    AnimatedVisibility(
        visible = offer != null,
        enter = fadeIn(tween(if (instant) 0 else 220)),
        exit = fadeOut(tween(if (instant) 0 else 180)),
        modifier = modifier,
    ) {
        val current = offer ?: return@AnimatedVisibility
        Surface(
            shape = shape,
            color = palette.bgElevated,
            shadowElevation = if (eink.borderInsteadOfShadow) 0.dp else 12.dp,
            modifier = Modifier
                .widthIn(max = 420.dp)
                .border(1.dp, if (eink.active) palette.text else palette.hairline, shape)
                .semantics { liveRegion = LiveRegionMode.Polite },
        ) {
            Column(Modifier.padding(Hearth.Spacing.L), verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.S)) {
                Overline("Evening scene")
                Text("Switch to ${current.title}?", style = HearthText.BookTitle, color = palette.text)
                Text(
                    "Your place stays where it is. Nothing changes and no sound starts until you switch.",
                    style = HearthText.Caption,
                    color = palette.textSecondary,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(Hearth.Spacing.S)) {
                    QuietButton("Not tonight", onClick = onDismiss)
                    EmberButton("Switch", onClick = onAccept)
                }
            }
        }
    }
}

@Composable
private fun ReaderWeatherGlimpseOverlay(glimpse: ReaderWeatherGlimpse, onFinished: () -> Unit) {
    val palette = Hearth.palette
    val suppressed = Hearth.eink.suppressAnimations || Hearth.reduceMotion
    val finished by rememberUpdatedState(onFinished)
    val progress = remember { Animatable(0f) }
    LaunchedEffect(glimpse.id, suppressed) {
        if (!suppressed) progress.animateTo(1f, tween(GLIMPSE_MS, easing = LinearEasing))
        finished()
    }
    if (suppressed) return
    val particles = remember(glimpse.id) {
        val random = Random(glimpse.id)
        List(GLIMPSE_PARTICLES) { Triple(random.nextFloat(), random.nextFloat(), random.nextFloat()) }
    }
    val color = when (glimpse.weather) {
        ReaderWeather.FIRE -> palette.ember
        ReaderWeather.RAIN, ReaderWeather.SEA -> palette.textSecondary
    }
    Canvas(Modifier.fillMaxSize()) {
        val t = progress.value
        val alpha = readerGlimpseAlpha(t)
        if (alpha <= 0f) return@Canvas
        val margin = min(size.width * 0.08f, 40.dp.toPx())
        when (glimpse.weather) {
            ReaderWeather.RAIN -> drawRain(particles, t, margin, color.copy(alpha = 0.55f * alpha))
            ReaderWeather.FIRE -> drawEmbers(particles, t, margin, color.copy(alpha = 0.8f * alpha))
            ReaderWeather.SEA -> drawWaves(t, margin, color.copy(alpha = 0.5f * alpha))
        }
    }
}

private fun DrawScope.marginX(index: Int, fraction: Float, margin: Float): Float =
    if (index % 2 == 0) margin * fraction else size.width - margin * fraction

private fun DrawScope.drawRain(particles: List<Triple<Float, Float, Float>>, t: Float, margin: Float, color: Color) {
    val length = 14.dp.toPx()
    particles.forEachIndexed { index, (x, y, weight) ->
        val top = ((y + t * (1.2f + weight)) % 1f) * size.height
        val left = marginX(index, x, margin)
        drawLine(color, Offset(left, top), Offset(left - length * 0.15f, top + length), strokeWidth = 1.dp.toPx() + weight.dp.toPx(), cap = StrokeCap.Round)
    }
}

private fun DrawScope.drawEmbers(particles: List<Triple<Float, Float, Float>>, t: Float, margin: Float, color: Color) {
    particles.forEachIndexed { index, (x, y, weight) ->
        val rise = (y + t * (0.5f + weight * 0.6f)) % 1f
        val wobble = sin((t * 6f + x * 10f) * PI.toFloat()) * 4.dp.toPx()
        val center = Offset(marginX(index, x, margin) + wobble, size.height * (1f - rise))
        drawCircle(color.copy(alpha = color.alpha * (1f - rise * 0.6f)), radius = 1.5.dp.toPx() + weight * 1.5.dp.toPx(), center = center)
    }
}

private fun DrawScope.drawWaves(t: Float, margin: Float, color: Color) {
    val stroke = Stroke(width = 1.5.dp.toPx(), cap = StrokeCap.Round)
    val amplitude = margin * 0.18f
    val wavelength = 80.dp.toPx()
    repeat(3) { line ->
        val baseline = size.height - margin * (0.3f + line * 0.25f)
        val phase = (t * 2f + line * 0.33f) * 2f * PI.toFloat()
        val path = Path().apply {
            var x = 0f
            moveTo(x, baseline)
            while (x <= size.width) {
                lineTo(x, baseline + sin(x / wavelength * 2f * PI.toFloat() + phase) * amplitude)
                x += 6.dp.toPx()
            }
        }
        drawPath(path, color.copy(alpha = color.alpha * (1f - line * 0.25f)), style = stroke)
    }
}

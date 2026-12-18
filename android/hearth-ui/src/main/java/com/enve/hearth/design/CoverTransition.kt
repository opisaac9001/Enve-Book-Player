package com.enve.hearth.design

import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.BoundsTransform
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier

fun bookCoverFlightKey(bookKey: String): String = "book:$bookKey"

fun playerCoverFlightKey(bookKey: String): String = "player:$bookKey"

@Immutable
class CoverFlightOrigin(val openBookKey: String?, val launch: (bookKey: String) -> Unit)

val LocalCoverFlightOrigin = compositionLocalOf<CoverFlightOrigin?> { null }

@Immutable
internal sealed interface CoverFlightRole {
    data class Source(val visible: Boolean) : CoverFlightRole
    class Destination(val scope: AnimatedVisibilityScope) : CoverFlightRole
}

@Immutable
internal class CoverFlight(val key: String, val model: Any?, val title: String?, val role: CoverFlightRole) {
    fun matches(model: Any?, title: String?): Boolean = this.model == model && this.title == title
}

@Immutable
private class CoverFlightStageState(val scope: AnimatedVisibilityScope, val key: String)

@OptIn(ExperimentalSharedTransitionApi::class)
private val LocalCoverFlightHost = staticCompositionLocalOf<SharedTransitionScope?> { null }
private val LocalCoverFlightStage = compositionLocalOf<CoverFlightStageState?> { null }
private val LocalCoverFlight = compositionLocalOf<CoverFlight?> { null }

@OptIn(ExperimentalSharedTransitionApi::class)
private val CoverFlightBounds = BoundsTransform { _, _ ->
    spring(dampingRatio = 0.86f, stiffness = Spring.StiffnessMediumLow)
}

@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
fun CoverFlightLayout(enabled: Boolean, content: @Composable () -> Unit) {
    SharedTransitionLayout(Modifier.fillMaxSize()) {
        CompositionLocalProvider(LocalCoverFlightHost provides takeIf { enabled }, content = content)
    }
}

@Composable
fun CoverFlightStage(scope: AnimatedVisibilityScope, key: String?, content: @Composable () -> Unit) {
    val stage = remember(scope, key) { key?.let { CoverFlightStageState(scope, it) } }
    CompositionLocalProvider(LocalCoverFlightStage provides stage, content = content)
}

@Composable
fun CoverFlightTarget(key: String?, model: Any?, title: String?, content: @Composable () -> Unit) {
    val stage = LocalCoverFlightStage.current
    val flight = remember(stage, key, model, title) {
        stage?.takeIf { key != null && it.key == key }?.let {
            CoverFlight(it.key, model, title, CoverFlightRole.Destination(it.scope))
        }
    }
    CompositionLocalProvider(LocalCoverFlight provides flight, content = content)
}

@Composable
fun CoverFlightSource(key: String, model: Any?, title: String?, visible: Boolean, content: @Composable () -> Unit) {
    val flight = remember(key, model, title, visible) { CoverFlight(key, model, title, CoverFlightRole.Source(visible)) }
    CompositionLocalProvider(LocalCoverFlight provides flight, content = content)
}

@Composable
internal fun Modifier.coverFlight(model: Any?, title: String?): Modifier {
    val flight = LocalCoverFlight.current?.takeIf { it.matches(model, title) } ?: return this
    return coverFlight(flight.key, flight.role)
}

@Composable
fun Modifier.coverFlightSource(key: String, visible: Boolean): Modifier =
    coverFlight(key, CoverFlightRole.Source(visible))

@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
private fun Modifier.coverFlight(key: String, role: CoverFlightRole): Modifier {
    val host = LocalCoverFlightHost.current ?: return this
    return with(host) {
        val state = rememberSharedContentState(key)
        when (role) {
            is CoverFlightRole.Source -> sharedElementWithCallerManagedVisibility(
                sharedContentState = state,
                visible = role.visible,
                boundsTransform = CoverFlightBounds,
            )
            is CoverFlightRole.Destination -> sharedElement(
                sharedContentState = state,
                animatedVisibilityScope = role.scope,
                boundsTransform = CoverFlightBounds,
            )
        }
    }
}

package com.enve.hearth.player

import android.content.Context
import android.os.Build
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.MenuBook
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.MyLocation
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.BlurredEdgeTreatment
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.enve.engine.playback.PlayerReadAloudState
import com.enve.engine.playback.ReadAloudLyricLine
import com.enve.hearth.design.Hearth
import com.enve.hearth.design.HearthText
import com.enve.hearth.design.hearthDisplay
import com.enve.hearth.design.hearthUI
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

private const val DISPLAY_PREFS = "read_aloud_display"
private const val KEY_UPCOMING = "upcoming"
private const val KEY_PLACEMENT = "placement"

private enum class ReadAloudUpcoming(val label: String) {
    SHOW("Show"),
    FADE("Fade"),
    BLUR("Blur"),
    HIDE("Hide"),
}

private enum class ReadAloudPlacement(val label: String, val anchor: Float, val fadeTop: Float, val fadeBottom: Float) {
    TOP("Top", 0.2f, 0.1f, 0.7f),
    MIDDLE("Middle", 0.5f, 0.3f, 0.7f),
    BOTTOM("Bottom", 0.78f, 0.3f, 0.9f),
}

private data class ReadAloudDisplay(
    val upcoming: ReadAloudUpcoming = ReadAloudUpcoming.SHOW,
    val placement: ReadAloudPlacement = ReadAloudPlacement.MIDDLE,
)

private class ReadAloudDisplayPrefs(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(DISPLAY_PREFS, Context.MODE_PRIVATE)

    fun load() = ReadAloudDisplay(
        upcoming = enumOrDefault(prefs.getString(KEY_UPCOMING, null), ReadAloudUpcoming.SHOW),
        placement = enumOrDefault(prefs.getString(KEY_PLACEMENT, null), ReadAloudPlacement.MIDDLE),
    )

    fun save(display: ReadAloudDisplay) {
        prefs.edit()
            .putString(KEY_UPCOMING, display.upcoming.name)
            .putString(KEY_PLACEMENT, display.placement.name)
            .apply()
    }
}

private inline fun <reified T : Enum<T>> enumOrDefault(name: String?, default: T): T =
    enumValues<T>().firstOrNull { it.name == name } ?: default

private class ScrollGuard {
    var depth = 0
}

@Composable
fun PlayerReadAloudLyrics(
    state: PlayerReadAloudState,
    onSeek: (ReadAloudLyricLine) -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = Hearth.palette
    val eink = Hearth.eink
    val shape = RoundedCornerShape(if (eink.sharpCorners) 0.dp else Hearth.Radius.Cover)
    val context = LocalContext.current
    val prefs = remember(context) { ReadAloudDisplayPrefs(context) }
    var display by remember(prefs) { mutableStateOf(prefs.load()) }

    BoxWithConstraints(
        modifier
            .clip(shape)
            .background(if (eink.active) palette.bgElevated else palette.bgElevated.copy(alpha = 0.72f))
            .then(if (eink.active) Modifier else Modifier.background(palette.ember.copy(alpha = 0.12f)))
            .then(
                if (eink.borderInsteadOfShadow) {
                    Modifier.border(1.5.dp, palette.text, shape)
                } else {
                    Modifier.border(1.dp, palette.hairline.copy(alpha = 0.7f), shape)
                },
            )
            .testTag("Player.ReadMode"),
        contentAlignment = Alignment.Center,
    ) {
        if (state.lines.isEmpty()) {
            Column(
                Modifier.padding(horizontal = Hearth.Spacing.XXL),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.S),
            ) {
                Icon(
                    Icons.AutoMirrored.Outlined.MenuBook,
                    contentDescription = null,
                    tint = palette.textSecondary.copy(alpha = 0.5f),
                    modifier = Modifier.size(22.dp),
                )
                Text(
                    state.error ?: if (state.loading) "Preparing the narration…" else "No narrated text for this chapter.",
                    style = hearthUI(12.sp),
                    color = palette.textSecondary,
                    textAlign = TextAlign.Center,
                )
            }
        } else {
            ReadAloudLines(
                lines = state.lines,
                activeLineId = state.activeLineId,
                display = display,
                viewportHeight = maxHeight,
                onSeek = onSeek,
            )
            ReadAloudDisplayMenu(
                display = display,
                onChange = {
                    display = it
                    prefs.save(it)
                },
                modifier = Modifier.align(Alignment.TopEnd).padding(Hearth.Spacing.XS),
            )
        }
    }
}

@Composable
private fun ReadAloudLines(
    lines: List<ReadAloudLyricLine>,
    activeLineId: String?,
    display: ReadAloudDisplay,
    viewportHeight: Dp,
    onSeek: (ReadAloudLyricLine) -> Unit,
) {
    val eink = Hearth.eink
    val animate = !eink.suppressAnimations && !Hearth.reduceMotion
    val listState = rememberLazyListState()
    val chapterKey = lines.first().id
    val activeIndex = remember(lines, activeLineId) { lines.indexOfFirst { it.id == activeLineId } }
    val boundary = activeIndex
    val hide = display.upcoming == ReadAloudUpcoming.HIDE
    val visible = remember(lines, boundary, hide) { if (hide) lines.take(boundary + 1) else lines }
    val guard = remember { ScrollGuard() }
    var following by remember { mutableStateOf(true) }
    var alignedChapterKey by remember { mutableStateOf<String?>(null) }
    val placement = display.placement

    LaunchedEffect(chapterKey) { following = true }

    LaunchedEffect(listState) {
        launch {
            listState.interactionSource.interactions.collect { if (it is DragInteraction.Start) following = false }
        }
        snapshotFlow { listState.isScrollInProgress }.collect { if (it && guard.depth == 0) following = false }
    }

    LaunchedEffect(chapterKey, activeIndex, visible.size, placement, following) {
        if (!following || activeIndex < 0) return@LaunchedEffect
        guard.depth++
        try {
            listState.align(activeIndex, placement.anchor, animate = animate && alignedChapterKey == chapterKey)
        } finally {
            guard.depth--
        }
        alignedChapterKey = chapterKey
    }

    Box(Modifier.fillMaxSize()) {
        LazyColumn(
            state = listState,
            contentPadding = PaddingValues(
                start = Hearth.Spacing.XL,
                end = Hearth.Spacing.XL,
                top = viewportHeight * placement.anchor * 0.84f,
                bottom = viewportHeight * (1f - placement.anchor) * if (hide) 1f else 0.68f,
            ),
            verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.XXS),
            modifier = Modifier
                .fillMaxSize()
                .then(if (eink.suppressGradients) Modifier else Modifier.fadeEdges(placement.fadeTop, placement.fadeBottom)),
        ) {
            itemsIndexed(visible, key = { _, line -> line.id }) { index, line ->
                ReadAloudLine(
                    line = line,
                    active = index == activeIndex,
                    distance = index - boundary,
                    upcoming = display.upcoming,
                    animate = animate,
                    onSeek = {
                        following = true
                        onSeek(it)
                    },
                )
            }
        }
        if (!following && activeIndex >= 0) {
            ReturnToCurrentLine(
                onClick = { following = true },
                modifier = Modifier
                    .align(if (placement == ReadAloudPlacement.BOTTOM) Alignment.TopCenter else Alignment.BottomCenter)
                    .padding(Hearth.Spacing.M),
            )
        }
    }
}

@Composable
private fun ReadAloudLine(
    line: ReadAloudLyricLine,
    active: Boolean,
    distance: Int,
    upcoming: ReadAloudUpcoming,
    animate: Boolean,
    onSeek: (ReadAloudLyricLine) -> Unit,
) {
    val palette = Hearth.palette
    val inactiveColor = if (Hearth.eink.active) palette.textSecondary else palette.text.copy(alpha = 0.4f)
    val color by animateColorAsState(
        targetValue = if (active) palette.text else inactiveColor,
        animationSpec = if (animate) tween(280) else snap(),
        label = "readAloudLineColor",
    )
    val treatment = if (distance > 0) upcoming else ReadAloudUpcoming.SHOW
    val blurred = treatment == ReadAloudUpcoming.BLUR
    val blurSupported = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
    val alpha = when (treatment) {
        ReadAloudUpcoming.FADE -> (0.8f - 0.2f * (distance - 1)).coerceAtLeast(0.2f)
        ReadAloudUpcoming.BLUR -> if (blurSupported) 0.7f else 0f
        else -> 1f
    }
    Text(
        line.text,
        style = if (active) {
            hearthDisplay(19.sp, FontWeight.SemiBold).copy(lineHeight = 25.sp)
        } else {
            hearthDisplay(16.sp, FontWeight.Normal).copy(lineHeight = 21.sp)
        },
        color = color,
        modifier = Modifier
            .fillMaxWidth()
            .testTag("Player.ReadMode.Line")
            .selectable(selected = active, role = Role.Button) { onSeek(line) }
            .then(if (blurred) Modifier.clearAndSetSemantics { contentDescription = "Upcoming line, blurred" } else Modifier)
            .graphicsLayer { this.alpha = alpha }
            .then(if (blurred && blurSupported) Modifier.blur(6.dp, BlurredEdgeTreatment.Unbounded) else Modifier)
            .padding(vertical = 7.dp),
    )
}

@Composable
private fun ReturnToCurrentLine(onClick: () -> Unit, modifier: Modifier) {
    val palette = Hearth.palette
    val eink = Hearth.eink
    val shape = RoundedCornerShape(if (eink.sharpCorners) 0.dp else Hearth.Radius.Bar)
    val content = if (eink.active) palette.text else palette.readableOnEmber
    Row(
        modifier
            .heightIn(min = 48.dp)
            .clip(shape)
            .background(if (eink.active) palette.bgElevated else palette.ember)
            .then(if (eink.borderInsteadOfShadow) Modifier.border(1.5.dp, palette.text, shape) else Modifier)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = Hearth.Spacing.L)
            .testTag("Player.ReadMode.ReturnToCurrent"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Hearth.Spacing.S),
    ) {
        Icon(Icons.Outlined.MyLocation, contentDescription = null, tint = content, modifier = Modifier.size(16.dp))
        Text("Return to current line", style = hearthUI(13.sp, FontWeight.SemiBold), color = content)
    }
}

@Composable
private fun ReadAloudDisplayMenu(
    display: ReadAloudDisplay,
    onChange: (ReadAloudDisplay) -> Unit,
    modifier: Modifier,
) {
    val palette = Hearth.palette
    val eink = Hearth.eink
    var open by remember { mutableStateOf(false) }
    Box(modifier) {
        Box(
            Modifier
                .size(48.dp)
                .clip(CircleShape)
                .clickable(role = Role.Button) { open = true }
                .testTag("Player.ReadMode.DisplayMenu"),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                Icons.Outlined.Tune,
                contentDescription = "Read-along display",
                tint = palette.textSecondary,
                modifier = Modifier.size(20.dp),
            )
        }
        DropdownMenu(
            expanded = open,
            onDismissRequest = { open = false },
            shape = if (eink.sharpCorners) RectangleShape else RoundedCornerShape(Hearth.Radius.Inner),
            containerColor = palette.bgElevated,
            tonalElevation = 0.dp,
            shadowElevation = if (eink.borderInsteadOfShadow) 0.dp else 8.dp,
            border = if (eink.borderInsteadOfShadow) BorderStroke(1.5.dp, palette.text) else BorderStroke(1.dp, palette.hairline),
        ) {
            MenuHeading("Upcoming lines")
            ReadAloudUpcoming.entries.forEach { option ->
                MenuOption(option.label, option == display.upcoming) { onChange(display.copy(upcoming = option)) }
            }
            MenuHeading("Current line")
            ReadAloudPlacement.entries.forEach { option ->
                MenuOption(option.label, option == display.placement) { onChange(display.copy(placement = option)) }
            }
        }
    }
}

@Composable
private fun MenuHeading(title: String) {
    Text(
        title.uppercase(),
        style = HearthText.Overline,
        color = Hearth.palette.textSecondary,
        modifier = Modifier
            .padding(horizontal = Hearth.Spacing.L, vertical = Hearth.Spacing.S)
            .semantics { heading() },
    )
}

@Composable
private fun MenuOption(label: String, isSelected: Boolean, onClick: () -> Unit) {
    val palette = Hearth.palette
    DropdownMenuItem(
        text = { Text(label, style = hearthUI(14.sp), color = palette.text) },
        onClick = onClick,
        leadingIcon = {
            if (isSelected) {
                Icon(
                    Icons.Outlined.Check,
                    contentDescription = null,
                    tint = if (Hearth.eink.active) palette.text else palette.ember,
                    modifier = Modifier.size(18.dp),
                )
            } else {
                Spacer(Modifier.size(18.dp))
            }
        },
        modifier = Modifier.semantics { selected = isSelected },
    )
}

private fun Modifier.fadeEdges(top: Float, bottom: Float): Modifier = this
    .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
    .drawWithContent {
        drawContent()
        drawRect(
            Brush.verticalGradient(
                0f to Color.Transparent,
                top / 3f to Color.Black.copy(alpha = 0.35f),
                top to Color.Black,
                bottom to Color.Black,
                bottom + (1f - bottom) * 2f / 3f to Color.Black.copy(alpha = 0.35f),
                1f to Color.Transparent,
            ),
            blendMode = BlendMode.DstIn,
        )
    }

private suspend fun LazyListState.align(index: Int, anchor: Float, animate: Boolean) {
    if (layoutInfo.visibleItemsInfo.none { it.index == index }) scrollToItem(index)
    val item = snapshotFlow { layoutInfo.visibleItemsInfo.firstOrNull { it.index == index } }
        .filterNotNull()
        .first()
    val viewport = layoutInfo
    val target = viewport.viewportStartOffset + (viewport.viewportEndOffset - viewport.viewportStartOffset) * anchor
    val delta = item.offset + item.size / 2f - target
    if (animate) animateScrollBy(delta, tween(400)) else scrollBy(delta)
}

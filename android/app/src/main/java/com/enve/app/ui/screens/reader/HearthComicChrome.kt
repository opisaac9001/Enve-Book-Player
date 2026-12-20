package com.enve.app.ui.screens.reader

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.BookmarkBorder
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.enve.app.data.reader.ReaderTheme
import com.enve.app.ui.screens.pageLabel
import com.enve.app.viewmodel.ComicBackgroundTheme
import com.enve.app.viewmodel.ComicPageFit
import com.enve.app.viewmodel.ComicProgressionMode
import com.enve.app.viewmodel.ComicReaderSettings
import com.enve.app.viewmodel.ComicReaderUiState
import com.enve.app.viewmodel.ComicReadingDirection
import com.enve.app.viewmodel.ComicSpreadMode
import com.enve.core.data.local.ReaderPageTurnStyle
import com.enve.engine.theme.HearthPaletteStyle
import com.enve.hearth.design.EmberAccent
import com.enve.hearth.design.Hearth
import com.enve.hearth.design.HearthChip
import com.enve.hearth.design.HearthPalette
import com.enve.hearth.design.HearthText
import com.enve.hearth.design.LocalHearth
import com.enve.hearth.design.LocalHearthEink
import com.enve.hearth.design.Overline
import kotlin.math.roundToInt

@Composable
fun HearthComicChrome(
    state: ComicReaderUiState,
    visiblePageIndices: List<Int>,
    chromeVisible: Boolean,
    einkActive: Boolean,
    paletteStyle: HearthPaletteStyle,
    onBack: () -> Unit,
    onToggleBookmark: () -> Unit,
    onOpenSettings: () -> Unit,
    onCloseSettings: () -> Unit,
    onSettingsChange: (ComicReaderSettings) -> Unit,
    onDefaultDirectionChange: (ComicReadingDirection) -> Unit,
    onDirectionChange: (ComicReadingDirection?) -> Unit,
    onPageChange: (Int) -> Unit,
    restReminder: ReaderRestReminderSpec,
    entries: List<List<Int>>,
    furthestPage: Int,
    navigation: ComicChromeNavigation,
    session: ComicSessionOptions,
) {
    val palette = comicChromePalette(state.settings.backgroundTheme, einkActive, paletteStyle)
    CompositionLocalProvider(
        LocalHearth provides palette,
        LocalHearthEink provides hearthEinkFor(palette, einkActive),
    ) {
        Box(Modifier.fillMaxSize()) {
            VeilSlot(visible = chromeVisible, fromTop = true) {
                ComicTopVeil(
                    title = state.title,
                    bookmarked = state.currentPage in state.bookmarks,
                    onBack = onBack,
                    onToggleBookmark = onToggleBookmark,
                )
            }
            VeilSlot(visible = chromeVisible && state.pages.isNotEmpty(), fromTop = false) {
                ComicBottomVeil(
                    state = state,
                    entries = entries,
                    visiblePageIndices = visiblePageIndices,
                    furthestPage = furthestPage,
                    showUpcoming = session.showUpcoming,
                    navigation = navigation,
                    onPageChange = onPageChange,
                    onOpenSettings = onOpenSettings,
                )
            }
            ReaderRestReminder(
                spec = restReminder,
                modifier = Modifier
                    .align(Alignment.Center)
                    .padding(horizontal = Hearth.Spacing.XL),
            )
            if (state.showSettingsSheet) {
                HearthComicSettingsSheet(
                    settings = state.defaultSettings,
                    effectiveDirection = state.settings.readingDirection,
                    directionOverride = state.directionOverride,
                    onSettingsChange = onSettingsChange,
                    onDefaultDirectionChange = onDefaultDirectionChange,
                    onDirectionChange = onDirectionChange,
                    session = session,
                    onDismiss = onCloseSettings,
                )
            }
        }
    }
}

class ComicChromeNavigation(
    val heldPage: Int?,
    val onJump: (Int) -> Unit,
    val onStep: (Int) -> Unit,
    val onHold: () -> Unit,
    val onReturn: () -> Unit,
    val onClearHold: () -> Unit,
)

class ComicSessionOptions(
    val flatReference: Boolean,
    val showUpcoming: Boolean,
    val pageTurnStyle: ReaderPageTurnStyle,
    val onFlatReferenceChange: (Boolean) -> Unit,
    val onShowUpcomingChange: (Boolean) -> Unit,
    val onPageTurnStyleChange: (ReaderPageTurnStyle) -> Unit,
)

internal fun comicChromePalette(bg: ComicBackgroundTheme, eink: Boolean, style: HearthPaletteStyle): HearthPalette = readerChromePalette(
    theme = when (bg) {
        ComicBackgroundTheme.WHITE -> ReaderTheme.LIGHT
        ComicBackgroundTheme.BLACK -> ReaderTheme.OLED
        else -> ReaderTheme.DARK
    },
    eink = eink,
    accent = EmberAccent,
    style = style,
)

@Composable
private fun ComicTopVeil(title: String, bookmarked: Boolean, onBack: () -> Unit, onToggleBookmark: () -> Unit) {
    val palette = Hearth.palette
    val eink = Hearth.eink
    Column(Modifier.fillMaxWidth().background(palette.bg.copy(alpha = if (eink.active) 1f else 0.94f))) {
        Row(
            Modifier.fillMaxWidth().statusBarsPadding()
                .padding(horizontal = Hearth.Spacing.S, vertical = Hearth.Spacing.S),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            VeilGlyph(Icons.AutoMirrored.Outlined.ArrowBack, "Close", palette.text, onBack)
            Spacer(Modifier.width(Hearth.Spacing.S))
            Overline(title, modifier = Modifier.weight(1f))
            VeilGlyph(
                if (bookmarked) Icons.Filled.Bookmark else Icons.Filled.BookmarkBorder,
                if (bookmarked) "Remove bookmark" else "Add bookmark",
                if (bookmarked) (if (eink.monochrome) palette.text else palette.ember) else palette.textSecondary,
                onToggleBookmark,
            )
        }
        if (eink.active) Box(Modifier.fillMaxWidth().height(1.dp).background(palette.hairline))
    }
}

@Composable
private fun ComicBottomVeil(
    state: ComicReaderUiState,
    entries: List<List<Int>>,
    visiblePageIndices: List<Int>,
    furthestPage: Int,
    showUpcoming: Boolean,
    navigation: ComicChromeNavigation,
    onPageChange: (Int) -> Unit,
    onOpenSettings: () -> Unit,
) {
    val palette = Hearth.palette
    val eink = Hearth.eink
    val pageCount = state.pages.size
    var scrubTarget by remember { mutableStateOf<Int?>(null) }
    Column(Modifier.fillMaxWidth().background(palette.bg.copy(alpha = if (eink.active) 1f else 0.94f))) {
        if (eink.active) Box(Modifier.fillMaxWidth().height(1.dp).background(palette.hairline))
        Column(
            Modifier.fillMaxWidth().navigationBarsPadding()
                .padding(horizontal = Hearth.Spacing.XL, vertical = Hearth.Spacing.M),
            verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.S),
        ) {
            if (entries.size > 1 && state.settings.progressionMode == ComicProgressionMode.PAGED) {
                ComicSpreadStrip(
                    pages = state.pages,
                    entries = entries,
                    currentEntryIndex = entries.indexOfFirst { state.currentPage in it }.coerceAtLeast(0),
                    availablePages = state.availablePages,
                    widePages = state.widePages,
                    bookmarks = state.bookmarks,
                    furthestPage = furthestPage,
                    showUpcoming = showUpcoming,
                    isRtl = state.settings.readingDirection == ComicReadingDirection.RIGHT_TO_LEFT,
                    heldPage = navigation.heldPage,
                    onJump = navigation.onJump,
                    onStep = navigation.onStep,
                    onHold = navigation.onHold,
                    onReturn = navigation.onReturn,
                    onClearHold = navigation.onClearHold,
                )
            } else {
                PageRibbon(
                    displayPage = scrubTarget ?: state.currentPage,
                    pageCount = pageCount,
                    onScrub = { scrubTarget = it },
                    onCommit = { scrubTarget = null; onPageChange(it) },
                )
            }
            val target = scrubTarget
            Text(
                if (target != null) "Page ${target + 1} of $pageCount" else pageLabel(visiblePageIndices, pageCount),
                style = HearthText.Caption,
                color = palette.textSecondary,
            )
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                VeilAction(Icons.Outlined.Tune, "Appearance", onOpenSettings)
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun HearthComicSettingsSheet(
    settings: ComicReaderSettings,
    effectiveDirection: ComicReadingDirection,
    directionOverride: ComicReadingDirection?,
    onSettingsChange: (ComicReaderSettings) -> Unit,
    onDefaultDirectionChange: (ComicReadingDirection) -> Unit,
    onDirectionChange: (ComicReadingDirection?) -> Unit,
    session: ComicSessionOptions,
    onDismiss: () -> Unit,
) {
    val palette = Hearth.palette
    val sheetShape = if (Hearth.eink.sharpCorners) RectangleShape else BottomSheetDefaults.ExpandedShape
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        shape = sheetShape,
        containerColor = palette.bgElevated,
    ) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
                .padding(horizontal = Hearth.Spacing.XL).padding(bottom = Hearth.Spacing.XXL),
            verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.L),
        ) {
            val defaultFlow = if (settings.progressionMode == ComicProgressionMode.VERTICAL_STRIP) {
                ComicReadingDirection.VERTICAL
            } else settings.readingDirection
            Overline("Default page flow")
            ChipRow(
                listOf(ComicReadingDirection.LEFT_TO_RIGHT, ComicReadingDirection.RIGHT_TO_LEFT, ComicReadingDirection.VERTICAL),
                { if (it == ComicReadingDirection.VERTICAL) "Scroll" else it.label },
                { it == defaultFlow },
                onDefaultDirectionChange,
            )

            Overline("Direction")
            ChipRow(
                listOf(null) + ComicReadingDirection.entries,
                { it?.label ?: if (directionOverride == null) "Auto · ${effectiveDirection.label}" else "Auto" },
                { it == directionOverride },
                onDirectionChange,
            )
            Text(
                "Auto uses the series or file direction, then your default page flow.",
                style = HearthText.Caption,
                color = palette.textSecondary,
            )

            Overline("Page turn")
            ChipRow(ReaderPageTurnStyle.entries, { if (it == ReaderPageTurnStyle.CURL) "Page curl" else "Standard" }, { it == session.pageTurnStyle }) {
                session.onPageTurnStyleChange(it)
            }
            Text(
                "Page curl follows your finger on paged comics. Reduced motion, e-ink and flat reference turn instantly.",
                style = HearthText.Caption,
                color = palette.textSecondary,
            )

            HearthToggleRow(
                "Flat reference",
                "Edge-to-edge pages, instant turns, no shadows. Zoom stays put on similar pages.",
                session.flatReference,
                session.onFlatReferenceChange,
            )
            HearthToggleRow(
                "Preview upcoming pages",
                "Show art for pages you have not reached in the page strip",
                session.showUpcoming,
                session.onShowUpcomingChange,
            )

            Overline("Page fit")
            ChipRow(ComicPageFit.entries, { it.label }, { it == settings.pageFit }) {
                onSettingsChange(settings.copy(pageFit = it))
            }

            Overline("Spread")
            ChipRow(ComicSpreadMode.entries, { it.label }, { it == settings.spreadMode }) {
                onSettingsChange(settings.copy(spreadMode = it))
            }

            Overline("Background")
            ChipRow(ComicBackgroundTheme.entries, { it.label }, { it == settings.backgroundTheme }) {
                onSettingsChange(settings.copy(backgroundTheme = it))
            }

            Overline("Brightness")
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(Hearth.Spacing.M),
            ) {
                ThinSlider(
                    value = if (settings.brightness < 0f) 0.5f else settings.brightness,
                    onValueChange = { onSettingsChange(settings.copy(brightness = it)) },
                    valueRange = 0.05f..1f,
                    modifier = Modifier.weight(1f),
                    accent = palette.ember,
                )
                Text(
                    if (settings.brightness < 0f) "System" else "${(settings.brightness * 100).roundToInt()}%",
                    style = HearthText.Caption,
                    color = palette.textSecondary,
                )
            }
            if (settings.brightness >= 0f) {
                Text(
                    "Use system brightness", style = HearthText.Label, color = palette.ember,
                    modifier = Modifier.sizeIn(minHeight = 48.dp).clip(RoundedCornerShape(50))
                        .clickable(role = Role.Button) { onSettingsChange(settings.copy(brightness = -1f)) }
                        .wrapContentHeight().padding(horizontal = Hearth.Spacing.S, vertical = Hearth.Spacing.XS),
                )
            }

            HearthToggleRow("Zoom & pan", "Pinch to zoom and pan pages", settings.zoomEnabled) {
                onSettingsChange(settings.copy(zoomEnabled = it))
            }
            HearthToggleRow("Volume navigation", "Volume down: next page. Volume up: previous page. Audio keeps volume control.", settings.volumeButtonNavigation) {
                onSettingsChange(settings.copy(volumeButtonNavigation = it))
            }
        }
    }
}

@Composable
private fun <T> ChipRow(options: List<T>, label: (T) -> String, selected: (T) -> Boolean, onSelect: (T) -> Unit) {
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(Hearth.Spacing.S),
    ) {
        options.forEach { option ->
            HearthChip(label(option), selected = selected(option), onClick = { onSelect(option) })
        }
    }
}

@Composable
private fun HearthToggleRow(title: String, note: String, checked: Boolean, onCheck: (Boolean) -> Unit) {
    val palette = Hearth.palette
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
        Column(Modifier.weight(1f).padding(end = Hearth.Spacing.L)) {
            Text(title, style = HearthText.Body, color = palette.text)
            Text(note, style = HearthText.Caption, color = palette.textSecondary)
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheck,
            colors = SwitchDefaults.colors(checkedTrackColor = palette.ember, checkedThumbColor = palette.readableOnEmber),
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ThinSlider(
    value: Float,
    onValueChange: (Float) -> Unit,
    valueRange: ClosedFloatingPointRange<Float>,
    accent: Color,
    modifier: Modifier = Modifier,
) {
    Slider(
        value = value,
        onValueChange = onValueChange,
        valueRange = valueRange,
        modifier = modifier,
        thumb = {
            Box(
                Modifier
                    .size(14.dp)
                    .clip(CircleShape)
                    .background(accent),
            )
        },
        track = { state ->
            val r = state.valueRange.endInclusive - state.valueRange.start
            val f = if (r == 0f) 0f else ((state.value - state.valueRange.start) / r).coerceIn(0f, 1f)
            Box(
                Modifier
                    .fillMaxWidth()
                    .height(3.dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(accent.copy(alpha = 0.16f)),
            ) {
                Box(
                    Modifier
                        .fillMaxHeight()
                        .fillMaxWidth(f)
                        .background(accent.copy(alpha = 0.88f)),
                )
            }
        },
    )
}

package com.enve.hearth.home

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AcUnit
import androidx.compose.material.icons.outlined.CalendarMonth
import androidx.compose.material.icons.outlined.Eco
import androidx.compose.material.icons.outlined.EmojiEvents
import androidx.compose.material.icons.outlined.FormatQuote
import androidx.compose.material.icons.outlined.HourglassBottom
import androidx.compose.material.icons.outlined.HourglassEmpty
import androidx.compose.material.icons.outlined.HourglassTop
import androidx.compose.material.icons.outlined.Layers
import androidx.compose.material.icons.outlined.Lightbulb
import androidx.compose.material.icons.outlined.LocalFlorist
import androidx.compose.material.icons.outlined.Mail
import androidx.compose.material.icons.outlined.Spa
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.outlined.WbSunny
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.enve.core.data.model.Book
import com.enve.engine.room.RoomDesign
import com.enve.engine.room.RoomDevice
import com.enve.engine.room.RoomLighting
import com.enve.engine.room.RoomMaterial
import com.enve.engine.room.RoomObject
import com.enve.engine.room.RoomRow
import com.enve.engine.room.RoomSeason
import com.enve.engine.room.RoomShelves
import com.enve.engine.room.RoomSide
import com.enve.engine.room.RoomSize
import com.enve.hearth.design.CoverBinding
import com.enve.hearth.design.CoverTile
import com.enve.hearth.design.Hearth
import com.enve.hearth.design.HearthText
import com.enve.hearth.design.Overline
import com.enve.hearth.design.ShelfHeader
import com.enve.hearth.design.hearthDisplay
import com.enve.hearth.design.hearthUI
import java.time.LocalDate
import java.time.format.TextStyle
import java.util.Locale
import kotlin.math.roundToInt

internal data class RoomShelfBooks(
    val desk: List<Book> = emptyList(),
    val arrivals: List<Book> = emptyList(),
    val finished: List<Book> = emptyList(),
) {
    fun on(row: RoomRow): List<Book> = when (row) {
        RoomRow.DESK -> desk
        RoomRow.ARRIVALS -> arrivals
        RoomRow.FINISHED -> finished
    }
}

internal data class RoomObjectFacts(
    val today: LocalDate,
    val queueCount: Int = 0,
    val focus: RoomFocusView = RoomFocusView(),
    val goalFraction: Float? = null,
    val goalComplete: Boolean = false,
    val goalSummary: String = "No reading goal set",
    val trophy: RoomTrophy? = null,
    val passageText: String? = null,
)

internal data class RoomMenuAction(val label: String, val onClick: () -> Unit)

private data class RoomMetrics(val cover: Dp, val art: Dp, val captions: Boolean) {
    val rowHeight: Dp get() = cover * 1.55f
}

private fun roomMetrics(size: RoomSize): RoomMetrics = when (size) {
    RoomSize.COMPACT -> RoomMetrics(cover = 56.dp, art = 34.dp, captions = false)
    RoomSize.COMFORTABLE -> RoomMetrics(cover = 72.dp, art = 42.dp, captions = true)
    RoomSize.LARGE -> RoomMetrics(cover = 88.dp, art = 54.dp, captions = true)
}

internal fun roomObjectIcon(target: RoomObject): ImageVector = when (target) {
    RoomObject.LAMP -> Icons.Outlined.Lightbulb
    RoomObject.PLANT -> Icons.Outlined.Spa
    RoomObject.HOURGLASS -> Icons.Outlined.HourglassEmpty
    RoomObject.TROPHY -> Icons.Outlined.EmojiEvents
    RoomObject.CALENDAR -> Icons.Outlined.CalendarMonth
    RoomObject.QUOTE -> Icons.Outlined.FormatQuote
    RoomObject.STACK -> Icons.Outlined.Layers
    RoomObject.ENVELOPE -> Icons.Outlined.Mail
}

internal fun roomObjectAction(target: RoomObject): String = when (target) {
    RoomObject.LAMP -> "Change lighting"
    RoomObject.PLANT -> "Open reading goal"
    RoomObject.HOURGLASS -> "Open focus timer"
    RoomObject.TROPHY -> "Choose a milestone"
    RoomObject.CALENDAR -> "Open Journal day"
    RoomObject.QUOTE -> "Open framed passage"
    RoomObject.STACK -> "Open Up next"
    RoomObject.ENVELOPE -> "Open deliveries"
}

internal fun roomFocusLabel(focus: RoomFocusView): String {
    val minutes = (focus.remainingMs + 59_999L) / 60_000L
    return when (focus.phase) {
        RoomFocusPhase.IDLE -> "ready"
        RoomFocusPhase.RUNNING -> "$minutes min left"
        RoomFocusPhase.PAUSED -> "paused, $minutes min left"
        RoomFocusPhase.FINISHED -> "finished"
    }
}

internal fun roomObjectDescription(target: RoomObject, facts: RoomObjectFacts, device: RoomDevice): String = when (target) {
    RoomObject.LAMP -> "Lamp, ${device.lighting.label.lowercase()} light"
    RoomObject.PLANT -> if (device.privacy) "Reading goal plant" else "Reading goal plant, ${facts.goalSummary}"
    RoomObject.HOURGLASS -> "Focus timer, ${roomFocusLabel(facts.focus)}"
    RoomObject.TROPHY -> when {
        facts.trophy == null -> "Milestone trophy, none on display"
        device.privacy -> "Milestone trophy"
        else -> "Milestone trophy, ${facts.trophy.title}"
    }
    RoomObject.CALENDAR -> "Journal calendar, ${facts.today.dayOfMonth} ${facts.today.month.getDisplayName(TextStyle.FULL, Locale.getDefault())}"
    RoomObject.QUOTE -> when {
        facts.passageText == null -> "Framed passage, nothing on display"
        device.privacy -> "Framed passage, hidden"
        else -> "Framed passage, ${facts.passageText.take(80)}"
    }
    RoomObject.STACK -> when (facts.queueCount) {
        0 -> "Up next stack, empty"
        1 -> "Up next stack, 1 queued"
        else -> "Up next stack, ${facts.queueCount} queued"
    }
    RoomObject.ENVELOPE -> "Envelope"
}

@Composable
internal fun HearthRoom(
    design: RoomDesign,
    device: RoomDevice,
    books: RoomShelfBooks,
    facts: RoomObjectFacts,
    menu: List<RoomMenuAction>,
    onObject: (RoomObject) -> Unit,
    onOpenBook: (Book) -> Unit,
    modifier: Modifier = Modifier,
    readingEnabled: Boolean = true,
    onObjectSecondary: (RoomObject) -> Unit = {},
    onContextBook: (Book, RoomRow) -> Unit = { _, _ -> },
    onSeeAllArrivals: (() -> Unit)? = null,
) {
    val palette = Hearth.palette
    val eink = Hearth.eink
    val metrics = roomMetrics(device.size)
    val available = remember(readingEnabled) {
        if (readingEnabled) RoomPlaceableObjects else RoomPlaceableObjects - RoomObject.QUOTE
    }
    val shape = RoundedCornerShape(if (eink.sharpCorners) 0.dp else Hearth.Radius.Card)
    val season = HearthRoomPolicy.season(design.season, facts.today)
    BoxWithConstraints(modifier.fillMaxWidth().padding(horizontal = Hearth.Spacing.XL).testTag("hearth-room")) {
        val layout = remember(design, maxWidth, available) {
            HearthRoomPolicy.layout(design, maxWidth.value.roundToInt(), available)
        }
        Column(
            Modifier
                .fillMaxWidth()
                .clip(shape)
                .background(roomBackdrop(device))
                .border(if (eink.active) 1.5.dp else 1.dp, if (eink.active) palette.text else palette.hairline, shape)
                .padding(vertical = Hearth.Spacing.M),
            verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.S),
        ) {
            RoomHeader(season, menu)
            if (layout.tools.isNotEmpty()) {
                DeskTools(layout.tools, facts, device, onObject, onObjectSecondary)
            }
            RoomRow.entries.forEach { row ->
                RoomShelf(
                    row = row,
                    books = books.on(row),
                    left = layout.at(row, RoomSide.LEFT),
                    right = layout.at(row, RoomSide.RIGHT),
                    design = design,
                    device = device,
                    season = season,
                    facts = facts,
                    metrics = metrics,
                    onObject = onObject,
                    onObjectSecondary = onObjectSecondary,
                    onOpenBook = onOpenBook,
                    onContextBook = { onContextBook(it, row) },
                    onSeeAll = onSeeAllArrivals.takeIf { row == RoomRow.ARRIVALS },
                )
            }
        }
    }
}

@Composable
private fun roomBackdrop(device: RoomDevice): Brush {
    val palette = Hearth.palette
    val base = if (device.lighting == RoomLighting.DIM) palette.bgSunken else palette.bgElevated
    val plain = !device.effects || Hearth.eink.suppressGradients || device.lighting != RoomLighting.WARM
    return if (plain) SolidColor(base) else Brush.verticalGradient(listOf(palette.ember.copy(alpha = 0.14f).compositeOver(base), base))
}

@Composable
private fun RoomHeader(season: RoomSeason, menu: List<RoomMenuAction>) {
    val palette = Hearth.palette
    var open by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(Hearth.Radius.Inner)
    Row(
        Modifier.fillMaxWidth().padding(horizontal = Hearth.Spacing.L),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Hearth.Spacing.S),
    ) {
        seasonIcon(season)?.let { icon ->
            Icon(icon, contentDescription = "${season.label} room", tint = seasonTint(season), modifier = Modifier.size(16.dp))
        }
        Overline("Reading room", Modifier.semantics { heading() })
        Spacer(Modifier.weight(1f))
        Box {
            Row(
                Modifier
                    .clip(shape)
                    .border(1.dp, if (Hearth.eink.active) palette.text else palette.outline, shape)
                    .sizeIn(minHeight = 48.dp)
                    .clickable(role = Role.Button, onClickLabel = "Open desk tools") { open = true }
                    .padding(horizontal = Hearth.Spacing.M)
                    .testTag("hearth-room-tools"),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(Hearth.Spacing.XS),
            ) {
                Icon(Icons.Outlined.Tune, contentDescription = null, tint = palette.textSecondary, modifier = Modifier.size(16.dp))
                Text("Desk tools", style = HearthText.Caption.copy(fontWeight = FontWeight.Medium), color = palette.text)
            }
            DropdownMenu(expanded = open, onDismissRequest = { open = false }, containerColor = palette.bgElevated) {
                menu.forEach { action ->
                    DropdownMenuItem(
                        text = { Text(action.label, style = HearthText.Label, color = palette.text) },
                        onClick = {
                            open = false
                            action.onClick()
                        },
                    )
                }
            }
        }
    }
}

private fun seasonIcon(season: RoomSeason): ImageVector? = when (season) {
    RoomSeason.SPRING -> Icons.Outlined.LocalFlorist
    RoomSeason.SUMMER -> Icons.Outlined.WbSunny
    RoomSeason.AUTUMN -> Icons.Outlined.Eco
    RoomSeason.WINTER -> Icons.Outlined.AcUnit
    RoomSeason.AUTOMATIC, RoomSeason.OFF -> null
}

@Composable
private fun seasonTint(season: RoomSeason): Color {
    val palette = Hearth.palette
    if (Hearth.eink.monochrome) return palette.text
    return when (season) {
        RoomSeason.SPRING, RoomSeason.SUMMER -> palette.statusOK
        RoomSeason.AUTUMN -> palette.ember
        RoomSeason.WINTER -> palette.textSecondary
        RoomSeason.AUTOMATIC, RoomSeason.OFF -> palette.textTertiary
    }
}

@Composable
private fun DeskTools(
    tools: List<RoomObject>,
    facts: RoomObjectFacts,
    device: RoomDevice,
    onObject: (RoomObject) -> Unit,
    onObjectSecondary: (RoomObject) -> Unit,
) {
    val palette = Hearth.palette
    val shape = RoundedCornerShape(Hearth.Radius.Inner)
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = Hearth.Spacing.L),
        horizontalArrangement = Arrangement.spacedBy(Hearth.Spacing.S),
    ) {
        tools.forEach { target ->
            val description = roomObjectDescription(target, facts, device)
            Row(
                Modifier
                    .clip(shape)
                    .background(palette.bg)
                    .border(1.dp, if (Hearth.eink.active) palette.text else palette.hairline, shape)
                    .sizeIn(minHeight = 48.dp)
                    .combinedClickable(
                        role = Role.Button,
                        onClickLabel = roomObjectAction(target),
                        onLongClickLabel = "Open appearance".takeIf { target == RoomObject.LAMP },
                        onLongClick = ({ onObjectSecondary(target) }).takeIf { target == RoomObject.LAMP },
                        onClick = { onObject(target) },
                    )
                    .semantics { contentDescription = description }
                    .padding(horizontal = Hearth.Spacing.M),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(Hearth.Spacing.XS),
            ) {
                Icon(roomObjectIcon(target), contentDescription = null, tint = palette.ember, modifier = Modifier.size(18.dp))
                Text(target.label, style = HearthText.Caption.copy(fontWeight = FontWeight.Medium), color = palette.text, maxLines = 1)
            }
        }
    }
}

@Composable
private fun RoomShelf(
    row: RoomRow,
    books: List<Book>,
    left: List<RoomObject>,
    right: List<RoomObject>,
    design: RoomDesign,
    device: RoomDevice,
    season: RoomSeason,
    facts: RoomObjectFacts,
    metrics: RoomMetrics,
    onObject: (RoomObject) -> Unit,
    onObjectSecondary: (RoomObject) -> Unit,
    onOpenBook: (Book) -> Unit,
    onContextBook: (Book) -> Unit,
    onSeeAll: (() -> Unit)?,
) {
    val palette = Hearth.palette
    Column(Modifier.fillMaxWidth()) {
        ShelfHeader(
            row.label,
            modifier = Modifier.fillMaxWidth().padding(horizontal = Hearth.Spacing.L).sizeIn(minHeight = 28.dp),
            actionLabel = "See all".takeIf { onSeeAll != null && books.isNotEmpty() },
            onAction = onSeeAll,
        )
        Row(
            Modifier.fillMaxWidth().height(metrics.rowHeight).padding(horizontal = Hearth.Spacing.M),
            verticalAlignment = Alignment.Bottom,
            horizontalArrangement = Arrangement.spacedBy(Hearth.Spacing.S),
        ) {
            left.forEach { RoomObjectView(it, facts, design, device, season, metrics, onObject, onObjectSecondary) }
            if (books.isEmpty()) {
                Box(Modifier.weight(1f).fillMaxHeight(), contentAlignment = Alignment.Center) {
                    Text(
                        emptyShelfLine(row),
                        style = HearthText.Caption,
                        color = palette.textTertiary,
                        textAlign = TextAlign.Center,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            } else {
                LazyRow(
                    Modifier.weight(1f).alpha(if (device.lighting == RoomLighting.DIM && !Hearth.eink.active) 0.82f else 1f),
                    horizontalArrangement = Arrangement.spacedBy(Hearth.Spacing.S),
                    verticalAlignment = Alignment.Bottom,
                ) {
                    items(books, key = { it.uniqueKey }) { book ->
                        RoomBook(book, metrics.cover, design.material, onOpenBook, onContextBook)
                    }
                }
            }
            right.forEach { RoomObjectView(it, facts, design, device, season, metrics, onObject, onObjectSecondary) }
        }
        RoomPlank(design.shelves)
    }
}

private fun emptyShelfLine(row: RoomRow): String = when (row) {
    RoomRow.DESK -> "Nothing in progress. Open a book and it waits here."
    RoomRow.ARRIVALS -> "No new arrivals yet."
    RoomRow.FINISHED -> "Finished books gather here."
}

@Composable
private fun RoomBook(
    book: Book,
    width: Dp,
    material: RoomMaterial,
    onOpen: (Book) -> Unit,
    onLongClick: (Book) -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    Box(
        Modifier
            .width(width)
            .combinedClickable(
                interactionSource = interaction,
                indication = LocalIndication.current,
                role = Role.Button,
                onClickLabel = "Open book",
                onLongClickLabel = "Book actions",
                onLongClick = { onLongClick(book) },
                onClick = { onOpen(book) },
            )
            .roomBinding(material),
    ) {
        CoverTile(
            model = book.coverUrl,
            modifier = Modifier.fillMaxWidth(),
            contentDescription = book.title,
            mediaType = book.mediaType,
            isFinished = book.isFinished,
            title = book.title,
            author = book.author,
            binding = when (material) {
                RoomMaterial.CLOTH, RoomMaterial.VINTAGE -> CoverBinding.Standard
                RoomMaterial.LEATHER -> CoverBinding.Featured
                RoomMaterial.PAPER -> CoverBinding.Flat
            },
            pressInteraction = interaction,
        )
    }
}

@Composable
private fun Modifier.roomBinding(material: RoomMaterial): Modifier {
    val palette = Hearth.palette
    val eink = Hearth.eink
    if (eink.active) return this
    val shape = RoundedCornerShape(Hearth.Radius.Cover)
    return when (material) {
        RoomMaterial.CLOTH -> this
        RoomMaterial.LEATHER -> border(2.dp, palette.ember.copy(alpha = 0.45f).compositeOver(palette.bgSunken), shape)
        RoomMaterial.PAPER -> border(1.dp, palette.hairline, shape)
        RoomMaterial.VINTAGE -> {
            val wash = palette.ember.copy(alpha = 0.14f)
            clip(shape).drawWithContent {
                drawContent()
                drawRect(wash)
            }
        }
    }
}

@Composable
private fun shelfTone(shelves: RoomShelves): Color {
    val palette = Hearth.palette
    return when (shelves) {
        RoomShelves.WALNUT -> palette.ember.copy(alpha = 0.32f).compositeOver(palette.bgSunken)
        RoomShelves.OAK -> palette.ember.copy(alpha = 0.22f).compositeOver(palette.bgElevated)
        RoomShelves.GLASS -> palette.text.copy(alpha = 0.14f)
        RoomShelves.EBONY -> if (palette.isInk) palette.bgSunken else palette.text.copy(alpha = 0.86f).compositeOver(palette.bg)
    }
}

@Composable
private fun RoomPlank(shelves: RoomShelves) {
    val palette = Hearth.palette
    val eink = Hearth.eink
    if (eink.active) {
        Box(
            Modifier.fillMaxWidth().padding(horizontal = Hearth.Spacing.S)
                .height(if (shelves == RoomShelves.GLASS) 1.dp else 2.dp).background(palette.text),
        )
        return
    }
    val shape = RoundedCornerShape(3.dp)
    Box(
        Modifier.fillMaxWidth().padding(horizontal = Hearth.Spacing.S).height(if (shelves == RoomShelves.GLASS) 6.dp else 10.dp)
            .background(shelfTone(shelves), shape)
            .border(1.dp, palette.outline, shape),
    )
}

@Composable
private fun RoomObjectView(
    target: RoomObject,
    facts: RoomObjectFacts,
    design: RoomDesign,
    device: RoomDevice,
    season: RoomSeason,
    metrics: RoomMetrics,
    onObject: (RoomObject) -> Unit,
    onObjectSecondary: (RoomObject) -> Unit,
) {
    val palette = Hearth.palette
    val description = roomObjectDescription(target, facts, device)
    Column(
        Modifier
            .widthIn(min = 48.dp)
            .sizeIn(minHeight = 48.dp)
            .clip(RoundedCornerShape(Hearth.Radius.Inner))
            .combinedClickable(
                role = Role.Button,
                onClickLabel = roomObjectAction(target),
                onLongClickLabel = "Open appearance".takeIf { target == RoomObject.LAMP },
                onLongClick = ({ onObjectSecondary(target) }).takeIf { target == RoomObject.LAMP },
                onClick = { onObject(target) },
            )
            .semantics(mergeDescendants = true) { contentDescription = description }
            .testTag("hearth-room-${target.name.lowercase()}"),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.XXS, Alignment.Bottom),
    ) {
        Box(Modifier.size(metrics.art), contentAlignment = Alignment.Center) {
            when (target) {
                RoomObject.LAMP -> LampArt(device, metrics.art)
                RoomObject.PLANT -> PlantArt(facts, season, metrics.art)
                RoomObject.HOURGLASS -> HourglassArt(facts.focus, metrics.art)
                RoomObject.CALENDAR -> CalendarArt(facts.today, metrics.art)
                RoomObject.TROPHY -> Icon(
                    Icons.Outlined.EmojiEvents,
                    contentDescription = null,
                    tint = if (facts.trophy != null) palette.ember else palette.textTertiary,
                    modifier = Modifier.size(metrics.art * 0.8f),
                )
                RoomObject.QUOTE -> QuoteArt(facts.passageText != null, design.shelves, metrics.art)
                RoomObject.STACK -> StackArt(facts.queueCount, metrics.art)
                RoomObject.ENVELOPE -> Unit
            }
        }
        if (metrics.captions) {
            Text(
                objectCaption(target, facts, device),
                style = hearthUI(10.sp, FontWeight.Medium),
                color = palette.textSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

private fun objectCaption(target: RoomObject, facts: RoomObjectFacts, device: RoomDevice): String = when (target) {
    RoomObject.LAMP -> device.lighting.label
    RoomObject.HOURGLASS -> when (facts.focus.phase) {
        RoomFocusPhase.IDLE -> "Focus"
        RoomFocusPhase.FINISHED -> "Done"
        else -> "${(facts.focus.remainingMs + 59_999L) / 60_000L}m"
    }
    RoomObject.STACK -> "Up next"
    RoomObject.CALENDAR -> "Journal"
    RoomObject.PLANT -> "Goal"
    RoomObject.TROPHY -> "Trophy"
    RoomObject.QUOTE -> "Passage"
    RoomObject.ENVELOPE -> ""
}

@Composable
private fun LampArt(device: RoomDevice, extent: Dp) {
    val palette = Hearth.palette
    val eink = Hearth.eink
    val lit = device.lighting != RoomLighting.DIM
    if (lit && device.effects && !eink.suppressGradients) {
        val animate = device.motion && !Hearth.reduceMotion && !eink.suppressAnimations
        val glow = if (animate) {
            val pulse by rememberInfiniteTransition(label = "roomLamp").animateFloat(
                initialValue = 0.55f,
                targetValue = 1f,
                animationSpec = infiniteRepeatable(tween(Hearth.Motion.GlowCycleMs / 2), RepeatMode.Reverse),
                label = "roomLampGlow",
            )
            pulse
        } else {
            0.8f
        }
        val strength = if (device.lighting == RoomLighting.WARM) 0.42f else 0.24f
        Box(
            Modifier.size(extent).alpha(glow)
                .background(Brush.radialGradient(listOf(palette.ember.copy(alpha = strength), Color.Transparent)), CircleShape),
        )
    }
    Icon(
        Icons.Outlined.Lightbulb,
        contentDescription = null,
        tint = when {
            eink.monochrome -> palette.text
            device.lighting == RoomLighting.WARM -> palette.ember
            device.lighting == RoomLighting.BRIGHT -> palette.text
            else -> palette.textTertiary
        },
        modifier = Modifier.size(extent * 0.72f),
    )
}

@Composable
private fun PlantArt(facts: RoomObjectFacts, season: RoomSeason, extent: Dp) {
    val palette = Hearth.palette
    val mono = Hearth.eink.monochrome
    val leaf = when {
        mono -> palette.text
        season == RoomSeason.AUTUMN -> palette.ember
        season == RoomSeason.WINTER -> palette.textTertiary
        else -> palette.statusOK
    }
    val pot = if (mono) palette.text else palette.ember.copy(alpha = 0.5f).compositeOver(palette.bgSunken)
    val bloom = if (mono) palette.text else palette.ember
    val growth = (facts.goalFraction ?: 0f).coerceIn(0f, 1f)
    val complete = facts.goalComplete
    Canvas(Modifier.size(extent)) {
        val w = size.width
        val h = size.height
        val soil = h * 0.74f
        drawRoundRect(pot, topLeft = Offset(w * 0.3f, soil), size = Size(w * 0.4f, h * 0.24f), cornerRadius = CornerRadius(w * 0.06f))
        val top = soil - h * (0.2f + 0.46f * growth)
        drawLine(leaf, Offset(w / 2f, soil), Offset(w / 2f, top), strokeWidth = w * 0.05f, cap = StrokeCap.Round)
        val leaves = 1 + (growth * 4f).roundToInt()
        repeat(leaves) { index ->
            val y = soil - (soil - top) * (index + 1f) / (leaves + 1f)
            val leftward = index % 2 == 0
            drawOval(
                leaf,
                topLeft = Offset(if (leftward) w / 2f - w * 0.24f else w / 2f, y - h * 0.05f),
                size = Size(w * 0.24f, h * 0.1f),
            )
        }
        if (complete) drawCircle(bloom, radius = w * 0.09f, center = Offset(w / 2f, top))
    }
}

@Composable
private fun HourglassArt(focus: RoomFocusView, extent: Dp) {
    val palette = Hearth.palette
    val mono = Hearth.eink.monochrome
    val halfway = focus.remainingMs * 2 <= focus.minutes * 60_000L
    Icon(
        when (focus.phase) {
            RoomFocusPhase.IDLE -> Icons.Outlined.HourglassEmpty
            RoomFocusPhase.FINISHED -> Icons.Outlined.HourglassBottom
            else -> if (halfway) Icons.Outlined.HourglassBottom else Icons.Outlined.HourglassTop
        },
        contentDescription = null,
        tint = when {
            mono -> palette.text
            focus.phase == RoomFocusPhase.RUNNING -> palette.ember
            focus.phase == RoomFocusPhase.FINISHED -> palette.statusOK
            focus.phase == RoomFocusPhase.PAUSED -> palette.textSecondary
            else -> palette.textTertiary
        },
        modifier = Modifier.size(extent * 0.78f),
    )
}

@Composable
private fun CalendarArt(today: LocalDate, extent: Dp) {
    val palette = Hearth.palette
    val eink = Hearth.eink
    val shape = RoundedCornerShape(if (eink.sharpCorners) 0.dp else 6.dp)
    Column(
        Modifier.size(extent * 0.86f).clip(shape).background(palette.bg)
            .border(1.dp, if (eink.active) palette.text else palette.outline, shape),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            Modifier.fillMaxWidth().height(extent * 0.24f).background(if (eink.monochrome) palette.text else palette.ember),
        )
        Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
            Text(
                today.dayOfMonth.toString(),
                style = hearthDisplay((extent.value * 0.36f).sp, FontWeight.SemiBold),
                color = palette.text,
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun QuoteArt(framed: Boolean, shelves: RoomShelves, extent: Dp) {
    val palette = Hearth.palette
    val eink = Hearth.eink
    val shape = RoundedCornerShape(if (eink.sharpCorners) 0.dp else 4.dp)
    Box(
        Modifier.size(extent * 0.86f).clip(shape).background(palette.bg)
            .border(3.dp, if (eink.active) palette.text else shelfTone(shelves).compositeOver(palette.bgSunken), shape),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            Icons.Outlined.FormatQuote,
            contentDescription = null,
            tint = if (framed && !eink.monochrome) palette.ember else if (framed) palette.text else palette.textTertiary,
            modifier = Modifier.size(extent * 0.46f),
        )
    }
}

@Composable
private fun StackArt(count: Int, extent: Dp) {
    val palette = Hearth.palette
    val mono = Hearth.eink.monochrome
    Box(Modifier.size(extent), contentAlignment = Alignment.Center) {
        Icon(
            Icons.Outlined.Layers,
            contentDescription = null,
            tint = if (count > 0 && !mono) palette.ember else if (mono) palette.text else palette.textTertiary,
            modifier = Modifier.size(extent * 0.78f),
        )
        if (count > 0) {
            Box(
                Modifier.align(Alignment.TopEnd).sizeIn(minWidth = 16.dp, minHeight = 16.dp).clip(CircleShape)
                    .background(if (mono) palette.text else palette.ember),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    if (count > 9) "9+" else count.toString(),
                    style = hearthUI(9.sp, FontWeight.Bold),
                    color = if (mono) palette.bg else palette.readableOnEmber,
                    modifier = Modifier.padding(horizontal = 3.dp),
                )
            }
        }
    }
}

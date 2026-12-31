package com.enve.hearth.home

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import com.enve.engine.room.RoomAccount
import com.enve.engine.room.RoomDesign
import com.enve.engine.room.RoomLighting
import com.enve.engine.room.RoomMaterial
import com.enve.engine.room.RoomObject
import com.enve.engine.room.RoomPlacement
import com.enve.engine.room.RoomRow
import com.enve.engine.room.RoomSeason
import com.enve.engine.room.RoomShelves
import com.enve.engine.room.RoomSide
import com.enve.engine.room.RoomSize
import com.enve.hearth.design.EmberButton
import com.enve.hearth.design.Hearth
import com.enve.hearth.design.HearthChip
import com.enve.hearth.design.HearthText
import com.enve.hearth.design.HearthToggleRow
import com.enve.hearth.design.LocalMantelInset
import com.enve.hearth.design.Overline
import com.enve.hearth.design.QuietButton

private val PutAwaySpot = RoomPlacement(RoomRow.DESK, RoomSide.HIDDEN)

@Composable
internal fun HearthRoomCustomizer(
    draft: RoomDraft,
    sync: RoomSyncState,
    accounts: List<RoomAccount>,
    books: RoomShelfBooks,
    facts: RoomObjectFacts,
    readingEnabled: Boolean,
    onEdit: ((RoomDraft) -> RoomDraft) -> Unit,
    onApply: () -> Unit,
    onCancel: () -> Unit,
    onReset: () -> Unit,
    onClear: () -> Unit,
    onSelectAccount: (String?) -> Unit,
    onKeepAccountCopy: () -> Unit,
    onKeepDeviceCopy: () -> Unit,
) {
    val palette = Hearth.palette
    val objects = remember(readingEnabled) {
        if (readingEnabled) RoomPlaceableObjects else RoomPlaceableObjects - RoomObject.QUOTE
    }
    BackHandler(onBack = onCancel)
    sync.conflict?.let { RoomConflictDialog(it, onKeepAccountCopy, onKeepDeviceCopy) }

    Column(Modifier.fillMaxSize().background(palette.bg).statusBarsPadding().testTag("hearth-room-customizer")) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = Hearth.Spacing.L, vertical = Hearth.Spacing.M),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Hearth.Spacing.S),
        ) {
            QuietButton("Cancel", onCancel)
            Text(
                "Reading room",
                style = HearthText.BookTitle,
                color = palette.text,
                textAlign = TextAlign.Center,
                maxLines = 1,
                modifier = Modifier.weight(1f).semantics { heading() },
            )
            if (sync.busy) Text("Saving…", style = HearthText.Label, color = palette.textSecondary)
            else EmberButton("Apply", onClick = onApply)
        }
        LazyColumn(
            Modifier.fillMaxSize(),
            contentPadding = PaddingValues(bottom = LocalMantelInset.current + Hearth.Spacing.XL),
            verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.XL),
        ) {
            item(key = "preview") {
                Column(verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.S)) {
                    Overline("Live preview", Modifier.padding(horizontal = Hearth.Spacing.XL))
                    HearthRoom(
                        design = draft.design,
                        device = draft.device,
                        books = books,
                        facts = facts,
                        menu = emptyList(),
                        onObject = { target ->
                            if (target == RoomObject.LAMP) {
                                onEdit { it.copy(device = it.device.copy(lighting = HearthRoomPolicy.nextLighting(it.device.lighting))) }
                            }
                        },
                        onOpenBook = {},
                        readingEnabled = readingEnabled,
                    )
                }
            }
            item(key = "enabled") {
                Section("Hearth") {
                    HearthToggleRow("Show the reading room in place of the Continue and Recently Added rows", draft.enabled) { on ->
                        onEdit { it.copy(enabled = on) }
                    }
                    Note(if (draft.enabled) "Your other Hearth sections stay where they are." else "Your Hearth stays exactly as it is now.")
                }
            }
            item(key = "shelves") {
                Choices("Shelves", RoomShelves.entries, draft.design.shelves, RoomShelves::label) { choice ->
                    onEdit { it.copy(design = it.design.copy(shelves = choice)) }
                }
            }
            item(key = "material") {
                Choices("Bindings", RoomMaterial.entries, draft.design.material, RoomMaterial::label) { choice ->
                    onEdit { it.copy(design = it.design.copy(material = choice)) }
                }
            }
            item(key = "season") {
                Choices("Season", RoomSeason.entries, draft.design.season, RoomSeason::label) { choice ->
                    onEdit { it.copy(design = it.design.copy(season = choice)) }
                }
            }
            item(key = "placement") {
                PlacementBoard(draft.design, objects) { design -> onEdit { it.copy(design = design) } }
            }
            item(key = "device") {
                Column(verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.M)) {
                    Section("This device only") {
                        Note("Lighting, size, effects, privacy and motion never leave this device.")
                    }
                    Choices("Lighting", RoomLighting.entries, draft.device.lighting, RoomLighting::label) { choice ->
                        onEdit { it.copy(device = it.device.copy(lighting = choice)) }
                    }
                    Choices("Size", RoomSize.entries, draft.device.size, RoomSize::label) { choice ->
                        onEdit { it.copy(device = it.device.copy(size = choice)) }
                    }
                    Column(Modifier.padding(horizontal = Hearth.Spacing.XL)) {
                        HearthToggleRow("Glow and lighting effects", draft.device.effects) { on ->
                            onEdit { it.copy(device = it.device.copy(effects = on)) }
                        }
                        HearthToggleRow("Keep passages, milestones and goal details off the shelf labels", draft.device.privacy) { on ->
                            onEdit { it.copy(device = it.device.copy(privacy = on)) }
                        }
                        HearthToggleRow("Gentle motion", draft.device.motion) { on ->
                            onEdit { it.copy(device = it.device.copy(motion = on)) }
                        }
                    }
                }
            }
            if (accounts.isNotEmpty() || draft.accountId != null) {
                item(key = "account") {
                    Column(verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.S)) {
                        Choices(
                            "Account sync",
                            listOf<String?>(null) + accounts.map { it.id },
                            draft.accountId,
                            { id -> accounts.firstOrNull { it.id == id }?.name ?: if (id == null) "Off" else "Signed-out account" },
                            onSelectAccount,
                        )
                        Note(
                            sync.message ?: when {
                                sync.busy -> "Checking your account…"
                                draft.accountId == null -> "Your room stays on this device."
                                else -> "Shelves, bindings, season and placement sync with this Enve Library account when you apply."
                            },
                            Modifier.padding(horizontal = Hearth.Spacing.XL),
                        )
                    }
                }
            } else if (sync.message != null) {
                item(key = "sync-message") { Note(sync.message, Modifier.padding(horizontal = Hearth.Spacing.XL)) }
            }
            item(key = "reset") {
                Row(
                    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = Hearth.Spacing.XL),
                    horizontalArrangement = Arrangement.spacedBy(Hearth.Spacing.S),
                ) {
                    QuietButton("Reset", onReset)
                    QuietButton("Clear decorations", onClear)
                }
            }
        }
    }
}

@Composable
private fun RoomConflictDialog(conflict: RoomConflict, onKeepAccountCopy: () -> Unit, onKeepDeviceCopy: () -> Unit) {
    val palette = Hearth.palette
    AlertDialog(
        onDismissRequest = {},
        containerColor = palette.bgElevated,
        title = { Text("Two versions of your room", style = HearthText.BookTitle, color = palette.text) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.M)) {
                Text(
                    "Your account's room changed somewhere else. Choose which one to keep.",
                    style = HearthText.Body,
                    color = palette.textSecondary,
                )
                DesignSummary("This device", conflict.mine)
                DesignSummary("Your account", conflict.theirs)
            }
        },
        confirmButton = {
            TextButton(onClick = onKeepDeviceCopy) { Text("Keep this device's room", color = palette.ember) }
        },
        dismissButton = {
            TextButton(onClick = onKeepAccountCopy) { Text("Use the account's room", color = palette.text) }
        },
    )
}

@Composable
private fun DesignSummary(title: String, design: RoomDesign) {
    val palette = Hearth.palette
    val out = HearthRoomPolicy.visibleObjects(design)
    Column(verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.XXS)) {
        Overline(title)
        Text(
            "${design.shelves.label} shelves · ${design.material.label} bindings · ${design.season.label} season",
            style = HearthText.Caption,
            color = palette.text,
        )
        Text(
            if (out.isEmpty()) "No decorations out" else out.joinToString { it.label },
            style = HearthText.Caption,
            color = palette.textSecondary,
        )
    }
}

@Composable
private fun Section(title: String, content: @Composable () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(horizontal = Hearth.Spacing.XL), verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.S)) {
        Overline(title, Modifier.semantics { heading() })
        content()
    }
}

@Composable
private fun Note(text: String, modifier: Modifier = Modifier) {
    Text(text, style = HearthText.Caption, color = Hearth.palette.textSecondary, modifier = modifier)
}

@Composable
private fun <T> Choices(title: String, options: List<T>, selected: T, label: (T) -> String, onSelect: (T) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.S)) {
        Overline(title, Modifier.padding(horizontal = Hearth.Spacing.XL).semantics { heading() })
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = Hearth.Spacing.XL),
            horizontalArrangement = Arrangement.spacedBy(Hearth.Spacing.S),
        ) {
            options.forEach { option ->
                HearthChip(label(option), selected = option == selected, onClick = { onSelect(option) })
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PlacementBoard(design: RoomDesign, objects: List<RoomObject>, onChange: (RoomDesign) -> Unit) {
    val palette = Hearth.palette
    val current by rememberUpdatedState(design)
    val zones = remember { mutableStateMapOf<RoomPlacement, Rect>() }
    var selected by rememberSaveable { mutableStateOf<RoomObject?>(null) }
    var picking by rememberSaveable { mutableStateOf<RoomObject?>(null) }
    var refocus by remember { mutableStateOf<RoomObject?>(null) }
    var dragging by remember { mutableStateOf<RoomObject?>(null) }
    var dragPoint by remember { mutableStateOf(Offset.Zero) }
    val hover = if (dragging == null) null else zones.entries.firstOrNull { it.value.contains(dragPoint) }?.key

    fun move(target: RoomObject, spot: RoomPlacement) {
        val row = if (spot.side == RoomSide.HIDDEN) current.placementOf(target).row else spot.row
        onChange(HearthRoomPolicy.place(current, target, row, spot.side))
    }

    @Composable
    fun Zone(spot: RoomPlacement, title: String, residents: List<RoomObject>, modifier: Modifier) {
        val shape = RoundedCornerShape(Hearth.Radius.Inner)
        val armed = selected
        val lit = hover == spot || armed != null
        Column(
            modifier
                .onGloballyPositioned { zones[spot] = it.boundsInRoot() }
                .heightIn(min = 72.dp)
                .clip(shape)
                .background(if (hover == spot) palette.emberSoft else palette.bgElevated)
                .border(if (lit) 2.dp else 1.dp, if (lit) palette.ember else palette.hairline, shape)
                .then(
                    if (armed != null) {
                        Modifier.clickable(role = Role.Button, onClickLabel = "Place ${armed.label} here") {
                            move(armed, spot)
                            selected = null
                        }
                    } else {
                        Modifier
                    },
                )
                .padding(Hearth.Spacing.S)
                .testTag("hearth-room-zone-${spot.row.name.lowercase()}-${spot.side.name.lowercase()}"),
            verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.XS),
        ) {
            Text(title, style = HearthText.Caption.copy(fontWeight = FontWeight.Medium), color = palette.textSecondary)
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(Hearth.Spacing.XS),
                verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.XS),
            ) {
                residents.forEach { target ->
                    ObjectChip(
                        target = target,
                        position = HearthRoomPolicy.describe(current.placementOf(target)),
                        selected = selected == target,
                        refocus = refocus == target,
                        onRefocused = { refocus = null },
                        onTap = { selected = if (selected == target) null else target },
                        onPick = { picking = target },
                        onNudge = { rows, side ->
                            refocus = target
                            onChange(HearthRoomPolicy.nudge(current, target, rows, side))
                        },
                        onDragStart = { start ->
                            selected = null
                            dragging = target
                            dragPoint = start
                        },
                        onDrag = { dragPoint += it },
                        onDragEnd = { dropped ->
                            val spotUnder = zones.entries.firstOrNull { it.value.contains(dragPoint) }?.key
                            if (dropped && spotUnder != null) move(target, spotUnder)
                            dragging = null
                        },
                    )
                }
            }
        }
    }

    Column(
        Modifier.fillMaxWidth().padding(horizontal = Hearth.Spacing.XL).testTag("hearth-room-placement"),
        verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.S),
    ) {
        Overline("Placement", Modifier.semantics { heading() })
        Note("Hold and drag an object to a shelf end, or tap it and then tap a spot. With a keyboard, arrow keys move the focused object and Delete puts it away.")
        RoomRow.entries.forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(Hearth.Spacing.S)) {
                listOf(RoomSide.LEFT, RoomSide.RIGHT).forEach { side ->
                    Zone(
                        spot = RoomPlacement(row, side),
                        title = "${row.label} · ${side.label}",
                        residents = HearthRoomPolicy.objectsAt(design, row, side).filter { it in objects },
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }
        Zone(
            spot = PutAwaySpot,
            title = "Put away",
            residents = objects.filter { design.placementOf(it).side == RoomSide.HIDDEN },
            modifier = Modifier.fillMaxWidth(),
        )
        objects.forEach { target ->
            Row(
                Modifier.fillMaxWidth().heightIn(min = 48.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(Hearth.Spacing.S),
            ) {
                Icon(roomObjectIcon(target), contentDescription = null, tint = palette.textSecondary, modifier = Modifier.size(18.dp))
                Column(Modifier.weight(1f)) {
                    Text(target.label, style = HearthText.Label, color = palette.text)
                    Text(HearthRoomPolicy.describe(design.placementOf(target)), style = HearthText.Caption, color = palette.textSecondary)
                }
                TextButton(onClick = { picking = target }) { Text("Move ${target.label}", color = palette.ember) }
            }
        }
    }

    picking?.let { target ->
        PlacementPicker(
            target = target,
            placement = design.placementOf(target),
            onPick = { spot ->
                move(target, spot)
                picking = null
            },
            onDismiss = { picking = null },
        )
    }
}

@Composable
private fun ObjectChip(
    target: RoomObject,
    position: String,
    selected: Boolean,
    refocus: Boolean,
    onRefocused: () -> Unit,
    onTap: () -> Unit,
    onPick: () -> Unit,
    onNudge: (rows: Int, side: RoomSide?) -> Unit,
    onDragStart: (Offset) -> Unit,
    onDrag: (Offset) -> Unit,
    onDragEnd: (dropped: Boolean) -> Unit,
) {
    val palette = Hearth.palette
    val shape = if (Hearth.eink.sharpCorners) RoundedCornerShape(4.dp) else RoundedCornerShape(50)
    val requester = remember { FocusRequester() }
    var coordinates by remember { mutableStateOf<LayoutCoordinates?>(null) }
    var lift by remember { mutableStateOf(Offset.Zero) }
    val start by rememberUpdatedState(onDragStart)
    val drag by rememberUpdatedState(onDrag)
    val end by rememberUpdatedState(onDragEnd)
    LaunchedEffect(refocus) {
        if (refocus) {
            requester.requestFocus()
            onRefocused()
        }
    }
    Row(
        Modifier
            .zIndex(if (lift == Offset.Zero) 0f else 1f)
            .onGloballyPositioned { coordinates = it }
            .pointerInput(target) {
                detectDragGesturesAfterLongPress(
                    onDragStart = { touch -> start(coordinates?.localToRoot(touch) ?: Offset.Zero) },
                    onDrag = { change, amount ->
                        change.consume()
                        lift += amount
                        drag(amount)
                    },
                    onDragEnd = {
                        lift = Offset.Zero
                        end(true)
                    },
                    onDragCancel = {
                        lift = Offset.Zero
                        end(false)
                    },
                )
            }
            .graphicsLayer {
                translationX = lift.x
                translationY = lift.y
            }
            .focusRequester(requester)
            .onKeyEvent { event ->
                if (event.type != KeyEventType.KeyDown) return@onKeyEvent false
                when (event.key) {
                    Key.DirectionLeft -> onNudge(0, RoomSide.LEFT)
                    Key.DirectionRight -> onNudge(0, RoomSide.RIGHT)
                    Key.DirectionUp -> onNudge(-1, null)
                    Key.DirectionDown -> onNudge(1, null)
                    Key.Delete, Key.Backspace -> onNudge(0, RoomSide.HIDDEN)
                    else -> return@onKeyEvent false
                }
                true
            }
            .clip(shape)
            .background(if (selected) palette.emberSoft else palette.bg)
            .border(if (selected) 2.dp else 1.dp, if (selected) palette.ember else palette.outline, shape)
            .sizeIn(minHeight = 48.dp)
            .clickable(role = Role.Button, onClickLabel = if (selected) "Cancel move" else "Pick up to move", onClick = onTap)
            .semantics {
                stateDescription = if (selected) "Picked up, $position" else position
                customActions = listOf(
                    CustomAccessibilityAction("Choose a position") {
                        onPick()
                        true
                    },
                )
            }
            .padding(horizontal = Hearth.Spacing.M)
            .testTag("hearth-room-chip-${target.name.lowercase()}"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Hearth.Spacing.XS),
    ) {
        Icon(roomObjectIcon(target), contentDescription = null, tint = palette.ember, modifier = Modifier.size(16.dp))
        Text(target.label, style = HearthText.Caption.copy(fontWeight = FontWeight.Medium), color = palette.text, maxLines = 1)
    }
}

@Composable
private fun PlacementPicker(
    target: RoomObject,
    placement: RoomPlacement,
    onPick: (RoomPlacement) -> Unit,
    onDismiss: () -> Unit,
) {
    val palette = Hearth.palette
    val spots = RoomRow.entries.flatMap { row -> listOf(RoomPlacement(row, RoomSide.LEFT), RoomPlacement(row, RoomSide.RIGHT)) } + PutAwaySpot
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = palette.bgElevated,
        title = { Text("Move ${target.label}", style = HearthText.BookTitle, color = palette.text) },
        text = {
            Column {
                spots.forEach { spot ->
                    val chosen = if (spot.side == RoomSide.HIDDEN) placement.side == RoomSide.HIDDEN else spot == placement
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = 48.dp)
                            .selectable(selected = chosen, role = Role.RadioButton, onClick = { onPick(spot) }),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            if (chosen) "✓" else "",
                            style = HearthText.Label,
                            color = palette.ember,
                            modifier = Modifier.width(Hearth.Spacing.XXL),
                        )
                        Text(HearthRoomPolicy.describe(spot), style = HearthText.Label, color = if (chosen) palette.ember else palette.text)
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Done", color = palette.ember) } },
    )
}

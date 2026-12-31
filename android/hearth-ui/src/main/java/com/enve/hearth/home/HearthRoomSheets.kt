package com.enve.hearth.home

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material.icons.outlined.KeyboardArrowUp
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.enve.core.data.local.ReadingGoalMedia
import com.enve.core.data.model.AppMediaType
import com.enve.core.data.model.Book
import com.enve.core.data.model.HistorySession
import com.enve.core.data.model.ReaderAnnotation
import com.enve.engine.playback.PlaybackQueueItem
import com.enve.engine.room.HearthRoomSettings
import com.enve.engine.room.RoomFocus
import com.enve.engine.room.RoomObject
import com.enve.hearth.design.EmberButton
import com.enve.hearth.design.Hearth
import com.enve.hearth.design.HearthChip
import com.enve.hearth.design.HearthText
import com.enve.hearth.design.Overline
import com.enve.hearth.design.QuietButton
import com.enve.hearth.design.hearthDisplay
import com.enve.hearth.design.hearthUI
import com.enve.hearth.journal.DailyGoalProgress
import com.enve.hearth.journal.ReadingGoalRing
import com.enve.hearth.journal.ReadingGoalViewModel
import com.enve.hearth.shell.profileViewModel
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

private const val CALENDAR_DAYS = 28
private val FOCUS_CHOICES = listOf(15, RoomFocus.DEFAULT_MINUTES, 45, 60)

@Composable
internal fun rememberRoomFacts(vm: HearthRoomViewModel, settings: HearthRoomSettings): RoomObjectFacts {
    val goalVm: ReadingGoalViewModel = profileViewModel()
    val goal by goalVm.progress.collectAsStateWithLifecycle()
    val queue by vm.queue.collectAsStateWithLifecycle()
    val focus by vm.focus.collectAsStateWithLifecycle()
    val trophies by vm.trophies.collectAsStateWithLifecycle()
    val passage by vm.passage.collectAsStateWithLifecycle()
    val tracked = goal?.takeIf { it.goal.enabled }
    return RoomObjectFacts(
        today = LocalDate.now(),
        queueCount = queue.size,
        focus = focus,
        goalFraction = tracked?.fraction,
        goalComplete = tracked?.complete == true,
        goalSummary = tracked?.let(::goalSummary) ?: "No reading goal set",
        trophy = RoomTrophyPolicy.selected(trophies, settings.trophyKey),
        passageText = passage?.annotation?.selectedText?.trim(),
    )
}

private fun goalSummary(progress: DailyGoalProgress): String = when {
    !progress.scheduledToday -> "rest day"
    progress.complete -> "goal met"
    else -> "${progress.remainingMinutes} of ${progress.goal.targetMinutes} minutes left"
}

@Composable
internal fun HearthRoomSheets(
    active: RoomObject?,
    vm: HearthRoomViewModel,
    settings: HearthRoomSettings,
    books: List<Book>,
    onDismiss: () -> Unit,
    onOpenJournal: () -> Unit,
    onOpenAnnotation: (Book, ReaderAnnotation) -> Unit,
) {
    when (active) {
        RoomObject.STACK -> {
            val queue by vm.queue.collectAsStateWithLifecycle()
            val live by vm.queueLive.collectAsStateWithLifecycle()
            StackSheet(queue, live, vm::playQueued, vm::moveQueued, vm::removeQueued, onDismiss)
        }
        RoomObject.HOURGLASS -> {
            val focus by vm.focus.collectAsStateWithLifecycle()
            HourglassSheet(focus, vm::startFocus, vm::pauseFocus, vm::resumeFocus, vm::stopFocus, vm::resetFocus, onDismiss)
        }
        RoomObject.CALENDAR -> {
            val days by vm.days.collectAsStateWithLifecycle()
            CalendarSheet(days, books, onOpenJournal = { onDismiss(); onOpenJournal() }, onDismiss = onDismiss)
        }
        RoomObject.PLANT -> {
            val goalVm: ReadingGoalViewModel = profileViewModel()
            val goal by goalVm.progress.collectAsStateWithLifecycle()
            PlantSheet(goal, onOpenJournal = { onDismiss(); onOpenJournal() }, onDismiss = onDismiss)
        }
        RoomObject.TROPHY -> {
            val trophies by vm.trophies.collectAsStateWithLifecycle()
            TrophySheet(trophies, settings.trophyKey, vm::selectTrophy, onOpenJournal = { onDismiss(); onOpenJournal() }, onDismiss = onDismiss)
        }
        RoomObject.QUOTE -> {
            val passage by vm.passage.collectAsStateWithLifecycle()
            val choices by vm.passageChoices.collectAsStateWithLifecycle()
            QuoteSheet(
                passage = passage,
                choices = choices,
                onLoadChoices = vm::loadPassageChoices,
                onChoose = vm::framePassage,
                onOpen = { framed ->
                    onDismiss()
                    onOpenAnnotation(framed.book, framed.annotation)
                },
                onDismiss = onDismiss,
            )
        }
        RoomObject.LAMP, RoomObject.ENVELOPE, null -> Unit
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun RoomSheet(title: String, tag: String, onDismiss: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    val palette = Hearth.palette
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = palette.bgElevated,
        contentColor = palette.text,
    ) {
        Column(
            Modifier.fillMaxWidth().navigationBarsPadding().verticalScroll(rememberScrollState())
                .padding(horizontal = Hearth.Spacing.L).padding(bottom = Hearth.Spacing.XL).testTag(tag),
            verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.M),
        ) {
            Text(title, style = HearthText.BookTitle, color = palette.text, modifier = Modifier.semantics { heading() })
            content()
        }
    }
}

@Composable
private fun SheetNote(text: String) {
    Text(text, style = HearthText.Caption, color = Hearth.palette.textSecondary)
}

private data class QueueChange(val summary: String, val run: () -> Unit)

@Composable
private fun StackSheet(
    queue: List<PlaybackQueueItem>,
    live: Boolean,
    onPlay: (String) -> Unit,
    onMove: (String, Int) -> Unit,
    onRemove: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val palette = Hearth.palette
    var pending by remember { mutableStateOf<QueueChange?>(null) }
    fun request(summary: String, run: () -> Unit) {
        if (live) pending = QueueChange(summary, run) else run()
    }
    RoomSheet("Up next", "hearth-room-stack", onDismiss) {
        if (queue.isEmpty()) {
            SheetNote("Nothing is queued. Choose Play next or Add to queue on any audiobook and it stacks up here.")
        } else if (live) {
            SheetNote("Playback is live. You'll be asked before the queue changes.")
        }
        queue.forEachIndexed { index, item ->
            val book = item.book
            Row(
                Modifier.fillMaxWidth().heightIn(min = 56.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(Hearth.Spacing.XS),
            ) {
                Text("${index + 1}", style = hearthDisplay(16.sp, FontWeight.SemiBold), color = palette.textTertiary, modifier = Modifier.padding(end = Hearth.Spacing.S))
                Column(Modifier.weight(1f)) {
                    Text(book.title, style = HearthText.Label, color = palette.text, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    book.author?.takeIf(String::isNotBlank)?.let {
                        Text(it, style = HearthText.Caption, color = palette.textSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
                IconButton(onClick = { request("Play “${book.title}” now") { onPlay(book.uniqueKey) } }) {
                    Icon(Icons.Outlined.PlayArrow, contentDescription = "Play ${book.title} now", tint = palette.ember)
                }
                IconButton(
                    onClick = { request("Move “${book.title}” earlier") { onMove(book.uniqueKey, -1) } },
                    enabled = index > 0,
                ) {
                    Icon(
                        Icons.Outlined.KeyboardArrowUp,
                        contentDescription = "Move ${book.title} earlier",
                        tint = if (index > 0) palette.text else palette.textTertiary,
                    )
                }
                IconButton(
                    onClick = { request("Move “${book.title}” later") { onMove(book.uniqueKey, 1) } },
                    enabled = index < queue.lastIndex,
                ) {
                    Icon(
                        Icons.Outlined.KeyboardArrowDown,
                        contentDescription = "Move ${book.title} later",
                        tint = if (index < queue.lastIndex) palette.text else palette.textTertiary,
                    )
                }
                IconButton(onClick = { request("Remove “${book.title}” from Up next") { onRemove(book.uniqueKey) } }) {
                    Icon(Icons.Outlined.Close, contentDescription = "Remove ${book.title} from Up next", tint = palette.textSecondary)
                }
            }
        }
    }
    pending?.let { change ->
        AlertDialog(
            onDismissRequest = { pending = null },
            containerColor = palette.bgElevated,
            title = { Text("Change the live queue?", style = HearthText.BookTitle, color = palette.text) },
            text = {
                Text(
                    "${change.summary}. This changes what plays after the current title.",
                    style = HearthText.Body,
                    color = palette.textSecondary,
                )
            },
            confirmButton = {
                TextButton(onClick = { change.run(); pending = null }) { Text("Change queue", color = palette.ember) }
            },
            dismissButton = {
                TextButton(onClick = { pending = null }) { Text("Keep queue", color = palette.text) }
            },
        )
    }
}

@Composable
private fun HourglassSheet(
    focus: RoomFocusView,
    onStart: (Int) -> Unit,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onStop: () -> Unit,
    onReset: () -> Unit,
    onDismiss: () -> Unit,
) {
    val palette = Hearth.palette
    var minutes by rememberSaveable { mutableIntStateOf(focus.minutes) }
    val credited = focus.creditedSeconds / 60L
    RoomSheet("Focus timer", "hearth-room-hourglass", onDismiss) {
        when (focus.phase) {
            RoomFocusPhase.IDLE -> {
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(Hearth.Spacing.S)) {
                    (FOCUS_CHOICES + minutes).distinct().sorted().forEach { choice ->
                        HearthChip("$choice min", selected = choice == minutes, onClick = { minutes = choice })
                    }
                }
                EmberButton("Start focus timer", onClick = { onStart(minutes) })
            }
            RoomFocusPhase.RUNNING, RoomFocusPhase.PAUSED -> {
                Text(clock(focus.remainingMs), style = HearthText.SectionNumber, color = palette.text)
                Text(
                    if (focus.phase == RoomFocusPhase.PAUSED) "Paused" else "of ${focus.minutes} minutes",
                    style = HearthText.Caption,
                    color = palette.textSecondary,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(Hearth.Spacing.S)) {
                    if (focus.phase == RoomFocusPhase.PAUSED) EmberButton("Resume", onClick = onResume)
                    else QuietButton("Pause", onPause)
                    QuietButton("Stop", onStop)
                }
            }
            RoomFocusPhase.FINISHED -> {
                Text("Session finished", style = HearthText.Label, color = palette.text)
                EmberButton("New timer", onClick = onReset)
            }
        }
        if (focus.phase != RoomFocusPhase.IDLE) {
            Text(
                when (credited) {
                    0L -> "No reading or listening time credited yet"
                    1L -> "1 minute credited from your sessions"
                    else -> "$credited minutes credited from your sessions"
                },
                style = HearthText.Body,
                color = palette.text,
            )
        }
        SheetNote("This timer runs on its own and never touches the player's sleep timer. Only time logged by real reading or listening sessions is credited.")
    }
}

private fun clock(remainingMs: Long): String {
    val seconds = (remainingMs + 999L) / 1_000L
    return "%d:%02d".format(seconds / 60L, seconds % 60L)
}

@Composable
private fun CalendarSheet(
    days: Map<LocalDate, List<HistorySession>>,
    books: List<Book>,
    onOpenJournal: () -> Unit,
    onDismiss: () -> Unit,
) {
    val palette = Hearth.palette
    val today = remember { LocalDate.now() }
    var selectedDay by rememberSaveable { mutableLongStateOf(today.toEpochDay()) }
    val day = LocalDate.ofEpochDay(selectedDay)
    val sessions = days[day].orEmpty()
    val titles = remember(books) { books.associate { it.uniqueKey to it.title } }
    val perBook = remember(sessions) { sessions.groupBy(HistorySession::bookKey).toList() }
    val formatter = remember { DateTimeFormatter.ofLocalizedDate(FormatStyle.FULL) }
    RoomSheet("Journal day", "hearth-room-calendar", onDismiss) {
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(Hearth.Spacing.S)) {
            repeat(CALENDAR_DAYS) { back ->
                val option = today.minusDays(back.toLong())
                val label = when (back) {
                    0 -> "Today"
                    1 -> "Yesterday"
                    else -> "${option.dayOfMonth}/${option.monthValue}"
                }
                HearthChip(
                    if (option in days) "$label •" else label,
                    selected = option == day,
                    onClick = { selectedDay = option.toEpochDay() },
                )
            }
        }
        Text(day.format(formatter), style = HearthText.Label, color = palette.text)
        if (sessions.isEmpty()) {
            SheetNote("No reading or listening logged on this day.")
        } else {
            val total = sessions.sumOf(HistorySession::activeDurationSeconds) / 60L
            Text("$total min across ${perBook.size} ${if (perBook.size == 1) "title" else "titles"}", style = HearthText.Body, color = palette.textSecondary)
            perBook.forEach { (key, entries) ->
                val minutes = entries.sumOf(HistorySession::activeDurationSeconds) / 60L
                val listened = entries.any { it.mediaType == AppMediaType.AUDIOBOOK || it.mediaType == AppMediaType.PODCAST }
                Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        titles[key] ?: "A book no longer on your shelves",
                        style = HearthText.Label,
                        color = palette.text,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f).padding(end = Hearth.Spacing.M),
                    )
                    Text("${if (listened) "Listened" else "Read"} · $minutes min", style = HearthText.Caption, color = palette.textSecondary)
                }
            }
        }
        EmberButton("Open Journal", onClick = onOpenJournal)
    }
}

@Composable
private fun PlantSheet(goal: DailyGoalProgress?, onOpenJournal: () -> Unit, onDismiss: () -> Unit) {
    val palette = Hearth.palette
    val tracked = goal?.takeIf { it.goal.enabled }
    RoomSheet("Reading goal", "hearth-room-plant", onDismiss) {
        if (tracked == null) {
            SheetNote("The plant grows with your reading goal. Set one in the Journal and it starts to leaf out.")
            EmberButton("Set a goal in Journal", onClick = onOpenJournal)
        } else {
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                if (tracked.scheduledToday) ReadingGoalRing(tracked, size = 104.dp)
                else Text("Rest day", style = HearthText.BookTitle, color = palette.text)
            }
            val media = tracked.goal.media
            if (media != ReadingGoalMedia.LISTENING) {
                Text("Read ${tracked.periodReadingSeconds / 60L} min this period", style = HearthText.Body, color = palette.text)
            }
            if (media != ReadingGoalMedia.READING) {
                Text("Listened ${tracked.periodListeningSeconds / 60L} min this period", style = HearthText.Body, color = palette.text)
            }
            if (tracked.streak > 0) {
                Text(
                    if (tracked.streak == 1) "1 day in a row" else "${tracked.streak} days in a row",
                    style = HearthText.Caption,
                    color = palette.textSecondary,
                )
            }
            QuietButton("Open Journal", onOpenJournal)
        }
    }
}

@Composable
private fun TrophySheet(
    trophies: List<RoomTrophy>,
    selectedKey: String?,
    onSelect: (String?) -> Unit,
    onOpenJournal: () -> Unit,
    onDismiss: () -> Unit,
) {
    val shown = RoomTrophyPolicy.selected(trophies, selectedKey)
    RoomSheet("Milestones", "hearth-room-trophy", onDismiss) {
        if (trophies.isEmpty()) {
            SheetNote("Finish a book or a series, build listening hours or keep a goal streak, and the milestone can stand here.")
            QuietButton("Open Journal", onOpenJournal)
        } else {
            SheetNote("Choose one earned milestone to display on the shelf.")
            RoomTrophyKind.entries.forEach { kind ->
                val earned = trophies.filter { it.kind == kind }
                if (earned.isNotEmpty()) {
                    Overline(kind.label)
                    earned.forEach { trophy ->
                        ChoiceLine(trophy.title, trophy.detail, selected = trophy.key == shown?.key) { onSelect(trophy.key) }
                    }
                }
            }
            ChoiceLine("No milestone on display", null, selected = shown == null) { onSelect(null) }
        }
    }
}

@Composable
private fun ChoiceLine(title: String, detail: String?, selected: Boolean, onClick: () -> Unit) {
    val palette = Hearth.palette
    Column(
        Modifier.fillMaxWidth().heightIn(min = 48.dp)
            .selectable(selected = selected, role = Role.RadioButton, onClick = onClick)
            .padding(vertical = Hearth.Spacing.XS),
        verticalArrangement = Arrangement.Center,
    ) {
        Text(
            if (selected) "✓ $title" else title,
            style = HearthText.Label,
            color = if (selected) palette.ember else palette.text,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        detail?.let { Text(it, style = HearthText.Caption, color = palette.textSecondary, maxLines = 2, overflow = TextOverflow.Ellipsis) }
    }
}

@Composable
private fun QuoteSheet(
    passage: RoomFramedPassage?,
    choices: List<RoomFramedPassage>?,
    onLoadChoices: () -> Unit,
    onChoose: (RoomFramedPassage?) -> Unit,
    onOpen: (RoomFramedPassage) -> Unit,
    onDismiss: () -> Unit,
) {
    val palette = Hearth.palette
    var choosing by rememberSaveable { mutableStateOf(false) }
    val browsing = choosing || passage == null
    LaunchedEffect(browsing) { if (browsing) onLoadChoices() }
    RoomSheet("Framed passage", "hearth-room-quote", onDismiss) {
        if (!browsing) {
            Text(
                "“${passage.annotation.selectedText.trim()}”",
                style = hearthDisplay(17.sp, FontWeight.Normal).copy(fontStyle = FontStyle.Italic),
                color = palette.text,
                maxLines = 12,
                overflow = TextOverflow.Ellipsis,
            )
            Overline(passage.book.title, color = palette.textTertiary)
            EmberButton("Open in book", onClick = { onOpen(passage) })
            Row(horizontalArrangement = Arrangement.spacedBy(Hearth.Spacing.S)) {
                QuietButton("Choose another", { choosing = true })
                QuietButton("Take down", { onChoose(null) })
            }
        } else {
            SheetNote("Nothing hangs here until you choose a highlight. Your choice stays with this profile on this device.")
            when {
                choices == null -> SheetNote("Gathering your highlights…")
                choices.isEmpty() -> SheetNote("Highlight a passage while reading and you can frame it here.")
                else -> choices.forEach { choice ->
                    Column(
                        Modifier.fillMaxWidth().heightIn(min = 56.dp)
                            .clickable(role = Role.Button, onClickLabel = "Frame this passage") {
                                onChoose(choice)
                                choosing = false
                            }
                            .padding(vertical = Hearth.Spacing.S),
                        verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.XXS),
                    ) {
                        Text(
                            "“${choice.annotation.selectedText.trim()}”",
                            style = hearthUI(14.sp),
                            color = palette.text,
                            maxLines = 3,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(choice.book.title, style = HearthText.Caption, color = palette.textSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
            if (passage != null) QuietButton("Keep the current passage", { choosing = false })
        }
    }
}

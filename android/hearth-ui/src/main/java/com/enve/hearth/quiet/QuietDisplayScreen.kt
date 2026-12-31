package com.enve.hearth.quiet

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.enve.core.data.model.Book
import com.enve.engine.eink.QuietDisplayPreferences
import com.enve.engine.eink.QuietIdleContent
import com.enve.hearth.design.EmberButton
import com.enve.hearth.design.Hearth
import com.enve.hearth.design.HearthChip
import com.enve.hearth.design.HearthText
import com.enve.hearth.design.HearthToggleRow
import com.enve.hearth.design.LocalMantelInset
import com.enve.hearth.design.Overline
import com.enve.hearth.journal.ReadingHistory
import com.enve.hearth.shell.LocalEinkPageTurnRefresh
import com.enve.hearth.shell.LocalHearthPageKeys
import com.enve.hearth.shell.profileViewModel
import kotlinx.coroutines.delay
import java.time.YearMonth
import java.time.ZoneId
import java.time.temporal.WeekFields

private const val CALENDAR_MONTHS_BACK = 11

@Composable
fun QuietDisplayScreen(
    onBack: () -> Unit,
    onOpenBook: (Book) -> Unit,
    onOpenInbox: (() -> Unit)? = null,
) {
    val vm: QuietDisplayViewModel = profileViewModel()
    val palette = Hearth.palette
    val einkState by vm.einkState.collectAsStateWithLifecycle()
    val inboxes by vm.inboxes.collectAsStateWithLifecycle()
    var inboxId by remember { mutableStateOf<String?>(null) }
    val prefs by vm.preferences.collectAsStateWithLifecycle()
    val readingEnabled by vm.readingEnabled.collectAsStateWithLifecycle()
    val shelves by vm.shelves.collectAsStateWithLifecycle()
    val resumeBook by vm.resumeBook.collectAsStateWithLifecycle()
    val sessions by vm.historySessions.collectAsStateWithLifecycle()
    val highlights by vm.highlights.collectAsStateWithLifecycle()
    val connectionIds by vm.connectionIds.collectAsStateWithLifecycle()
    val syncStatus by vm.syncStatus.collectAsStateWithLifecycle()
    val nowMs by vm.nowMs.collectAsStateWithLifecycle()

    val view = LocalView.current
    val locale = LocalConfiguration.current.locales[0]
    val zone = remember { ZoneId.systemDefault() }
    val pageTurnRefresh by rememberUpdatedState(LocalEinkPageTurnRefresh.current)

    var shelf by rememberSaveable { mutableStateOf(QuietShelf.CONTINUE) }
    var shelfPage by rememberSaveable { mutableIntStateOf(0) }
    var highlightPage by rememberSaveable { mutableIntStateOf(0) }
    var monthsBack by rememberSaveable { mutableIntStateOf(0) }
    var consentOpen by rememberSaveable { mutableStateOf(false) }
    var foreground by remember { mutableStateOf(true) }
    var idleShowing by remember { mutableStateOf(false) }
    var activity by remember { mutableIntStateOf(0) }
    val listState = rememberLazyListState()

    val today = remember(nowMs, zone) { ReadingHistory.day(nowMs, zone) }
    val currentMonth = remember(sessions, today, nowMs, zone, locale) {
        QuietCalendar.month(sessions, YearMonth.from(today), nowMs, zone, WeekFields.of(locale).firstDayOfWeek)
    }
    val shownMonth = remember(sessions, today, monthsBack, nowMs, zone, locale) {
        QuietCalendar.month(
            sessions,
            YearMonth.from(today).minusMonths(monthsBack.toLong()),
            nowMs,
            zone,
            WeekFields.of(locale).firstDayOfWeek,
        )
    }

    val knownConnections = connectionIds.orEmpty()
    val signedIn = knownConnections.isNotEmpty()
    val idlePassage = QuietIdle.passage(prefs, knownConnections)?.takeIf { passage ->
        readingEnabled && highlights.any { QuietHighlights.isIdlePassage(it, passage) }
    }
    val idleVisible = QuietIdle.visible(prefs, foreground, signedIn, idleShowing)
    val idleArmed = inboxId == null && QuietIdle.armed(prefs, foreground, signedIn, idleShowing)

    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        foreground = true
        vm.refreshClock()
    }
    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) {
        foreground = false
        idleShowing = false
    }
    LaunchedEffect(connectionIds) { idleShowing = false }
    LaunchedEffect(idleArmed, activity, prefs.idleDelayMinutes) {
        if (idleArmed) {
            delay(QuietIdle.delayMillis(prefs))
            vm.refreshClock()
            idleShowing = true
            pageTurnRefresh()
        }
    }
    LaunchedEffect(nowMs, foreground) {
        if (foreground) {
            delay(QuietCalendar.millisUntilNextDay(nowMs, zone))
            vm.refreshClock()
        }
    }

    val dismissIdle = {
        idleShowing = false
        activity++
        pageTurnRefresh()
    }
    BackHandler(enabled = idleVisible, onBack = dismissIdle)

    val shelfBooks = shelves[shelf].orEmpty()
    val shelfPageState = QuietPaging.page(shelfBooks, shelfPage, QuietPaging.SHELF_ROWS)
    val latestShelfPage by rememberUpdatedState(shelfPageState)
    val turnShelfPage = remember {
        { forward: Boolean ->
            val current = latestShelfPage
            if (if (forward) current.hasNext else current.hasPrevious) {
                shelfPage = current.index + if (forward) 1 else -1
                activity++
                pageTurnRefresh()
            }
        }
    }
    val pageKeys = LocalHearthPageKeys.current
    val einkActive = einkState.active
    DisposableEffect(pageKeys, einkActive, idleVisible) {
        val detach = if (pageKeys != null && einkActive && !idleVisible) pageKeys.attach(turnShelfPage) else null
        onDispose { detach?.invoke() }
    }

    if (!foreground) {
        Box(Modifier.fillMaxSize().background(palette.bg))
        return
    }
    inboxes.firstOrNull { it.connectionId == inboxId }?.let { book ->
        com.enve.hearth.detail.RoomDeliverySheet(listOf(book), vm.deliveries, inboxOnly = true) {
            inboxId = null
            activity++
        }
    }
    if (idleVisible) {
        QuietIdleScreen(
            content = QuietIdle.content(prefs.copy(passage = idlePassage), knownConnections),
            today = today,
            month = currentMonth,
            passage = idlePassage,
            locale = locale,
            onDismiss = dismissIdle,
        )
        return
    }

    if (consentOpen) {
        QuietIdleConsentDialog(
            delayMinutes = prefs.idleDelayMinutes,
            onConfirm = {
                consentOpen = false
                activity++
                vm.setIdleScreenEnabled(true)
            },
            onDismiss = {
                consentOpen = false
                activity++
            },
        )
    }

    Column(
        Modifier
            .fillMaxSize()
            .background(palette.bg)
            .testTag("quiet-display")
            .pointerInput(Unit) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                    activity++
                }
            },
    ) {
        Row(
            Modifier.fillMaxWidth().statusBarsPadding().padding(Hearth.Spacing.S),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                Modifier.size(48.dp).clip(CircleShape).clickable(role = Role.Button, onClick = onBack),
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.AutoMirrored.Outlined.ArrowBack, "Back", tint = palette.text, modifier = Modifier.size(26.dp))
            }
            Spacer(Modifier.size(Hearth.Spacing.S))
            Column(Modifier.weight(1f)) {
                Overline("E-Ink")
                Text(
                    "Quiet display",
                    style = HearthText.ScreenTitle,
                    color = palette.text,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.semantics { heading() },
                )
            }
        }
        LazyColumn(
            modifier = Modifier.testTag("quiet-sections"),
            state = listState,
            contentPadding = PaddingValues(
                start = Hearth.Spacing.L,
                end = Hearth.Spacing.L,
                top = Hearth.Spacing.M,
                bottom = LocalMantelInset.current + Hearth.Spacing.XL,
            ),
            verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.L),
        ) {
            item(key = "resume") {
                QuietSection("Resume", "quiet-resume") {
                    val book = resumeBook
                    if (book == null) {
                        QuietNote("Nothing to resume yet. Open a book from a shelf below.")
                    } else {
                        QuietBookText(book, readingEnabled, titleLines = 3)
                        val label = QuietBooks.resumeLabel(book, readingEnabled)
                        EmberButton(
                            label,
                            onClick = {
                                activity++
                                onOpenBook(book)
                            },
                            modifier = Modifier.fillMaxWidth().semantics { contentDescription = "$label, ${book.title}" },
                        )
                    }
                }
            }
            item(key = "shelves") {
                QuietSection("Shelves", "quiet-shelves") {
                    QuietChips(QuietShelf.entries.map { it.label to (it == shelf) }) { index ->
                        activity++
                        shelf = QuietShelf.entries[index]
                        shelfPage = 0
                        pageTurnRefresh()
                    }
                    if (shelfBooks.isEmpty()) {
                        QuietNote(shelf.emptyMessage)
                    } else {
                        shelfPageState.items.forEachIndexed { index, book ->
                            if (index > 0) QuietRule()
                            QuietBookRow(book, readingEnabled) {
                                activity++
                                onOpenBook(book)
                            }
                        }
                        QuietPagerControls(
                            page = shelfPageState,
                            subject = shelf.label,
                            onPrevious = { turnShelfPage(false) },
                            onNext = { turnShelfPage(true) },
                        )
                    }
                }
            }
            item(key = "calendar") {
                QuietSection("Calendar", "quiet-calendar") {
                    Text(
                        QuietCalendar.title(shownMonth.month, locale),
                        style = HearthText.BookTitle,
                        color = palette.text,
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    )
                    QuietCalendarGrid(shownMonth, locale)
                    QuietNote(QuietCalendar.summary(shownMonth))
                    QuietNote("The framed day is today. Bold, underlined days have reading or listening.")
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Hearth.Spacing.S)) {
                        QuietAction(
                            "‹ Earlier",
                            onClick = {
                                activity++
                                monthsBack += 1
                                pageTurnRefresh()
                            },
                            modifier = Modifier.weight(1f),
                            enabled = monthsBack < CALENDAR_MONTHS_BACK,
                            description = "Earlier month",
                        )
                        QuietAction(
                            "Later ›",
                            onClick = {
                                activity++
                                monthsBack -= 1
                                pageTurnRefresh()
                            },
                            modifier = Modifier.weight(1f),
                            enabled = monthsBack > 0,
                            description = "Later month",
                        )
                    }
                }
            }
            if (prefs.showHighlights) {
                item(key = "highlights") {
                    QuietSection("Highlights", "quiet-highlights") {
                        if (highlights.isEmpty()) {
                            QuietNote("No highlights in your in-progress books yet.")
                        } else {
                            val page = QuietPaging.page(highlights, highlightPage, QuietPaging.HIGHLIGHT_ROWS)
                            page.items.forEachIndexed { index, highlight ->
                                if (index > 0) QuietRule()
                                QuietHighlightRow(
                                    highlight = highlight,
                                    onIdleScreen = QuietHighlights.isIdlePassage(highlight, prefs.passage),
                                    onUse = {
                                        activity++
                                        vm.useAsIdlePassage(highlight)
                                    },
                                    onRemove = {
                                        activity++
                                        vm.clearIdlePassage()
                                    },
                                )
                            }
                            QuietPagerControls(
                                page = page,
                                subject = "Highlights",
                                onPrevious = {
                                    activity++
                                    highlightPage = page.index - 1
                                    pageTurnRefresh()
                                },
                                onNext = {
                                    activity++
                                    highlightPage = page.index + 1
                                    pageTurnRefresh()
                                },
                            )
                        }
                    }
                }
            }
            if (inboxes.isNotEmpty()) {
                item(key = "deliveries") {
                    QuietSection("Reader deliveries", "quiet-deliveries") {
                        inboxes.forEach { book ->
                            QuietAction(
                                if (inboxes.size > 1) "Deliveries · ${book.libraryName}" else "View deliveries",
                                onClick = { inboxId = book.connectionId },
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    }
                }
            }
            if (onOpenInbox != null) {
                item(key = "inbox") {
                    QuietSection("Inbox", "quiet-inbox") {
                        QuietNote("Review books waiting in Book Drop.")
                        QuietAction(
                            "Open inbox",
                            onClick = {
                                activity++
                                onOpenInbox()
                            },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            }
            item(key = "sync") {
                QuietSection("Sync", "quiet-sync") {
                    QuietSyncBlock(syncStatus) {
                        activity++
                        vm.syncNow()
                    }
                }
            }
            item(key = "options") {
                QuietSection("Display options", "quiet-options") {
                    HearthToggleRow("Show recent highlights", prefs.showHighlights) { shown ->
                        activity++
                        highlightPage = 0
                        vm.setHighlightsShown(shown)
                    }
                    HearthToggleRow("Idle screen", prefs.idleScreenEnabled) { enabled ->
                        activity++
                        if (enabled) consentOpen = true else vm.setIdleScreenEnabled(false)
                    }
                    if (prefs.idleScreenEnabled) {
                        QuietIdleOptions(
                            prefs = prefs,
                            passageAvailable = idlePassage != null,
                            signedIn = signedIn,
                            onContent = { content ->
                                activity++
                                vm.setIdleContent(content)
                            },
                            onDelay = { minutes ->
                                activity++
                                vm.setIdleDelayMinutes(minutes)
                            },
                            onPreview = {
                                vm.refreshClock()
                                idleShowing = true
                                pageTurnRefresh()
                            },
                        )
                    } else {
                        QuietNote("Off. Nothing is shown in place of this screen unless you turn the idle screen on.")
                    }
                    if (einkState.nativeRefresh) {
                        QuietAction(
                            "Refresh screen now",
                            onClick = {
                                activity++
                                vm.requestFullRefresh(view)
                            },
                            modifier = Modifier.fillMaxWidth(),
                            description = "Refresh screen now to clear ghosting",
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun QuietSection(title: String, tag: String, content: @Composable ColumnScope.() -> Unit) {
    val palette = Hearth.palette
    val eink = Hearth.eink
    val shape = RoundedCornerShape(if (eink.sharpCorners) 0.dp else Hearth.Radius.Card)
    Column(Modifier.testTag(tag), verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.S)) {
        Overline(title, Modifier.semantics { heading() })
        Column(
            Modifier
                .fillMaxWidth()
                .clip(shape)
                .background(palette.bgElevated)
                .border(1.dp, if (eink.active) palette.text else palette.hairline, shape)
                .padding(Hearth.Spacing.M),
            verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.S),
            content = content,
        )
    }
}

@Composable
private fun QuietNote(text: String, modifier: Modifier = Modifier) {
    Text(text, style = HearthText.Caption, color = Hearth.palette.textSecondary, modifier = modifier)
}

@Composable
private fun QuietRule() {
    Box(Modifier.fillMaxWidth().heightIn(min = 1.dp).background(Hearth.palette.hairline))
}

@Composable
private fun QuietChips(options: List<Pair<String, Boolean>>, onSelect: (Int) -> Unit) {
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(Hearth.Spacing.S),
    ) {
        options.forEachIndexed { index, (label, selected) ->
            HearthChip(label, selected = selected, onClick = { onSelect(index) })
        }
    }
}

@Composable
private fun QuietAction(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    description: String = text,
) {
    val palette = Hearth.palette
    val shape = RoundedCornerShape(if (Hearth.eink.sharpCorners) 0.dp else Hearth.Radius.Inner)
    Box(
        modifier
            .clip(shape)
            .background(palette.bgElevated)
            .border(if (enabled) 1.5.dp else 1.dp, if (enabled) palette.text else palette.hairline, shape)
            .heightIn(min = 48.dp)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .semantics { contentDescription = description }
            .padding(horizontal = Hearth.Spacing.L, vertical = Hearth.Spacing.M),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text,
            style = HearthText.Label,
            color = if (enabled) palette.text else palette.textTertiary,
            textAlign = TextAlign.Center,
        )
    }
}

@Composable
private fun QuietBookText(book: Book, readingEnabled: Boolean, titleLines: Int) {
    val palette = Hearth.palette
    Text(
        book.title,
        style = if (titleLines > 2) HearthText.BookTitle else HearthText.Label,
        color = palette.text,
        maxLines = titleLines,
        overflow = TextOverflow.Ellipsis,
    )
    book.author?.takeIf(String::isNotBlank)?.let { author ->
        Text(author, style = HearthText.Caption, color = palette.textSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
    Text(
        QuietBooks.statusLine(book, readingEnabled),
        style = HearthText.Caption.copy(fontWeight = FontWeight.Medium),
        color = palette.text,
    )
}

@Composable
private fun QuietBookRow(book: Book, readingEnabled: Boolean, onOpen: () -> Unit) {
    val description = QuietBooks.description(book, readingEnabled)
    Column(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .clickable(role = Role.Button, onClickLabel = "Open", onClick = onOpen)
            .semantics { contentDescription = description }
            .padding(vertical = Hearth.Spacing.XS),
        verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.XXS, Alignment.CenterVertically),
    ) {
        QuietBookText(book, readingEnabled, titleLines = 2)
    }
}

@Composable
private fun QuietPagerControls(page: QuietPage<*>, subject: String, onPrevious: () -> Unit, onNext: () -> Unit) {
    if (page.count <= 1) return
    Text(
        page.label,
        style = HearthText.Caption,
        color = Hearth.palette.textSecondary,
        textAlign = TextAlign.Center,
        modifier = Modifier.fillMaxWidth().semantics {
            liveRegion = LiveRegionMode.Polite
            contentDescription = "$subject, ${page.label}"
        },
    )
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Hearth.Spacing.S)) {
        QuietAction(
            "‹ Previous",
            onClick = onPrevious,
            modifier = Modifier.weight(1f),
            enabled = page.hasPrevious,
            description = "Previous page of $subject",
        )
        QuietAction(
            "Next ›",
            onClick = onNext,
            modifier = Modifier.weight(1f),
            enabled = page.hasNext,
            description = "Next page of $subject",
        )
    }
}

@Composable
private fun QuietHighlightRow(
    highlight: QuietHighlight,
    onIdleScreen: Boolean,
    onUse: () -> Unit,
    onRemove: () -> Unit,
) {
    val palette = Hearth.palette
    Column(verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.XS)) {
        Text(highlight.text, style = HearthText.Body, color = palette.text, maxLines = 8, overflow = TextOverflow.Ellipsis)
        QuietNote(highlight.attribution)
        if (onIdleScreen) {
            QuietNote("Chosen for your idle screen.")
            QuietAction(
                "Remove from idle screen",
                onClick = onRemove,
                modifier = Modifier.fillMaxWidth(),
                description = "Remove this passage from the idle screen",
            )
        } else {
            QuietAction(
                "Show on idle screen",
                onClick = onUse,
                modifier = Modifier.fillMaxWidth(),
                description = "Show this passage on the idle screen",
            )
        }
    }
}

@Composable
private fun QuietSyncBlock(status: QuietSyncStatus, onSync: () -> Unit) {
    val palette = Hearth.palette
    val shape = RoundedCornerShape(if (Hearth.eink.sharpCorners) 0.dp else Hearth.Radius.Inner)
    Column(
        Modifier
            .fillMaxWidth()
            .testTag("quiet-sync-status")
            .then(if (status.failed) Modifier.border(2.dp, palette.text, shape).padding(Hearth.Spacing.S) else Modifier)
            .semantics(mergeDescendants = true) {
                liveRegion = LiveRegionMode.Polite
                contentDescription = status.description
            },
        verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.XXS),
    ) {
        Text(
            status.headline,
            style = HearthText.Label.copy(fontWeight = FontWeight.SemiBold),
            color = palette.text,
        )
        QuietNote(status.detail)
    }
    QuietAction(
        status.actionLabel,
        onClick = onSync,
        modifier = Modifier.fillMaxWidth(),
        enabled = !status.working,
    )
    QuietNote("Enve does not check for changes on its own while this screen is open.")
}

@Composable
private fun QuietIdleOptions(
    prefs: QuietDisplayPreferences,
    passageAvailable: Boolean,
    signedIn: Boolean,
    onContent: (QuietIdleContent) -> Unit,
    onDelay: (Int) -> Unit,
    onPreview: () -> Unit,
) {
    Overline("Idle screen shows")
    QuietChips(QuietIdleContent.entries.map { it.label to (it == prefs.idleContent) }) { index ->
        onContent(QuietIdleContent.entries[index])
    }
    if (prefs.idleContent == QuietIdleContent.PASSAGE && !passageAvailable) {
        QuietNote(
            "No passage is chosen, so the calendar is shown. Turn on recent highlights and choose " +
                "“Show on idle screen” on a passage.",
        )
    }
    Overline("After no touch for")
    QuietChips(
        QuietDisplayPreferences.IDLE_DELAY_MINUTES.map { QuietIdle.delayLabel(it) to (it == prefs.idleDelayMinutes) },
    ) { index ->
        onDelay(QuietDisplayPreferences.IDLE_DELAY_MINUTES[index])
    }
    QuietNote(
        "Shown only on this screen inside Enve. It hides when Enve leaves the foreground, the device locks, " +
            "or you sign out. Your device sleeps and locks on its own schedule, and idle time is never " +
            "recorded as reading or listening.",
    )
    if (signedIn) {
        QuietAction("Preview idle screen", onClick = onPreview, modifier = Modifier.fillMaxWidth())
    } else {
        QuietNote("Connect a source to use the idle screen.")
    }
}

@Composable
private fun QuietIdleConsentDialog(delayMinutes: Int, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    val palette = Hearth.palette
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Turn on the idle screen?") },
        text = {
            Text(
                "After ${QuietIdle.delayLabel(delayMinutes)} without touch on the quiet display, Enve shows art, " +
                    "a calendar, or a passage you choose in place of the dashboard. It appears only inside Enve, " +
                    "never over your lock screen, and it does not keep the device awake.",
            )
        },
        confirmButton = {
            TextButton(onClick = onConfirm) { Text("Turn on", color = palette.ember) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Not now", color = palette.text) }
        },
        containerColor = palette.bgElevated,
        titleContentColor = palette.text,
        textContentColor = palette.textSecondary,
    )
}

package com.enve.hearth.settings

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.LibraryBooks
import androidx.compose.material.icons.automirrored.outlined.ManageSearch
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Accessibility
import androidx.compose.material.icons.outlined.AudioFile
import androidx.compose.material.icons.outlined.BarChart
import androidx.compose.material.icons.outlined.Book
import androidx.compose.material.icons.outlined.BugReport
import androidx.compose.material.icons.outlined.CloudSync
import androidx.compose.material.icons.outlined.DirectionsCar
import androidx.compose.material.icons.outlined.ChevronRight
import androidx.compose.material.icons.outlined.Dns
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.EmojiEvents
import androidx.compose.material.icons.outlined.FolderOff
import androidx.compose.material.icons.outlined.GraphicEq
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material.icons.outlined.KeyboardArrowUp
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.People
import androidx.compose.material.icons.outlined.PhonelinkSetup
import androidx.compose.material.icons.outlined.Storage
import androidx.compose.material.icons.outlined.Sync
import androidx.compose.material.icons.outlined.Translate
import androidx.compose.material.icons.outlined.ViewAgenda
import androidx.compose.material.icons.outlined.ViewModule
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.material.icons.outlined.Save
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import com.enve.core.data.local.StartupReopenFormat
import com.enve.core.data.local.StartupReopenStore
import com.enve.core.data.model.Book
import com.enve.core.data.model.BookSource
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch
import com.enve.hearth.library.SourceAction
import com.enve.hearth.library.SourceAttention
import com.enve.hearth.library.settingsSyncStatus
import com.enve.hearth.library.sourceAttention
import com.enve.hearth.design.EmberAccent
import com.enve.hearth.design.HearthToggleRow
import com.enve.hearth.design.parseHexColor
import com.enve.hearth.bookorbit.BookOrbitTool
import com.enve.hearth.opds.HearthOpdsCatalogScreen
import com.enve.hearth.quiet.QuietDisplayScreen
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.enve.hearth.shell.profileViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.enve.core.data.model.ProviderConnection
import com.enve.core.data.model.ComicPageLoadingMode
import com.enve.engine.eink.EinkMode
import com.enve.engine.prefs.EbookSyncInterval
import com.enve.engine.prefs.HearthHomeSection
import com.enve.engine.prefs.HearthStartTab
import com.enve.engine.prefs.ReadNextPosition
import com.enve.engine.theme.HearthPaletteStyle
import com.enve.engine.theme.HearthThemeMode
import com.enve.hearth.design.EmberButton
import com.enve.hearth.design.Hearth
import com.enve.hearth.design.HearthChip
import com.enve.hearth.design.HearthText
import com.enve.hearth.design.LocalMantelInset
import com.enve.hearth.design.Overline

private val ACCENTS = listOf(
    "Orange" to "#F5921A",
    "Red" to "#E0533A",
    "Gold" to "#E6A800",
    "Blue" to "#3D91E6",
    "Cyan" to "#3EC2D9",
    "Green" to "#4DD861",
    "Purple" to "#B347E6",
    "Pink" to "#F24693",
)

enum class HearthSettingsDestination {
    Profiles,
    Sources,
    ServerManagement,
    LibraryHub,
    Hardcover,
    Metadata,
    StoryAlign,
    Downloads,
    Storage,
    SyncCloud,
    KOReader,
    Obsidian,
    Readwise,
    Vocabulary,
    Dictionaries,
    LibraryDisplay,
    HiddenBooks,
    Annotations,
    Stats,
    Achievements,
    Appearance,
    Accessibility,
    Playback,
    About,
    CrashLogs,
    AudioEffects,
}

private enum class SettingsCategory(val label: String, val pageTitle: String, val blurb: String, val icon: ImageVector) {
    Sources("Sources", "Sources", "", Icons.Outlined.Dns),
    Appearance("Home & appearance", "Home & appearance", "Startup, shelves, theme, text size, and e-ink", Icons.Outlined.Palette),
    Library("Library & reading", "Library & reading", "Shelves, annotations, vocabulary, stats", Icons.AutoMirrored.Outlined.LibraryBooks),
    Playback("Playback & audio", "Playback & audio", "Player defaults and audio effects", Icons.Outlined.GraphicEq),
    Downloads("Downloads & sync", "Downloads & sync", "Offline files, storage, sync services", Icons.Outlined.Download),
    Services("Services & tools", "Services & tools", "Server, metadata, StoryAlign, Hardcover", Icons.Outlined.PhonelinkSetup),
    About("About & support", "About & support", "App info and crash logs", Icons.Outlined.Info),
}

@Composable
fun HearthSettingsScreen(
    onBack: () -> Unit,
    onManageSources: () -> Unit,
    onOpenDestination: (HearthSettingsDestination) -> Unit = {},
    onOpdsAuthorize: (connectionId: String, methodType: String, authorizeUrl: String) -> Unit = { _, _, _ -> },
    onOpenBookOrbitTool: (BookOrbitTool, String?) -> Unit = { _, _ -> },
    startInSources: Boolean = false,
    startConnectionId: String? = null,
    startupReopen: StartupReopenStore? = null,
    onOpenBook: (Book) -> Unit = {},
) {
    val vm: HearthSettingsViewModel = profileViewModel()
    val connections by vm.connections.collectAsStateWithLifecycle()
    val bookCounts by vm.bookCounts.collectAsStateWithLifecycle()
    val catalogIssues by vm.catalogIssues.collectAsStateWithLifecycle()
    val progressEvidence by vm.progressEvidence.collectAsStateWithLifecycle()
    val retryingProgress by vm.retryingProgress.collectAsStateWithLifecycle()
    val refreshing by vm.isRefreshing.collectAsStateWithLifecycle()
    val attention = remember(connections, catalogIssues) { sourceAttention(connections, catalogIssues).associateBy { it.connectionId } }
    var category by rememberSaveable { mutableStateOf(if (startInSources) SettingsCategory.Sources else null) }
    androidx.compose.runtime.LaunchedEffect(connections, category) {
        if (category == SettingsCategory.Sources) vm.loadBookCounts()
    }
    var selectedConnectionId by rememberSaveable { mutableStateOf(startConnectionId) }
    var catalogConnectionId by rememberSaveable { mutableStateOf<String?>(null) }
    var quietDisplayOpen by rememberSaveable { mutableStateOf(false) }
    BackHandler(enabled = quietDisplayOpen || category != null || selectedConnectionId != null) {
        when {
            quietDisplayOpen -> quietDisplayOpen = false
            selectedConnectionId != null -> selectedConnectionId = null
            else -> category = null
        }
    }

    if (quietDisplayOpen) {
        val inboxAvailable = connections.any { it.enabled && it.source.usesLibraryApi }
        QuietDisplayScreen(
            onBack = { quietDisplayOpen = false },
            onOpenBook = onOpenBook,
            onOpenInbox = if (inboxAvailable) ({ onOpenBookOrbitTool(BookOrbitTool.BOOK_DROP, null) }) else null,
        )
        return
    }

    catalogConnectionId?.let { id ->
        val connection = connections.firstOrNull { it.id == id }
        if (connection != null) {
            val context = LocalContext.current
            HearthOpdsCatalogScreen(
                connectionId = connection.id,
                sourceName = connection.name.ifBlank { connection.source.displayName },
                onBack = { catalogConnectionId = null },
                onAuthorize = onOpdsAuthorize,
                onOpenExternal = { url -> context.openExternally(url) },
            )
            return
        }
        catalogConnectionId = null
    }

    selectedConnectionId?.let { id ->
        val connection = connections.firstOrNull { it.id == id }
        if (connection != null) {
            val openBookOrbitTool: ((BookOrbitTool) -> Unit)? =
                if (connection.source.usesLibraryApi && connection.enabled) {
                    { tool -> onOpenBookOrbitTool(tool, connection.id) }
                } else {
                    null
                }
            SourceDetailPage(
                connection = connection,
                attention = attention[connection.id],
                serverBookCount = bookCounts[connection.id],
                progress = progressEvidence[connection.id],
                retryingProgress = connection.id in retryingProgress,
                onRetryProgress = { vm.retryProgress(connection.id) },
                refreshing = refreshing,
                onRefresh = vm::syncNow,
                onBack = { selectedConnectionId = null },
                onBrowseCatalog = { catalogConnectionId = connection.id }
                    .takeIf { connection.source == BookSource.OPDS },
                onOpenBookOrbitTool = openBookOrbitTool,
                onSave = vm::updateConnection,
                sources = vm.sources,
                onEnabled = { vm.setConnectionEnabled(connection, it) },
                onReauthenticate = onManageSources,
                onDelete = {
                    vm.removeConnection(connection)
                    selectedConnectionId = null
                },
            )
            return
        }
        selectedConnectionId = null
    }

    when (category) {
        null -> SettingsOverview(
            connections, attention.size, onBack, onSelect = { category = it },
            onProfiles = { onOpenDestination(HearthSettingsDestination.Profiles) },
        )
        SettingsCategory.Sources -> SourcesPage(
            connections,
            bookCounts,
            attention,
            onBack = { category = null },
            onManageSources = onManageSources,
            onSelectConnection = { selectedConnectionId = it },
        )
        SettingsCategory.Appearance -> AppearancePage(
            vm,
            onBack = { category = null },
            onOpenDestination,
            startupReopen,
            onOpenQuietDisplay = { quietDisplayOpen = true },
        )
        SettingsCategory.Library -> LibraryPage(vm, onBack = { category = null }, onOpenDestination)
        SettingsCategory.Playback -> PlaybackPage(onBack = { category = null }, onOpenDestination)
        SettingsCategory.Downloads -> DownloadsPage(vm, onBack = { category = null }, onOpenDestination)
        SettingsCategory.Services -> ServicesPage(onBack = { category = null }, onOpenDestination)
        SettingsCategory.About -> AboutPage(onBack = { category = null }, onOpenDestination)
    }
}

@Composable
private fun SettingsOverview(
    connections: List<ProviderConnection>,
    attentionCount: Int,
    onBack: () -> Unit,
    onSelect: (SettingsCategory) -> Unit,
    onProfiles: () -> Unit,
) {
    val palette = Hearth.palette
    SettingsPage("Sources & Settings", "Settings", onBack) {
        item {
            QuietCard {
                ToolRow(Icons.Outlined.People, "Profiles", "Separate libraries and positions for each person", onProfiles)
            }
        }
        item {
            QuietCard {
                CategoryRow(
                    SettingsCategory.Sources,
                    subtitle = sourcesSummary(connections, attentionCount),
                    subtitleColor = if (attentionCount > 0) palette.statusWarn else null,
                ) { onSelect(SettingsCategory.Sources) }
            }
        }
        item {
            QuietCard {
                CategoryRow(SettingsCategory.Appearance) { onSelect(SettingsCategory.Appearance) }
                CategoryRow(SettingsCategory.Library) { onSelect(SettingsCategory.Library) }
                CategoryRow(SettingsCategory.Playback) { onSelect(SettingsCategory.Playback) }
                CategoryRow(SettingsCategory.Downloads) { onSelect(SettingsCategory.Downloads) }
            }
        }
        item {
            QuietCard {
                CategoryRow(SettingsCategory.Services) { onSelect(SettingsCategory.Services) }
                CategoryRow(SettingsCategory.About) { onSelect(SettingsCategory.About) }
            }
        }
    }
}

@Composable
private fun SourcesPage(
    connections: List<ProviderConnection>,
    bookCounts: Map<String, Int>,
    attention: Map<String?, SourceAttention>,
    onBack: () -> Unit,
    onManageSources: () -> Unit,
    onSelectConnection: (String) -> Unit,
) {
    SettingsPage("Settings", SettingsCategory.Sources.pageTitle, onBack) {
        item {
            Group("Connected libraries") {
                if (connections.isEmpty()) {
                    Text("No libraries connected.", style = HearthText.Body, color = Hearth.palette.textSecondary)
                } else {
                    connections.forEach { c -> ConnectionRow(c, bookCounts[c.id], attention[c.id]) { onSelectConnection(c.id) } }
                }
                Spacer(Modifier.size(Hearth.Spacing.M))
                EmberButton("Add a source", onClick = onManageSources, leadingIcon = Icons.Outlined.Add)
            }
        }
    }
}

@Composable
private fun AppearancePage(
    vm: HearthSettingsViewModel,
    onBack: () -> Unit,
    onOpenDestination: (HearthSettingsDestination) -> Unit,
    startupReopen: StartupReopenStore?,
    onOpenQuietDisplay: () -> Unit,
) {
    val palette = Hearth.palette
    val themeMode by vm.themeMode.collectAsStateWithLifecycle()
    val oled by vm.oled.collectAsStateWithLifecycle()
    val paletteStyle by vm.paletteStyle.collectAsStateWithLifecycle()
    val uiTextScale by vm.uiTextScale.collectAsStateWithLifecycle()
    val accent by vm.accent.collectAsStateWithLifecycle()
    val eink by vm.einkState.collectAsStateWithLifecycle()
    val preferredStartTab by vm.preferredStartTab.collectAsStateWithLifecycle()
    val homeSectionOrder by vm.homeSectionOrder.collectAsStateWithLifecycle()
    val hiddenHomeSections by vm.hiddenHomeSections.collectAsStateWithLifecycle()
    val showTodayStack by vm.showTodayStack.collectAsStateWithLifecycle()
    val showDockBookShortcut by vm.showDockBookShortcut.collectAsStateWithLifecycle()

    SettingsPage("Settings", SettingsCategory.Appearance.pageTitle, onBack) {
        item {
            Group("Home & startup") {
                Overline("Start tab")
                ChipRow(
                    HearthStartTab.entries.map { tab ->
                        tab.label to (tab == preferredStartTab)
                    },
                ) { index -> vm.setPreferredStartTab(HearthStartTab.entries[index]) }
                Text(
                    "Used the next time Enve launches.",
                    style = HearthText.Caption,
                    color = palette.textSecondary,
                )
                startupReopen?.let { StartupReopenControls(it) }
                Spacer(Modifier.size(Hearth.Spacing.XS))
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Overline("Hearth shelf order")
                    HearthChip("Reset", selected = false, onClick = vm::resetHomeSectionOrder)
                }
                homeSectionOrder.forEachIndexed { index, section ->
                    HomeSectionOrderRow(
                        section = section,
                        hidden = section in hiddenHomeSections,
                        canMoveUp = index > 0,
                        canMoveDown = index < homeSectionOrder.lastIndex,
                        onToggleHidden = { vm.setHomeSectionHidden(section, section !in hiddenHomeSections) },
                        onMoveUp = { vm.moveHomeSection(section, -1) },
                        onMoveDown = { vm.moveHomeSection(section, 1) },
                    )
                }
                Text(
                    "Hidden shelves stay off the Hearth. Only shelves with books appear. Your current book and optional library overview stay at the top.",
                    style = HearthText.Caption,
                    color = palette.textSecondary,
                )
                HearthToggleRow("Library overview", showTodayStack, vm::setShowTodayStack)
                Text(
                    "Shows how many books are in progress, downloaded, and recently added on Hearth.",
                    style = HearthText.Caption,
                    color = palette.textSecondary,
                )
                HearthToggleRow("Book shortcut in dock", showDockBookShortcut, vm::setShowDockBookShortcut)
                Text(
                    "Shows your last book above the tabs. Turn off to hide it; books and the player stay available from Hearth.",
                    style = HearthText.Caption,
                    color = palette.textSecondary,
                )
            }
        }
        item {
            Group("Theme & accent") {
                ChipRow(HearthThemeMode.entries.map { it.name.lowercase().replaceFirstChar(Char::uppercase) to (it == themeMode) }) { i -> vm.setThemeMode(HearthThemeMode.entries[i]) }
                HearthToggleRow("OLED black", oled, vm::setOled)
                Overline("Palette")
                ChipRow(HearthPaletteStyle.entries.map { it.name.lowercase().replaceFirstChar(Char::uppercase) to (it == paletteStyle) }) { i -> vm.setPaletteStyle(HearthPaletteStyle.entries[i]) }
                Overline("Accent")
                Row(
                    Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(Hearth.Spacing.XS),
                ) {
                    ACCENTS.forEach { (name, hex) ->
                        val selected = accentMatches(accent, hex)
                        val c = if (Hearth.eink.monochrome) {
                            if (selected) palette.text else palette.bg
                        } else {
                            parseHexColor(hex) ?: EmberAccent
                        }
                        Box(
                            Modifier
                                .size(48.dp)
                                .clip(CircleShape)
                                .semantics {
                                    contentDescription = "$name accent"
                                    this.selected = selected
                                }
                                .clickable { vm.setAccent(hex) },
                            contentAlignment = Alignment.Center,
                        ) {
                            Box(
                                Modifier.size(30.dp).clip(CircleShape).background(c)
                                    .border(
                                        if (selected) 2.dp else 1.dp,
                                        if (selected) palette.text else palette.hairline,
                                        CircleShape,
                                    ),
                            )
                        }
                    }
                }
            }
        }
        item {
            Group("Text size") {
                ChipRow(
                    listOf(
                        "Default" to 1f,
                        "Large" to 1.15f,
                        "Extra large" to 1.3f,
                    ).map { (label, scale) ->
                        label to (kotlin.math.abs(uiTextScale - scale) < 0.01f)
                    },
                ) { index -> vm.setUiTextScale(listOf(1f, 1.15f, 1.3f)[index]) }
                Text(
                    "Applies to Enve's menus and reader controls, and combines with your device's font-size setting.",
                    style = HearthText.Caption,
                    color = palette.textSecondary,
                )
            }
        }
        item {
            Group("E-Ink") {
                ChipRow(EinkMode.entries.map { einkModeLabel(it) to (it == eink.mode) }) { i -> vm.setEinkMode(EinkMode.entries[i]) }
                HearthToggleRow("Bold text", eink.boldText, vm::setEinkBold)
                Spacer(Modifier.size(Hearth.Spacing.S))
                Overline("Refresh strength")
                ChipRow((0..3).map { it.toString() to (it == eink.refreshStrength) }) { i -> vm.setEinkStrength(i) }
                Box(Modifier.testTag("settings-quiet-display")) {
                    ToolRow(
                        Icons.Outlined.ViewAgenda,
                        "Quiet display",
                        "Low-motion dashboard and optional idle screen",
                        onOpenQuietDisplay,
                    )
                }
            }
        }
        item {
            Group("Reading & access") {
                ToolRow(Icons.Outlined.Palette, "Reader & custom fonts", "Reader display and custom typefaces") {
                    onOpenDestination(HearthSettingsDestination.Appearance)
                }
                ToolRow(Icons.Outlined.Accessibility, "Accessibility", "Motion, contrast, and e-ink controls") {
                    onOpenDestination(HearthSettingsDestination.Accessibility)
                }
            }
        }
    }
}

@Composable
private fun HomeSectionOrderRow(
    section: HearthHomeSection,
    hidden: Boolean,
    canMoveUp: Boolean,
    canMoveDown: Boolean,
    onToggleHidden: () -> Unit,
    onMoveUp: () -> Unit,
    onMoveDown: () -> Unit,
) {
    val palette = Hearth.palette
    Row(
        Modifier.fillMaxWidth().heightIn(min = 44.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Hearth.Spacing.S),
    ) {
        Icon(Icons.Outlined.Home, contentDescription = null, tint = if (hidden) palette.textTertiary else palette.ember, modifier = Modifier.size(19.dp))
        Text(section.label, style = HearthText.Body, color = if (hidden) palette.textTertiary else palette.text, modifier = Modifier.weight(1f))
        Icon(
            if (hidden) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility,
            contentDescription = if (hidden) "Show ${section.label}" else "Hide ${section.label}",
            tint = palette.textSecondary,
            modifier = Modifier
                .size(36.dp)
                .clip(CircleShape)
                .clickable(onClick = onToggleHidden)
                .padding(7.dp),
        )
        Icon(
            Icons.Outlined.KeyboardArrowUp,
            contentDescription = "Move ${section.label} up",
            tint = if (canMoveUp) palette.textSecondary else palette.textTertiary,
            modifier = Modifier
                .size(36.dp)
                .clip(CircleShape)
                .clickable(enabled = canMoveUp, onClick = onMoveUp)
                .padding(7.dp),
        )
        Icon(
            Icons.Outlined.KeyboardArrowDown,
            contentDescription = "Move ${section.label} down",
            tint = if (canMoveDown) palette.textSecondary else palette.textTertiary,
            modifier = Modifier
                .size(36.dp)
                .clip(CircleShape)
                .clickable(enabled = canMoveDown, onClick = onMoveDown)
                .padding(7.dp),
        )
    }
}

@Composable
private fun LibraryPage(
    vm: HearthSettingsViewModel,
    onBack: () -> Unit,
    onOpenDestination: (HearthSettingsDestination) -> Unit,
) {
    val palette = Hearth.palette
    val comicPageLoadingMode by vm.comicPageLoadingMode.collectAsStateWithLifecycle()
    val readNextEnabled by vm.readNextEnabled.collectAsStateWithLifecycle()
    val readNextPosition by vm.readNextPosition.collectAsStateWithLifecycle()
    val restReminderEnabled by vm.restReminderEnabled.collectAsStateWithLifecycle()
    val restReminderMinutes by vm.restReminderMinutes.collectAsStateWithLifecycle()
    val ebookSyncInterval by vm.ebookSyncInterval.collectAsStateWithLifecycle()
    val readingEnabled by vm.readingEnabled.collectAsStateWithLifecycle()
    SettingsPage("Settings", SettingsCategory.Library.pageTitle, onBack) {
        item {
            Group("Library") {
                HearthToggleRow("Audiobooks only", !readingEnabled, vm::setAudiobooksOnly)
                Text(
                    "Browse audiobooks and podcasts with reading controls hidden. Your books and reading positions stay saved.",
                    style = HearthText.Caption,
                    color = palette.textSecondary,
                )
                ToolRow(Icons.AutoMirrored.Outlined.LibraryBooks, "Library management", "Connections, scans, and bulk actions") {
                    onOpenDestination(HearthSettingsDestination.LibraryHub)
                }
                ToolRow(Icons.Outlined.ViewModule, "Library display", "Grid density, sort defaults, and shelves") {
                    onOpenDestination(HearthSettingsDestination.LibraryDisplay)
                }
                ToolRow(Icons.Outlined.FolderOff, "Hidden books", "Restore or permanently hide items") {
                    onOpenDestination(HearthSettingsDestination.HiddenBooks)
                }
            }
        }
        item {
            Group("Reading") {
                HearthToggleRow("Read Next suggestions", readNextEnabled, vm::setReadNextEnabled)
                if (readNextEnabled) {
                    Text("Read Next position", style = HearthText.Caption, color = palette.textSecondary)
                    ChipRow(
                        ReadNextPosition.entries.map { position ->
                            position.label to (position == readNextPosition)
                        },
                    ) { index -> vm.setReadNextPosition(ReadNextPosition.entries[index]) }
                }
                Text("Rest your eyes", style = HearthText.Caption, color = palette.textSecondary)
                RestReminderControls(
                    enabled = restReminderEnabled,
                    minutes = restReminderMinutes,
                    onEnabledChange = vm::setRestReminderEnabled,
                    onMinutesChange = vm::setRestReminderMinutes,
                )
                Text("Ebook sync interval", style = HearthText.Caption, color = palette.textSecondary)
                ChipRow(
                    EbookSyncInterval.entries.map { interval ->
                        interval.label to (interval == ebookSyncInterval)
                    },
                ) { index -> vm.setEbookSyncInterval(EbookSyncInterval.entries[index]) }
                Text(
                    "Controls routine server updates while reading ebooks; your place is still saved locally. Leaving the reader syncs immediately. Audio, comics and PDFs use their own timing.",
                    style = HearthText.Caption,
                    color = palette.textSecondary,
                )
                ToolRow(Icons.AutoMirrored.Outlined.ManageSearch, "Annotations", "Bookmarks, highlights, and notes") {
                    onOpenDestination(HearthSettingsDestination.Annotations)
                }
                ToolRow(Icons.Outlined.Translate, "Vocabulary", "Saved words, study mode, and dictionaries") {
                    onOpenDestination(HearthSettingsDestination.Vocabulary)
                }
                ToolRow(Icons.Outlined.Book, "Dictionaries", "Dictionary sources and lookup behavior") {
                    onOpenDestination(HearthSettingsDestination.Dictionaries)
                }
            }
        }
        item {
            Group("Progress") {
                ToolRow(Icons.Outlined.BarChart, "Stats", "Reading totals, streaks, and goals") {
                    onOpenDestination(HearthSettingsDestination.Stats)
                }
                ToolRow(Icons.Outlined.EmojiEvents, "Achievements", "Goals and listening milestones") {
                    onOpenDestination(HearthSettingsDestination.Achievements)
                }
            }
        }
        item {
            Group("Comics") {
                Text("Comic page loading", style = HearthText.Body, color = palette.text)
                Text(
                    if (comicPageLoadingMode == ComicPageLoadingMode.STREAM) {
                        "Loads only nearby pages and keeps storage use bounded."
                    } else {
                        "Caches every page while you read, then removes them when the reader closes."
                    },
                    style = HearthText.Caption,
                    color = palette.textSecondary,
                )
                ChipRow(
                    ComicPageLoadingMode.entries.map { mode ->
                        (if (mode == ComicPageLoadingMode.STREAM) "Stream" else "Preload") to
                            (mode == comicPageLoadingMode)
                    },
                ) { index -> vm.setComicPageLoadingMode(ComicPageLoadingMode.entries[index]) }
            }
        }
    }
}

@Composable
private fun PlaybackPage(
    onBack: () -> Unit,
    onOpenDestination: (HearthSettingsDestination) -> Unit,
) {
    SettingsPage("Settings", SettingsCategory.Playback.pageTitle, onBack) {
        item {
            Group("Playback") {
                ToolRow(Icons.Outlined.Book, "Playback settings", "Skip intervals, sleep timer, and playback defaults") {
                    onOpenDestination(HearthSettingsDestination.Playback)
                }
                ToolRow(Icons.Outlined.GraphicEq, "Audio effects", "Equalizer, boost, and effects controls") {
                    onOpenDestination(HearthSettingsDestination.AudioEffects)
                }
            }
        }
        item { SideloadedAndroidAutoGroup() }
    }
}

@Composable
private fun SideloadedAndroidAutoGroup() {
    val context = LocalContext.current
    val visible = remember(context) {
        val pm = context.packageManager
        val autoInstalled = runCatching { pm.getPackageInfo(ANDROID_AUTO_PACKAGE, 0) }.isSuccess
        val installer = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) pm.getInstallSourceInfo(context.packageName).installingPackageName
            else @Suppress("DEPRECATION") pm.getInstallerPackageName(context.packageName)
        }.getOrNull()
        autoInstalled && installer != "com.android.vending"
    }
    if (!visible) return
    Group("Android Auto") {
        Text(
            "Enve wasn't installed from Google Play, so Android Auto hides its car screen until you allow unknown sources: " +
                "in Android Auto's settings, tap Version about 10 times, then open ⋮ → Developer settings and turn on Unknown sources. Reconnect to your car afterwards.",
            style = HearthText.Body,
            color = Hearth.palette.textSecondary,
        )
        ToolRow(Icons.Outlined.DirectionsCar, "Open Android Auto settings", "Turn on Unknown sources in Developer settings") {
            try {
                context.startActivity(Intent(Intent.ACTION_APPLICATION_PREFERENCES).setPackage(ANDROID_AUTO_PACKAGE).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            } catch (_: ActivityNotFoundException) {
                context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", ANDROID_AUTO_PACKAGE, null)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
        }
    }
}

private const val ANDROID_AUTO_PACKAGE = "com.google.android.projection.gearhead"

@Composable
private fun DownloadsPage(
    vm: HearthSettingsViewModel,
    onBack: () -> Unit,
    onOpenDestination: (HearthSettingsDestination) -> Unit,
) {
    val palette = Hearth.palette
    val refreshing by vm.isRefreshing.collectAsStateWithLifecycle()
    val refreshError by vm.refreshError.collectAsStateWithLifecycle()
    val syncOutcome by vm.syncOutcome.collectAsStateWithLifecycle()
    SettingsPage("Settings", SettingsCategory.Downloads.pageTitle, onBack) {
        item {
            Group("Library data") {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(if (refreshing) "Syncing…" else "Refresh your library", style = HearthText.Body, color = palette.text)
                    HearthChip("Sync now", selected = false, onClick = vm::syncNow)
                }
                if (!refreshing) {
                    val sync = settingsSyncStatus(syncOutcome, refreshError)
                    Text(
                        sync.text,
                        style = HearthText.Caption,
                        color = if (sync.failed) palette.statusError else palette.textSecondary,
                        modifier = Modifier.testTag("settings-sync-status"),
                    )
                }
                ToolRow(Icons.Outlined.Download, "Downloads", "Queue, finished files, and download rules") {
                    onOpenDestination(HearthSettingsDestination.Downloads)
                }
                ToolRow(Icons.Outlined.Storage, "Storage", "Cache, downloaded media, and local cleanup") {
                    onOpenDestination(HearthSettingsDestination.Storage)
                }
            }
        }
        item {
            Group("Sync services") {
                ToolRow(Icons.Outlined.CloudSync, "Sync cloud", "Grimmory KOReader, auto-sync, and manual sync") {
                    onOpenDestination(HearthSettingsDestination.SyncCloud)
                }
                ToolRow(Icons.Outlined.Sync, "KOReader", "Standalone server and book links") {
                    onOpenDestination(HearthSettingsDestination.KOReader)
                }
                ToolRow(Icons.Outlined.Book, "Readwise", "Preview and export your highlights") {
                    onOpenDestination(HearthSettingsDestination.Readwise)
                }
                ToolRow(Icons.Outlined.Book, "Obsidian", "Reading notes and vault export") {
                    onOpenDestination(HearthSettingsDestination.Obsidian)
                }
            }
        }
    }
}

@Composable
private fun ServicesPage(
    onBack: () -> Unit,
    onOpenDestination: (HearthSettingsDestination) -> Unit,
) {
    SettingsPage("Settings", SettingsCategory.Services.pageTitle, onBack) {
        item {
            Group("Services") {
                ToolRow(Icons.Outlined.PhonelinkSetup, "Server Hub", "Personal insights, health, and admin tools") {
                    onOpenDestination(HearthSettingsDestination.ServerManagement)
                }
                ToolRow(Icons.AutoMirrored.Outlined.ManageSearch, "Metadata", "Matches, duplicates, and enrichment tools") {
                    onOpenDestination(HearthSettingsDestination.Metadata)
                }
                ToolRow(Icons.Outlined.AudioFile, "StoryAlign", "Create read-aloud books from an ebook + audiobook") {
                    onOpenDestination(HearthSettingsDestination.StoryAlign)
                }
                ToolRow(Icons.AutoMirrored.Outlined.LibraryBooks, "Hardcover", "Reading sync and book profile integration") {
                    onOpenDestination(HearthSettingsDestination.Hardcover)
                }
            }
        }
    }
}

@Composable
private fun AboutPage(
    onBack: () -> Unit,
    onOpenDestination: (HearthSettingsDestination) -> Unit,
) {
    val palette = Hearth.palette
    val ctx = LocalContext.current
    val version = remember(ctx) {
        runCatching { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName }.getOrNull() ?: ""
    }
    SettingsPage("Settings", SettingsCategory.About.pageTitle, onBack) {
        item {
            Group("App & support") {
                ToolRow(Icons.Outlined.Info, "About Enve", "Website, privacy, and support") {
                    onOpenDestination(HearthSettingsDestination.About)
                }
                ToolRow(Icons.Outlined.BugReport, "Crash logs", "Recent startup and runtime diagnostics") {
                    onOpenDestination(HearthSettingsDestination.CrashLogs)
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("Version", style = HearthText.Body, color = palette.text)
                    Text(version, style = HearthText.Caption, color = palette.textTertiary)
                }
            }
        }
    }
}

@Composable
private fun SettingsPage(
    overline: String,
    title: String,
    onBack: () -> Unit,
    content: LazyListScope.() -> Unit,
) {
    val palette = Hearth.palette
    Column(Modifier.fillMaxSize().background(palette.bg)) {
        Row(Modifier.fillMaxWidth().statusBarsPadding().padding(Hearth.Spacing.S), verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier.size(48.dp).clip(CircleShape).clickable(onClick = onBack),
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.AutoMirrored.Outlined.ArrowBack, "Back", tint = palette.text, modifier = Modifier.size(26.dp))
            }
            Spacer(Modifier.size(Hearth.Spacing.S))
            Column(Modifier.weight(1f)) {
                Overline(overline)
                Text(title, style = HearthText.ScreenTitle, color = palette.text, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
        LazyColumn(
            contentPadding = PaddingValues(
                start = Hearth.Spacing.L, end = Hearth.Spacing.L,
                top = Hearth.Spacing.M, bottom = LocalMantelInset.current + Hearth.Spacing.XL,
            ),
            verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.L),
            content = content,
        )
    }
}

@Composable
private fun QuietCard(content: @Composable ColumnScope.() -> Unit) {
    val palette = Hearth.palette
    val shape = RoundedCornerShape(Hearth.Radius.Card)
    Column(
        Modifier.fillMaxWidth().clip(shape).background(palette.bgElevated)
            .border(1.dp, palette.hairline, shape).padding(Hearth.Spacing.XS),
        content = content,
    )
}

@Composable
private fun CategoryRow(
    category: SettingsCategory,
    subtitle: String = category.blurb,
    subtitleColor: Color? = null,
    onClick: () -> Unit,
) {
    val palette = Hearth.palette
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(Hearth.Radius.Inner)).clickable(onClick = onClick)
            .heightIn(min = 48.dp).padding(horizontal = Hearth.Spacing.S, vertical = Hearth.Spacing.S),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Hearth.Spacing.M),
    ) {
        Icon(category.icon, contentDescription = null, tint = palette.ember, modifier = Modifier.size(22.dp))
        Column(Modifier.weight(1f)) {
            Text(category.label, style = HearthText.Label, color = palette.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(subtitle, style = HearthText.Caption, color = subtitleColor ?: palette.textTertiary, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Icon(Icons.Outlined.ChevronRight, contentDescription = null, tint = palette.textTertiary, modifier = Modifier.size(20.dp))
    }
}

@Composable
private fun ToolRow(icon: ImageVector, title: String, subtitle: String, onClick: () -> Unit) {
    val palette = Hearth.palette
    val shape = RoundedCornerShape(Hearth.Radius.Inner)
    Row(
        Modifier.fillMaxWidth().clip(shape).clickable(onClick = onClick)
            .heightIn(min = 48.dp).padding(vertical = Hearth.Spacing.XS),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Hearth.Spacing.M),
    ) {
        Box(
            Modifier.size(38.dp).clip(RoundedCornerShape(12.dp)).background(palette.bgSunken)
                .border(1.dp, palette.hairline, RoundedCornerShape(12.dp)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(icon, contentDescription = null, tint = palette.ember, modifier = Modifier.size(20.dp))
        }
        Column(Modifier.weight(1f)) {
            Text(title, style = HearthText.Label, color = palette.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(subtitle, style = HearthText.Caption, color = palette.textTertiary, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun Group(title: String, content: @Composable ColumnScope.() -> Unit) {
    val palette = Hearth.palette
    Column(verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.S)) {
        Overline(title)
        Column(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(Hearth.Radius.Card)).background(palette.bgElevated)
                .border(1.dp, palette.hairline, RoundedCornerShape(Hearth.Radius.Card)).padding(Hearth.Spacing.M),
            verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.S),
            content = content,
        )
    }
}

private typealias ColumnScope = androidx.compose.foundation.layout.ColumnScope

@Composable
private fun ChipRow(options: List<Pair<String, Boolean>>, onSelect: (Int) -> Unit) {
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(Hearth.Spacing.S),
    ) {
        options.forEachIndexed { i, (label, selected) ->
            HearthChip(label, selected = selected, onClick = { onSelect(i) })
        }
    }
}

@Composable
private fun StartupReopenControls(store: StartupReopenStore) {
    val scope = rememberCoroutineScope()
    val enabled by store.enabled.collectAsStateWithLifecycle(initialValue = false)
    val format by store.format.collectAsStateWithLifecycle(initialValue = StartupReopenFormat.LAST_USED)
    Box(Modifier.testTag("home-startup-reopen-toggle")) {
        HearthToggleRow("Reopen last book", enabled) { scope.launch { store.setEnabled(it) } }
    }
    if (enabled) {
        Overline("Format")
        Box(Modifier.testTag("home-startup-reopen-format")) {
            ChipRow(StartupReopenFormat.entries.map { it.label to (it == format) }) { index ->
                scope.launch { store.setFormat(StartupReopenFormat.entries[index]) }
            }
        }
    }
    Text(
        "Opens the book you had open last when Enve starts. Ebooks open only when the file is already on this device. Audiobooks never start playing on their own; if nothing is loaded in the player, the book's page opens instead. Links, shared files, and shortcuts take priority.",
        style = HearthText.Caption,
        color = Hearth.palette.textSecondary,
    )
}

internal fun sourcesSummary(connections: List<ProviderConnection>, attentionCount: Int): String {
    val enabled = connections.count { it.enabled }
    val sources = "${connections.size} source${if (connections.size == 1) "" else "s"}"
    return when {
        connections.isEmpty() -> "No libraries connected"
        attentionCount > 0 -> "$sources · $attentionCount need${if (attentionCount == 1) "s" else ""} attention"
        enabled < connections.size -> "$enabled of ${connections.size} enabled"
        else -> "$sources enabled"
    }
}

internal enum class SourceRowStatus { NEEDS_SIGN_IN, IMPORT_INCOMPLETE, DISABLED, RESPONDING, UNKNOWN }

internal fun sourceRowStatus(connection: ProviderConnection, attention: SourceAttention?, serverBookCount: Int?): SourceRowStatus = when {
    connection.needsReauth || attention?.action == SourceAction.SIGN_IN -> SourceRowStatus.NEEDS_SIGN_IN
    !connection.enabled -> SourceRowStatus.DISABLED
    attention != null -> SourceRowStatus.IMPORT_INCOMPLETE
    serverBookCount != null -> SourceRowStatus.RESPONDING
    else -> SourceRowStatus.UNKNOWN
}

@Composable
private fun ConnectionRow(c: ProviderConnection, bookCount: Int?, attention: SourceAttention?, onClick: () -> Unit) {
    val palette = Hearth.palette
    val status = sourceRowStatus(c, attention, bookCount)
    val statusColor = when (status) {
        SourceRowStatus.NEEDS_SIGN_IN -> palette.statusWarn
        SourceRowStatus.IMPORT_INCOMPLETE -> palette.statusError
        SourceRowStatus.RESPONDING -> palette.statusOK
        SourceRowStatus.DISABLED, SourceRowStatus.UNKNOWN -> palette.textTertiary
    }
    val statusLabel = when (status) {
        SourceRowStatus.NEEDS_SIGN_IN -> "Needs sign-in"
        SourceRowStatus.IMPORT_INCOMPLETE -> "Import incomplete"
        SourceRowStatus.DISABLED -> "Disabled"
        SourceRowStatus.RESPONDING, SourceRowStatus.UNKNOWN -> null
    }
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(Hearth.Radius.Inner)).clickable(onClick = onClick)
            .heightIn(min = 48.dp).padding(vertical = Hearth.Spacing.XS),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(8.dp).clip(CircleShape).background(statusColor))
        Spacer(Modifier.size(Hearth.Spacing.M))
        Column(Modifier.weight(1f)) {
            Text(c.name.ifBlank { c.source.name }, style = HearthText.Label, color = palette.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(c.serverUrl, style = HearthText.Caption, color = palette.textTertiary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (statusLabel != null) Text(statusLabel, style = HearthText.Caption, color = statusColor)
        }
        if (bookCount != null) {
            Text(
                java.text.NumberFormat.getIntegerInstance().format(bookCount),
                style = HearthText.Caption,
                color = palette.textSecondary,
            )
        }
        Icon(
            Icons.Outlined.ChevronRight, "Edit", tint = palette.textTertiary,
            modifier = Modifier.padding(Hearth.Spacing.XS).size(20.dp),
        )
    }
}

private fun accentMatches(current: String, hex: String) = current.removePrefix("#").equals(hex.removePrefix("#"), ignoreCase = true)
private fun einkModeLabel(m: EinkMode) = when (m) {
    EinkMode.OFF -> "Off"; EinkMode.AUTO -> "Auto"; EinkMode.ON -> "On"; EinkMode.ON_COLOR -> "On (color)"
}

private fun android.content.Context.openExternally(url: String) {
    val intent = android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(url))
        .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
    runCatching { startActivity(intent) }
}

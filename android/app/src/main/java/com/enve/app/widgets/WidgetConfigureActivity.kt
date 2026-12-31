package com.enve.app.widgets

import android.appwidget.AppWidgetManager
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.runtime.toMutableStateList
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowInsetsControllerCompat
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import coil.ImageLoader
import coil.compose.AsyncImage
import com.enve.app.MainActivity
import com.enve.app.profiles.ActiveProfileRuntime
import com.enve.app.profiles.ProfileLifecycleRegistry
import com.enve.app.profiles.ProfileSwitchCoordinator
import com.enve.core.data.model.AppMediaType
import com.enve.core.data.model.Book
import com.enve.engine.theme.HearthPaletteStyle
import com.enve.engine.theme.HearthThemeMode
import com.enve.hearth.design.EmberAccent
import com.enve.hearth.design.Hearth
import com.enve.hearth.design.HearthEink
import com.enve.hearth.design.HearthTheme
import com.enve.hearth.design.parseHexColor
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal fun searchWidgetBooks(books: List<Book>, query: String, limit: Int = 60): List<Book> {
    val terms = query.trim().lowercase().split(Regex("\\s+")).filter(String::isNotBlank)
    val unique = books.distinctBy { it.uniqueKey }
    val matches = if (terms.isEmpty()) {
        unique.sortedByDescending { maxOf(it.lastReadTime, it.addedOn) }
    } else {
        unique.filter { book ->
            val fields = listOfNotNull(book.title, book.author, book.narrator, book.seriesName).map(String::lowercase)
            terms.all { term -> fields.any { it.contains(term) } }
        }.sortedBy { it.title.lowercase() }
    }
    return matches.take(limit)
}

@AndroidEntryPoint
class WidgetConfigureActivity : ComponentActivity() {
    @Inject lateinit var profiles: ProfileSwitchCoordinator
    @Inject lateinit var profileLifecycle: ProfileLifecycleRegistry

    private val runtime = mutableStateOf<ActiveProfileRuntime?>(null)
    private val unavailable = mutableStateOf(false)
    private var registration: AutoCloseable? = null
    private var appWidgetId = AppWidgetManager.INVALID_APPWIDGET_ID

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        appWidgetId = intent.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
        val kind = WidgetKind.of(this, appWidgetId) ?: run { finish(); return }
        setResult(RESULT_CANCELED, result())
        enableEdgeToEdge()
        lifecycleScope.launch {
            try {
                profiles.initialize()
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
            }
            val state = profiles.state.value
            val active = profiles.activeRuntime.value?.takeUnless { state.locked || state.switching }
            if (active == null) {
                unavailable.value = true
                return@launch
            }
            registration = profileLifecycle.register(active.profileId) {
                withContext(Dispatchers.Main.immediate) { finish() }
            }
            runtime.value = active
        }
        setContent {
            val active = runtime.value
            ConfigureTheme(active) {
                Box(Modifier.fillMaxSize().background(Hearth.palette.bg)) {
                    when {
                        active != null -> when (kind) {
                            WidgetKind.COVER -> CoverConfiguration(
                                initial = WidgetConfigStore.cover(this@WidgetConfigureActivity, active.profileId, appWidgetId),
                                runtime = active,
                                onSave = { config -> save(kind) { WidgetConfigStore.saveCover(this@WidgetConfigureActivity, it, appWidgetId, config) } },
                            )
                            WidgetKind.SHELF -> ShelfConfiguration(
                                initial = WidgetConfigStore.shelf(this@WidgetConfigureActivity, active.profileId, appWidgetId),
                                runtime = active,
                                onSave = { config -> save(kind) { WidgetConfigStore.saveShelf(this@WidgetConfigureActivity, it, appWidgetId, config) } },
                            )
                        }
                        unavailable.value -> Unavailable()
                        else -> CircularProgressIndicator(Modifier.align(Alignment.Center), color = Hearth.palette.ember)
                    }
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        val active = runtime.value ?: return
        val state = profiles.state.value
        if (state.locked || state.switching || profiles.activeRuntime.value?.generation != active.generation) finish()
    }

    override fun onDestroy() {
        registration?.close()
        super.onDestroy()
    }

    private fun result() = Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId)

    private fun save(kind: WidgetKind, write: (String) -> Boolean) {
        val active = runtime.value ?: return
        lifecycleScope.launch {
            val state = profiles.state.value
            if (state.locked || state.switching || profiles.activeRuntime.value?.generation != active.generation) {
                finish()
                return@launch
            }
            if (!withContext(Dispatchers.IO) { write(active.profileId) }) return@launch
            val glanceId = GlanceAppWidgetManager(this@WidgetConfigureActivity).getGlanceIdBy(appWidgetId)
            when (kind) {
                WidgetKind.COVER -> CoverWidget().update(this@WidgetConfigureActivity, glanceId)
                WidgetKind.SHELF -> ShelfWidget().update(this@WidgetConfigureActivity, glanceId)
            }
            setResult(RESULT_OK, result())
            finish()
        }
    }

    @Composable
    private fun ConfigureTheme(active: ActiveProfileRuntime?, content: @Composable () -> Unit) {
        if (active == null) {
            HearthTheme { BarAppearance(); content() }
        } else {
            val preferences = active.component.preferencesFacade()
            val mode by preferences.themeMode.collectAsStateWithLifecycle(initialValue = HearthThemeMode.SYSTEM)
            val oled by preferences.oledEnabled.collectAsStateWithLifecycle(initialValue = false)
            val accent by preferences.accentHex.collectAsStateWithLifecycle(initialValue = "")
            val scale by preferences.uiTextScale.collectAsStateWithLifecycle(initialValue = 1f)
            val paletteStyle by preferences.paletteStyle.collectAsStateWithLifecycle(initialValue = HearthPaletteStyle.PARCHMENT)
            val reduceMotion by preferences.reduceMotion.collectAsStateWithLifecycle(initialValue = false)
            val eink by active.component.einkFacade().state.collectAsStateWithLifecycle()
            HearthTheme(
                mode = mode,
                accent = parseHexColor(accent) ?: EmberAccent,
                oledEnabled = oled,
                paletteStyle = paletteStyle,
                uiTextScale = scale,
                reduceMotion = reduceMotion,
                eink = HearthEink(eink),
            ) { BarAppearance(); content() }
        }
    }

    @Composable
    private fun BarAppearance() {
        val lightBars = !Hearth.palette.isInk
        SideEffect {
            WindowInsetsControllerCompat(window, window.decorView).apply {
                isAppearanceLightStatusBars = lightBars
                isAppearanceLightNavigationBars = lightBars
            }
        }
    }

    @Composable
    private fun Unavailable() {
        Column(
            Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().padding(24.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text("Unlock Enve to choose books", color = Hearth.palette.text, fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(8.dp))
            Text("Until then, this widget follows what you're reading or listening to.",
                color = Hearth.palette.textSecondary, fontSize = 14.sp)
            Spacer(Modifier.height(24.dp))
            Row {
                TextButton(onClick = {
                    startActivity(Intent(this@WidgetConfigureActivity, MainActivity::class.java))
                    finish()
                }) { Text("Open Enve", color = Hearth.palette.ember) }
                Spacer(Modifier.width(8.dp))
                TextButton(onClick = {
                    setResult(RESULT_OK, result())
                    finish()
                }) { Text("Use current book", color = Hearth.palette.ember) }
            }
        }
    }

    @Composable
    private fun CoverConfiguration(initial: CoverWidgetConfig, runtime: ActiveProfileRuntime, onSave: (CoverWidgetConfig) -> Unit) {
        var pinnedKey by rememberSaveable { mutableStateOf(initial.pinnedKey) }
        var pinnedTitle by rememberSaveable { mutableStateOf(initial.pinnedTitle) }
        var pinning by rememberSaveable { mutableStateOf(initial.pinnedKey != null) }
        var showProgress by rememberSaveable { mutableStateOf(initial.showProgress) }
        var showPercentage by rememberSaveable { mutableStateOf(initial.showPercentage) }
        var showRemaining by rememberSaveable { mutableStateOf(initial.showRemaining) }
        var showControls by rememberSaveable { mutableStateOf(initial.showControls) }
        var showOpenPlayer by rememberSaveable { mutableStateOf(initial.showOpenPlayer) }
        var query by rememberSaveable { mutableStateOf("") }
        val books by runtime.component.library().allBooks.collectAsStateWithLifecycle(initialValue = emptyList())
        val results = remember(books, query) { searchWidgetBooks(books, query) }
        val imageLoader = remember(runtime) { runtime.component.imageLoader() }
        ConfigurationScaffold(
            title = "Book Cover",
            saveEnabled = !pinning || pinnedKey != null,
            onSave = {
                onSave(CoverWidgetConfig(
                    pinnedKey = pinnedKey.takeIf { pinning },
                    pinnedTitle = pinnedTitle.takeIf { pinning },
                    showProgress = showProgress,
                    showPercentage = showPercentage,
                    showRemaining = showRemaining,
                    showControls = showControls,
                    showOpenPlayer = showOpenPlayer,
                ))
            },
        ) {
            item { Overline("Book") }
            item { Choice("Follow what I'm reading or listening to", !pinning) { pinning = false } }
            item { Choice("Always show one book", pinning) { pinning = true } }
            item { Overline("Show") }
            item { Toggle("Progress bar", showProgress) { showProgress = it } }
            item { Toggle("Percentage", showPercentage) { showPercentage = it } }
            item { Toggle("Time remaining", showRemaining) { showRemaining = it } }
            item { Toggle("Play and skip controls", showControls) { showControls = it } }
            item { Toggle("Open player button", showOpenPlayer) { showOpenPlayer = it } }
            if (pinning) {
                item { Overline("Pinned book") }
                item { SearchField(query) { query = it } }
                bookResults(results, imageLoader, selected = { it.uniqueKey == pinnedKey }) { book ->
                    pinnedKey = book.uniqueKey
                    pinnedTitle = book.title
                }
            }
        }
    }

    @Composable
    private fun ShelfConfiguration(initial: ShelfWidgetConfig, runtime: ActiveProfileRuntime, onSave: (ShelfWidgetConfig) -> Unit) {
        var content by rememberSaveable { mutableStateOf(initial.content) }
        var pinning by rememberSaveable { mutableStateOf(initial.pinnedKeys.isNotEmpty()) }
        val showsBooks = content == ShelfWidgetContent.BOOKS
        val pinned = rememberSaveable(saver = listSaver<SnapshotStateList<String>, String>(
            save = { it.toList() }, restore = { it.toMutableStateList() },
        )) {
            initial.pinnedKeys.toMutableStateList()
        }
        var query by rememberSaveable { mutableStateOf("") }
        val books by runtime.component.library().allBooks.collectAsStateWithLifecycle(initialValue = emptyList())
        val byKey = remember(books) { books.associateBy { it.uniqueKey } }
        val results = remember(books, query) { searchWidgetBooks(books, query) }
        val imageLoader = remember(runtime) { runtime.component.imageLoader() }
        ConfigurationScaffold(
            title = "Bookshelf",
            saveEnabled = !showsBooks || !pinning || pinned.isNotEmpty(),
            onSave = { onSave(ShelfWidgetConfig(if (showsBooks && pinning) pinned.toList() else emptyList(), content)) },
        ) {
            item { Overline("Show") }
            item { Choice("Books with progress and Up Next", showsBooks) { content = ShelfWidgetContent.BOOKS } }
            item { Choice("Reading goal", content == ShelfWidgetContent.GOAL) { content = ShelfWidgetContent.GOAL } }
            item { Choice("Daily highlight", content == ShelfWidgetContent.HIGHLIGHT) { content = ShelfWidgetContent.HIGHLIGHT } }
            if (!showsBooks) {
                item {
                    Text(
                        if (content == ShelfWidgetContent.GOAL) {
                            "Shows this profile's goal progress on the home screen. Nothing personal is shown while Enve is locked."
                        } else {
                            "Shows one of this profile's saved highlights on the home screen, where anyone holding the device can read it. " +
                                "Nothing personal is shown while Enve is locked, and a quote appears when no highlight is available."
                        },
                        color = Hearth.palette.textSecondary,
                        fontSize = 13.sp,
                        modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
                    )
                }
                return@ConfigurationScaffold
            }
            item { Overline("Books") }
            item { Choice("Automatic: continue reading and listening, then Up Next", !pinning) { pinning = false } }
            item { Choice("Choose books", pinning) { pinning = true } }
            if (pinning) {
                item { Overline("On the shelf (${pinned.size} of $MAX_SHELF_BOOKS)") }
                items(pinned.toList(), key = { "pinned-$it" }) { key ->
                    Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(byKey[key]?.title ?: "Unavailable book", color = Hearth.palette.text, maxLines = 1,
                            overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                        IconButton(onClick = { pinned.remove(key) }) {
                            Icon(Icons.Default.Close, contentDescription = "Remove ${byKey[key]?.title ?: "book"}", tint = Hearth.palette.textSecondary)
                        }
                    }
                }
                item { SearchField(query) { query = it } }
                bookResults(results, imageLoader, multiple = true, selected = { it.uniqueKey in pinned }) { book ->
                    if (!pinned.remove(book.uniqueKey) && pinned.size < MAX_SHELF_BOOKS) pinned.add(book.uniqueKey)
                }
            }
        }
    }

    @Composable
    private fun ConfigurationScaffold(title: String, saveEnabled: Boolean, onSave: () -> Unit, content: LazyListScope.() -> Unit) {
        Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().imePadding()) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = ::finish) { Text("Cancel", color = Hearth.palette.textSecondary) }
                Text(title, color = Hearth.palette.text, fontSize = 18.sp, fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f).padding(horizontal = 8.dp))
                TextButton(onClick = onSave, enabled = saveEnabled) {
                    Text("Save", color = if (saveEnabled) Hearth.palette.ember else Hearth.palette.textTertiary, fontWeight = FontWeight.SemiBold)
                }
            }
            HorizontalDivider(color = Hearth.palette.hairline)
            LazyColumn(Modifier.fillMaxSize(), content = content)
        }
    }

    @Composable
    private fun Overline(text: String) {
        Text(text.uppercase(), color = Hearth.palette.ember, fontSize = 11.sp, fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 20.dp, bottom = 6.dp))
    }

    @Composable
    private fun Choice(label: String, selected: Boolean, onSelect: () -> Unit) {
        Row(
            Modifier.fillMaxWidth().selectable(selected, onClick = onSelect, role = Role.RadioButton)
                .padding(horizontal = 12.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            RadioButton(selected = selected, onClick = null, modifier = Modifier.padding(8.dp))
            Text(label, color = Hearth.palette.text, fontSize = 15.sp)
        }
    }

    @Composable
    private fun Toggle(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
        Row(
            Modifier.fillMaxWidth().toggleable(checked, role = Role.Switch, onValueChange = onChange)
                .padding(horizontal = 20.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(label, color = Hearth.palette.text, fontSize = 15.sp, modifier = Modifier.weight(1f))
            Switch(checked = checked, onCheckedChange = null)
        }
    }

    @Composable
    private fun SearchField(query: String, onChange: (String) -> Unit) {
        OutlinedTextField(
            value = query,
            onValueChange = onChange,
            singleLine = true,
            label = { Text("Search your library") },
            modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp),
        )
    }

    private fun LazyListScope.bookResults(
        results: List<Book>,
        imageLoader: ImageLoader,
        multiple: Boolean = false,
        selected: (Book) -> Boolean,
        onPick: (Book) -> Unit,
    ) {
        if (results.isEmpty()) {
            item {
                Text("No matching books", color = Hearth.palette.textSecondary,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 16.dp))
            }
        }
        items(results, key = { it.uniqueKey }) { book ->
            val isSelected = selected(book)
            Row(
                Modifier.fillMaxWidth()
                    .then(if (multiple) Modifier.toggleable(isSelected, role = Role.Checkbox) { onPick(book) }
                        else Modifier.selectable(isSelected, role = Role.RadioButton) { onPick(book) })
                    .padding(horizontal = 20.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(Modifier.size(40.dp, 56.dp).clip(RoundedCornerShape(if (Hearth.eink.active) 0.dp else 6.dp))
                    .background(Hearth.palette.bgElevated)) {
                    if (book.coverUrl != null) {
                        AsyncImage(book.coverUrl, contentDescription = null, imageLoader = imageLoader,
                            modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                    }
                }
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(book.title, color = Hearth.palette.text, fontSize = 15.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    val kind = when {
                        book.readAlongAvailable -> "Read-along"
                        book.mediaType == AppMediaType.EBOOK -> "Ebook"
                        book.mediaType == AppMediaType.PODCAST -> "Podcast"
                        else -> "Audiobook"
                    }
                    Text(listOfNotNull(book.author?.takeIf { it.isNotBlank() }, kind).joinToString(" · "),
                        color = Hearth.palette.textSecondary, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                if (multiple) Checkbox(checked = isSelected, onCheckedChange = null)
                else RadioButton(selected = isSelected, onClick = null)
            }
        }
    }
}

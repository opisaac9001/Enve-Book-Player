package com.enve.hearth.journal

import android.app.DatePickerDialog
import android.content.ActivityNotFoundException
import android.content.Context
import android.graphics.Bitmap
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.imageLoader
import com.enve.hearth.design.EmberButton
import com.enve.hearth.design.Hearth
import com.enve.hearth.design.HearthChip
import com.enve.hearth.design.HearthPalette
import com.enve.hearth.design.HearthText
import com.enve.hearth.design.LocalHearthImageLoader
import com.enve.hearth.design.Overline
import com.enve.hearth.design.QuietButton
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import java.io.IOException
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale

private val Context.posterPreferences by preferencesDataStore("reading_collage_appearance")

private object CollageAppearance {
    val columns = intPreferencesKey("columns")
    val theme = stringPreferencesKey("theme")
    val crop = booleanPreferencesKey("crop")
    val stats = booleanPreferencesKey("stats")
    val activity = booleanPreferencesKey("activity")
    val genres = booleanPreferencesKey("genres")

    private fun read(prefs: Preferences) = CollageStyle(
        columns = prefs[columns] ?: 0,
        crop = prefs[crop] ?: false,
        theme = prefs[theme] ?: "Auto",
        stats = prefs[stats] ?: false,
        activity = prefs[activity] ?: false,
        genres = prefs[genres] ?: false,
    )

    fun observe(context: Context) = context.posterPreferences.data.catch {
        if (it is IOException) emit(emptyPreferences()) else throw it
    }.map { read(it) }

    suspend fun update(context: Context, change: (CollageStyle) -> CollageStyle) {
        context.posterPreferences.edit {
            val style = change(read(it))
            it[columns] = style.columns
            it[theme] = style.theme
            it[crop] = style.crop
            it[stats] = style.stats
            it[activity] = style.activity
            it[genres] = style.genres
        }
    }
}

@Composable
internal fun CoverCollageScreen(period: ReadingRecapPeriod, vm: ReadingRecapViewModel, onBack: () -> Unit) {
    val context = LocalContext.current
    val loader = LocalHearthImageLoader.current ?: context.imageLoader
    val scope = rememberCoroutineScope()
    val today = LocalDate.now()
    val end = minOf(period.endExclusive.minusDays(1), today)
    var fromDay by rememberSaveable(period) { mutableStateOf(period.start.toEpochDay()) }
    var throughDay by rememberSaveable(period) { mutableStateOf(end.toEpochDay()) }
    var hidden by rememberSaveable { mutableStateOf(arrayListOf<String>()) }
    var showTitles by rememberSaveable { mutableStateOf(false) }
    var requestedPage by rememberSaveable { mutableIntStateOf(0) }
    var sharing by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val from = LocalDate.ofEpochDay(fromDay)
    val through = LocalDate.ofEpochDay(throughDay)
    val label = if (from == period.start && through == end) ReadingRecapFormat.title(period, Locale.getDefault())
        else "${from.format(collageDateFormat)} – ${through.format(collageDateFormat)}"
    val books = key(vm, from, through) {
        val source = remember { vm.collageBooks(from, through) }
        val loaded by source.collectAsStateWithLifecycle(initialValue = null)
        loaded
    }
    val appearance by remember(context) { CollageAppearance.observe(context) }.collectAsStateWithLifecycle(initialValue = CollageStyle())
    val selection = remember(books, hidden, vm) { books?.let { vm.selectCollage(it, hidden.toSet()) } }
    val palette = Hearth.palette
    val posterPalette = when (appearance.theme) {
        "Light" -> HearthPalette.paper()
        "Dark" -> HearthPalette.ink()
        else -> palette
    }
    val poster = remember(selection, label, from, through, appearance, posterPalette) {
        selection?.takeIf { it.books.isNotEmpty() }?.let { CoverCollagePoster(it, label, from, through, appearance, posterPalette) }
    }
    val page = requestedPage.coerceIn(0, ((poster?.pages ?: 1) - 1).coerceAtLeast(0))
    fun applyStyle(change: (CollageStyle) -> CollageStyle) {
        scope.launch {
            try { CollageAppearance.update(context, change) }
            catch (_: IOException) { error = "Couldn’t save that layout. Try again." }
        }
    }

    BackHandler { onBack() }
    LazyColumn(
        Modifier.fillMaxSize().background(palette.bg).statusBarsPadding(),
        contentPadding = PaddingValues(Hearth.Spacing.L),
        verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.M),
    ) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, "Back", tint = palette.text) }
                Text("Cover collage", style = HearthText.ScreenTitle, color = palette.text, modifier = Modifier.semantics { heading() })
            }
        }
        if (poster != null) {
            item {
                key(poster, page, loader) {
                    val preview by produceState<Bitmap?>(null) { value = poster.render(context, loader, page, 600) }
                    val image = preview
                    Box(Modifier.fillMaxWidth().aspectRatio(960f / poster.height(page)), contentAlignment = Alignment.Center) {
                        if (image == null) Text("Preparing preview…", style = HearthText.Caption, color = palette.textSecondary)
                        else Image(image.asImageBitmap(), poster.pageDescription(page),
                            Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
                    }
                }
            }
            if (poster.pages > 1) item {
                CollageOptions {
                    if (page > 0) QuietButton("Previous page", { requestedPage = page - 1 })
                    Text("${page + 1} / ${poster.pages}", style = HearthText.Label, color = palette.text)
                    if (page + 1 < poster.pages) QuietButton("Next page", { requestedPage = page + 1 })
                }
            }
            item {
                if (!sharing) EmberButton(if (poster.pages == 1) "Share collage" else "Share all ${poster.pages} pages", {
                    sharing = true
                    error = null
                    scope.launch {
                        try { poster.share(context, loader) }
                        catch (_: IOException) { error = "Couldn’t save the collage. Check your storage and try again." }
                        catch (_: ActivityNotFoundException) { error = "No app is available to share the collage." }
                        finally { sharing = false }
                    }
                }, Modifier.fillMaxWidth())
                else Text("Preparing images to share…", style = HearthText.Label, color = palette.text)
            }
        } else item {
            Text(when {
                books == null -> "Gathering books…"
                books.isEmpty() -> "No book sessions in this date range."
                else -> "Select a title to preview your collage."
            }, style = HearthText.Body, color = palette.textSecondary)
        }
        error?.let { message -> item { Text(message, style = HearthText.Caption, color = palette.statusError) } }
        if (!sharing) {
            item {
                Overline("Dates")
                CollageOptions {
                    CollageDate("From", from, today) {
                        fromDay = it.toEpochDay()
                        throughDay = maxOf(throughDay, fromDay)
                        requestedPage = 0
                    }
                    CollageDate("Through", through, today) {
                        throughDay = it.toEpochDay()
                        fromDay = minOf(fromDay, throughDay)
                        requestedPage = 0
                    }
                }
            }
            item {
                Overline("Artwork")
                CollageOptions {
                    HearthChip("Full cover", !appearance.crop, { applyStyle { it.copy(crop = false) } })
                    HearthChip("Square crop", appearance.crop, { applyStyle { it.copy(crop = true) } })
                }
            }
            item {
                Overline("Columns")
                CollageOptions {
                    for (count in listOf(0, 2, 3, 4, 5, 6)) {
                        HearthChip(if (count == 0) "Auto" else count.toString(), appearance.columns == count, {
                            requestedPage = 0
                            applyStyle { it.copy(columns = count) }
                        })
                    }
                }
            }
            item {
                Overline("Poster theme")
                CollageOptions {
                    for (theme in listOf("Auto", "Light", "Dark")) HearthChip(theme, appearance.theme == theme, { applyStyle { it.copy(theme = theme) } })
                }
            }
            item {
                Overline("On the poster")
                CollageToggle("Reading stats", appearance.stats) { applyStyle { s -> s.copy(stats = it) } }
                CollageToggle("Activity heatmap", appearance.activity) { applyStyle { s -> s.copy(activity = it) } }
                CollageToggle("Genre breakdown", appearance.genres) { applyStyle { s -> s.copy(genres = it) } }
            }
            if (!books.isNullOrEmpty()) {
                item {
                    QuietButton(if (showTitles) "Done choosing books" else "Choose books (${selection?.books?.size} of ${books.size})",
                        { showTitles = !showTitles }, Modifier.fillMaxWidth())
                }
                if (showTitles) items(books, key = { it.key }) { book ->
                    CollageToggle(book.title, book.key !in hidden) { include ->
                        hidden = ArrayList(if (include) hidden - book.key else hidden + book.key)
                        requestedPage = 0
                    }
                }
            }
            item {
                Text("Based on book sessions saved on this device. Older activity may be incomplete.",
                    style = HearthText.Caption, color = palette.textSecondary)
            }
        }
    }
}

private val collageDateFormat = DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM)

@Composable
private fun CollageDate(label: String, value: LocalDate, today: LocalDate, change: (LocalDate) -> Unit) {
    val context = LocalContext.current
    QuietButton("$label ${value.format(collageDateFormat)}", {
        DatePickerDialog(context, { _, year, month, day -> change(LocalDate.of(year, month + 1, day)) },
            value.year, value.monthValue - 1, value.dayOfMonth).apply {
            datePicker.maxDate = today.atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
        }.show()
    })
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CollageOptions(content: @Composable () -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(Hearth.Spacing.S), verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.XS)) { content() }
}

@Composable
private fun CollageToggle(label: String, selected: Boolean, change: (Boolean) -> Unit) {
    val palette = Hearth.palette
    Row(
        Modifier.fillMaxWidth().toggleable(selected, role = Role.Checkbox, onValueChange = change).padding(vertical = Hearth.Spacing.S),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Hearth.Spacing.S),
    ) {
        Checkbox(selected, onCheckedChange = null, colors = CheckboxDefaults.colors(
            checkedColor = palette.ember, uncheckedColor = palette.textSecondary, checkmarkColor = palette.readableOnEmber,
        ))
        Text(label, style = HearthText.Label, color = palette.text)
    }
}

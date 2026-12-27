package com.enve.app.insights

import android.content.Context
import android.text.format.Formatter
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.datastore.preferences.core.doublePreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import com.enve.app.data.insights.*
import com.enve.app.data.offline.offlineDownloadKey
import com.enve.app.document.EbookSourceFormat
import com.enve.app.packs.PackUnavailable
import com.enve.app.packs.ReadingPacks
import com.enve.app.profiles.ProfileRuntimeComponent
import com.enve.app.document.ReaderCachedSource
import com.enve.core.data.model.AppMediaType
import com.enve.core.data.model.Book
import com.enve.core.data.model.BookSource
import com.enve.hearth.design.Hearth
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import java.io.File
import java.io.IOException

private enum class Page(val title: String) {
    LIBRARY("Library insights"), BOOK("Book insights"), PLAN("Reading plan"), WORDS("Word explorer")
}

private data class Candidate(val book: Book, val file: File)
private data class Destination(val page: Page, val id: String? = null, val term: String? = null)
private val readingPace = intPreferencesKey("bookInsights.pace")

private class AnalysisSession(
    val component: ProfileRuntimeComponent,
    private val context: Context,
    private val initial: Book?,
    private val scope: CoroutineScope,
) {
    private val locations = component.storageLocations()
    private val cache = BookAnalysisCache(File(locations.cacheDirectory, "reading-insights"))
    private var candidates = emptyMap<String, Candidate>()
    val stack = mutableStateListOf(initial?.let { Destination(Page.BOOK, insightBookKey(it)) } ?: Destination(Page.LIBRARY))
    var books by mutableStateOf<List<InsightBook>>(emptyList())
    var busy by mutableStateOf(true)
    var progress by mutableFloatStateOf(0f)
    var status by mutableStateOf("Checking downloaded EPUBs…")
    var message by mutableStateOf<String?>(null)
    var bytes by mutableLongStateOf(0L)
    var job by mutableStateOf<Job?>(null)
    val total get() = candidates.size

    private fun source(book: Book): File? {
        val offline = component.comicStorage().getDownloadedFile(book.offlineDownloadKey)
        if (offline != null && offline.extension.lowercase() in setOf("epub", "kepub")) return offline
        val dir = ReaderCachedSource.directory(locations.cacheDirectory, book.source, book.connectionId)
        return ReaderCachedSource.find(dir, book.id, EbookSourceFormat.EPUB)
            ?: ReaderCachedSource.find(dir, book.id, EbookSourceFormat.KEPUB)
    }

    fun load() = runTask {
        val catalog = component.library().allBooks.first()
        val available = (listOfNotNull(initial) + catalog.filter {
            (it.mediaType == AppMediaType.EBOOK || it.hasEbook) && (it.isDownloaded || it.source == BookSource.LOCAL)
        }).distinctBy(::insightBookKey)
        candidates = available.mapNotNull { book ->
            currentCoroutineContext().ensureActive()
            source(book)?.let { insightBookKey(book) to Candidate(book, it) }
        }.toMap()
        books = candidates.values.mapNotNull { (book, file) ->
            currentCoroutineContext().ensureActive()
            cache.read(book, file, false)?.let { InsightBook(book, it) }
        }
        val selected = stack.last().id?.let { candidates[it] }
        if (selected != null && books.none { it.book == selected.book }) analyze(listOf(selected))
    }

    fun scan(all: Boolean) = runTask {
        val done = books.mapTo(hashSetOf()) { it.id }
        analyze(candidates.filterKeys { all || it !in done }.values.toList())
    }

    private suspend fun analyze(queue: List<Candidate>) {
        var failed = 0
        val lexicons = mutableMapOf<String, InsightLexicon>()
        val service = BookAnalysisService { code -> lexicons.getOrPut(code) { ReadingPacks.lexicon(context, code) } }
        for ((i, candidate) in queue.withIndex()) {
            val (book, file) = candidate
            status = "Analyzing " + (i + 1) + " of " + queue.size + " · " + book.title
            try {
                val result = service.analyze(file, book.language) { progress = (i + it) / queue.size }
                cache.save(book, file, result)
                val entry = InsightBook(book, result.copy(counts = emptyMap(), forms = emptyMap()))
                books = books.filterNot { it.id == entry.id } + entry
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: PackUnavailable) {
                message = e.message
                return
            } catch (_: Exception) {
                failed++
            }
        }
        if (failed > 0) message = "$failed EPUB(s) could not be analyzed. Check the files and try again."
    }

    private fun runTask(work: suspend () -> Unit) {
        if (job?.isActive == true) return
        busy = true
        progress = 0f
        message = null
        job = scope.launch {
            try {
                withContext(Dispatchers.IO) { work() }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                message = "Couldn’t update saved analyses. Please try again."
            } finally {
                bytes = withContext(NonCancellable + Dispatchers.IO) { cache.bytes() }
                busy = false
            }
        }
    }

    fun clear() = runTask {
        cache.clear()
        withContext(Dispatchers.Main) {
            books = emptyList()
            stack.clear()
            stack.add(Destination(Page.LIBRARY))
        }
    }

    suspend fun full(group: List<InsightBook>) = withContext(Dispatchers.IO) {
        group.mapNotNull { item ->
            ensureActive()
            val file = candidates.getValue(item.id).file
            cache.read(item.book, file, true)?.let { InsightBook(item.book, it) }
        }
    }
}

@Composable
internal fun InsightCard(title: String, content: @Composable ColumnScope.() -> Unit) {
    Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(20.dp), color = Hearth.palette.bgElevated, contentColor = Hearth.palette.text) {
        Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (title.isNotBlank()) Text(title, style = MaterialTheme.typography.titleLarge)
            content()
        }
    }
}

@Composable
internal fun InsightsScreen(component: ProfileRuntimeComponent, initial: Book?, close: () -> Unit) {
    val context = LocalContext.current
    val store = component.resources().profilePreferences.enve
    val prefs by store.data.collectAsState(initial = null)
    val pace = prefs?.get(readingPace) ?: 250
    val scope = rememberCoroutineScope()
    val session = remember(component, initial) { AnalysisSession(component, context.applicationContext, initial, scope) }
    LaunchedEffect(session) { session.load() }
    val stack = session.stack
    val destination = stack.last()
    fun back() {
        if (stack.size == 1) close() else stack.removeAt(stack.lastIndex)
    }
    val current = session.books.firstOrNull { it.id == destination.id }
    val languages = remember(session.books) { session.books.groupBy { it.analysis.language }.toList().sortedByDescending { it.second.size } }
    var language by remember { mutableStateOf<String?>(null) }
    val code = current?.analysis?.language ?: language?.takeIf { selected -> languages.any { it.first == selected } }
        ?: languages.firstOrNull()?.first.orEmpty()
    val group = languages.firstOrNull { it.first == code }?.second.orEmpty()
    val preferredKey = doublePreferencesKey("bookInsights.difficulty.$code")
    val palette = Hearth.palette
    Dialog(onDismissRequest = ::back, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        BackHandler { back() }
        MaterialTheme(colorScheme = MaterialTheme.colorScheme.copy(
            primary = palette.ember, onPrimary = palette.readableOnEmber, surface = palette.bg,
            onSurface = palette.text, surfaceVariant = palette.bgElevated, onSurfaceVariant = palette.textSecondary,
            background = palette.bg, onBackground = palette.text,
        )) {
            Surface(Modifier.fillMaxSize()) {
                Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().imePadding()) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        IconButton(onClick = ::back) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
                        Text(destination.page.title, style = MaterialTheme.typography.headlineSmall)
                    }
                    if (session.busy) {
                        Column(Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            Text(session.status)
                            if (session.progress > 0f) LinearProgressIndicator(progress = { session.progress }, modifier = Modifier.fillMaxWidth())
                            else LinearProgressIndicator(Modifier.fillMaxWidth())
                            TextButton(onClick = { session.job?.cancel() }) { Text("Stop analysis") }
                        }
                    } else if (destination.page == Page.LIBRARY) {
                        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(16.dp)) {
                            AnalysisControls(session, languages, code) { language = it }
                            if (group.isNotEmpty()) key(code) {
                                LibraryInsights(group, pace, prefs?.get(preferredKey), { value ->
                                    scope.launch { store.edit { if (value == null) it.remove(preferredKey) else it[preferredKey] = value } }
                                }) { stack.add(Destination(Page.BOOK, it.id)) }
                            }
                        }
                    } else if (current == null) {
                        Column(Modifier.padding(24.dp)) {
                            Text(session.message ?: "Download this EPUB or open it in the reader first.")
                            TextButton(onClick = session::load) { Text("Try again") }
                        }
                    } else if (destination.page == Page.PLAN) {
                        val entries by component.vocabRepository().all.collectAsState(initial = emptyList())
                        val saved = remember(entries, current.id) {
                            entries.filter { it.bookStableId == current.book.id }
                                .associate { it.word.lowercase() to it.id }
                        }
                        ChapterPlanner(current, pace, saved) { stack.add(Destination(Page.WORDS, current.id, it)) }
                    } else {
                        var retry by remember(code) { mutableIntStateOf(0) }
                        var error by remember(code) { mutableStateOf<String?>(null) }
                        val words = destination.page == Page.WORDS
                        val report by produceState<Pair<List<InsightBook>, InsightLexicon?>?>(null, group, words, retry) {
                            value = null
                            error = null
                            try {
                                val lexicon = if (words) ReadingPacks.lexicon(context, code) else null
                                value = session.full(group) to lexicon
                            } catch (e: IOException) {
                                error = e.message
                            }
                        }
                        val result = report
                        val book = result?.first?.firstOrNull { it.id == current.id }
                        when {
                            error != null -> Column(Modifier.padding(24.dp)) {
                                Text(error.orEmpty())
                                TextButton(onClick = { retry++ }) { Text("Try again") }
                            }
                            result == null || (words && result.second == null) -> CircularProgressIndicator(Modifier.padding(24.dp))
                            book == null -> TextButton(onClick = { session.scan(true) }) { Text("Re-analyze downloaded EPUBs") }
                            words -> InsightWords(book, result.first, requireNotNull(result.second), component, destination.term, ::back)
                            else -> BookInsights(book, result.first, pace,
                                { value -> scope.launch { store.edit { it[readingPace] = value } } },
                                { stack.add(Destination(Page.WORDS, current.id, it)) },
                                { stack.add(Destination(Page.PLAN, current.id)) },
                                { language = code; stack.add(Destination(Page.LIBRARY)) })
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AnalysisControls(
    session: AnalysisSession,
    languages: List<Pair<String, List<InsightBook>>>,
    code: String,
    onLanguage: (String) -> Unit,
) {
    var clear by remember { mutableStateOf<Boolean?>(null) }
    InsightCard("On-device analysis") {
        Text(if (session.total == 0) "Download an EPUB to compare writing across your library."
            else session.books.size.toString() + " of " + session.total + " downloaded EPUBs analyzed")
        session.message?.let { Text(it, color = Hearth.palette.statusError) }
        if (session.total > session.books.size) Button(onClick = { session.scan(false) }) { Text("Analyze new & changed") }
        if (session.books.isNotEmpty()) TextButton(onClick = { clear = false }) { Text("Re-analyze all") }
        if (session.bytes > 0L) TextButton(onClick = { clear = true }) {
            Text("Clear saved analyses · " + Formatter.formatShortFileSize(LocalContext.current, session.bytes))
        }
        if (session.total == 0) TextButton(onClick = session::load) { Text("Refresh") }
        if (languages.size > 1) {
            var open by remember { mutableStateOf(false) }
            Box {
                TextButton(onClick = { open = true }) { Text("Language · " + insightLanguageName(code) + " ▾") }
                DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                    languages.forEach { (id, items) ->
                        DropdownMenuItem(text = { Text(insightLanguageName(id) + " (" + items.size + ")") },
                            onClick = { onLanguage(id); open = false })
                    }
                }
            }
        }
    }
    clear?.let { remove ->
        val action = if (remove) "Clear saved analyses" else "Re-analyze all"
        AlertDialog(onDismissRequest = { clear = null }, title = { Text("$action?") },
            text = { Text(if (remove) "Downloads, reading progress and saved words will stay on this device."
                else "This will read every downloaded EPUB again. You can stop at any time.") },
            confirmButton = { TextButton(onClick = {
                clear = null
                if (remove) session.clear() else session.scan(true)
            }) { Text(action) } },
            dismissButton = { TextButton(onClick = { clear = null }) { Text("Cancel") } })
    }
}

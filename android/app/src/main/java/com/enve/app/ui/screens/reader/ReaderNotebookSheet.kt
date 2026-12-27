package com.enve.app.ui.screens.reader

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.MenuBook
import androidx.compose.material.icons.outlined.BookmarkBorder
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Headphones
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.enve.app.data.repository.VocabRepository
import com.enve.app.viewmodel.PageMark
import com.enve.app.viewmodel.ReaderViewModel
import com.enve.core.data.model.ReaderAnnotation
import com.enve.core.data.model.VocabEntry
import com.enve.core.data.vocab.LeitnerScheduler
import com.enve.engine.playback.PlaybackFacade
import com.enve.hearth.design.EmberButton
import com.enve.hearth.design.Hearth
import com.enve.hearth.design.HearthChip
import com.enve.hearth.design.HearthText
import com.enve.hearth.design.HearthToggleRow
import com.enve.hearth.design.Overline
import com.enve.hearth.design.QuietButton
import com.enve.hearth.design.hearthDisplay
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

internal data class NotebookBook(val id: String, val connectionId: String?, val title: String, val author: String?) {
    val key: String get() = notebookBookKey(id, connectionId)
}

private sealed interface NotebookPage {
    data object Entries : NotebookPage
    data object Meanings : NotebookPage
    data object Packet : NotebookPage
    data class Practice(val wordId: String?) : NotebookPage
    data class Record(val anchor: VoiceAnchor) : NotebookPage
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ReaderNotebookSheet(
    vm: ReaderViewModel,
    book: NotebookBook,
    store: ReaderNotebookStore,
    vocabulary: VocabRepository,
    playback: PlaybackFacade,
    onOpenTrail: (TrailEnd) -> Unit,
    onDismiss: () -> Unit,
    practiceWordId: String? = null,
) {
    val context = LocalContext.current
    val state by vm.state.collectAsStateWithLifecycle()
    val notebook by store.state.collectAsStateWithLifecycle()
    LaunchedEffect(store) { store.load() }
    val bookWords = remember(vocabulary, book.id) { vocabulary.all.map { all -> all.filter { it.bookStableId == book.id } } }
    val words by bookWords.collectAsStateWithLifecycle(emptyList())
    val voices = remember(notebook.voiceNotes, book.key) { notebook.voiceNotes.filter { it.bookKey == book.key } }
    val items = remember(state.annotations, state.bookmarks, words, voices, state.chapterMarks) {
        ReaderNotebook.build(state.annotations + state.bookmarks, words, voices, state.chapterMarks)
    }
    val reading = remember(state.progressPct, state.currentPage, state.currentSection) { vm.currentReadingProgress() }
    val scope = rememberCoroutineScope()
    val player = rememberReaderVoicePlayer()
    var page by remember { mutableStateOf<NotebookPage>(if (practiceWordId != null) NotebookPage.Practice(practiceWordId) else NotebookPage.Entries) }
    var revealAll by rememberSaveable(book.key) { mutableStateOf(false) }
    var revealed by rememberSaveable(book.key) { mutableStateOf(listOf<String>()) }
    var message by remember { mutableStateOf<String?>(null) }

    fun isAhead(position: Double?): Boolean =
        !revealAll && position != null && position > reading + ReaderNotebook.AHEAD_TOLERANCE

    fun isHidden(id: String, position: Double?): Boolean = id !in revealed && isAhead(position)

    fun go(locatorJson: String?, position: Double?, pin: Boolean, mark: ReaderAnnotation? = null, quote: String? = null) {
        scope.launch {
            if (pin) vm.readiumReadingAnchor()?.let(vm::noteInternalLinkJump)
            when {
                mark != null -> vm.seekToAnnotation(mark)
                locatorJson != null -> vm.seekToAnnotation(
                    ReaderAnnotation(
                        id = "notebook-${book.id}", bookId = book.id, locatorJson = locatorJson,
                        totalProgression = position, textQuoteExact = quote,
                    ),
                )
                position != null -> vm.seekToProgress(position.toFloat())
            }
            onDismiss()
        }
    }

    fun open(item: NotebookItem) {
        val source = item.source
        go(
            item.locatorJson, item.position, pin = false,
            mark = (source as? NotebookSource.Mark)?.annotation,
            quote = (source as? NotebookSource.Voice)?.note?.quote,
        )
    }

    fun trailEnd(item: NotebookItem) = TrailEnd(
        bookId = book.id,
        connectionId = book.connectionId,
        bookTitle = book.title,
        locatorJson = item.locatorJson,
        quote = item.quote.ifBlank { item.note }.ifBlank { item.chapter.orEmpty() }.take(TRAIL_QUOTE_CHARS),
        position = item.position,
    )

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        shape = if (Hearth.eink.sharpCorners) RectangleShape else BottomSheetDefaults.ExpandedShape,
        containerColor = Hearth.palette.bgElevated,
    ) {
        when (val current = page) {
            NotebookPage.Entries -> EntriesPage(
                book = book,
                items = items,
                notebook = notebook,
                pageMarks = state.pageMarks,
                isHidden = ::isHidden,
                isAhead = ::isAhead,
                revealAll = revealAll,
                onRevealAll = { revealAll = it },
                onReveal = { revealed = revealed + it },
                playingPath = player.playingPath,
                recordingPath = { store.recordingFile(it).absolutePath },
                onOpen = ::open,
                onPlay = { player.toggle(store.recordingFile(it)) },
                onDeleteVoice = { note -> scope.launch { player.stop(); store.deleteVoiceNote(note.id) } },
                onPractice = { page = NotebookPage.Practice(it.id) },
                onTrail = { item ->
                    val end = trailEnd(item)
                    val pending = notebook.pendingTrail
                    scope.launch {
                        when {
                            pending == null -> store.startTrail(end)
                            pending == end -> store.cancelTrail()
                            else -> store.finishTrail(end)
                        }
                    }
                },
                onCancelTrail = { scope.launch { store.cancelTrail() } },
                onTrailEnd = { end ->
                    if (end.bookKey == book.key) go(end.locatorJson, end.position, pin = true) else onOpenTrail(end)
                },
                onDeleteTrail = { trail -> scope.launch { store.deleteTrail(trail.id) } },
                onRecord = {
                    scope.launch {
                        page = NotebookPage.Record(VoiceAnchor.from(vm.readiumReadingAnchor(), "", state.currentSection))
                    }
                },
                onMeanings = { page = NotebookPage.Meanings },
                onPacket = { page = NotebookPage.Packet },
                onPracticeAll = { page = NotebookPage.Practice(null) },
                hasWords = words.isNotEmpty(),
                trailStart = { trailEnd(it) },
            )
            NotebookPage.Meanings -> MeaningsPage(
                meanings = notebook.meanings,
                usedColors = items.mapNotNull { it.colorHex }.map { it.uppercase() }.distinct(),
                onSave = { meanings ->
                    scope.launch {
                        store.saveMeanings(meanings)
                        page = NotebookPage.Entries
                    }
                },
                onBack = { page = NotebookPage.Entries },
            )
            NotebookPage.Packet -> PacketPage(
                items = items.filterNot { isHidden(it.id, it.position) },
                meanings = notebook.meanings,
                pageMarks = state.pageMarks,
                error = message,
                onShare = { selected, recordings ->
                    scope.launch {
                        message = null
                        try {
                            val intent = studyPacketIntent(context, store, book, selected, notebook.meanings, state.pageMarks, recordings)
                            context.startActivity(Intent.createChooser(intent, "Share study packet"))
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: IOException) {
                            message = "Couldn’t prepare the recordings. Try again without them."
                        } catch (_: android.content.ActivityNotFoundException) {
                            message = "No app is available to share the packet."
                        }
                    }
                },
                onBack = { page = NotebookPage.Entries },
            )
            is NotebookPage.Practice -> PracticePage(
                words = words,
                startId = current.wordId,
                onReview = { entry, action -> scope.launch { vocabulary.review(entry, action) } },
                onReturn = { entry -> go(entry.locator, entry.position, pin = true) },
                onBack = { page = NotebookPage.Entries },
            )
            is NotebookPage.Record -> Column(
                Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
                    .padding(horizontal = Hearth.Spacing.XL).padding(bottom = Hearth.Spacing.XXL),
                verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.M),
            ) {
                ReaderVoiceNotePanel(
                    anchor = current.anchor,
                    bookKey = book.key,
                    store = store,
                    vm = vm,
                    playback = playback,
                    onSaved = { page = NotebookPage.Entries },
                    onCancel = { page = NotebookPage.Entries },
                )
            }
        }
    }
}

@Composable
private fun EntriesPage(
    book: NotebookBook,
    items: List<NotebookItem>,
    notebook: NotebookState,
    pageMarks: List<PageMark>,
    isHidden: (String, Double?) -> Boolean,
    isAhead: (Double?) -> Boolean,
    revealAll: Boolean,
    onRevealAll: (Boolean) -> Unit,
    onReveal: (String) -> Unit,
    playingPath: String?,
    recordingPath: (VoiceNote) -> String,
    onOpen: (NotebookItem) -> Unit,
    onPlay: (VoiceNote) -> Unit,
    onDeleteVoice: (VoiceNote) -> Unit,
    onPractice: (VocabEntry) -> Unit,
    onTrail: (NotebookItem) -> Unit,
    onCancelTrail: () -> Unit,
    onTrailEnd: (TrailEnd) -> Unit,
    onDeleteTrail: (PassageTrail) -> Unit,
    onRecord: () -> Unit,
    onMeanings: () -> Unit,
    onPacket: () -> Unit,
    onPracticeAll: () -> Unit,
    hasWords: Boolean,
    trailStart: (NotebookItem) -> TrailEnd,
) {
    val palette = Hearth.palette
    var kind by rememberSaveable { mutableStateOf<NotebookKind?>(null) }
    var meaning by rememberSaveable { mutableStateOf<String?>(null) }
    var confirmDelete by remember { mutableStateOf<VoiceNote?>(null) }
    val kinds = remember(items) { NotebookKind.entries.filter { k -> items.any { it.matches(k) } } }
    val meanings = remember(items, notebook.meanings) {
        notebook.meanings.filter { m -> items.any { it.colorHex.equals(m.hex, ignoreCase = true) } }
    }
    val shown = remember(items, kind, meaning) { ReaderNotebook.filter(items, kind, meaning) }
    val hiddenCount = shown.count { isHidden(it.id, it.position) }
    val trails = remember(notebook.trails, book.key) { notebook.trails.filter { it.touches(book.key) } }

    LazyColumn(
        Modifier.fillMaxWidth().padding(horizontal = Hearth.Spacing.XL),
        verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.M),
    ) {
        item {
            Column(verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.S)) {
                Overline("Notebook", color = palette.ember)
                Text(book.title, style = hearthDisplay(22.sp, FontWeight.SemiBold), color = palette.text, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Row(
                    Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(Hearth.Spacing.S),
                ) {
                    QuietButton("Record a thought", onRecord)
                    if (hasWords) QuietButton("Practice words", onPracticeAll)
                    QuietButton("Meanings", onMeanings)
                    QuietButton("Study packet", onPacket)
                }
            }
        }
        notebook.pendingTrail?.let { pending ->
            item {
                Banner(
                    text = "Linking from “${pending.quote.ifBlank { pending.bookTitle }}” in ${pending.bookTitle}. Choose Link here on another passage, in this book or another.",
                    action = "Cancel",
                    onAction = onCancelTrail,
                )
            }
        }
        if (kinds.size > 1 || meanings.isNotEmpty()) {
            item {
                Row(
                    Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(Hearth.Spacing.S),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    HearthChip("All", selected = kind == null && meaning == null, onClick = { kind = null; meaning = null })
                    kinds.forEach { k -> HearthChip(k.label, selected = kind == k, onClick = { kind = if (kind == k) null else k }) }
                    meanings.forEach { m ->
                        val selected = meaning.equals(m.hex, ignoreCase = true)
                        Row(
                            Modifier.heightIn(min = 48.dp).clickable(role = Role.Button, onClickLabel = "Show ${m.label}") {
                                meaning = if (selected) null else m.hex
                            },
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            InkGlyph(m.hex, m.shape, size = 18.dp, outline = if (selected) palette.ember else palette.hairline, selected = selected)
                            Text(
                                m.label,
                                style = HearthText.Label,
                                color = if (selected) palette.ember else palette.textSecondary,
                                modifier = Modifier.padding(start = Hearth.Spacing.XS, end = Hearth.Spacing.S),
                            )
                        }
                    }
                }
            }
        }
        if (hiddenCount > 0 || revealAll) {
            item {
                Banner(
                    text = if (revealAll) "Showing notes from later in the book." else
                        "$hiddenCount ${if (hiddenCount == 1) "entry" else "entries"} past your place ${if (hiddenCount == 1) "is" else "are"} hidden.",
                    action = if (revealAll) "Hide them" else "Reveal all",
                    onAction = { onRevealAll(!revealAll) },
                )
            }
        }
        if (shown.isEmpty()) {
            item {
                Text(
                    "Bookmarks, highlights, notes, saved words, clips and voice notes for this book collect here in reading order.",
                    style = HearthText.Body,
                    color = palette.textSecondary,
                    modifier = Modifier.padding(vertical = Hearth.Spacing.L),
                )
            }
        }
        var chapter: String? = null
        shown.forEachIndexed { index, entry ->
            val heading = entry.chapter?.takeIf { it.isNotBlank() }
            if (heading != null && (index == 0 || heading != chapter)) {
                item(key = "chapter-$index") {
                    Text(
                        heading,
                        style = HearthText.Label,
                        color = palette.textSecondary,
                        modifier = Modifier.padding(top = Hearth.Spacing.S).semantics { heading() },
                    )
                }
            }
            chapter = heading ?: chapter
            item(key = "${entry.kind}-${entry.id}") {
                if (isHidden(entry.id, entry.position)) {
                    HiddenEntry(entry, onReveal = { onReveal(entry.id) })
                } else {
                    val pending = notebook.pendingTrail
                    val thisEnd = trailStart(entry)
                    EntryRow(
                        item = entry,
                        meaning = ReaderNotebook.meaningFor(entry.colorHex, notebook.meanings),
                        pageRef = ReaderNotebook.pageReference(entry.position, pageMarks),
                        playing = (entry.source as? NotebookSource.Voice)?.let { playingPath == recordingPath(it.note) } == true,
                        trailLabel = when {
                            pending == null -> "Start a trail"
                            pending == thisEnd -> "Cancel trail"
                            else -> "Link here"
                        },
                        onOpen = { onOpen(entry) },
                        onPlay = onPlay,
                        onDeleteVoice = { confirmDelete = it },
                        onPractice = onPractice,
                        onTrail = { onTrail(entry) },
                    )
                }
            }
        }
        if (trails.isNotEmpty()) {
            item {
                Overline("Trails", modifier = Modifier.padding(top = Hearth.Spacing.L))
            }
            items(trails, key = { "trail-${it.id}" }) { trail ->
                TrailRow(trail, book, isAhead, onTrailEnd, onDelete = { onDeleteTrail(trail) })
            }
        }
        item { Box(Modifier.padding(bottom = Hearth.Spacing.XXL)) }
    }

    confirmDelete?.let { note ->
        AlertDialog(
            onDismissRequest = { confirmDelete = null },
            containerColor = palette.bgElevated,
            shape = RoundedCornerShape(if (Hearth.eink.sharpCorners) 0.dp else Hearth.Radius.Card),
            title = { Text("Delete this voice note?", style = HearthText.Label, color = palette.text) },
            text = { Text("The recording is removed from this device.", style = HearthText.Body, color = palette.textSecondary) },
            confirmButton = {
                TextButton(onClick = { confirmDelete = null; onDeleteVoice(note) }) { Text("Delete", color = palette.statusError) }
            },
            dismissButton = {
                TextButton(onClick = { confirmDelete = null }) { Text("Keep", color = palette.textSecondary) }
            },
        )
    }
}

@Composable
private fun Banner(text: String, action: String, onAction: () -> Unit) {
    val palette = Hearth.palette
    val shape = RoundedCornerShape(if (Hearth.eink.sharpCorners) 0.dp else Hearth.Radius.Inner)
    Row(
        Modifier.fillMaxWidth().border(1.dp, palette.hairline, shape).padding(Hearth.Spacing.M)
            .semantics { liveRegion = LiveRegionMode.Polite },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Hearth.Spacing.S),
    ) {
        Text(text, style = HearthText.Caption, color = palette.textSecondary, modifier = Modifier.weight(1f))
        QuietButton(action, onAction)
    }
}

@Composable
private fun HiddenEntry(item: NotebookItem, onReveal: () -> Unit) {
    val palette = Hearth.palette
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp)
            .clickable(role = Role.Button, onClickLabel = "Reveal this entry", onClick = onReveal),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            "${item.kind.label.removeSuffix("s")} later in the book",
            style = HearthText.Body,
            color = palette.textTertiary,
            modifier = Modifier.weight(1f),
        )
        Text("Reveal", style = HearthText.Label, color = palette.textSecondary)
    }
}

@Composable
private fun EntryRow(
    item: NotebookItem,
    meaning: InkMeaning?,
    pageRef: String?,
    playing: Boolean,
    trailLabel: String,
    onOpen: () -> Unit,
    onPlay: (VoiceNote) -> Unit,
    onDeleteVoice: (VoiceNote) -> Unit,
    onPractice: (VocabEntry) -> Unit,
    onTrail: () -> Unit,
) {
    val palette = Hearth.palette
    val source = item.source
    val title = listOfNotNull(item.kind.label.removeSuffix("s"), meaning?.label, pageRef).joinToString(" · ")
    Column(
        Modifier.fillMaxWidth()
            .clickable(role = Role.Button, onClickLabel = "Go to this place", onClick = onOpen)
            .padding(vertical = Hearth.Spacing.XS),
        verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.XS),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Hearth.Spacing.S)) {
            when {
                item.colorHex != null -> InkGlyph(item.colorHex, meaning?.shape, size = 16.dp, outline = palette.hairline)
                else -> Icon(
                    when (item.kind) {
                        NotebookKind.BOOKMARK -> Icons.Outlined.BookmarkBorder
                        NotebookKind.WORD -> Icons.AutoMirrored.Outlined.MenuBook
                        NotebookKind.VOICE -> Icons.Outlined.Mic
                        NotebookKind.CLIP -> Icons.Outlined.Headphones
                        else -> Icons.Outlined.Edit
                    },
                    contentDescription = null,
                    tint = palette.textSecondary,
                    modifier = Modifier.size(16.dp),
                )
            }
            Text(title, style = HearthText.Caption, color = palette.textSecondary)
        }
        when (source) {
            is NotebookSource.Word -> {
                Text(source.entry.word, style = hearthDisplay(18.sp, FontWeight.SemiBold), color = palette.text)
                source.entry.definitionSnapshot?.takeIf { it.isNotBlank() }?.let {
                    Text(it, style = HearthText.Body, color = palette.textSecondary, maxLines = 3, overflow = TextOverflow.Ellipsis)
                }
            }
            is NotebookSource.Voice -> {
                if (item.quote.isNotBlank()) Quote(item.quote)
                val linked = source.note.audioPositionMs?.let { " · at ${VoiceNoteFormat.clock(it)} in the audiobook" }.orEmpty()
                Text("Your voice · ${VoiceNoteFormat.clock(source.note.durationMs)}$linked", style = HearthText.Caption, color = palette.textSecondary)
            }
            is NotebookSource.Mark -> {
                if (item.kind == NotebookKind.CLIP) {
                    source.annotation.audioPositionMs?.let {
                        Text("Narrator clip at ${VoiceNoteFormat.clock(it)}", style = HearthText.Caption, color = palette.textSecondary)
                    }
                }
                if (item.quote.isNotBlank()) Quote(item.quote)
            }
        }
        if (item.note.isNotBlank()) Text(item.note, style = HearthText.Body, color = palette.text)
        Row(
            Modifier.horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(Hearth.Spacing.XS),
        ) {
            when (source) {
                is NotebookSource.Voice -> {
                    EntryAction(if (playing) "Stop" else "Play") { onPlay(source.note) }
                    EntryAction("Delete") { onDeleteVoice(source.note) }
                }
                is NotebookSource.Word -> EntryAction("Practice") { onPractice(source.entry) }
                is NotebookSource.Mark -> Unit
            }
            EntryAction(trailLabel, onTrail)
        }
    }
}

@Composable
private fun Quote(text: String) {
    Text("“${text.trim()}”", style = hearthDisplay(16.sp), color = Hearth.palette.text, maxLines = 6, overflow = TextOverflow.Ellipsis)
}

@Composable
private fun EntryAction(label: String, onClick: () -> Unit) {
    Box(
        Modifier.heightIn(min = 48.dp).clickable(role = Role.Button, onClick = onClick).padding(horizontal = Hearth.Spacing.S),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, style = HearthText.Label, color = Hearth.palette.textSecondary)
    }
}

@Composable
private fun TrailRow(
    trail: PassageTrail,
    book: NotebookBook,
    isAhead: (Double?) -> Boolean,
    onOpen: (TrailEnd) -> Unit,
    onDelete: () -> Unit,
) {
    val palette = Hearth.palette
    val shape = RoundedCornerShape(if (Hearth.eink.sharpCorners) 0.dp else Hearth.Radius.Inner)
    Column(
        Modifier.fillMaxWidth().border(1.dp, palette.hairline, shape).padding(Hearth.Spacing.M),
        verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.XS),
    ) {
        listOf(trail.from, trail.to).forEach { end ->
            val here = end.bookKey == book.key
            val hidden = here && isAhead(end.position)
            val label = when {
                hidden -> "Later in this book"
                here -> "“${end.quote}”"
                else -> "“${end.quote}” · ${end.bookTitle}"
            }
            Row(
                Modifier.fillMaxWidth().heightIn(min = 48.dp)
                    .clickable(role = Role.Button, onClickLabel = if (here) "Jump to this passage" else "Open ${end.bookTitle}") { onOpen(end) },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(label, style = HearthText.Body, color = if (hidden) palette.textTertiary else palette.text, maxLines = 3, overflow = TextOverflow.Ellipsis)
            }
        }
        EntryAction("Remove trail", onDelete)
    }
}

@Composable
private fun MeaningsPage(
    meanings: List<InkMeaning>,
    usedColors: List<String>,
    onSave: (List<InkMeaning>) -> Unit,
    onBack: () -> Unit,
) {
    val palette = Hearth.palette
    val initial = remember(meanings, usedColors) {
        meanings + usedColors.filter { hex -> meanings.none { it.hex.equals(hex, ignoreCase = true) } }
            .map { InkMeaning(it, "", InkShape.CIRCLE) }
    }
    var drafts by remember(initial) { mutableStateOf(initial) }
    Column(
        Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
            .padding(horizontal = Hearth.Spacing.XL).padding(bottom = Hearth.Spacing.XXL),
        verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.L),
    ) {
        Overline("Mark meanings", color = palette.ember)
        Text(
            "Name each colour and give it a shape so it reads the same on any screen. Colours without a name stay plain, including ones from older notes.",
            style = HearthText.Caption,
            color = palette.textSecondary,
        )
        drafts.forEachIndexed { index, draft ->
            Column(verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.S)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Hearth.Spacing.M)) {
                    InkGlyph(draft.hex, draft.shape, size = 28.dp, outline = palette.hairline)
                    OutlinedTextField(
                        value = draft.label,
                        onValueChange = { label -> drafts = drafts.toMutableList().also { it[index] = draft.copy(label = label.take(32)) } },
                        label = { Text(annotationInkName(draft.hex)) },
                        placeholder = { Text("Plain colour") },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedTextColor = palette.text,
                            unfocusedTextColor = palette.text,
                            focusedBorderColor = palette.ember,
                            unfocusedBorderColor = palette.hairline,
                            cursorColor = palette.ember,
                            focusedLabelColor = palette.ember,
                            unfocusedLabelColor = palette.textSecondary,
                            focusedPlaceholderColor = palette.textTertiary,
                            unfocusedPlaceholderColor = palette.textTertiary,
                        ),
                    )
                }
                Row(
                    Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(Hearth.Spacing.S),
                ) {
                    InkShape.entries.forEach { shape ->
                        HearthChip(shape.label, selected = draft.shape == shape, onClick = {
                            drafts = drafts.toMutableList().also { it[index] = draft.copy(shape = shape) }
                        })
                    }
                }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(Hearth.Spacing.M)) {
            QuietButton("Back", onBack, modifier = Modifier.weight(1f))
            EmberButton("Save meanings", onClick = { onSave(drafts) }, modifier = Modifier.weight(1f))
        }
    }
}

@Composable
private fun PacketPage(
    items: List<NotebookItem>,
    meanings: List<InkMeaning>,
    pageMarks: List<PageMark>,
    error: String?,
    onShare: (List<NotebookItem>, Boolean) -> Unit,
    onBack: () -> Unit,
) {
    val palette = Hearth.palette
    var selected by rememberSaveable { mutableStateOf(items.filter { it.kind != NotebookKind.VOICE }.map { it.id }) }
    var includeRecordings by rememberSaveable { mutableStateOf(false) }
    val chosen = items.filter { it.id in selected }
    val hasRecordings = chosen.any { it.kind == NotebookKind.VOICE }
    Column(
        Modifier.fillMaxWidth().padding(horizontal = Hearth.Spacing.XL).padding(bottom = Hearth.Spacing.XXL),
        verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.M),
    ) {
        Overline("Study packet", color = palette.ember)
        Text(
            "Selected entries are grouped by chapter with page references and links that open the passage in Enve.",
            style = HearthText.Caption,
            color = palette.textSecondary,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(Hearth.Spacing.S)) {
            QuietButton("Select all", onClick = { selected = items.map { it.id } })
            QuietButton("Clear", onClick = { selected = emptyList() })
        }
        LazyColumn(Modifier.fillMaxWidth().heightIn(max = 420.dp)) {
            items(items, key = { "${it.kind}-${it.id}" }) { item ->
                val checked = item.id in selected
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(role = Role.Checkbox) {
                        selected = if (checked) selected - item.id else selected + item.id
                    },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Checkbox(
                        checked = checked,
                        onCheckedChange = null,
                        colors = CheckboxDefaults.colors(checkedColor = palette.ember, uncheckedColor = palette.textSecondary, checkmarkColor = palette.bg),
                    )
                    Column(Modifier.weight(1f).padding(start = Hearth.Spacing.S)) {
                        Text(
                            listOfNotNull(
                                item.kind.label.removeSuffix("s"),
                                ReaderNotebook.meaningFor(item.colorHex, meanings)?.label,
                                ReaderNotebook.pageReference(item.position, pageMarks),
                            ).joinToString(" · "),
                            style = HearthText.Caption,
                            color = palette.textSecondary,
                        )
                        Text(
                            item.quote.ifBlank { item.note }.ifBlank { item.chapter.orEmpty() },
                            style = HearthText.Body,
                            color = palette.text,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
        if (hasRecordings) {
            HearthToggleRow("Include my selected recordings", includeRecordings) { includeRecordings = it }
        }
        error?.let {
            Text(it, style = HearthText.Caption, color = palette.statusError, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
        }
        Row(horizontalArrangement = Arrangement.spacedBy(Hearth.Spacing.M)) {
            QuietButton("Back", onBack, modifier = Modifier.weight(1f))
            Box(Modifier.weight(1f)) {
                if (chosen.isNotEmpty()) EmberButton("Share", onClick = { onShare(chosen, includeRecordings && hasRecordings) }, modifier = Modifier.fillMaxWidth())
            }
        }
    }
}

@Composable
private fun PracticePage(
    words: List<VocabEntry>,
    startId: String?,
    onReview: (VocabEntry, LeitnerScheduler.Action) -> Unit,
    onReturn: (VocabEntry) -> Unit,
    onBack: () -> Unit,
) {
    val palette = Hearth.palette
    val queue = remember(startId, words.isEmpty()) {
        val first = words.firstOrNull { it.id == startId }
        listOfNotNull(first) + words.filter { it.id != startId && it.isDue() }.sortedBy { it.nextReviewAt ?: 0L }
    }
    var index by rememberSaveable(startId) { mutableIntStateOf(0) }
    var answered by rememberSaveable(startId, index) { mutableStateOf(false) }
    val word = queue.getOrNull(index)?.let { queued -> words.firstOrNull { it.id == queued.id } ?: queued }
    Column(
        Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
            .padding(horizontal = Hearth.Spacing.XL).padding(bottom = Hearth.Spacing.XXL),
        verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.L),
    ) {
        Overline("Practice in context", color = palette.ember)
        if (word == null) {
            Text(
                if (queue.isEmpty()) "No words are due in this book." else "That’s every word due in this book.",
                style = HearthText.Body,
                color = palette.textSecondary,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            )
            QuietButton("Back to notebook", onBack)
            return@Column
        }
        Text("${index + 1} of ${queue.size}", style = HearthText.Caption, color = palette.textSecondary)
        word.chapterTitle?.takeIf { it.isNotBlank() }?.let { Text(it, style = HearthText.Caption, color = palette.textSecondary) }
        val prompt = if (answered) word.sentence else word.maskedSentence ?: word.sentence
        if (prompt.isNotBlank()) Text("“$prompt”", style = hearthDisplay(18.sp), color = palette.text)
        if (!answered) {
            if (word.maskedSentence == null) Text("Recall the meaning of “${word.word}”.", style = HearthText.Body, color = palette.textSecondary)
            EmberButton("Show answer", onClick = { answered = true }, modifier = Modifier.fillMaxWidth())
        } else {
            Column(
                Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.S),
            ) {
                Text(word.word, style = hearthDisplay(24.sp, FontWeight.SemiBold), color = palette.text)
                word.definitionSnapshot?.takeIf { it.isNotBlank() }?.let { Text(it, style = HearthText.Body, color = palette.text) }
                word.userNote?.takeIf { it.isNotBlank() }?.let { Text("Note: $it", style = HearthText.Body, color = palette.textSecondary) }
            }
            WordListeningControls(word.word, word.sentence, word.sourceLanguage)
            Row(horizontalArrangement = Arrangement.spacedBy(Hearth.Spacing.S)) {
                listOf(
                    LeitnerScheduler.Action.AGAIN to "Again",
                    LeitnerScheduler.Action.GOT_IT to "Got it",
                    LeitnerScheduler.Action.MASTERED to "Know it",
                ).forEach { (action, label) ->
                    QuietButton(label, onClick = {
                        onReview(word, action)
                        index += 1
                    }, modifier = Modifier.weight(1f))
                }
            }
        }
        if (word.locator != null || word.position > 0.0) {
            QuietButton("Back to the paragraph", onClick = { onReturn(word) }, modifier = Modifier.fillMaxWidth())
        }
        QuietButton("Back to notebook", onBack, modifier = Modifier.fillMaxWidth())
    }
}

private suspend fun studyPacketIntent(
    context: Context,
    store: ReaderNotebookStore,
    book: NotebookBook,
    selected: List<NotebookItem>,
    meanings: List<InkMeaning>,
    pageMarks: List<PageMark>,
    includeRecordings: Boolean,
): Intent {
    val voices = if (includeRecordings) selected.mapNotNull { (it.source as? NotebookSource.Voice)?.note } else emptyList()
    val shared = withContext(Dispatchers.IO) {
        val directory = store.shareDirectory
        directory.deleteRecursively()
        if (voices.isNotEmpty() && !directory.mkdirs()) throw IOException("Couldn’t prepare the share folder.")
        voices.mapIndexed { index, note ->
            val copy = File(directory, "Voice note ${index + 1}.m4a")
            store.recordingFile(note).copyTo(copy, overwrite = true)
            note.id to copy
        }
    }
    val text = ReaderNotebook.studyPacket(
        title = book.title,
        author = book.author,
        items = selected.filter { item -> item.kind != NotebookKind.VOICE || shared.any { it.first == item.id } },
        meanings = meanings,
        pageMarks = pageMarks,
        recordings = shared.associate { (id, file) -> id to file.name },
    )
    val subject = "${book.title} study packet"
    if (shared.isEmpty()) {
        return Intent(Intent.ACTION_SEND).setType("text/plain")
            .putExtra(Intent.EXTRA_SUBJECT, subject)
            .putExtra(Intent.EXTRA_TEXT, text)
    }
    val uris = ArrayList<Uri>(shared.map { (_, file) -> FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file) })
    return Intent(Intent.ACTION_SEND_MULTIPLE).setType("audio/mp4")
        .putExtra(Intent.EXTRA_SUBJECT, subject)
        .putExtra(Intent.EXTRA_TEXT, text)
        .putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        .apply {
            clipData = ClipData.newRawUri(subject, uris.first()).also { clip ->
                uris.drop(1).forEach { clip.addItem(ClipData.Item(it)) }
            }
        }
}

private const val TRAIL_QUOTE_CHARS = 240

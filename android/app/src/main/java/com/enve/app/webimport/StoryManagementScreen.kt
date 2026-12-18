package com.enve.app.webimport

import android.text.format.Formatter
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import com.enve.hearth.design.EmberButton
import com.enve.hearth.design.Hearth
import com.enve.hearth.design.HearthText
import com.enve.hearth.design.Overline
import com.enve.hearth.design.QuietButton
import com.enve.hearth.design.ScreenHeader
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private sealed interface StoryManagementDialog {
    data class Merge(val stories: List<PortableStory>) : StoryManagementDialog
    data class Split(val story: PortableStory) : StoryManagementDialog
    data class Edit(val story: PortableStory) : StoryManagementDialog
    data class Cleanup(val story: PortableStory) : StoryManagementDialog
    data class Reclaim(val item: StoryStorageItem) : StoryManagementDialog
    data class Recover(val data: ByteArray, val summary: String) : StoryManagementDialog
    data class Refresh(val plan: WebArticleRefresh.Append) : StoryManagementDialog
}

@Composable
internal fun StoryManagementScreen(transfer: StoryTransfer, folder: StorySyncFolder, onBack: () -> Unit) {
    BackHandler(onBack = onBack)
    val context = LocalContext.current
    val resolver = context.contentResolver
    val scope = rememberCoroutineScope()
    val palette = Hearth.palette
    val manager = remember(transfer) { StoryManagementStorage(transfer) }
    var items by remember { mutableStateOf<List<StoryStorageItem>?>(null) }
    var selected by remember { mutableStateOf(emptySet<String>()) }
    var expanded by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    var dialog by remember { mutableStateOf<StoryManagementDialog?>(null) }
    var exporting by remember { mutableStateOf<PortableStory?>(null) }
    var showArchived by remember { mutableStateOf(false) }

    fun pruneHidden() {
        val visible = items.orEmpty().filter { it.archived == showArchived }.mapTo(hashSetOf()) { it.story.id }
        selected = selected.filterTo(linkedSetOf()) { it in visible }
        if (expanded !in visible) expanded = null
    }

    fun run(reload: Boolean, block: suspend () -> String?) {
        if (busy) return
        busy = true
        message = null
        scope.launch {
            try {
                message = block()
                if (reload) {
                    items = manager.library()
                    pruneHidden()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                message = e.message ?: "Something went wrong."
            } finally {
                busy = false
            }
        }
    }

    LaunchedEffect(manager) { run(reload = true) { null } }

    val epubPicker = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/epub+zip")) { uri ->
        val story = exporting
        exporting = null
        if (uri == null || story == null) return@rememberLauncherForActivityResult
        run(reload = false) {
            withContext(Dispatchers.IO) {
                checkNotNull(resolver.openOutputStream(uri, "wt")) { "Couldn't write that file." }.use { manager.epub(story, it) }
            }
            "Exported ${story.title} as an EPUB."
        }
    }

    Column(
        Modifier
            .fillMaxSize()
            .background(palette.bg)
            .statusBarsPadding()
            .navigationBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(bottom = Hearth.Spacing.XL),
        verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.L),
    ) {
        ScreenHeader(
            title = "Manage stories",
            overline = "Story library",
            trailing = { QuietButton(text = "Done", onClick = onBack) },
        )
        Column(
            Modifier.padding(horizontal = Hearth.Spacing.XL),
            verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.M),
        ) {
            Text(
                "Every change here creates a new book. Your original stories, bookmarks, highlights, notes and reading positions stay as they are.",
                style = HearthText.Caption,
                color = palette.textSecondary,
            )
            if (busy) Text(
                "Working…",
                style = HearthText.Caption,
                color = palette.textSecondary,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            )
            message?.let {
                Text(it, style = HearthText.Body, color = palette.text, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
            }

            val all = items
            if (all != null) {
                Overline("Storage", Modifier.semantics { heading() })
                Text(
                    "${all.size} stories using ${Formatter.formatShortFileSize(context, all.sumOf { it.bytes })}. " +
                        "${all.count { it.keeper != null }} duplicate copies, ${all.count { it.reclaimable }} safe to remove.",
                    style = HearthText.Caption,
                    color = palette.textSecondary,
                )
                val archivedCount = all.count { it.archived }
                Row(
                    Modifier.fillMaxWidth().selectableGroup(),
                    horizontalArrangement = Arrangement.spacedBy(Hearth.Spacing.S),
                ) {
                    listOf(false to "Active (${all.size - archivedCount})", true to "Archived ($archivedCount)").forEach { (archivedTab, label) ->
                        val chosen = showArchived == archivedTab
                        Text(
                            label,
                            style = HearthText.Body,
                            color = if (chosen) palette.bg else palette.text,
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .clip(RoundedCornerShape(Hearth.Spacing.S))
                                .background(if (chosen) palette.ember else palette.bg)
                                .border(1.dp, if (chosen) palette.ember else palette.textTertiary, RoundedCornerShape(Hearth.Spacing.S))
                                .selectable(selected = chosen, role = Role.Tab) {
                                    if (!chosen) {
                                        showArchived = archivedTab
                                        message = null
                                        pruneHidden()
                                    }
                                }
                                .padding(horizontal = Hearth.Spacing.M, vertical = Hearth.Spacing.S),
                        )
                    }
                }
                Text(
                    "Archived stories leave the Active list. The book and all its reading data stay on your device.",
                    style = HearthText.Caption,
                    color = palette.textTertiary,
                )
                val list = all.filter { it.archived == showArchived }
                if (selected.size >= 2) {
                    EmberButton(
                        text = "Combine ${selected.size} stories",
                        onClick = {
                            dialog = StoryManagementDialog.Merge(selected.mapNotNull { id -> list.firstOrNull { it.story.id == id }?.story })
                        },
                    )
                } else {
                    Text("Select two or more stories to combine them into one book.", style = HearthText.Caption, color = palette.textTertiary)
                }
                if (list.isEmpty()) Text(
                    when {
                        all.isEmpty() -> "No imported stories yet."
                        showArchived -> "No archived stories."
                        else -> "Every story is archived."
                    },
                    style = HearthText.Body,
                    color = palette.textSecondary,
                )
                list.forEach { item ->
                    val story = item.story
                    val open = expanded == story.id
                    ImportCard {
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .semantics { stateDescription = if (open) "Actions shown" else "Actions hidden" }
                                .clickable(role = Role.Button, onClickLabel = if (open) "Hide actions" else "Show actions") {
                                    expanded = story.id.takeIf { it != expanded }
                                },
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Checkbox(
                                checked = story.id in selected,
                                onCheckedChange = { selected = if (it) selected + story.id else selected - story.id },
                                modifier = Modifier.semantics { contentDescription = "Select ${story.title}" },
                                colors = CheckboxDefaults.colors(
                                    checkedColor = palette.ember,
                                    uncheckedColor = palette.textSecondary,
                                    checkmarkColor = palette.bg,
                                ),
                            )
                            Column(Modifier.weight(1f)) {
                                Text(story.title, style = HearthText.Body, color = palette.text)
                                Text(
                                    listOfNotNull(
                                        story.author.ifBlank { null },
                                        "${story.chapters.size} chapters",
                                        "${story.marks.count { it.kind != PROGRESS_MARK }} marks",
                                        Formatter.formatShortFileSize(context, item.bytes),
                                    ).joinToString(" · "),
                                    style = HearthText.Caption,
                                    color = palette.textSecondary,
                                )
                                item.keeper?.let { keeper ->
                                    Text(
                                        if (item.reclaimable) "Duplicate of ${keeper.title}. All its reading data is in that copy."
                                        else "Duplicate of ${keeper.title}. It has its own reading data, so it is kept.",
                                        style = HearthText.Caption,
                                        color = palette.textTertiary,
                                    )
                                }
                            }
                        }
                        if (open) {
                            QuietButton(text = "Export EPUB", onClick = {
                                exporting = story
                                epubPicker.launch(story.title.replace(Regex("[\\\\/:*?\"<>|]"), " ").trim().ifEmpty { "Story" } + ".epub")
                            })
                            QuietButton(text = "Edit details in a copy", onClick = { dialog = StoryManagementDialog.Edit(story) })
                            QuietButton(text = "Clean up text in a copy", onClick = { dialog = StoryManagementDialog.Cleanup(story) })
                            if (story.chapters.size >= 2) QuietButton(text = "Split into volumes", onClick = { dialog = StoryManagementDialog.Split(story) })
                            QuietButton(
                                text = if (item.archived) "Unarchive" else "Archive",
                                onClick = { run(reload = true) { manager.setArchived(!item.archived, story).also { folder.enqueue() } } },
                            )
                            if (item.reclaimable) QuietButton(text = "Remove duplicate copy", onClick = { dialog = StoryManagementDialog.Reclaim(item) })
                            WebArticleRefresh.source(story)?.let { source ->
                                Text("Saved from ${source.host}", style = HearthText.Caption, color = palette.textTertiary)
                                QuietButton(text = "Check article for new text", onClick = {
                                    run(reload = false) {
                                        when (val result = manager.checkArticle(story)) {
                                            WebArticleRefresh.Unchanged -> "${story.title} has no new text."
                                            is WebArticleRefresh.Blocked -> result.reason
                                            is WebArticleRefresh.Append -> {
                                                dialog = StoryManagementDialog.Refresh(result)
                                                null
                                            }
                                        }
                                    }
                                })
                            }
                        }
                    }
                }
            }

            Overline("Recovery", Modifier.semantics { heading() })
            Text(
                "Before a restore or sync changes your stories, Enve keeps the previous library. Restoring it merges with your current stories and never removes anything.",
                style = HearthText.Caption,
                color = palette.textSecondary,
            )
            QuietButton(text = "Review recovery copy", onClick = {
                run(reload = false) {
                    val data = manager.recoveryCopy() ?: return@run "There is no recovery copy yet."
                    dialog = StoryManagementDialog.Recover(data, StoryTransfer.preview(data))
                    null
                }
            })
        }
    }

    when (val pending = dialog) {
        is StoryManagementDialog.Merge -> MergeDialog(pending.stories, onDismiss = { dialog = null }) { title ->
            dialog = null
            run(reload = true) {
                manager.create(listOf(StoryVolumes.merge(pending.stories, title))).also { selected = emptySet() }
            }
        }
        is StoryManagementDialog.Split -> SplitDialog(pending.story, onDismiss = { dialog = null }) { starts ->
            dialog = null
            run(reload = true) { manager.create(StoryVolumes.split(pending.story, starts)) }
        }
        is StoryManagementDialog.Edit -> EditDialog(pending.story, onDismiss = { dialog = null }) { title, author, cover ->
            dialog = null
            run(reload = true) { manager.create(listOf(StoryVolumes.edited(pending.story, title, author, cover))) }
        }
        is StoryManagementDialog.Cleanup -> CleanupDialog(pending.story, onDismiss = { dialog = null }) { cleanup ->
            dialog = null
            run(reload = true) { manager.create(listOf(cleanup.story)) }
        }
        is StoryManagementDialog.Reclaim -> AlertDialog(
            onDismissRequest = { dialog = null },
            title = { Text("Remove duplicate copy?") },
            text = {
                Text(
                    "${pending.item.story.title} will be removed from this device. ${pending.item.keeper?.title.orEmpty()} " +
                        "keeps the same text and every bookmark, highlight, note and reading position from this copy.",
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    dialog = null
                    run(reload = true) { manager.reclaim(pending.item.story.id) }
                }) { Text("Remove") }
            },
            dismissButton = { TextButton(onClick = { dialog = null }) { Text("Cancel") } },
        )
        is StoryManagementDialog.Refresh -> AlertDialog(
            onDismissRequest = { dialog = null },
            title = { Text("Add new text?") },
            text = {
                Text(
                    "${pending.plan.paragraphs} new paragraphs were added after your saved text. They will be added to " +
                        "${pending.plan.story.title} as a new chapter. Existing text, bookmarks, highlights, notes and reading positions stay as they are.",
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    dialog = null
                    run(reload = true) { manager.appendArticle(pending.plan).also { folder.enqueue() } }
                }) { Text("Add") }
            },
            dismissButton = { TextButton(onClick = { dialog = null }) { Text("Cancel") } },
        )
        is StoryManagementDialog.Recover -> AlertDialog(
            onDismissRequest = { dialog = null },
            title = { Text("Restore recovery copy?") },
            text = { Text("${pending.summary}\n\nThese stories will be merged with this profile's library. Nothing will be removed.") },
            confirmButton = {
                TextButton(onClick = {
                    dialog = null
                    run(reload = true) { manager.recover(pending.data) }
                }) { Text("Restore") }
            },
            dismissButton = { TextButton(onClick = { dialog = null }) { Text("Cancel") } },
        )
        null -> Unit
    }
}

@Composable
private fun MergeDialog(stories: List<PortableStory>, onDismiss: () -> Unit, onConfirm: (String) -> Unit) {
    var title by remember { mutableStateOf(stories.first().title) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Combine stories") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.M)) {
                Text("Chapters are added in this order: " + stories.joinToString(", ") { it.title } + ".", style = HearthText.Caption)
                ImportTextField(label = "New title", value = title, onValueChange = { title = it })
            }
        },
        confirmButton = { TextButton(onClick = { onConfirm(title) }, enabled = title.isNotBlank()) { Text("Create") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
private fun SplitDialog(story: PortableStory, onDismiss: () -> Unit, onConfirm: (Set<Int>) -> Unit) {
    val palette = Hearth.palette
    var starts by remember { mutableStateOf(emptySet<Int>()) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Split into volumes") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.S)) {
                Text("Mark each chapter that starts a new volume.", style = HearthText.Caption)
                LazyColumn(Modifier.heightIn(max = 360.dp)) {
                    itemsIndexed(story.chapters, key = { _, chapter -> chapter.id }) { index, chapter ->
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .toggleable(
                                    value = index == 0 || index in starts,
                                    enabled = index != 0,
                                    role = Role.Checkbox,
                                    onValueChange = { starts = if (it) starts + index else starts - index },
                                ),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Checkbox(
                                checked = index == 0 || index in starts,
                                enabled = index != 0,
                                onCheckedChange = null,
                                colors = CheckboxDefaults.colors(
                                    checkedColor = palette.ember,
                                    uncheckedColor = palette.textSecondary,
                                    checkmarkColor = palette.bg,
                                ),
                            )
                            Text(chapter.title, style = HearthText.Body, color = palette.text)
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(starts) }, enabled = starts.isNotEmpty()) { Text("Create ${starts.size + 1} volumes") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
private fun EditDialog(story: PortableStory, onDismiss: () -> Unit, onConfirm: (String, String, String?) -> Unit) {
    val resolver = LocalContext.current.contentResolver
    val scope = rememberCoroutineScope()
    var title by remember { mutableStateOf("${story.title} (edited)") }
    var author by remember { mutableStateOf(story.author) }
    var cover by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri ?: return@rememberLauncherForActivityResult
        scope.launch {
            try {
                val bytes = withContext(Dispatchers.IO) {
                    checkNotNull(resolver.openInputStream(uri)) { "Couldn't open that image." }.use { it.readLimited(WebStoryPackage.MAX_COVER_BYTES) }
                }
                cover = StoryVolumes.encodeCover(bytes)
                error = null
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = e.message ?: "Couldn't use that image."
            }
        }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Edit details in a copy") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.M)) {
                Text("A new book is created with these details. Its reading data is copied from the original.", style = HearthText.Caption)
                ImportTextField(label = "Title", value = title, onValueChange = { title = it })
                ImportTextField(label = "Author", value = author, onValueChange = { author = it })
                QuietButton(text = if (cover == null) "Replace cover" else "Cover selected", onClick = { picker.launch(arrayOf("image/*")) })
                error?.let { ImportErrorText(it) }
            }
        },
        confirmButton = { TextButton(onClick = { onConfirm(title, author, cover) }, enabled = title.isNotBlank()) { Text("Create copy") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
private fun CleanupDialog(story: PortableStory, onDismiss: () -> Unit, onConfirm: (StoryCleanup) -> Unit) {
    val palette = Hearth.palette
    var options by remember { mutableStateOf(StoryCleanupOptions()) }
    var result by remember { mutableStateOf<StoryCleanup?>(null) }
    LaunchedEffect(options) {
        result = null
        result = withContext(Dispatchers.Default) { StoryVolumes.cleanup(story, options) }
    }
    @Composable
    fun Option(label: String, checked: Boolean, change: (Boolean) -> StoryCleanupOptions) {
        Row(
            Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .toggleable(value = checked, role = Role.Checkbox, onValueChange = { options = change(it) }),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Checkbox(
                checked = checked,
                onCheckedChange = null,
                colors = CheckboxDefaults.colors(checkedColor = palette.ember, uncheckedColor = palette.textSecondary, checkmarkColor = palette.bg),
            )
            Text(label, style = HearthText.Body, color = palette.text)
        }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Clean up text in a copy") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.S)) {
                Option("Repeated headers and footers", options.recurring) { options.copy(recurring = it) }
                Option("Previous and next links", options.navigation) { options.copy(navigation = it) }
                Option("Author's notes at chapter edges", options.authorNotes) { options.copy(authorNotes = it) }
                val current = result
                Text(
                    when {
                        current == null -> "Checking…"
                        current.removed == 0 -> "Nothing to remove with these options."
                        else -> "Removes ${current.removed} paragraphs." +
                            if (current.protectedChapters > 0) " ${current.protectedChapters} chapters with saved marks that couldn't be matched are left unchanged." else ""
                    },
                    style = HearthText.Caption,
                )
            }
        },
        confirmButton = {
            val current = result
            TextButton(onClick = { current?.let(onConfirm) }, enabled = current != null && current.removed > 0) { Text("Create copy") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

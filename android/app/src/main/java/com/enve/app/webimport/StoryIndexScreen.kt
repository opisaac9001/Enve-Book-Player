package com.enve.app.webimport

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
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
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.enve.hearth.design.Hearth
import com.enve.hearth.design.HearthChip
import com.enve.hearth.design.HearthText
import com.enve.hearth.design.QuietButton
import java.io.File
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun StoryIndexScreen(transfer: StoryTransfer, onBack: () -> Unit) {
    val scope = rememberCoroutineScope()
    var books by remember { mutableStateOf<List<PortableStory>>(emptyList()) }
    var selected by remember { mutableStateOf<PortableStory?>(null) }
    var notice by remember { mutableStateOf<String?>(null) }
    var loading by remember { mutableStateOf(true) }
    var query by remember { mutableStateOf("") }
    var reveal by remember(selected) { mutableStateOf(false) }
    var terms by remember(selected, reveal) { mutableStateOf<List<StoryIndexTerm>>(emptyList()) }
    var kind by remember { mutableStateOf(StoryIndexTerm.Kind.NAME) }
    var showingLinks by remember(selected) { mutableStateOf(false) }
    var links by remember(selected, reveal) { mutableStateOf<List<Pair<String, StoryLink>>>(emptyList()) }
    val uriHandler = androidx.compose.ui.platform.LocalUriHandler.current
    var expanded by remember(selected, reveal) { mutableStateOf<String?>(null) }
    var speaking by remember { mutableStateOf<String?>(null) }
    var replacement by remember { mutableStateOf("") }

    LaunchedEffect(transfer) {
        try {
            books = withContext(Dispatchers.IO) { StoryArchiveCodec.decode(transfer.export()).books }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            notice = e.message
        } finally {
            loading = false
        }
    }
    val story = selected
    LaunchedEffect(story, reveal, showingLinks) {
        if (story == null) return@LaunchedEffect
        loading = true
        val full = reveal
        if (showingLinks) links = withContext(Dispatchers.Default) { StoryLinks.index(story, full) }
        else terms = withContext(Dispatchers.Default) { StoryIndex.terms(story, full) }
        loading = false
    }
    val matches = remember(terms, kind, query) { terms.filter { it.kind == kind && it.word.contains(query, true) } }
    val matchingLinks = remember(links, query) {
        links.filter { (chapter, entry) ->
            chapter.contains(query, true) || entry.label.contains(query, true) || entry.url.host.contains(query, true)
        }
    }
    val back: () -> Unit = {
        if (story == null) onBack() else {
            selected = null
            query = ""
            loading = false
            notice = null
        }
    }
    BackHandler(onBack = back)
    StoryReferencePage("Story index", back) {
        item {
            ImportTextField(null, query, { query = it }, placeholder = if (story == null) "Find a story" else if (showingLinks) "Find links by chapter, title or site" else "Find a name, place or term")
            notice?.let {
                Text(it, style = HearthText.Caption, color = Hearth.palette.textSecondary, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
            }
        }
        if (story == null) {
            if (books.isEmpty() && !loading && notice == null) item { Text("Import a story to build its index.", style = HearthText.Body, color = Hearth.palette.text) }
            items(books.filter { it.title.contains(query, true) }, key = { it.id }) { book ->
                QuietButton(text = book.title, onClick = { query = ""; selected = book }, modifier = Modifier.fillMaxWidth())
            }
        } else {
            item {
                Column(verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.S)) {
                    Text(story.title, style = HearthText.Body.copy(fontWeight = FontWeight.SemiBold), color = Hearth.palette.text,
                        modifier = Modifier.semantics { heading() })
                    Text("Only passages before your saved place are included by default. Names and places are inferred from context.",
                        style = HearthText.Caption, color = Hearth.palette.textSecondary)
                    QuietButton(text = if (reveal) "Hide unread text" else "Include unread text", onClick = { reveal = !reveal })
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(Hearth.Spacing.S),
                        verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.S),
                    ) {
                        StoryIndexTerm.Kind.entries.forEach { option ->
                            HearthChip(label = option.label, selected = !showingLinks && option == kind, onClick = { kind = option; showingLinks = false })
                        }
                        HearthChip(label = "Links & media", selected = showingLinks, onClick = { showingLinks = true })
                    }
                    if (!loading && showingLinks && matchingLinks.isEmpty()) Text("No links here. Read further or include unread text.",
                        style = HearthText.Body, color = Hearth.palette.textSecondary)
                    if (!loading && !showingLinks && matches.isEmpty()) Text("No recurring matches here. Read further or include unread text.",
                        style = HearthText.Body, color = Hearth.palette.textSecondary)
                }
            }
            if (showingLinks) items(matchingLinks) { (chapter, entry) ->
                Column(
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                        .clickable(role = Role.Button, onClickLabel = "Open link in browser") {
                            try {
                                uriHandler.openUri(entry.url.toString())
                            } catch (_: IllegalArgumentException) {
                                notice = "No app could open that link."
                            }
                        }.padding(vertical = Hearth.Spacing.S),
                ) {
                    Text(chapter, style = HearthText.Caption, color = Hearth.palette.textSecondary)
                    Text(entry.label, style = HearthText.Body, color = Hearth.palette.text)
                    Text("${entry.kind.replaceFirstChar { it.uppercase() }} · ${entry.url.host}",
                        style = HearthText.Caption, color = Hearth.palette.textSecondary)
                }
            } else items(matches, key = { it.word }) { term ->
                val open = term.word == expanded
                Column(verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.S)) {
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = 48.dp)
                            .semantics { stateDescription = if (open) "Expanded" else "Collapsed" }
                            .clickable(role = Role.Button, onClickLabel = if (open) "Hide passages" else "Show passages") {
                                expanded = term.word.takeUnless { it == expanded }
                            }
                            .padding(vertical = Hearth.Spacing.M),
                        horizontalArrangement = Arrangement.spacedBy(Hearth.Spacing.M),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(term.word, style = HearthText.Body, color = Hearth.palette.text, modifier = Modifier.weight(1f))
                        Text(term.count.toString(), style = HearthText.Body, color = Hearth.palette.textSecondary,
                            modifier = Modifier.semantics { contentDescription = "${term.count} mentions" })
                    }
                    if (open) {
                        term.references.forEachIndexed { i, ref ->
                            Text((if (i == 0) "First appearance · " else "") + ref.chapter, style = HearthText.Caption, color = Hearth.palette.textSecondary)
                            Text(ref.excerpt, style = HearthText.Body, color = Hearth.palette.text)
                        }
                        QuietButton(text = "Set pronunciation", onClick = { replacement = ""; speaking = term.word })
                    }
                }
            }
        }
        if (loading) item {
            Text("Building index…", style = HearthText.Caption, color = Hearth.palette.textSecondary,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
        }
    }
    speaking?.let { word ->
        if (story != null) AlertDialog(
            onDismissRequest = { speaking = null },
            title = { Text("How should Enve say “$word”?") },
            text = { ImportTextField("Spoken form", replacement, { replacement = it }) },
            confirmButton = {
                TextButton(enabled = replacement.isNotBlank(), onClick = {
                    speaking = null
                    val spoken = replacement.trim()
                    scope.launch {
                        notice = try {
                            withContext(Dispatchers.IO) {
                                val component = transfer.component
                                val ids = StoryIdentityStore(File(component.storageLocations().filesDirectory, "story-transfer/books.json"))
                                val id = checkNotNull(ids.all().firstOrNull { it.portableId == story.id }?.bookId) { "Reopen the story and try again." }
                                val reader = StoryReaderTransfer(component)
                                val ruleId = reader.rules(id).firstOrNull { it.from == word }?.id ?: UUID.randomUUID().toString()
                                reader.saveRules(listOf(StoryRule(ruleId, word, spoken, true, true)), id)
                            }
                            "Saved the pronunciation for “$word”."
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            e.message
                        }
                    }
                }) { Text("Save for this story") }
            },
            dismissButton = { TextButton(onClick = { speaking = null }) { Text("Cancel") } },
        )
    }
}

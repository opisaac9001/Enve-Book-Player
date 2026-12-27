package com.enve.app.ui.screens.reader

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.enve.app.data.librarian.StoryEncyclopedia
import com.enve.app.data.librarian.StoryEntry
import com.enve.hearth.design.Hearth
import com.enve.hearth.design.HearthText
import com.enve.hearth.design.Overline
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun StoryEncyclopediaSheet(sections: List<Pair<String, String>>, initialQuery: String?, onDismiss: () -> Unit) {
    val entries = key(sections) {
        produceState<List<StoryEntry>?>(null) {
            value = withContext(Dispatchers.Default) { StoryEncyclopedia.build(sections) }
        }.value
    }
    val palette = Hearth.palette
    var query by remember(sections) { mutableStateOf(initialQuery.orEmpty()) }
    var category by remember(sections) { mutableStateOf("All") }
    var selected by remember(sections) { mutableStateOf<StoryEntry?>(null) }
    val profile = selected
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = palette.bgElevated,
        contentColor = palette.text,
    ) {
        Column(Modifier.fillMaxWidth().fillMaxHeight(0.9f).padding(horizontal = 22.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Overline("Story Guide", color = palette.ember, modifier = Modifier.padding(top = 14.dp))
                TextButton(onClick = { if (profile != null) selected = null else onDismiss() }) {
                    Text(if (profile == null) "Done" else "All entries", color = palette.ember)
                }
            }
            when {
                entries == null -> Text("Finding names in earlier passages…", style = HearthText.Body)
                profile != null -> key(profile.name) {
                    StoryProfile(profile) { name -> selected = entries.firstOrNull { it.name == name } }
                }
                else -> {
                    val matches = remember(query, category, entries) {
                        val term = query.trim()
                        entries.filter { entry ->
                            (category == "All" || category == entry.kind || category == "Recent" && entry.recent) &&
                                (entry.name.contains(term, true) || entry.aliases.any { it.contains(term, true) })
                        }
                    }
                    OutlinedTextField(value = query, onValueChange = { query = it }, singleLine = true,
                        label = { Text("Search names and aliases") }, modifier = Modifier.fillMaxWidth())
                    Row(Modifier.horizontalScroll(rememberScrollState())) {
                        listOf("All", "Recent", "People", "Places", "Groups", "Terms").forEach { kind ->
                            TextButton(onClick = { category = kind }) {
                                Text(kind, color = if (category == kind) palette.ember else palette.textSecondary)
                            }
                        }
                    }
                    if (matches.isEmpty()) Text("No matching entries in earlier passages.", style = HearthText.Body)
                    LazyColumn {
                        items(matches, key = { it.name }) { entry ->
                            Column(Modifier.fillMaxWidth().clickable(role = Role.Button) { selected = entry }.padding(vertical = 12.dp)) {
                                Text(entry.name, style = HearthText.BookTitle)
                                Text("${entry.kind} · ${entry.timeline.last().chapter}", style = HearthText.Caption, color = palette.ember)
                                Text(entry.portrait.text, style = HearthText.Body, color = palette.textSecondary,
                                    maxLines = 2, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun StoryProfile(entry: StoryEntry, open: (String) -> Unit) {
    val palette = Hearth.palette
    val linked = remember(entry) { entry.connections.flatMap { listOfNotNull(it.evidence, it.meeting, it.event) }.toSet() }
    val history = remember(entry) { entry.timeline.filterNot { it == entry.portrait || it in linked } }
    LazyColumn(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        item {
            Text(entry.name, style = HearthText.BookTitle)
            if (entry.aliases.isNotEmpty()) Text("Also known as " + entry.aliases.joinToString(), style = HearthText.Caption)
        }
        if (entry.portrait !in linked) item {
            Text(entry.portrait.text, style = HearthText.Body)
            Text(entry.portrait.chapter, style = HearthText.Caption, color = palette.textSecondary)
        }
        if (entry.connections.isNotEmpty()) {
            item { Overline("Connections in the text", color = palette.ember) }
            items(entry.connections) { link ->
                Column(Modifier.fillMaxWidth().clickable(role = Role.Button) { open(link.name) }.padding(vertical = 4.dp)) {
                    Text(link.name, style = HearthText.Body, color = palette.ember)
                    listOf("When they met" to link.meeting, link.relationship to link.evidence, link.action to link.event)
                        .forEach { (label, source) ->
                            if (source != null && label != null) {
                                Text(label, style = HearthText.Caption, color = palette.ember, modifier = Modifier.padding(top = 8.dp))
                                Text(source.text, style = HearthText.Body)
                                Text(source.chapter, style = HearthText.Caption, color = palette.textSecondary)
                            }
                        }
                }
            }
        }
        if (history.isNotEmpty()) item { Overline("Other chapters", color = palette.ember) }
        items(history.asReversed()) { scene ->
            Column {
                Text(scene.chapter, style = HearthText.Caption, color = palette.textSecondary)
                Text(scene.text, style = HearthText.Body)
            }
        }
    }
}

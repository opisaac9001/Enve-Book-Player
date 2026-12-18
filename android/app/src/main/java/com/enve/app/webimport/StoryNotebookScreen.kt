package com.enve.app.webimport

import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.core.content.edit
import com.enve.hearth.design.Hearth
import com.enve.hearth.design.HearthText
import com.enve.hearth.design.QuietButton
import com.enve.hearth.design.ScreenHeader
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun StoryReferencePage(title: String, onBack: () -> Unit, content: LazyListScope.() -> Unit) {
    Column(Modifier.fillMaxSize().background(Hearth.palette.bg).statusBarsPadding().navigationBarsPadding()) {
        ScreenHeader(title = title, overline = "Story library", trailing = { QuietButton(text = "Done", onClick = onBack) })
        LazyColumn(
            Modifier.fillMaxSize(), contentPadding = PaddingValues(Hearth.Spacing.XL),
            verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.M), content = content,
        )
    }
}

private data class NotebookEntry(val id: String, val title: String, val quote: String, val note: String, val tags: String) {
    fun markdown(): String = listOf(
        "## " + title, if (quote.isBlank()) "" else "> " + quote.replace("\n", "\n> "), note, tags,
    ).filter(String::isNotBlank).joinToString("\n\n")
}

@Composable
internal fun StoryNotebookScreen(transfer: StoryTransfer, onBack: () -> Unit) {
    BackHandler(onBack = onBack)
    val component = transfer.component
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val prefs = remember(component) {
        context.getSharedPreferences("story_notebook_" + component.storageLocations().profileId, Context.MODE_PRIVATE)
    }
    var entries by remember(component) { mutableStateOf<List<NotebookEntry>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<String?>(null) }
    var query by remember { mutableStateOf("") }
    var editing by remember { mutableStateOf<NotebookEntry?>(null) }
    var draft by remember { mutableStateOf("") }
    var pending by remember { mutableStateOf<List<NotebookEntry>>(emptyList()) }
    val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/markdown")) { uri ->
        val snapshot = pending
        pending = emptyList()
        if (uri != null && snapshot.isNotEmpty()) scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    checkNotNull(context.contentResolver.openOutputStream(uri, "wt")).bufferedWriter().use { writer ->
                        writer.write("# Notebook\n\n")
                        for (entry in snapshot) writer.write(entry.markdown() + "\n\n")
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = e.message ?: "Couldn’t export the notebook."
            }
        }
    }
    LaunchedEffect(component) {
        try {
            entries = withContext(Dispatchers.IO) {
                val titles = mutableMapOf<Pair<String, String?>, String>()
                val books = component.bookCacheDao()
                component.database().annotationDao().flowAll().first().filterNot { it.connectionUnresolved }.map { item ->
                    val title = titles.getOrPut(item.bookId to item.connectionId) {
                        books.getByIdAndConnection(item.bookId, item.connectionId)?.title ?: "Unknown book"
                    }
                    NotebookEntry(item.id, title, item.selectedText.ifBlank { item.textQuoteExact.orEmpty() },
                        item.note, prefs.getString(item.id, "").orEmpty())
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            error = e.message ?: "Couldn’t open the notebook."
        } finally {
            loading = false
        }
    }
    val results = remember(query, entries) {
        entries.filter { row -> listOf(row.title, row.quote, row.note, row.tags).any { it.contains(query, true) } }
    }
    StoryReferencePage("Notebook", onBack) {
        item {
            ImportTextField(null, query, { query = it }, placeholder = "Books, passages, notes or tags")
            if (results.isNotEmpty()) QuietButton(text = "Export Markdown", onClick = {
                pending = results
                export.launch("Notebook.md")
            })
            val status = error ?: when {
                loading -> "Loading…"
                results.isEmpty() -> "No matching bookmarks or notes."
                else -> null
            }
            status?.let {
                Text(it, style = HearthText.Body, color = if (error != null) Hearth.palette.statusError else Hearth.palette.textSecondary,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
            }
        }
        items(results, key = { it.id }) { row ->
            ImportCard {
                Text(row.title, style = HearthText.Caption.copy(fontWeight = FontWeight.SemiBold), color = Hearth.palette.textSecondary,
                    modifier = Modifier.semantics { heading() })
                if (row.quote.isNotBlank()) Text(row.quote, style = HearthText.Body, color = Hearth.palette.text)
                if (row.note.isNotBlank()) Text(row.note, style = HearthText.Body, color = Hearth.palette.textSecondary)
                QuietButton(text = if (row.tags.isBlank()) "Add tags" else "Tags: ${row.tags}", onClick = { draft = row.tags; editing = row })
            }
        }
    }
    editing?.let { entry ->
        AlertDialog(
            onDismissRequest = { editing = null },
            title = { Text("Tags on this device") },
            text = { ImportTextField("Tags", draft, { draft = it }) },
            confirmButton = {
                TextButton(onClick = {
                    val tags = draft.trim()
                    prefs.edit { putString(entry.id, tags.ifEmpty { null }) }
                    entries = entries.map { if (it.id == entry.id) it.copy(tags = tags) else it }
                    editing = null
                }) { Text("Save") }
            },
            dismissButton = { TextButton(onClick = { editing = null }) { Text("Cancel") } },
        )
    }
}

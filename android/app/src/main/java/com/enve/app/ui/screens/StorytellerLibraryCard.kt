package com.enve.app.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.enve.app.ui.components.SettingsCard
import com.enve.app.ui.components.SettingsSectionHeader
import com.enve.app.ui.theme.DS
import com.enve.app.ui.theme.EnveTheme
import com.enve.app.viewmodel.StorytellerHubState
import com.enve.app.viewmodel.StorytellerHubViewModel
import com.enve.storyteller.StorytellerBookEdit
import com.enve.storyteller.containsBook
import com.enve.storyteller.dto.StorytellerBookDto
import com.enve.storyteller.dto.StorytellerCollectionDto

private val StorytellerCollectionDto.visibilityLabel: String get() = when (isPublic) {
    true -> "Public"
    false -> "Private"
    null -> "Access unknown"
}

@Composable
internal fun StorytellerLibraryCard(state: StorytellerHubState, vm: StorytellerHubViewModel) {
    val colors = EnveTheme.colors
    val access = state.access
    val busy = state.libraryBusy || state.isLoading
    val canUpdate = access?.permissions?.bookUpdate == true
    var editing by remember(state.libraryRevision) { mutableStateOf(false) }
    var collection by remember(state.libraryRevision) { mutableStateOf<StorytellerCollectionDto?>(null) }
    var deleting by remember(state.libraryRevision) { mutableStateOf<StorytellerCollectionDto?>(null) }
    var selectedId by remember { mutableStateOf<String?>(null) }
    var chooseBook by remember { mutableStateOf(false) }
    var book by remember(state.libraryRevision) { mutableStateOf<StorytellerBookDto?>(null) }
    var expanded by remember { mutableStateOf(false) }
    val selected = state.collections.firstOrNull { it.uuid == selectedId }
    fun dismiss() {
        vm.clearLibraryError()
        editing = false
        collection = null
        deleting = null
        book = null
        chooseBook = false
        selectedId = null
    }
    SettingsCard(modifier = Modifier.padding(horizontal = DS.Spacing.LG)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            SettingsSectionHeader(
                title = "Collections",
                subtitle = if (canUpdate) "Manage books on this server" else "Visible to your account",
                modifier = Modifier.weight(1f),
            )
            if (access?.permissions?.collectionCreate == true) {
                TextButton(enabled = !busy, onClick = { editing = true }) { Text("New") }
            }
        }
        Column(Modifier.padding(horizontal = DS.Spacing.LG, vertical = DS.Spacing.SM)) {
            if (state.loaded && !busy) {
                val notice = when {
                    state.libraryError != null && access == null -> state.libraryError
                    state.collectionsError != null -> state.collectionsError
                    access == null -> "Couldn’t verify permissions. Refresh to enable changes."
                    !canUpdate -> "Your account can view collections. Editing requires book update permission."
                    state.collections.isEmpty() -> "No collections yet."
                    else -> null
                }
                notice?.let { Text(it, color = colors.secondaryText) }
            }
            val rows = if (expanded) state.collections else state.collections.take(5)
            for (item in rows) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(item.name, color = colors.primaryText, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Text(item.visibilityLabel, color = colors.secondaryText, fontSize = DS.FontSize.Caption)
                    }
                    TextButton(onClick = { selectedId = item.uuid }, enabled = !busy) { Text("Books") }
                    if (canUpdate && item.isPublic != null) {
                        IconButton(onClick = { collection = item; editing = true }, enabled = !busy) {
                            Icon(Icons.Default.Edit, "Edit ${item.name}", tint = colors.primaryText)
                        }
                        IconButton(onClick = { deleting = item }, enabled = !busy) {
                            Icon(Icons.Default.Delete, "Delete ${item.name}", tint = colors.primaryText)
                        }
                    }
                }
            }
            if (state.collections.size > 5) {
                TextButton(onClick = { expanded = !expanded }) {
                    Text(if (expanded) "Show fewer" else "All ${state.collections.size} collections")
                }
            }
            if (access?.editBooks == true) {
                TextButton(onClick = { chooseBook = true }, enabled = !busy && state.books.isNotEmpty()) {
                    Text("Edit book details")
                }
            }
        }
    }
    val removing = deleting
    val current = book
    when {
        editing -> {
            var name by remember { mutableStateOf(collection?.name.orEmpty()) }
            var description by remember { mutableStateOf(collection?.description.orEmpty()) }
            var isPublic by remember { mutableStateOf(collection?.isPublic == true) }
            LibraryEditDialog(
                title = if (collection == null) "New collection" else "Edit collection",
                state = state,
                canSave = name.isNotBlank() && if (collection == null) access?.permissions?.collectionCreate == true else canUpdate,
                onDismiss = ::dismiss,
                onSave = { vm.saveCollection(collection, name, description, isPublic) },
            ) {
                DetailField("Name", name) { name = it }
                DetailField("Description", description, multiline = true) { description = it }
                if (collection == null) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Public collection", Modifier.weight(1f))
                        Switch(isPublic, { isPublic = it }, Modifier.semantics { contentDescription = "Public collection" })
                    }
                    Text(if (isPublic) "Everyone on this server can see this collection." else "Only you can see this collection.")
                } else {
                    Text("${collection?.visibilityLabel} · Existing access will stay the same.")
                }
            }
        }
        removing != null -> LibraryEditDialog(
            "Delete collection?", state, canUpdate, ::dismiss, { vm.deleteCollection(removing) }, "Delete",
        ) {
            Text("Delete “${removing.name}” for everyone? The books will stay on the server.")
        }
        current != null -> {
            val original = remember(current) { StorytellerBookEdit(current) }
            var edit by remember(current) { mutableStateOf(original) }
            LibraryEditDialog(
                "Edit book details", state, access?.editBooks == true && edit != original && edit.title.isNotBlank(),
                ::dismiss, { vm.saveBook(current, edit) },
            ) {
                DetailField("Title", edit.title) { edit = edit.copy(title = it) }
                DetailField("Subtitle", edit.subtitle) { edit = edit.copy(subtitle = it) }
                DetailField("Description", edit.description, multiline = true) { edit = edit.copy(description = it) }
                DetailField("Language code", edit.language) { edit = edit.copy(language = it) }
                DetailField("Publication date", edit.publicationDate) { edit = edit.copy(publicationDate = it) }
                DetailField("Audio release date", edit.releaseDate) { edit = edit.copy(releaseDate = it) }
                Text("Enter a year, YYYY-MM-DD or an ISO timestamp.")
                DetailField("Page count", edit.pageCount) { edit = edit.copy(pageCount = it) }
            }
        }
        chooseBook || selected != null -> LibraryBookPicker(state, selected, ::dismiss) { target, add ->
            if (selected != null) vm.setMember(selected, target.uuid, add)
            else {
                chooseBook = false
                book = target
            }
        }
    }
}

@Composable
private fun LibraryBookPicker(
    state: StorytellerHubState,
    collection: StorytellerCollectionDto?,
    onDismiss: () -> Unit,
    onChoose: (StorytellerBookDto, Boolean) -> Unit,
) {
    val canEdit = state.access?.permissions?.bookUpdate == true && collection?.isPublic != null
    var adding by remember { mutableStateOf(false) }
    var search by remember { mutableStateOf("") }
    val books = remember(state.books, search, collection, adding) {
        state.books.filter { book ->
            (collection == null || collection.containsBook(book) != adding) &&
                (search.isBlank() || storytellerBookSearchText(book).contains(search.trim(), ignoreCase = true))
        }
    }
    AlertDialog(
        containerColor = EnveTheme.colors.cardBackground,
        onDismissRequest = { if (!state.libraryBusy) onDismiss() },
        title = { Text(collection?.name ?: "Choose a book", maxLines = 2, overflow = TextOverflow.Ellipsis) },
        text = {
            Column(Modifier.fillMaxWidth().heightIn(max = 440.dp)) {
                if (collection != null) {
                    Text("${collection.visibilityLabel} · ${collection.description.orEmpty()}".trimEnd(' ', '·'), maxLines = 2, overflow = TextOverflow.Ellipsis)
                    if (canEdit) TextButton(onClick = { adding = !adding }) { Text(if (adding) "View members" else "Add books") }
                }
                DetailField("Search title or author", search) { search = it }
                if (state.libraryBusy || state.isLoading) LinearProgressIndicator(Modifier.fillMaxWidth())
                state.libraryError?.let { Text(it) }
                if (books.isEmpty()) Text(state.processingError ?: if (adding) "No more books to add." else "No matching books.")
                LazyColumn {
                    items(books, key = { it.uuid }) { item ->
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(storytellerBookLabel(item), maxLines = 2, overflow = TextOverflow.Ellipsis)
                                item.authors?.firstOrNull()?.let { Text(it.name, fontSize = DS.FontSize.Caption) }
                            }
                            if (canEdit || collection == null) {
                                TextButton(
                                    onClick = { onChoose(item, adding) },
                                    enabled = !state.libraryBusy && !state.isLoading,
                                ) { Text(if (collection == null) "Edit" else if (adding) "Add" else "Remove") }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss, enabled = !state.libraryBusy) { Text("Done") } },
    )
}

@Composable
private fun LibraryEditDialog(
    title: String,
    state: StorytellerHubState,
    canSave: Boolean,
    onDismiss: () -> Unit,
    onSave: () -> Unit,
    action: String = "Save",
    fields: @Composable () -> Unit,
) {
    AlertDialog(
        containerColor = EnveTheme.colors.cardBackground,
        onDismissRequest = { if (!state.libraryBusy) onDismiss() },
        title = { Text(title) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(DS.Spacing.SM)) {
                fields()
                if (state.libraryBusy) LinearProgressIndicator(Modifier.fillMaxWidth())
                state.libraryError?.let { Text(it) }
            }
        },
        confirmButton = { TextButton(onClick = onSave, enabled = canSave && !state.libraryBusy && !state.isLoading) { Text(action) } },
        dismissButton = { TextButton(onClick = onDismiss, enabled = !state.libraryBusy) { Text("Cancel") } },
    )
}

@Composable
private fun DetailField(label: String, value: String, multiline: Boolean = false, onChange: (String) -> Unit) {
    OutlinedTextField(
        value, onChange, modifier = Modifier.fillMaxWidth(), label = { Text(label) },
        singleLine = !multiline, maxLines = if (multiline) 6 else 1,
    )
}

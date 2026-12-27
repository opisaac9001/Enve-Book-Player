package com.enve.hearth.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.enve.core.data.model.Library
import com.enve.core.data.model.ProviderConnection
import com.enve.core.data.util.runSuspendCatching
import com.enve.engine.sources.SourcesFacade
import kotlinx.coroutines.launch

@Composable
fun SourceLibrarySelectionDialog(
    connection: ProviderConnection,
    sources: SourcesFacade,
    onClose: (() -> Unit)? = null,
) {
    var attempt by remember(connection.id) { mutableStateOf(0) }
    var libraries by remember(connection.id) { mutableStateOf<List<Library>?>(null) }
    var selected by remember(connection.id) { mutableStateOf<Set<String>>(emptySet()) }
    var loadFailed by remember(connection.id) { mutableStateOf(false) }
    var saving by remember(connection.id) { mutableStateOf(false) }
    var saveFailed by remember(connection.id) { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    LaunchedEffect(connection.id, attempt) {
        loadFailed = false
        sources.librariesForSelection(connection.id).onSuccess { rows ->
            libraries = rows
            selected = rows.filter { connection.includesLibrary(it.id) }.mapTo(mutableSetOf()) { it.id }
        }.onFailure { loadFailed = true }
    }

    fun finish(ids: Set<String>?) {
        saving = true
        saveFailed = false
        scope.launch {
            runSuspendCatching { sources.finishLibrarySelection(connection.id, ids) }.onSuccess { onClose?.invoke() }.onFailure {
                saving = false
                saveFailed = true
            }
        }
    }

    AlertDialog(
        onDismissRequest = { if (!saving) onClose?.invoke() },
        title = { Text("Choose libraries") },
        text = {
            Column {
                Text("Choose what Enve imports from ${connection.source.displayName}.")
                val rows = libraries
                when {
                    loadFailed -> {
                        Text("Couldn’t load libraries. Retry or continue with all libraries.")
                        TextButton(onClick = { attempt++ }) { Text("Retry") }
                    }
                    rows == null -> CircularProgressIndicator()
                    rows.isEmpty() -> Text("This source has no libraries to choose from.")
                    else -> Column(Modifier.heightIn(max = 280.dp).verticalScroll(rememberScrollState())) {
                        for (library in rows) {
                            val checked = library.id in selected
                            Row(
                                Modifier.fillMaxWidth().toggleable(checked, enabled = !saving, role = Role.Checkbox) {
                                    selected = if (it) selected + library.id else selected - library.id
                                }.padding(vertical = 8.dp).testTag("onboard-library-${library.id}"),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Checkbox(checked = checked, onCheckedChange = null)
                                Column(Modifier.padding(start = 10.dp)) {
                                    Text(library.name)
                                    if (library.bookCount > 0) Text("${library.bookCount} books")
                                }
                            }
                        }
                    }
                }
                if (saveFailed) Text("Couldn’t save these choices. Try again.")
            }
        },
        confirmButton = {
            TextButton(
                onClick = { finish(selected.takeUnless { it.size == libraries?.size }) },
                enabled = !saving && selected.isNotEmpty(),
                modifier = Modifier.testTag("onboard-confirm-libraries"),
            ) { Text("Continue") }
        },
        dismissButton = {
            TextButton(onClick = { finish(null) }, enabled = !saving) { Text("Use all libraries") }
        },
    )
}

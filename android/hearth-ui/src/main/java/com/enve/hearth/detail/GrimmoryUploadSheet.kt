package com.enve.hearth.detail

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import com.enve.core.data.model.Book
import com.enve.engine.library.GrimmoryUploadException
import com.enve.engine.library.GrimmoryUploadFacade
import com.enve.engine.library.GrimmoryUploadLibrary
import com.enve.engine.library.GrimmoryUploadServer
import com.enve.hearth.design.Hearth
import com.enve.hearth.design.HearthText
import kotlinx.coroutines.CancellationException

internal data class GrimmoryTransfer(
    val bookKey: String,
    val percent: Int? = null,
    val accepted: Boolean = false,
    val error: String? = null,
) {
    val active: Boolean get() = !accepted && error == null
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun GrimmoryUploadSheet(
    book: Book,
    servers: List<GrimmoryUploadServer>,
    facade: GrimmoryUploadFacade,
    transfer: GrimmoryTransfer?,
    onUpload: (String, String, String) -> Unit,
    onDismiss: () -> Unit,
) {
    val palette = Hearth.palette
    val uploading by rememberUpdatedState(transfer?.active == true)
    var serverId by rememberSaveable { mutableStateOf<String?>(null) }
    var libraryId by rememberSaveable { mutableStateOf<String?>(null) }
    var pathId by rememberSaveable { mutableStateOf<String?>(null) }
    val sheet = rememberModalBottomSheetState(
        skipPartiallyExpanded = true,
        confirmValueChange = { value -> value != SheetValue.Hidden || !uploading },
    )
    ModalBottomSheet(
        onDismissRequest = { if (!uploading) onDismiss() },
        sheetState = sheet,
        containerColor = palette.bgElevated,
        contentColor = palette.text,
    ) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).navigationBarsPadding()
                .padding(horizontal = Hearth.Spacing.XL).padding(bottom = Hearth.Spacing.XXL),
            verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.M),
        ) {
            Text(if (transfer?.accepted == true) "Uploaded to Grimmory" else "Upload to Grimmory", style = HearthText.BookTitle)
            Text(book.title, style = HearthText.Body, color = palette.textSecondary)
            when {
                transfer?.accepted == true -> {
                    Text("Grimmory received the EPUB. It will appear in the library after indexing.", style = HearthText.Body)
                    TextButton(onClick = onDismiss) { Text("Done") }
                }
                transfer?.active == true -> {
                    val percent = transfer.percent
                    val status = when (percent) {
                        null -> "Uploading…"
                        100 -> "Waiting for Grimmory to confirm…"
                        else -> "Uploading ${percent}%"
                    }
                    Text(status, style = HearthText.Label)
                    if (percent != null) {
                        LinearProgressIndicator(
                            progress = { percent / 100f },
                            modifier = Modifier.fillMaxWidth(),
                            color = palette.ember,
                            trackColor = palette.hairline,
                        )
                    }
                }
                else -> {
                    transfer?.error?.let { Text(it, color = palette.statusError) }
                    val server = servers.find { it.id == serverId } ?: servers.singleOrNull()
                    if (servers.isEmpty()) {
                        Text("This EPUB is no longer available to upload.", style = HearthText.Body)
                    } else {
                        DestinationPicker("Server", servers, server, { it.name }) {
                            serverId = it.id
                            libraryId = null
                            pathId = null
                        }
                    }
                    if (server != null) key(server.id) {
                        LibraryDestination(
                            facade = facade,
                            serverId = server.id,
                            libraryId = libraryId,
                            pathId = pathId,
                            onLibrary = { libraryId = it; pathId = null },
                            onPath = { pathId = it },
                            onUpload = { library, path -> onUpload(server.id, library, path) },
                        )
                    }
                    TextButton(onClick = onDismiss) { Text("Cancel") }
                }
            }
        }
    }
}

@Composable
private fun LibraryDestination(
    facade: GrimmoryUploadFacade,
    serverId: String,
    libraryId: String?,
    pathId: String?,
    onLibrary: (String) -> Unit,
    onPath: (String) -> Unit,
    onUpload: (String, String) -> Unit,
) {
    val palette = Hearth.palette
    var libraries by remember { mutableStateOf<List<GrimmoryUploadLibrary>?>(null) }
    var loadError by remember { mutableStateOf<String?>(null) }
    var attempt by remember { mutableIntStateOf(0) }
    LaunchedEffect(attempt) {
        loadError = null
        try {
            libraries = facade.libraries(serverId)
        } catch (error: CancellationException) {
            throw error
        } catch (error: GrimmoryUploadException) {
            loadError = error.message ?: "Couldn’t load libraries."
        } catch (_: Exception) {
            loadError = "Couldn’t load libraries. Check your Grimmory connection."
        }
    }
    loadError?.let { message ->
        Text(message, color = palette.statusError)
        TextButton(onClick = { attempt++ }) { Text("Retry") }
        return
    }
    val options = libraries
    if (options.isNullOrEmpty()) {
        Text(if (options == null) "Loading libraries…" else "This server has no available EPUB library.", style = HearthText.Body)
        return
    }
    val library = options.find { it.id == libraryId } ?: options.singleOrNull()
    DestinationPicker("Library", options, library, { it.name }) { onLibrary(it.id) }
    if (library == null) return
    val path = library.paths.find { it.id == pathId } ?: library.paths.singleOrNull()
    if (library.paths.isEmpty()) {
        Text("This library has no available folder.", color = palette.statusWarn)
        return
    }
    if (library.paths.size > 1) {
        DestinationPicker("Folder", library.paths, path, { it.name }) { onPath(it.id) }
    }
    Button(
        onClick = { path?.let { onUpload(library.id, it.id) } },
        enabled = path != null,
        colors = ButtonDefaults.buttonColors(containerColor = palette.ember, contentColor = palette.readableOnEmber),
    ) { Text("Upload EPUB") }
}

@Composable
private fun <T> DestinationPicker(
    label: String,
    options: List<T>,
    selected: T?,
    name: (T) -> String,
    onSelect: (T) -> Unit,
) {
    val palette = Hearth.palette
    Column {
        Text(label, style = HearthText.Caption, color = palette.textSecondary)
        if (options.size == 1) {
            Text(name(options.single()), style = HearthText.Label)
        } else {
            var expanded by remember { mutableStateOf(false) }
            Box {
                OutlinedButton(onClick = { expanded = true }) { Text(selected?.let(name) ?: "Choose ${label.lowercase()}", color = palette.text) }
                DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                    for (option in options) {
                        DropdownMenuItem(
                            text = { Text(name(option)) },
                            onClick = { expanded = false; onSelect(option) },
                        )
                    }
                }
            }
        }
    }
}

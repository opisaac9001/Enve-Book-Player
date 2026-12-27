package com.enve.hearth.detail

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import com.enve.core.data.model.Book
import com.enve.engine.library.BookCopyFailure
import com.enve.engine.library.CopyDestination
import com.enve.engine.library.StorytellerBookCopy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun StorytellerCopyDialog(
    book: Book,
    destinations: List<CopyDestination>,
    service: StorytellerBookCopy,
    onDismiss: () -> Unit,
) {
    var selected by remember(book.uniqueKey) { mutableStateOf(destinations.firstOrNull()) }
    var includePlaces by remember { mutableStateOf(true) }
    var busy by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<String?>(null) }
    var failure by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text("Copy to another source") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(book.title)
                when {
                    busy -> {
                        Text("Copying…")
                        LinearProgressIndicator()
                    }
                    result != null -> Text(result.orEmpty())
                    else -> {
                        if (destinations.isEmpty()) Text("No compatible destination is available.")
                        destinations.forEach { destination ->
                            TextButton(onClick = { selected = destination; failure = null }) {
                                Text(if (selected == destination) "✓ ${destination.title}" else destination.title)
                            }
                        }
                        TextButton(onClick = { includePlaces = !includePlaces }) {
                            Checkbox(checked = includePlaces, onCheckedChange = null)
                            Text("Include reading data")
                        }
                        Text("Copies the downloaded format and leaves the original in place. Progress uses your sync settings. Recent places, bookmarks, highlights and notes stay in Enve.")
                        failure?.let { Text(it) }
                    }
                }
            }
        },
        confirmButton = {
            if (result != null) {
                TextButton(onClick = onDismiss) { Text("Done") }
            } else {
                TextButton(
                    enabled = !busy && selected in destinations,
                    onClick = {
                        val target = selected ?: return@TextButton
                        busy = true
                        failure = null
                        scope.launch {
                            try {
                                result = service.copy(book, target, includePlaces)
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (e: BookCopyFailure) {
                                failure = e.message
                            } catch (_: Exception) {
                                failure = "Couldn’t finish the copy. Check access and the destination before retrying."
                            } finally {
                                busy = false
                            }
                        }
                    },
                ) { Text("Copy book") }
            }
        },
        dismissButton = {
            if (result == null && !busy) TextButton(onClick = onDismiss) { Text("Cancel") }
        },
    )
}

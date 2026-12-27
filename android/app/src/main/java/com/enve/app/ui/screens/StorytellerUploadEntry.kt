package com.enve.app.ui.screens

import android.content.ContentResolver
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.UploadFile
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.enve.app.ui.components.SettingsCard
import com.enve.app.ui.components.SettingsNavigationRow
import com.enve.app.ui.theme.DS
import com.enve.app.ui.theme.EnveTheme
import com.enve.app.ui.theme.rememberAdaptiveMetrics
import com.enve.app.ui.theme.scaled
import com.enve.core.data.model.ProviderConnection
import com.enve.storyteller.StorytellerAccess
import com.enve.storyteller.StorytellerUploadAsset
import com.enve.storyteller.StorytellerUploadError
import com.enve.storyteller.StorytellerUploadFormat
import com.enve.storyteller.StorytellerUploader
import com.enve.storyteller.dto.StorytellerBookDto
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

private const val OFFLINE_NOTICE = "Existing offline copies stay unchanged. After indexing, refresh the library and download the new version on each device."

@Composable
internal fun StorytellerUploadEntry(
    connection: ProviderConnection,
    books: List<StorytellerBookDto>,
    access: StorytellerAccess,
    uploader: StorytellerUploader,
    onUploaded: () -> Unit,
) {
    key(connection.id, connection.serverUrl) {
        val colors = EnveTheme.colors
        val metrics = rememberAdaptiveMetrics()
        var open by remember { mutableStateOf(false) }
        var notice by remember { mutableStateOf<String?>(null) }
        SettingsCard(modifier = Modifier.padding(horizontal = DS.Spacing.LG.scaled(metrics))) {
            SettingsNavigationRow(
                icon = Icons.Default.UploadFile,
                iconTint = colors.accent,
                title = "Upload books",
                subtitle = "Ebooks, audio tracks and narrated EPUBs",
                onClick = { notice = null; open = true },
            )
        }
        notice?.let { message ->
            Text(message, color = colors.secondaryText, modifier = Modifier.padding(horizontal = DS.Spacing.LG.scaled(metrics)))
        }
        if (open) {
            UploadDialog(connection, books, access, uploader) { message, success ->
                open = false
                notice = message
                if (success) onUploaded()
            }
        }
    }
}

@Composable
private fun UploadDialog(
    connection: ProviderConnection,
    books: List<StorytellerBookDto>,
    access: StorytellerAccess,
    uploader: StorytellerUploader,
    finish: (String?, Boolean) -> Unit,
) {
    val resolver = LocalContext.current.contentResolver
    val scope = rememberCoroutineScope()
    val colors = EnveTheme.colors
    val canCreate = access.permissions.bookCreate
    val canReplace = access.permissions.bookUpdate && access.permissions.bookList
    var replacing by remember { mutableStateOf(!canCreate) }
    var target by remember { mutableStateOf<StorytellerBookDto?>(null) }
    var search by remember { mutableStateOf("") }
    var format by remember { mutableStateOf(StorytellerUploadFormat.EBOOK) }
    var files by remember { mutableStateOf(emptyList<StorytellerUploadAsset>()) }
    var error by remember { mutableStateOf<String?>(null) }
    var reviewing by remember { mutableStateOf(false) }
    var loading by remember { mutableStateOf(false) }
    var transfer by remember { mutableStateOf<Job?>(null) }
    var progress by remember { mutableStateOf(0.0) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isEmpty()) return@rememberLauncherForActivityResult
        loading = true
        scope.launch {
            try {
                val chosen = withContext(Dispatchers.IO) { uris.distinct().map { resolver.uploadAsset(it, format) } }
                val prior = if (replacing || format == StorytellerUploadFormat.READALOUD) emptyList() else {
                    files.filter { it.format != format && it.format != StorytellerUploadFormat.READALOUD }
                }
                files = prior + chosen
                error = null
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                error = "Choose readable documents with a known size."
            } finally {
                loading = false
            }
        }
    }

    fun upload() {
        val id = if (replacing) target?.uuid ?: return else null
        if (transfer != null || files.isEmpty()) return
        progress = 0.0
        error = null
        transfer = scope.launch {
            try {
                uploader.uploadAssets(connection.id, files, id, expectedAccount = access.userId) { progress = it }
                finish(
                    if (replacing) "Replacement received. $OFFLINE_NOTICE"
                    else "Files received. Allow time for indexing before refreshing the library.",
                    true,
                )
            } catch (cancelled: CancellationException) {
                finish("Upload stopped. Check Storyteller before retrying.", false)
                throw cancelled
            } catch (failure: StorytellerUploadError) {
                error = failure.message
                reviewing = false
            } finally {
                transfer = null
            }
        }
    }

    val allowed = if (replacing) canReplace && target != null else canCreate
    AlertDialog(
        onDismissRequest = { if (transfer == null) finish(null, false) },
        title = { Text(if (reviewing && replacing) "Replace this format?" else "Upload books") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(connection.name, fontWeight = FontWeight.SemiBold)
                when {
                    transfer != null -> {
                        Text("Uploading · ${(progress * 100).roundToInt()}%")
                        LinearProgressIndicator(progress = { progress.toFloat() }, modifier = Modifier.fillMaxWidth())
                    }
                    reviewing -> {
                        Text(target?.uploadTitle() ?: "New book")
                        if (replacing) {
                            Text("This replaces the entire ${files.first().format.label.lowercase()}. Existing files may be lost and alignment may need to be rebuilt.")
                            Text(OFFLINE_NOTICE)
                        } else {
                            Text("Storyteller will import the selected files together as one book.")
                        }
                    }
                    !canCreate && !canReplace -> Text("This account cannot upload or replace books.")
                    loading -> Text("Reading file details…")
                    else -> {
                        if (canCreate && canReplace) {
                            TextButton(onClick = { replacing = !replacing; target = null; files = emptyList(); error = null }) {
                                Text(if (replacing) "Switch to new book" else "Replace an existing format")
                            }
                        }
                        if (replacing) {
                            val book = target
                            if (book == null) {
                                Text("Choose a book to update")
                                OutlinedTextField(search, { search = it }, label = { Text("Title or author") }, singleLine = true)
                                val matches = books.asSequence().filter { it.uploadTitle().contains(search, ignoreCase = true) }.take(12).toList()
                                if (matches.isEmpty()) Text("No matching books available.")
                                matches.forEach { candidate ->
                                    TextButton(onClick = { target = candidate }) { Text(candidate.uploadTitle()) }
                                }
                            } else {
                                Text(book.uploadTitle())
                                TextButton(onClick = { target = null }) { Text("Choose another book") }
                            }
                        } else {
                            Text("New book · Choose one ebook, audio tracks, or both. Upload a narrated EPUB on its own.")
                        }
                        if (!replacing || target != null) {
                            StorytellerUploadFormat.entries.forEach { choice ->
                                TextButton(onClick = {
                                    format = choice
                                    val types = if (choice == StorytellerUploadFormat.AUDIOBOOK) {
                                        arrayOf("audio/*", "video/mp4", "application/octet-stream")
                                    } else {
                                        arrayOf("application/epub+zip", "application/octet-stream")
                                    }
                                    picker.launch(types)
                                }) { Text(if (choice == StorytellerUploadFormat.AUDIOBOOK) "Choose audio tracks" else "Choose ${choice.label.lowercase()}") }
                            }
                        }
                    }
                }
                files.take(4).forEach { Text("${it.format.label} · ${it.filename}") }
                if (files.size > 4) Text("Plus ${files.size - 4} more files")
                if (!reviewing && files.isNotEmpty() && !loading) {
                    TextButton(onClick = { files = emptyList() }) { Text("Clear files") }
                }
                error?.let { Text(it, color = Color(0xFFB3453E)) }
            }
        },
        confirmButton = {
            if (transfer == null && allowed && files.isNotEmpty() && !loading) {
                TextButton(onClick = { if (reviewing) upload() else reviewing = true }) {
                    Text(
                        if (!reviewing) "Review" else if (replacing) "Replace format" else "Upload book",
                        color = if (reviewing && replacing) Color(0xFFB3453E) else colors.accent,
                    )
                }
            }
        },
        dismissButton = {
            TextButton(onClick = {
                when {
                    transfer != null -> transfer?.cancel()
                    reviewing -> reviewing = false
                    else -> finish(null, false)
                }
            }) { Text(if (transfer != null) "Cancel upload" else if (reviewing) "Back" else "Close") }
        },
    )
}

private fun StorytellerBookDto.uploadTitle(): String =
    listOfNotNull(title, authors?.firstOrNull()?.name, uuid.take(8)).joinToString(" · ")

private fun ContentResolver.uploadAsset(uri: Uri, format: StorytellerUploadFormat): StorytellerUploadAsset {
    if (uri.scheme != ContentResolver.SCHEME_CONTENT) throw IOException()
    val (name, size) = query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { cursor ->
        if (!cursor.moveToFirst()) throw IOException()
        val sizeColumn = cursor.getColumnIndex(OpenableColumns.SIZE)
        val bytes = if (sizeColumn >= 0 && !cursor.isNull(sizeColumn)) cursor.getLong(sizeColumn) else -1L
        (cursor.getString(cursor.getColumnIndexOrThrow(OpenableColumns.DISPLAY_NAME)) ?: throw IOException()) to bytes
    } ?: throw IOException()
    val length = if (size > 0) size else openAssetFileDescriptor(uri, "r")?.use { it.length } ?: -1L
    if (length <= 0) throw IOException()
    return StorytellerUploadAsset(name, format, length) { openInputStream(uri) ?: throw IOException() }
}

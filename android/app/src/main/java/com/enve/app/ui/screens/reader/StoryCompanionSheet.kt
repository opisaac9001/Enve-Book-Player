package com.enve.app.ui.screens.reader

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.enve.app.data.librarian.LibrarianBookRef
import com.enve.app.data.librarian.LibrarianReadingAnchor
import com.enve.app.data.librarian.StorySnapshot
import com.enve.app.data.offline.offlineDownloadKey
import com.enve.app.profiles.ProfileRuntimeComponent
import com.enve.app.ui.readerFormat
import com.enve.hearth.design.Hearth
import com.enve.hearth.design.HearthText
import com.enve.hearth.design.Overline
import com.enve.hearth.shell.StoryRequest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

@Composable
internal fun StoryCompanion(request: StoryRequest, component: ProfileRuntimeComponent, close: () -> Unit) {
    val story by produceState<StorySnapshot?>(null, request, component) {
        value = try {
            withContext(Dispatchers.IO) {
                val book = request.book
                if (request.positionMs != null) {
                    val lines = request.lines.ifEmpty { component.storyAudio().storyLines(book) }
                    StorySnapshot.listening(lines, book.chapters, requireNotNull(request.positionMs))
                } else {
                    val progress = (book.epubProgress ?: book.readProgress).toDouble()
                    val ref = LibrarianBookRef(book.id, book.source.name, book.connectionId, book.title, book.author, book.readerFormat(), progress)
                    val file = component.comicStorage().getDownloadedFile(book.offlineDownloadKey)
                        ?.takeIf { it.extension.equals("epub", true) }
                    val locator = book.epubLocator?.let { runCatching { JSONObject(it) }.getOrNull() }
                    val text = locator?.optJSONObject("text")
                    val anchor = locator?.optString("href")?.takeIf { it.isNotBlank() }?.let {
                        LibrarianReadingAnchor(it, text?.optString("highlight").orEmpty(), text?.optString("before").orEmpty(),
                            text?.optString("after").orEmpty(), publicationPath = file?.absolutePath)
                    }
                    val publication = anchor ?: file?.let { LibrarianReadingAnchor("", publicationPath = it.absolutePath) }
                    val context = component.ebookContextService().prepareContext(ref, publication)
                    StorySnapshot.reading(context, anchor, progress)
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            StorySnapshot.listening(emptyList(), request.book.chapters, request.positionMs ?: 0)
        }
    }
    StoryCompanionSheet(story, null, request.onRewind, close)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun StoryCompanionSheet(story: StorySnapshot?, initialQuery: String?, onRewind: (() -> Unit)? = null, onDismiss: () -> Unit) {
    var browsing by remember(story) { mutableStateOf(!initialQuery.isNullOrBlank()) }
    if (browsing && story != null) {
        StoryEncyclopediaSheet(story.sections, initialQuery) { browsing = false }
        return
    }
    val palette = Hearth.palette
    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = palette.bgElevated, contentColor = palette.text) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("Where was I?", style = HearthText.BookTitle)
            if (story == null) {
                Text("Finding your last passage…", style = HearthText.Body)
            } else {
                story.lastChapter?.let { title ->
                    Overline("Last completed chapter", color = palette.ember)
                    Text(title, style = HearthText.Body)
                    if (story.highlights.isNotBlank()) Text(story.highlights, style = HearthText.Body, color = palette.textSecondary)
                }
                if (story.passage.isNotBlank()) {
                    Overline("Just before you stopped", color = palette.ember)
                    Text(story.passage, style = HearthText.Body)
                    TextButton(onClick = { browsing = true }) {
                        Text("Explore people, places and terms", color = palette.ember)
                    }
                } else {
                    Text("No earlier text available. Try Story Guide inside the ebook or use an edition with timed text.", style = HearthText.Body)
                }
            }
            if (onRewind != null) {
                TextButton(onClick = { onRewind(); onDismiss() }) { Text("Go back 30 seconds", color = palette.ember) }
            }
            TextButton(onClick = onDismiss) { Text("Done", color = palette.ember) }
        }
    }
}

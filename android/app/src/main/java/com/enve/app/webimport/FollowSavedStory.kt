package com.enve.app.webimport

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import com.enve.app.data.fileimport.WebStoryFollowKind
import com.enve.app.data.offline.ComicOfflineStorage
import com.enve.core.data.model.BookSource
import com.enve.hearth.design.Hearth
import com.enve.hearth.design.HearthText
import com.enve.hearth.design.QuietButton
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal data class StoryCopy(val id: String, val seed: WebStoryFollowSeed)

internal suspend fun ComicOfflineStorage.savedStories(
    preview: WebStoryPreview.Serial,
    followed: Set<String>,
): List<StoryCopy> = withContext(Dispatchers.IO) {
    val fiction = WebStoryUrls.royalRoadFictionId(preview.metadata.sourceUrl) ?: return@withContext emptyList()
    val remote = preview.chapters.map { it.sourceId }
    listManifests().mapNotNull { book ->
        ensureActive()
        if (book.source != BookSource.LOCAL || book.id in followed || !book.id.startsWith("local-")) return@mapNotNull null
        val file = getDownloadedFile(book.id)?.takeIf { it.name == "book.epub" } ?: return@mapNotNull null
        try {
            WebStoryPackage.open(file, remote.size).use { pkg ->
                val m = pkg.manifest
                if (m.kind != WebStoryFollowKind.ROYAL_ROAD || WebStoryUrls.royalRoadFictionId(m.source) != fiction ||
                    m.chapters.map { it.id } != remote.take(m.chapters.size)
                ) return@mapNotNull null
                StoryCopy(book.id, WebStoryFollowSeed(
                    m.kind, book.title, m.source, RoyalRoadSource.feedUrl(m.source, fiction),
                    m.chapters.size, emptyList(), locked = false,
                ))
            }
        } catch (_: WebStoryImportException) {
            null
        } catch (_: IOException) {
            null
        }
    }
}

@Composable
internal fun FollowSavedStory(preview: WebStoryPreview.Serial, updates: WebStoryUpdateService) {
    val scope = rememberCoroutineScope()
    var busy by remember(preview) { mutableStateOf(false) }
    var copies by remember(preview) { mutableStateOf<List<StoryCopy>>(emptyList()) }
    var message by remember(preview) { mutableStateOf<String?>(null) }
    if (copies.isEmpty() && !busy && message == null) {
        QuietButton("Find a saved copy", onClick = {
            busy = true
            scope.launch {
                try {
                    copies = updates.savedStories(preview)
                    if (copies.isEmpty()) message = "No matching unfollowed copy with the same chapter order."
                } catch (_: IOException) {
                    message = "Couldn’t check your saved books."
                } finally {
                    busy = false
                }
            }
        }, modifier = Modifier.fillMaxWidth())
    }
    if (busy) Text("Checking saved chapters…", style = HearthText.Caption, color = Hearth.palette.textSecondary)
    if (!busy) copies.forEachIndexed { index, copy ->
        val number = if (copies.size > 1) " (copy ${index + 1})" else ""
        QuietButton("Follow ${copy.seed.title}$number · ${copy.seed.chapterCount} chapters", onClick = {
            busy = true
            scope.launch {
                try {
                    updates.follow(copy.id, copy.seed)
                    message = "Following your saved copy. Check Updates for new chapters."
                    copies = emptyList()
                } catch (_: IOException) {
                    message = "Couldn’t save this follow."
                } catch (error: IllegalStateException) {
                    message = error.message
                } finally {
                    busy = false
                }
            }
        }, modifier = Modifier.fillMaxWidth())
    }
    message?.let { Text(it, style = HearthText.Caption, color = Hearth.palette.textSecondary) }
}

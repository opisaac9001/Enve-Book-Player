package com.enve.app.ui.screens.reader

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.enve.app.data.fileimport.WebStoryFollowStore
import java.io.IOException
import kotlinx.coroutines.delay

internal val LocalUnreadChapters = compositionLocalOf<Set<String>> { emptySet() }

internal fun chapterPath(href: String): String =
    href.substringBefore('#').substringBefore('?').trimStart('/').removePrefix("./").removePrefix("OEBPS/")

@Composable
internal fun unreadChapters(store: WebStoryFollowStore, bookId: String, visibleHref: String?): Set<String> {
    val stories by store.follows.collectAsStateWithLifecycle()
    val incoming = stories.firstOrNull { it.bookId == bookId }?.unreadHrefs.orEmpty()
    val current = visibleHref?.let(::chapterPath)
    LaunchedEffect(store, bookId, current) {
        try {
            val follow = store.get(bookId) ?: return@LaunchedEffect
            val path = follow.unreadHrefs.firstOrNull { chapterPath(it) == current } ?: return@LaunchedEffect
            delay(1000)
            store.markChapterRead(bookId, path)
        } catch (_: IOException) {
            return@LaunchedEffect
        } catch (_: IllegalStateException) {
            return@LaunchedEffect
        }
    }
    return incoming.mapTo(mutableSetOf(), ::chapterPath)
}

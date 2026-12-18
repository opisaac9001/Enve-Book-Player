package com.enve.app.webimport

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.enve.app.cloud.WebStoryImportActivity
import com.enve.app.data.fileimport.WebStoryFollow
import com.enve.app.data.fileimport.WebStoryFollowStore
import com.enve.hearth.design.Hearth
import com.enve.hearth.design.HearthText
import com.enve.hearth.design.hearthDisplay
import java.io.File
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal val WebStoryFollow.hasUnread: Boolean get() = newChapters > 0 || pendingPosts.isNotEmpty()

internal fun List<WebStoryFollow>.recentStories(): List<WebStoryFollow> =
    sortedWith(compareByDescending<WebStoryFollow> { it.updatedAt ?: it.pendingPosts.lastOrNull()?.publishedAt ?: 0L }
        .thenBy(String.CASE_INSENSITIVE_ORDER) { it.title })

internal fun List<WebStoryFollow>.shelfStories(archived: Set<String>): List<WebStoryFollow> =
    filter { it.bookId !in archived && (it.hasUnread || it.updatedAt != null) }.recentStories().take(10)

internal fun WebStoryFollow.nextUnreadTitle(chapterTitles: Map<String, String>): String? =
    (pendingPosts.firstOrNull()?.title ?: unreadHrefs.firstOrNull()?.let(chapterTitles::get))
        ?.trim()
        ?.takeIf { it.isNotEmpty() }

private suspend fun WebStoryFollow.loadNextUnreadTitle(bookFile: (suspend (String) -> File?)?): String? {
    if (pendingPosts.isNotEmpty() || unreadHrefs.isEmpty()) return nextUnreadTitle(emptyMap())
    val file = bookFile?.invoke(bookId) ?: return null
    return withContext(Dispatchers.IO) {
        try {
            WebStoryPackage.open(file, WebStoryLimits().maxChapters).use { pkg ->
                nextUnreadTitle(pkg.manifest.chapters.associate { it.href to it.title })
            }
        } catch (_: WebStoryImportException) {
            null
        } catch (_: IOException) {
            null
        }
    }
}

private data class PeekedTitle(val title: String?)

@Composable
internal fun StoryUpdatesShelf(store: WebStoryFollowStore, archive: StoryArchiveLookup, bookFile: (suspend (String) -> File?)? = null) {
    val stories by store.follows.collectAsStateWithLifecycle()
    val archived by archive.archived.collectAsStateWithLifecycle()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(lifecycle, archive, stories) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) { archive.refresh() }
    }
    val recent = stories.shelfStories(archived)
    if (recent.isEmpty()) return
    val context = LocalContext.current
    val palette = Hearth.palette
    val openUpdates = { context.startActivity(WebStoryImportActivity.createIntent(context, openUpdates = true)) }
    Column(verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.M)) {
        Text(
            "Recently updated",
            modifier = Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = openUpdates),
            style = hearthDisplay(21.sp, FontWeight.SemiBold),
            color = palette.text,
        )
        LazyRow(horizontalArrangement = Arrangement.spacedBy(Hearth.Spacing.M)) {
            items(recent, key = { it.bookId }) { story ->
                StoryUpdateCard(story, bookFile, openUpdates)
            }
        }
    }
}

@Composable
private fun StoryUpdateCard(story: WebStoryFollow, bookFile: (suspend (String) -> File?)?, onOpen: () -> Unit) {
    val palette = Hearth.palette
    var peeked by rememberSaveable(story.bookId) { mutableStateOf(false) }
    val nextKey = story.pendingPosts.firstOrNull()?.key ?: story.unreadHrefs.firstOrNull()
    val peekedTitle by produceState<PeekedTitle?>(null, peeked, story.bookId, nextKey) {
        value = null
        if (peeked) value = PeekedTitle(story.loadNextUnreadTitle(bookFile))
    }
    Box(Modifier.width(190.dp)) {
        Column(Modifier.clickable(role = Role.Button, onClickLabel = "Show story updates", onClick = onOpen)) {
            ImportCard {
                Text(
                    story.title,
                    style = hearthDisplay(17.sp, FontWeight.SemiBold),
                    color = palette.text,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(end = if (story.hasUnread) 28.dp else 0.dp),
                )
                Text(story.updateLabel(), style = HearthText.Caption, color = palette.ember)
                if (peeked && story.hasUnread) {
                    val result = peekedTitle
                    Text(
                        when {
                            result == null -> "Peeking…"
                            result.title == null -> "The next title isn't available on this device."
                            else -> "Next: ${result.title}"
                        },
                        style = HearthText.Caption,
                        color = palette.textSecondary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    )
                }
            }
        }
        if (story.hasUnread) {
            PeelCorner(
                peeked = peeked,
                onToggle = { peeked = !peeked },
                modifier = Modifier.align(Alignment.TopEnd),
            )
        }
    }
}

@Composable
private fun PeelCorner(peeked: Boolean, onToggle: () -> Unit, modifier: Modifier = Modifier) {
    val palette = Hearth.palette
    val eink = Hearth.eink
    val still = eink.suppressAnimations || Hearth.reduceMotion
    val target = if (peeked) 34.dp else 24.dp
    val animated by animateDpAsState(target, label = "storyPeel")
    val fold = if (still) target else animated
    val flap = if (eink.monochrome) palette.text else palette.ember
    val under = palette.bg
    val label = if (peeked) "Hide next chapter title" else "Peek at the next unread title"
    Box(
        modifier
            .size(48.dp)
            .clickable(role = Role.Button, onClickLabel = label, onClick = onToggle),
        contentAlignment = Alignment.TopEnd,
    ) {
        Canvas(Modifier.size(fold)) {
            val edge = size.width
            drawPath(Path().apply {
                moveTo(0f, 0f)
                lineTo(edge, 0f)
                lineTo(edge, edge)
                close()
            }, under)
            drawPath(Path().apply {
                moveTo(0f, 0f)
                lineTo(edge, edge)
                lineTo(0f, edge)
                close()
            }, flap)
            drawLine(if (eink.active) palette.bg else palette.hairline, Offset(0f, 0f), Offset(edge, edge), strokeWidth = 1.dp.toPx())
        }
    }
}

internal fun WebStoryFollow.updateLabel(): String = when {
    pendingPosts.size == 1 -> "1 post to review"
    pendingPosts.isNotEmpty() -> "${pendingPosts.size} posts to review"
    newChapters == 1 -> "1 new chapter"
    newChapters > 1 -> "$newChapters new chapters"
    else -> "Up to date"
}

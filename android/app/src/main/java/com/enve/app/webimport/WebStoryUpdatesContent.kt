package com.enve.app.webimport

import android.Manifest
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Text
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.enve.app.data.fileimport.WebStoryFeedPost
import com.enve.app.data.fileimport.WebStoryFollow
import com.enve.app.data.fileimport.WebStoryFollowKind
import com.enve.hearth.design.EmberButton
import com.enve.hearth.design.Hearth
import com.enve.hearth.design.HearthChip
import com.enve.hearth.design.HearthText
import com.enve.hearth.design.HearthToggleRow
import com.enve.hearth.design.Overline
import com.enve.hearth.design.QuietButton
import com.enve.hearth.design.hearthDisplay
import com.enve.hearth.design.hearthUI
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.util.concurrent.TimeUnit

@Composable
internal fun WebStoryUpdatesContent(viewModel: WebStoryUpdatesViewModel, onOpenBook: (String, String?) -> Unit, onSaveSeparately: (WebStoryReview) -> Unit) {
    val follows by viewModel.follows.collectAsStateWithLifecycle()
    val busy by viewModel.busy.collectAsStateWithLifecycle()
    val messages by viewModel.messages.collectAsStateWithLifecycle()
    val review by viewModel.review.collectAsStateWithLifecycle()
    val palette = Hearth.palette

    review?.let { current ->
        ReviewContent(
            review = current,
            busy = current.bookId in busy,
            message = messages[current.bookId],
            onAppend = { viewModel.append(current) },
            onSaveSeparately = { onSaveSeparately(current) },
            onDismiss = { viewModel.dismiss(current.bookId, current.post) },
            onClose = viewModel::closeReview,
        )
        return
    }
    val editPreview by viewModel.editPreview.collectAsStateWithLifecycle()
    editPreview?.let { preview ->
        EditPreviewContent(preview, busy = preview.bookId in busy, onApply = viewModel::applyEdits, onDiscard = viewModel::discardEdits)
        return
    }
    val history by viewModel.history.collectAsStateWithLifecycle()
    history?.let { current ->
        HistoryContent(current, onClose = viewModel::closeHistory)
        return
    }

    if (follows.isEmpty()) {
        Text(
            "Stories you follow appear here. Import a whole Royal Road story or a forum reader thread with Follow turned on, " +
                "or follow a site's feed when you import one of its pages.",
            style = HearthText.Caption,
            color = palette.textSecondary,
        )
        return
    }
    BackgroundCard(viewModel, busy = WebStoryUpdatesViewModel.BACKGROUND_KEY in busy, message = messages[WebStoryUpdatesViewModel.BACKGROUND_KEY])
    var unreadOnly by rememberSaveable { mutableStateOf(false) }
    HearthChip("Unread only", selected = unreadOnly, onClick = { unreadOnly = !unreadOnly })
    val visible = if (unreadOnly) follows.filter { it.hasUnread } else follows
    if (visible.isEmpty()) Text("You're caught up.", style = HearthText.Caption, color = palette.textSecondary)
    visible.forEach { follow ->
        FollowCard(
            follow = follow,
            onOpen = { href -> onOpenBook(follow.bookId, href) },
            busy = follow.bookId in busy,
            message = messages[follow.bookId],
            viewModel = viewModel,
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FollowCard(follow: WebStoryFollow, onOpen: (String?) -> Unit, busy: Boolean, message: String?, viewModel: WebStoryUpdatesViewModel) {
    val palette = Hearth.palette
    val now = System.currentTimeMillis()
    val hasBackup by produceState(false, follow.bookId, busy) {
        if (!busy) value = withContext(Dispatchers.IO) { viewModel.hasBackup(follow.bookId) }
    }
    var confirmation by rememberSaveable(follow.bookId) { mutableStateOf<String?>(null) }
    confirmation?.let { action ->
        val restore = action == "restore"
        AlertDialog(
            onDismissRequest = { confirmation = null },
            title = { Text(if (restore) "Restore previous copy?" else "Check every chapter?") },
            text = {
                Text(if (restore) "This replaces the current chapters with the last saved backup."
                    else "This downloads every chapter and can take a while. You'll see every change before anything is replaced.")
            },
            confirmButton = {
                TextButton(onClick = {
                    confirmation = null
                    if (restore) viewModel.restore(follow.bookId) else viewModel.previewEdits(follow.bookId)
                }) { Text(if (restore) "Restore" else "Check for edits") }
            },
            dismissButton = { TextButton(onClick = { confirmation = null }) { Text("Cancel") } },
        )
    }
    ImportCard {
        Overline("${follow.kind.label()} · ${follow.sourceUrl.toHttpUrlOrNull()?.host.orEmpty()}", color = palette.ember)
        Text(follow.title, style = hearthDisplay(17.sp, FontWeight.SemiBold), color = palette.text, maxLines = 2, overflow = TextOverflow.Ellipsis)
        if (follow.hasUnread) Text(follow.updateLabel(), style = hearthUI(14.sp, FontWeight.SemiBold), color = palette.ember)
        follow.revisionSummary?.let { Text(it, style = HearthText.Caption, color = palette.textSecondary) }
        follow.lastPublishedAt?.let {
            val gap = follow.gapMs?.let { ms -> " · Typical gap ${elapsed(ms)}" }.orEmpty()
            Text("Last published ${elapsed(now - it)} ago$gap", style = HearthText.Caption, color = palette.textSecondary)
        }
        Text(status(follow, now), style = HearthText.Caption, color = palette.textSecondary)
        follow.error?.let { ImportErrorText(it) }
        message?.takeIf { it != follow.error && it != follow.revisionSummary }?.let { Text(it, style = HearthText.Caption, color = palette.text) }

        if (busy) {
            Text("Working…", style = HearthText.Caption, color = palette.textSecondary)
        } else {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(Hearth.Spacing.S),
                verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.S),
            ) {
                HearthChip("Open book", selected = false, onClick = { onOpen(null) })
                follow.unreadHrefs.firstOrNull()?.let { href ->
                    HearthChip("First unread", selected = false, onClick = { onOpen(href) })
                }
                HearthChip("Check now", selected = false, onClick = { viewModel.check(follow.bookId, thorough = false) })
                if (follow.kind != WebStoryFollowKind.FEED) {
                    HearthChip("Check chapter list", selected = false, onClick = { viewModel.check(follow.bookId, thorough = true) })
                    HearthChip("Check for edits", selected = false, onClick = { confirmation = "deep" })
                    HearthChip("Earlier versions", selected = false, onClick = { viewModel.openHistory(follow) })
                }
                if (hasBackup) {
                    HearthChip("Restore previous copy", selected = false, onClick = { confirmation = "restore" })
                }
                if (follow.newChapters > 0) HearthChip("Mark as read", selected = false, onClick = { viewModel.markSeen(follow.bookId) })
                HearthChip("Unfollow", selected = false, onClick = { viewModel.unfollow(follow.bookId) })
            }
        }
        HearthToggleRow(
            label = "Check automatically",
            checked = follow.autoCheck && !follow.locked,
            onCheck = { if (!follow.locked) viewModel.setAutoCheck(follow.bookId, it) },
        )
        if (follow.kind == WebStoryFollowKind.FEED) {
            var filter by rememberSaveable(follow.bookId) { mutableStateOf(follow.filter) }
            ImportTextField(
                label = "Only posts whose title contains",
                value = filter,
                onValueChange = { filter = it.take(100) },
                placeholder = "Any title",
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { viewModel.setFilter(follow.bookId, filter) }),
            )
            follow.pendingPosts.forEach { post -> PendingPost(post) { viewModel.review(follow.bookId, post) } }
        }
    }
}

@Composable
private fun PendingPost(post: WebStoryFeedPost, onReview: () -> Unit) {
    val palette = Hearth.palette
    Text(post.title, style = hearthUI(14.sp), color = palette.text, maxLines = 2, overflow = TextOverflow.Ellipsis)
    QuietButton("Review", onClick = onReview, modifier = Modifier.fillMaxWidth())
}

@Composable
private fun ReviewContent(
    review: WebStoryReview,
    busy: Boolean,
    message: String?,
    onAppend: () -> Unit,
    onSaveSeparately: () -> Unit,
    onDismiss: () -> Unit,
    onClose: () -> Unit,
) {
    val palette = Hearth.palette
    ImportCard {
        Overline(review.post.link.toHttpUrlOrNull()?.host.orEmpty(), color = palette.ember)
        Text(review.post.title, style = hearthDisplay(17.sp, FontWeight.SemiBold), color = palette.text)
        when {
            review.error != null -> ImportErrorText(review.error)
            review.page == null -> Text("Reading the post…", style = HearthText.Caption, color = palette.textSecondary)
            else -> Text(review.excerpt, style = hearthUI(13.sp), color = palette.textSecondary, maxLines = 12, overflow = TextOverflow.Ellipsis)
        }
        message?.let { Text(it, style = HearthText.Caption, color = palette.text) }
    }
    if (busy) {
        WorkingContent("Adding the chapter", null, onCancel = null)
        return
    }
    if (review.page != null) EmberButton("Add as the next chapter", onClick = onAppend, modifier = Modifier.fillMaxWidth())
    QuietButton("Save as a separate book", onClick = onSaveSeparately, modifier = Modifier.fillMaxWidth())
    QuietButton("Dismiss post", onClick = onDismiss, modifier = Modifier.fillMaxWidth())
    QuietButton("Back to updates", onClick = onClose, modifier = Modifier.fillMaxWidth())
}

@Composable
private fun BackgroundCard(viewModel: WebStoryUpdatesViewModel, busy: Boolean, message: String?) {
    val settings by viewModel.background.collectAsStateWithLifecycle()
    val current = settings ?: return
    val palette = Hearth.palette
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) viewModel.setNotifications(true)
    }
    ImportCard {
        Overline("Background checks", color = palette.ember)
        HearthToggleRow(
            label = "Check followed stories in the background",
            checked = current.periodic,
            onCheck = { if (!busy) viewModel.setBackgroundChecks(it) },
        )
        Text(
            "Stories with automatic checks on are checked every few hours while you're online and the battery isn't low.",
            style = HearthText.Caption,
            color = palette.textSecondary,
        )
        if (current.periodic) {
            HearthToggleRow(
                label = "Notify me about new chapters",
                checked = current.notify,
                onCheck = { enabled ->
                    when {
                        busy -> Unit
                        enabled && Build.VERSION.SDK_INT >= 33 && !viewModel.notificationsAllowed() ->
                            permission.launch(Manifest.permission.POST_NOTIFICATIONS)
                        else -> viewModel.setNotifications(enabled)
                    }
                },
            )
            if (current.notify && !viewModel.notificationsAllowed()) {
                ImportErrorText("Notifications are turned off for Enve in system settings.")
            }
        }
        message?.let { ImportErrorText(it) }
    }
}

@Composable
private fun EditPreviewContent(preview: WebStoryEditPreview, busy: Boolean, onApply: () -> Unit, onDiscard: () -> Unit) {
    val palette = Hearth.palette
    ImportCard {
        Overline("Review edits", color = palette.ember)
        Text(preview.title, style = hearthDisplay(17.sp, FontWeight.SemiBold), color = palette.text)
        Text(preview.summary, style = HearthText.Caption, color = palette.textSecondary)
        Text(
            "Nothing changes until you apply. A copy of the current book is saved first, and replaced chapter text stays readable under Earlier versions.",
            style = HearthText.Caption,
            color = palette.textSecondary,
        )
    }
    preview.changes.take(MAX_CHANGES_SHOWN).forEach { change ->
        ImportCard {
            Text("${change.position + 1}. ${change.title}", style = hearthUI(14.sp, FontWeight.SemiBold), color = palette.text)
            Text(change.label(), style = HearthText.Caption, color = palette.ember)
            if (change.before.isNotEmpty()) {
                Overline("Before", color = palette.textSecondary)
                Text(change.before, style = hearthUI(13.sp), color = palette.textSecondary)
            }
            if (change.after.isNotEmpty()) {
                Overline(if (change.kind == WebStoryChapterChange.Kind.ADDED) "Opening" else "After", color = palette.textSecondary)
                Text(change.after, style = hearthUI(13.sp), color = palette.text)
            }
        }
    }
    if (preview.changes.size > MAX_CHANGES_SHOWN) {
        Text("${preview.changes.size - MAX_CHANGES_SHOWN} more changes.", style = HearthText.Caption, color = palette.textSecondary)
    }
    var showOrder by rememberSaveable(preview.token) { mutableStateOf(false) }
    QuietButton(if (showOrder) "Hide chapter order" else "Show new chapter order", onClick = { showOrder = !showOrder }, modifier = Modifier.fillMaxWidth())
    if (showOrder) {
        ImportCard {
            preview.order.take(MAX_ORDER_SHOWN).forEachIndexed { index, title ->
                Text("${index + 1}. $title", style = HearthText.Caption, color = palette.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            if (preview.order.size > MAX_ORDER_SHOWN) {
                Text("${preview.order.size - MAX_ORDER_SHOWN} more chapters.", style = HearthText.Caption, color = palette.textSecondary)
            }
        }
    }
    if (busy) {
        WorkingContent("Applying edits", null, onCancel = null)
        return
    }
    EmberButton("Apply these changes", onClick = onApply, modifier = Modifier.fillMaxWidth())
    QuietButton("Discard", onClick = onDiscard, modifier = Modifier.fillMaxWidth())
}

@Composable
private fun HistoryContent(history: WebStoryHistoryView, onClose: () -> Unit) {
    val palette = Hearth.palette
    val now = System.currentTimeMillis()
    ImportCard {
        Overline("Earlier versions", color = palette.ember)
        Text(history.title, style = hearthDisplay(17.sp, FontWeight.SemiBold), color = palette.text)
        when {
            history.loading -> Text("Loading…", style = HearthText.Caption, color = palette.textSecondary)
            history.revisions.isEmpty() -> Text(
                "No earlier chapter text yet. When you apply edits, Enve keeps the replaced text of each chapter, up to five versions.",
                style = HearthText.Caption,
                color = palette.textSecondary,
            )
        }
    }
    var open by rememberSaveable(history.bookId) { mutableStateOf<String?>(null) }
    history.revisions.forEach { revision ->
        val key = "${revision.href}@${revision.savedAt}"
        ImportCard {
            Text(revision.title, style = hearthUI(14.sp, FontWeight.SemiBold), color = palette.text)
            Text("Replaced ${elapsed(now - revision.savedAt)} ago", style = HearthText.Caption, color = palette.textSecondary)
            if (open == key) SelectionContainer { Text(revision.text, style = hearthUI(14.sp), color = palette.text) }
            QuietButton(
                if (open == key) "Hide text" else "Read this version",
                onClick = { open = if (open == key) null else key },
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
    QuietButton("Back to updates", onClick = onClose, modifier = Modifier.fillMaxWidth())
}

private fun WebStoryChapterChange.label(): String {
    val from = previousPosition?.takeIf { it != position }?.let { "moved from chapter ${it + 1}" }
    return when (kind) {
        WebStoryChapterChange.Kind.ADDED -> "New chapter"
        WebStoryChapterChange.Kind.REVISED -> listOfNotNull("Text updated", from).joinToString(" · ")
        WebStoryChapterChange.Kind.MOVED -> from?.replaceFirstChar { it.uppercase() } ?: "Moved"
    }
}

private const val MAX_CHANGES_SHOWN = 40
private const val MAX_ORDER_SHOWN = 300

private fun WebStoryFollowKind.label() = when (this) {
    WebStoryFollowKind.ROYAL_ROAD -> "Royal Road"
    WebStoryFollowKind.AO3 -> "Archive of Our Own"
    WebStoryFollowKind.FORUM -> "Forum reader"
    WebStoryFollowKind.FEED -> "Site feed"
}

private fun status(follow: WebStoryFollow, now: Long): String {
    val checked = follow.checkedAt?.let { "Checked ${elapsed(now - it)} ago" } ?: "Not checked yet"
    val nextAt = follow.nextAt
    val next = when {
        follow.locked -> "thread closed"
        !follow.autoCheck -> "automatic checks off"
        nextAt == null || nextAt <= now -> "next check when you open Enve"
        else -> "next check in ${elapsed(nextAt - now)}"
    }
    return "$checked · $next · ${follow.chapterCount} chapters"
}

private fun elapsed(ms: Long): String {
    val minutes = TimeUnit.MILLISECONDS.toMinutes(ms.coerceAtLeast(0))
    return when {
        minutes < 1 -> "moments"
        minutes < 60 -> "$minutes min"
        minutes < 48 * 60 -> "${minutes / 60} h"
        else -> "${minutes / (24 * 60)} days"
    }
}

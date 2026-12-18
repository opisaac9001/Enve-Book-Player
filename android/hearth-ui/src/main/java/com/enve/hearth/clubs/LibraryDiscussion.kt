package com.enve.hearth.clubs

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import com.enve.core.data.model.LibraryClubPost
import com.enve.core.data.model.LibraryClubPosts
import com.enve.core.data.model.LibraryClubRead
import com.enve.hearth.design.Hearth
import com.enve.hearth.design.HearthChip
import com.enve.hearth.design.HearthText
import com.enve.hearth.design.Overline

private val checkpoints = listOf(0, 25, 50, 75, 100)

internal fun checkpointLabel(point: Int) = if (point == 0) "General" else "$point%"

internal fun LibraryClubRead.unlocked(point: Int) = point in checkpoints && point <= maxOf(progress, offline)

internal fun LibraryClubRead.thread(point: Int, page: LibraryClubPosts?): LibraryClubPosts {
    if (!unlocked(point)) return LibraryClubPosts(emptyList(), null)
    val visible = (page?.posts ?: posts).filter { it.checkpoint == point }
    val before = when {
        page != null -> page.next
        point in olderCheckpoints -> visible.lastOrNull()?.id
        else -> null
    }
    return LibraryClubPosts(visible, before)
}

@Composable
internal fun Checkpoints(selected: Int, through: Int, select: (Int) -> Unit) {
    ClubActions {
        checkpoints.filter { it <= through }.forEach { point ->
            HearthChip(checkpointLabel(point), selected == point, { select(point) })
        }
    }
}

@Composable
internal fun LibraryDiscussion(state: LibraryClubState, read: LibraryClubRead, host: Boolean, archived: Boolean) {
    val through = maxOf(read.progress, read.offline)
    var point by remember(read.id, through) { mutableStateOf(0) }
    var manual by remember(read.id) { mutableStateOf(false) }
    var message by remember(read.id, point) { mutableStateOf("") }
    var page by remember(read, point) { mutableStateOf<LibraryClubPosts?>(null) }
    val visible = read.thread(point, page)
    val ready = !state.requests.busy
    Overline(if (archived) "Archived discussion" else "Discussion")
    Checkpoints(point, through) { if (ready) point = it }
    if (through < 100) {
        val next = checkpoints.first { it > through }
        ClubCaption("Reach $next% to unlock the next discussion.")
    }
    TextButton({ manual = true }, enabled = ready) {
        Text(if (read.offline > 0) "Manual checkpoint · ${read.offline}%" else "Reading another edition?")
    }
    if (manual) ManualCheckpoint(read.offline, { manual = false }) { value ->
        manual = false
        state.change { checkpoint(state.id, read.id, value) }
    }
    if (!archived) {
        OutlinedTextField(
            message, { message = it }, modifier = Modifier.fillMaxWidth(), minLines = 2, maxLines = 6,
            label = { Text("Message · ${checkpointLabel(point)}") },
            supportingText = { Text(if (point == 0) "Everyone in the club can read this." else "No spoilers past $point%.") },
            isError = message.length > 2000, enabled = ready,
        )
        if (message.length > 2000) ClubCaption("Keep your message within 2,000 characters.")
        Button({
            state.change {
                discuss(state.id, read.id, point, message)
                message = ""
                page = null
            }
        }, enabled = ready && message.isNotBlank() && message.length <= 2000) { Text("Post") }
    }
    if (visible.posts.isEmpty()) ClubCaption("No messages at this checkpoint.")
    visible.posts.forEach { post ->
        DiscussionPost(post, host, ready) {
            state.change {
                removePost(state.id, read.id, post.id)
                page = null
            }
        }
    }
    ClubActions {
        visible.next?.let { before ->
            TextButton({
                state.requests.run { page = state.session.posts(state.id, read.id, point, before) }
            }, enabled = ready) { Text("Older posts") }
        }
        if (page != null) TextButton({ page = null }, enabled = ready) { Text("Latest posts") }
    }
}

@Composable
private fun DiscussionPost(post: LibraryClubPost, host: Boolean, ready: Boolean, remove: () -> Unit) {
    var confirm by remember(post.id) { mutableStateOf(false) }
    ClubPanel {
        Text(if (post.mine) "You" else post.author, color = Hearth.palette.text, style = HearthText.Label)
        ClubCaption(clubDate(post.postedAt, true))
        Text(post.body, color = Hearth.palette.text, style = HearthText.Body)
        if (host || post.mine) {
            TextButton({ confirm = true }, enabled = ready) { Text("Remove post") }
            if (confirm) ClubConfirm("Remove this post?", "This removes it for all readers.", { confirm = false }) {
                confirm = false
                remove()
            }
        }
    }
}

@Composable
private fun ManualCheckpoint(current: Int, close: () -> Unit, submit: (Int) -> Unit) {
    var value by remember(current) { mutableStateOf(current) }
    AlertDialog(
        onDismissRequest = close,
        title = { Text("Your checkpoint") },
        text = {
            Column {
                Text("Choose how far you’ve read in another copy. This unlocks only this discussion and keeps your library position.")
                Checkpoints(value, 100) { value = it }
                if (current > 0) TextButton({ value = 0 }) { Text("Use library progress") }
            }
        },
        confirmButton = { TextButton({ submit(value) }) { Text("Save") } },
        dismissButton = { TextButton(close) { Text("Cancel") } },
    )
}

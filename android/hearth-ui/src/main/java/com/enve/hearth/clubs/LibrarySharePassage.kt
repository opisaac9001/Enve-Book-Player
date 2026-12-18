package com.enve.hearth.clubs

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.enve.core.data.model.LibraryClub
import com.enve.core.data.model.LibraryClubRead
import com.enve.engine.clubs.LibraryClubAccount
import com.enve.engine.clubs.LibraryClubException
import com.enve.engine.clubs.LibraryClubsFacade

internal fun passageMessage(excerpt: String, comment: String): String {
    val quote = "“${excerpt.trim()}”"
    return if (comment.isBlank()) quote else "$quote\n\n${comment.trim()}"
}

@Composable
fun LibrarySharePassage(
    library: LibraryClubsFacade,
    account: LibraryClubAccount,
    bookId: Int,
    quote: String,
    active: () -> Boolean,
    close: () -> Unit,
) {
    val session = remember(library, account) { library.session(account) }
    val scope = rememberCoroutineScope()
    val requests = remember { ClubRequests(scope) }
    var clubs by remember { mutableStateOf<List<LibraryClub>?>(null) }
    var selected by remember { mutableStateOf<LibraryClub?>(null) }
    var current by remember { mutableStateOf<LibraryClubRead?>(null) }
    var point by remember { mutableStateOf<Int?>(null) }
    var excerpt by remember { mutableStateOf(quote) }
    var comment by remember { mutableStateOf("") }
    val message = passageMessage(excerpt, comment)

    fun load() = requests.run {
        if (active()) clubs = session.reading(bookId)
    }
    LaunchedEffect(Unit) { load() }
    val club = selected
    val read = current
    val checkpoint = point
    AlertDialog(
        onDismissRequest = { if (!requests.busy) close() },
        title = { Text("Share with a club") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(listOf(account.name, account.username).filter { it.isNotBlank() }.distinct().joinToString(" · "))
                OutlinedTextField(
                    excerpt, { excerpt = it }, label = { Text("Passage") },
                    modifier = Modifier.fillMaxWidth(), maxLines = 5, enabled = !requests.busy,
                )
                OutlinedTextField(
                    comment, { comment = it }, label = { Text("Comment (optional)") },
                    modifier = Modifier.fillMaxWidth(), maxLines = 3, enabled = !requests.busy,
                )
                if (message.length > 2000) Text("Shorten the passage or comment to fit 2,000 characters.")
                if (clubs?.isEmpty() == true) Text("None of your clubs is currently reading this book.")
                clubs.orEmpty().forEach { choice ->
                    FilterChip(
                        selected = choice.id == club?.id,
                        onClick = {
                            selected = choice
                            current = null
                            point = null
                            requests.run {
                                if (!active()) return@run
                                current = session.room(choice.id).current?.takeIf { it.bookId == bookId }
                                    ?: throw LibraryClubException("This club is no longer reading this book.")
                            }
                        },
                        enabled = !requests.busy,
                        label = { Text(choice.name) },
                    )
                }
                if (read != null) {
                    Text("Choose a discussion for “${read.title}”")
                    Checkpoints(checkpoint ?: -1, maxOf(read.progress, read.offline)) { if (!requests.busy) point = it }
                    if (checkpoint == 0) Text("Everyone in the club can read this passage.")
                    else if (checkpoint != null) Text("Keep spoilers within $checkpoint%.")
                }
                requests.error?.let { Text(it) }
                if (requests.error != null && clubs == null) TextButton({ load() }) { Text("Retry") }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    if (club != null && read != null && checkpoint != null) {
                        requests.run {
                            if (!active()) return@run
                            session.discuss(club.id, read.id, checkpoint, message)
                            close()
                        }
                    }
                },
                enabled = !requests.busy && excerpt.isNotBlank() && message.length <= 2000 &&
                    club != null && read != null && checkpoint != null && read.unlocked(checkpoint),
            ) { Text("Post to club") }
        },
        dismissButton = { TextButton(close) { Text("Cancel") } },
    )
}

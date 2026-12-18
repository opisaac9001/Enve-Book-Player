package com.enve.hearth.clubs

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import com.enve.core.data.model.Book
import com.enve.core.data.model.LibraryClub
import com.enve.core.data.model.LibraryClubAgenda
import com.enve.engine.clubs.LibraryClubAccount
import com.enve.engine.clubs.LibraryClubSession
import com.enve.engine.clubs.LibraryClubsFacade
import com.enve.hearth.design.Hearth
import com.enve.hearth.design.HearthChip
import com.enve.hearth.design.HearthText
import com.enve.hearth.design.Overline

@Composable
internal fun LibraryClubHome(
    library: LibraryClubsFacade,
    accounts: List<LibraryClubAccount>,
    firstBook: Book?,
    thread: ClubThreadTarget?,
    close: () -> Unit,
    onOpenBook: (Book, Long?) -> Unit,
    onRead: ((Book) -> Unit)?,
    onStandalone: (() -> Unit)?,
) {
    var selected by remember(library, firstBook, thread) {
        mutableStateOf(thread?.library ?: accounts.firstOrNull { it.id == firstBook?.connectionId } ?: accounts.first())
    }
    val account = accounts.firstOrNull { it == selected }
    if (account == null) {
        LaunchedEffect(Unit) { close() }
        return
    }
    key(library, account) {
        val session = remember { library.session(account) }
        var club by remember { mutableStateOf(thread?.takeIf { it.library == account }?.clubID?.toIntOrNull()) }
        val proposal = firstBook?.takeIf { it.connectionId == account.id }
        val roomId = club
        if (roomId == null) {
            ClubDirectory(session, accounts, account, proposal, close, { selected = it }, { club = it }, onStandalone)
        } else {
            LibraryClubRoomScreen(session, roomId, proposal, { club = null }, onOpenBook, onRead)
        }
    }
}

@Composable
private fun ClubDirectory(
    session: LibraryClubSession,
    accounts: List<LibraryClubAccount>,
    account: LibraryClubAccount,
    proposal: Book?,
    close: () -> Unit,
    switch: (LibraryClubAccount) -> Unit,
    open: (Int) -> Unit,
    onStandalone: (() -> Unit)?,
) {
    val scope = rememberCoroutineScope()
    val requests = remember { ClubRequests(scope) }
    var clubs by remember { mutableStateOf<List<LibraryClub>?>(null) }
    var agenda by remember { mutableStateOf(emptyMap<Int, LibraryClubAgenda>()) }
    var joining by remember { mutableStateOf<Boolean?>(null) }
    fun refresh() = requests.run {
        clubs = null
        agenda = emptyMap()
        val list = session.clubs()
        clubs = list
        if (list.isNotEmpty()) agenda = session.agenda().associateBy { it.clubId }
    }
    LaunchedEffect(Unit) { refresh() }
    LibraryClubPage("Book Clubs", requests, close, ::refresh) {
        Overline("Enve Library")
        if (accounts.size > 1) {
            ClubActions {
                accounts.forEach {
                    HearthChip(it.label, it == account, { switch(it) })
                }
            }
        } else ClubCaption(account.label)
        if (proposal != null) {
            Text("Read “${proposal.title}” together", color = Hearth.palette.text, style = HearthText.BookTitle)
            ClubCaption("Choose a club or create one to nominate this book.")
        }
        ClubActions {
            Button({ joining = false }, enabled = !requests.busy) { Text("Create club") }
            TextButton({ joining = true }, enabled = !requests.busy) { Text("Join with code") }
        }
        if (clubs?.isEmpty() == true) {
            ClubPanel {
                Text("Your first shared read", color = Hearth.palette.text, style = HearthText.BookTitle)
                ClubCaption("Invite friends on this library to vote on a book and talk as you reach each checkpoint.")
            }
        }
        clubs.orEmpty().forEach { club ->
            val read = agenda[club.id]
            ClubPanel {
                Overline(if (club.host) "Host" else "Member")
                Text(club.name, color = Hearth.palette.text, style = HearthText.BookTitle)
                if (read != null) {
                    Text(read.title, color = Hearth.palette.text)
                    read.startsAt?.let { ClubCaption("Meet ${clubDate(it, true)} · ${read.checkpoint}%") }
                    read.finishBy?.let { ClubCaption("Finish by ${clubDate(it)}") }
                }
                TextButton({ open(club.id) }) { Text("Open club") }
            }
        }
        if (onStandalone != null) TextButton(onStandalone) { Text("Open standalone clubs") }
    }
    joining?.let { join ->
        var value by remember(join) { mutableStateOf("") }
        val valid = if (join) inviteCode.matches(value.trim()) else value.trim().length in 1..80
        AlertDialog(
            onDismissRequest = { joining = null },
            title = { Text(if (join) "Join a club" else "Create a club") },
            text = {
                OutlinedTextField(
                    value, { value = it }, modifier = Modifier.fillMaxWidth(), singleLine = true,
                    label = { Text(if (join) "Invitation code" else "Club name") },
                    supportingText = { Text(if (join) "Paste the 32-character code from your host." else "Up to 80 characters") },
                )
            },
            confirmButton = {
                TextButton({
                    joining = null
                    requests.run { open(if (join) session.join(value) else session.create(value)) }
                }, enabled = valid && !requests.busy) { Text(if (join) "Join" else "Create") }
            },
            dismissButton = { TextButton({ joining = null }) { Text("Cancel") } },
        )
    }
}

private val inviteCode = Regex("[0-9a-fA-F]{32}")

private val LibraryClubAccount.label: String
    get() = listOf(name, username).filter(String::isNotBlank).distinct().joinToString(" · ")

package com.enve.hearth.clubs

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.os.Build
import android.os.PersistableBundle
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import com.enve.core.data.model.AppMediaType
import com.enve.core.data.model.Book
import com.enve.core.data.model.LibraryClubArchive
import com.enve.core.data.model.LibraryClubRead
import com.enve.core.data.model.LibraryClubRoom
import com.enve.engine.clubs.LibraryClubSession
import com.enve.hearth.design.Hearth
import com.enve.hearth.design.HearthChip
import com.enve.hearth.design.HearthText
import com.enve.hearth.design.Overline
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope

@Stable
internal class LibraryClubState(val session: LibraryClubSession, val id: Int, scope: CoroutineScope) {
    val requests = ClubRequests(scope) {
        past = null
        archive = null
        room = null
        cursor = null
    }
    var room by mutableStateOf<LibraryClubRoom?>(null)
        private set
    var archive by mutableStateOf<LibraryClubArchive?>(null)
        private set
    var past by mutableStateOf<LibraryClubRead?>(null)
        private set
    private var cursor: Int? = null

    private suspend fun reload() {
        val previous = past?.id
        if (previous != null) {
            past = session.past(id, previous)
        } else if (archive != null) {
            archive = session.archive(id, cursor)
        } else {
            room = session.room(id)
        }
    }

    fun refresh() = requests.run { reload() }

    fun change(action: suspend LibraryClubSession.() -> Unit) = requests.run {
        session.action()
        reload()
    }

    fun history(before: Int?) = requests.run {
        archive = session.archive(id, before)
        cursor = before
    }

    fun revisit(pick: Int) = requests.run { past = session.past(id, pick) }

    fun back(close: () -> Unit) {
        when {
            past != null -> past = null
            archive != null -> {
                archive = null
                refresh()
            }
            else -> close()
        }
    }
}

@Composable
internal fun LibraryClubRoomScreen(
    session: LibraryClubSession,
    id: Int,
    proposal: Book?,
    close: () -> Unit,
    onOpenBook: (Book, Long?) -> Unit,
    onRead: ((Book) -> Unit)?,
) {
    val scope = rememberCoroutineScope()
    val state = remember(session, id) { LibraryClubState(session, id, scope) }
    LaunchedEffect(state) { state.refresh() }
    val room = state.room
    val archive = state.archive
    val past = state.past
    key(archive != null, past?.id) {
        LibraryClubPage(
            title = if (archive == null) room?.name ?: "Book club" else "Past reads",
            requests = state.requests,
            back = { if (state.requests.busy) close() else state.back(close) },
            refresh = state::refresh,
        ) {
            if (room == null) return@LibraryClubPage
            when {
                past != null -> {
                    ClubReadingCard(session, past, onOpenBook, onRead)
                    LibraryDiscussion(state, past, room.host, archived = true)
                }
                archive != null -> ClubArchive(state, archive)
                else -> CurrentClub(state, room, proposal, close, onOpenBook, onRead)
            }
        }
    }
}

private enum class ClubTab(val label: String) { READ("Reading"), VOTE("Ballot"), MEMBERS("Members") }

@Composable
private fun CurrentClub(
    state: LibraryClubState,
    room: LibraryClubRoom,
    proposal: Book?,
    close: () -> Unit,
    onOpenBook: (Book, Long?) -> Unit,
    onRead: ((Book) -> Unit)?,
) {
    val current = room.current
    var tab by remember(current?.id) {
        mutableStateOf(if (current == null || proposal != null && proposal.id != current.bookId.toString()) ClubTab.VOTE else ClubTab.READ)
    }
    var confirm by remember(current?.id) { mutableStateOf(false) }
    ClubCaption("${room.readers} ${if (room.readers == 1) "reader" else "readers"} · ${if (room.host) "Host" else "Member"}")
    ClubActions {
        ClubTab.entries.forEach { item ->
            HearthChip(item.label, item == tab, { tab = item })
        }
    }
    when (tab) {
        ClubTab.READ -> {
            if (current != null) {
                key(current.id) {
                    ClubReadingCard(state.session, current, onOpenBook, onRead)
                    LibraryMeeting(state, current, room.host)
                    LibraryDiscussion(state, current, room.host, archived = false)
                }
                if (room.host) {
                    TextButton({ confirm = true }, enabled = !state.requests.busy) { Text("Close this read") }
                    if (confirm) ClubConfirm("Close this read?", "The discussion moves to Past reads. Your personal reading status stays the same.", { confirm = false }) {
                        confirm = false
                        state.change { finish(room.id, current.id) }
                    }
                }
            } else {
                ClubCaption(if (room.restricted) "You don’t have library access to the current book." else "Visit the ballot to choose the next book.")
            }
        }
        ClubTab.VOTE -> LibraryBallot(state, room, proposal)
        ClubTab.MEMBERS -> ClubMembership(state, room, close)
    }
    TextButton({ state.history(null) }, enabled = !state.requests.busy) { Text("Past reads") }
}

@Composable
private fun ClubReadingCard(
    session: LibraryClubSession,
    read: LibraryClubRead,
    onOpenBook: (Book, Long?) -> Unit,
    onRead: ((Book) -> Unit)?,
) {
    var book by remember(session, read.bookId) { mutableStateOf<Book?>(null) }
    var failed by remember(session, read.bookId) { mutableStateOf(false) }
    var attempt by remember { mutableStateOf(0) }
    LaunchedEffect(session, read.bookId, attempt) {
        failed = false
        try {
            book = session.book(read.bookId)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            failed = true
        }
    }
    ClubPanel {
        Overline("Your progress · ${read.progress}%")
        Text(read.title, style = HearthText.BookTitle, color = Hearth.palette.text)
        read.finishBy?.let { ClubCaption("Finish by ${clubDate(it)}") }
        val copy = book
        if (copy != null) {
            ClubActions {
                if (onRead != null && (copy.mediaType == AppMediaType.EBOOK || copy.hasEbook)) {
                    Button({ onRead(copy) }) { Text("Read") }
                }
                if (copy.mediaType == AppMediaType.AUDIOBOOK) {
                    Button({ onOpenBook(copy, null) }) { Text("Listen") }
                }
            }
        } else if (failed) TextButton({ attempt++ }) { Text("Retry opening book") }
    }
}

@Composable
private fun ClubMembership(state: LibraryClubState, room: LibraryClubRoom, close: () -> Unit) {
    val context = LocalContext.current
    var code by remember { mutableStateOf<String?>(null) }
    var confirm by remember { mutableStateOf(false) }
    ClubPanel {
        if (room.host) {
            Overline("Invite a reader")
            ClubCaption("Codes work once and expire in 48 hours. Creating another code replaces the last one. Readers need their own access to this library.")
            Button({
                code = null
                state.requests.run { code = state.session.invite(room.id) }
            }, enabled = !state.requests.busy) { Text(if (code == null) "Create invitation" else "Replace invitation") }
            code?.let { value ->
                Text(value, color = Hearth.palette.text)
                TextButton({
                    val clip = ClipData.newPlainText("Book club invitation", value)
                    if (Build.VERSION.SDK_INT >= 33) {
                        clip.description.extras = PersistableBundle().apply { putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true) }
                    }
                    context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(clip)
                }) { Text("Copy code") }
            }
        } else {
            TextButton({ confirm = true }, enabled = !state.requests.busy) { Text("Leave club") }
            if (confirm) ClubConfirm("Leave ${room.name}?", "Your posts will remain. Your votes, RSVPs and manual checkpoints will be removed.", { confirm = false }) {
                confirm = false
                state.requests.run { state.session.leave(room.id); close() }
            }
        }
    }
}

@Composable
private fun ClubArchive(state: LibraryClubState, archive: LibraryClubArchive) {
    if (archive.picks.isEmpty()) ClubCaption("No previous reads on this page.")
    archive.picks.forEach { pick ->
        ClubPanel {
            Text(pick.title, style = HearthText.BookTitle, color = Hearth.palette.text)
            pick.closedAt?.let { ClubCaption("Closed ${clubDate(it)}") }
            TextButton({ state.revisit(pick.id) }, enabled = !state.requests.busy) { Text("Open discussion") }
        }
    }
    ClubActions {
        archive.next?.let { TextButton({ state.history(it) }, enabled = !state.requests.busy) { Text("Older reads") } }
        TextButton({ state.history(null) }, enabled = !state.requests.busy) { Text("Latest reads") }
    }
}

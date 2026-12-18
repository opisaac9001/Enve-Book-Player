package com.enve.hearth.clubs

import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.content.Context
import android.text.format.DateFormat
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.ui.platform.LocalContext
import com.enve.core.data.model.Book
import com.enve.core.data.model.LibraryClubBook
import com.enve.core.data.model.LibraryClubNomination
import com.enve.core.data.model.LibraryClubRead
import com.enve.core.data.model.LibraryClubRoom
import com.enve.hearth.design.Hearth
import com.enve.hearth.design.HearthText
import com.enve.hearth.design.Overline
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

@Composable
internal fun LibraryBallot(state: LibraryClubState, room: LibraryClubRoom, proposal: Book?) {
    var selection by remember { mutableStateOf<LibraryClubNomination?>(null) }
    var query by remember { mutableStateOf("") }
    var matches by remember { mutableStateOf<List<LibraryClubBook>?>(null) }
    val requests = state.requests
    val nominated = room.ballot.mapTo(mutableSetOf()) { it.bookId }
    room.current?.let { nominated.add(it.bookId) }
    fun nominate(book: Int) = state.change { nominate(room.id, book) }
    ClubPanel {
        Overline("Nominate a book")
        val proposed = proposal?.id?.toIntOrNull()
        if (proposed != null && proposed !in nominated) {
            Text(proposal.title, color = Hearth.palette.text, style = HearthText.Label)
            Button({ nominate(proposed) }, enabled = !requests.busy) { Text("Nominate this book") }
        }
        OutlinedTextField(
            query, { query = it; matches = null }, label = { Text("Title or author") },
            modifier = Modifier.fillMaxWidth(), singleLine = true,
        )
        TextButton({
            val term = query.trim()
            requests.run {
                val results = state.session.search(term)
                if (query.trim() == term) matches = results
            }
        }, enabled = !requests.busy && query.trim().length in 2..200) { Text("Search library") }
        if (matches?.isEmpty() == true) ClubCaption("No books matched this search.")
        matches.orEmpty().forEach { book ->
            Text(book.title ?: "Untitled", style = HearthText.Label, color = Hearth.palette.text)
            if (book.authors.isNotEmpty()) ClubCaption(book.authors.joinToString(", "))
            if (book.id in nominated) ClubCaption("Already selected")
            else TextButton({ nominate(book.id) }, enabled = !requests.busy) { Text("Nominate") }
        }
    }
    Overline("Next read")
    if (room.ballot.isEmpty()) ClubCaption("Nominate a title to open the ballot.")
    room.ballot.forEach { pick ->
        ClubPanel {
            Text(pick.title, style = HearthText.BookTitle, color = Hearth.palette.text)
            ClubCaption("${pick.votes} ${if (pick.votes == 1) "vote" else "votes"}")
            ClubActions {
                TextButton({ state.change { vote(room.id, pick.id) } }, enabled = !requests.busy && !pick.mine) {
                    Text(if (pick.mine) "Your vote" else "Vote")
                }
                if (room.host) TextButton({ selection = pick }, enabled = !requests.busy) { Text("Start read") }
            }
        }
    }
    selection?.let { pick ->
        PlanClubRead(pick, room.current != null || room.restricted, { selection = null }) { finishBy ->
            selection = null
            state.change { start(room.id, pick.id, finishBy) }
        }
    }
}

private fun pickDay(context: Context, initial: LocalDate, choose: (LocalDate) -> Unit) {
    DatePickerDialog(context, { _, year, month, day ->
        choose(LocalDate.of(year, month + 1, day))
    }, initial.year, initial.monthValue - 1, initial.dayOfMonth).apply {
        datePicker.minDate = LocalDate.now().atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
    }.show()
}

@Composable
private fun PlanClubRead(pick: LibraryClubNomination, replacing: Boolean, close: () -> Unit, start: (Instant?) -> Unit) {
    val context = LocalContext.current
    var day by remember { mutableStateOf<LocalDate?>(null) }
    val finish = day?.atTime(23, 59, 59)?.atZone(ZoneId.systemDefault())?.toInstant()
    AlertDialog(
        onDismissRequest = close,
        title = { Text("Start “${pick.title}”?") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(if (replacing) "This closes the current discussion and resets votes." else "This resets the ballot for the next read.")
                TextButton({ pickDay(context, day ?: LocalDate.now().plusWeeks(2)) { day = it } }) {
                    Text(finish?.let { "Finish by ${clubDate(it.toString())}" } ?: "Add finish date")
                }
                if (day != null) TextButton({ day = null }) { Text("Remove date") }
            }
        },
        confirmButton = { TextButton({ start(finish) }) { Text("Start") } },
        dismissButton = { TextButton(close) { Text("Cancel") } },
    )
}

@Composable
internal fun LibraryMeeting(state: LibraryClubState, read: LibraryClubRead, host: Boolean) {
    val meeting = read.meeting
    if (meeting == null && !host) return
    var planning by remember { mutableStateOf(false) }
    var confirm by remember(meeting?.id) { mutableStateOf(false) }
    val ready = !state.requests.busy
    ClubPanel {
        Overline("Club meeting")
        if (meeting != null) {
            Text(clubDate(meeting.startsAt, true), style = HearthText.Label, color = Hearth.palette.text)
            ClubCaption("${checkpointLabel(meeting.checkpoint)} · ${meeting.going} going")
            ClubActions {
                if (Instant.parse(meeting.startsAt).isAfter(Instant.now())) TextButton({
                    state.change { attend(state.id, read.id, meeting.id, !meeting.attending) }
                }, enabled = ready) { Text(if (meeting.attending) "Withdraw RSVP" else "Count me in") }
                if (host) TextButton({ confirm = true }, enabled = ready) { Text("Cancel meeting") }
            }
            if (confirm) ClubConfirm("Cancel this meeting?", "All RSVPs will be removed.", { confirm = false }) {
                confirm = false
                state.change { cancel(state.id, read.id, meeting.id) }
            }
        } else TextButton({ planning = true }, enabled = ready) { Text("Schedule a meeting") }
    }
    if (planning) MeetingPlanner({ planning = false }) { startsAt, point ->
        planning = false
        state.change { meeting(state.id, read.id, point, startsAt) }
    }
}

@Composable
private fun MeetingPlanner(close: () -> Unit, submit: (Instant, Int) -> Unit) {
    val context = LocalContext.current
    var day by remember { mutableStateOf(LocalDate.now().plusDays(7)) }
    var time by remember { mutableStateOf(LocalTime.of(19, 0)) }
    var point by remember { mutableStateOf(0) }
    val start = day.atTime(time).atZone(ZoneId.systemDefault()).toInstant()
    val future = start > Instant.now()
    AlertDialog(
        onDismissRequest = close,
        title = { Text("Club meeting") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(clubDate(start.toString(), true))
                ClubActions {
                    TextButton({ pickDay(context, day) { day = it } }) { Text("Change date") }
                    TextButton({
                        TimePickerDialog(context, { _, hour, minute -> time = LocalTime.of(hour, minute) },
                            time.hour, time.minute, DateFormat.is24HourFormat(context)).show()
                    }) { Text("Change time") }
                }
                if (!future) Text("Choose a future time.")
                Text("Discussion checkpoint")
                Checkpoints(point, 100) { point = it }
            }
        },
        confirmButton = { TextButton({ submit(start, point) }, enabled = future) { Text("Schedule") } },
        dismissButton = { TextButton(close) { Text("Cancel") } },
    )
}

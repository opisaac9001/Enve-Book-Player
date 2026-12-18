package com.enve.hearth.clubs

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.enve.core.data.model.Book
import com.enve.core.data.model.BookSource
import com.enve.core.data.model.LibraryClub
import com.enve.engine.clubs.LibraryClubAccount
import com.enve.engine.clubs.LibraryClubsFacade
import com.enve.engine.clubs.ClubCheckpoint
import com.enve.engine.clubs.ClubCopyLink
import com.enve.engine.clubs.ClubDetails
import com.enve.engine.clubs.ClubReadDetails
import com.enve.engine.clubs.ClubsFacade
import com.enve.hearth.design.Hearth
import com.enve.hearth.design.HearthText
import com.enve.hearth.design.Overline
import com.enve.hearth.design.QuietButton
import kotlinx.coroutines.CancellationException

data class ClubThreadTarget(
    val clubID: String,
    val readID: String?,
    val checkpointID: String?,
    val library: LibraryClubAccount? = null,
)

internal data class ClubBookSummary(
    val clubName: String,
    val next: ClubCheckpoint?,
    val planned: Boolean,
    val target: ClubThreadTarget,
)

internal fun clubBookSummary(club: ClubDetails, read: ClubReadDetails, accountID: String): ClubBookSummary? {
    if (club.current?.id != read.read.id || read.read.closedAt != null) return null
    val completed = read.completions.filter { it.accountID == accountID }.mapTo(mutableSetOf()) { it.checkpointID }
    val next = read.checkpoints.filter { it.id !in completed }.minByOrNull(ClubCheckpoint::sortOrder)
    return ClubBookSummary(
        clubName = club.name,
        next = next,
        planned = read.checkpoints.isNotEmpty(),
        target = ClubThreadTarget(club.id, read.read.id, next?.id),
    )
}

internal fun clubLinksFor(bookKey: String, links: List<ClubCopyLink>): List<ClubCopyLink> =
    links.filter { it.bookKey == bookKey }

internal fun clubThread(read: ClubReadDetails, accountID: String, checkpointID: String?): Discussion {
    val checkpoint = read.checkpoints.firstOrNull { it.id == checkpointID }
    val reached = checkpoint == null ||
        read.completions.any { it.accountID == accountID && it.checkpointID == checkpoint.id }
    return Discussion(read.read, checkpoint, reached)
}

internal fun clubCheckpointLine(summary: ClubBookSummary): String {
    val next = summary.next
    return when {
        next != null -> listOfNotNull("Next checkpoint: ${next.label}", next.dueAt?.let { "due ${showDate(it)}" }).joinToString(" · ")
        summary.planned -> "Reading plan complete"
        else -> "No checkpoints yet"
    }
}

private data class ClubBookState(val summaries: List<ClubBookSummary>, val unavailable: List<ClubCopyLink>)

@Composable
fun ClubBookSection(
    clubs: ClubsFacade?,
    book: Book,
    onStartClub: () -> Unit,
    onOpenThread: (ClubThreadTarget) -> Unit,
) {
    if (clubs == null) return
    if (book.source == BookSource.ENVE_LIBRARY) {
        val accounts by clubs.library.accounts.collectAsState(initial = emptyList())
        val account = accounts.firstOrNull { it.id == book.connectionId }
        val id = book.id.toIntOrNull()
        if (account != null && id != null) {
            LibraryBookSection(clubs.library, account, id, onStartClub, onOpenThread)
            return
        }
    }
    if (!clubs.available) return
    val state = rememberLinkedClubs(clubs, book.uniqueKey)
    val canHost = rememberClubHostingPermission(clubs) == true
    Column(verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.S)) {
        state?.summaries?.forEach { summary ->
            ClubBookCard(summary.clubName, clubCheckpointLine(summary), "Open discussion") { onOpenThread(summary.target) }
        }
        state?.unavailable?.forEach { link ->
            ClubBookCard("Linked book club", "Club details are unavailable right now.", "Open club") {
                onOpenThread(ClubThreadTarget(link.clubID, link.readID, null))
            }
        }
        if (canHost) {
            TextButton(onClick = onStartClub) { Text("Start a Club") }
        }
    }
}

@Composable
private fun LibraryBookSection(
    library: LibraryClubsFacade,
    account: LibraryClubAccount,
    book: Int,
    onStartClub: () -> Unit,
    onOpenThread: (ClubThreadTarget) -> Unit,
) {
    var memberships by remember(library, account, book) { mutableStateOf(emptyList<LibraryClub>()) }
    LaunchedEffect(library, account, book) {
        memberships = try {
            library.session(account).reading(book)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            emptyList()
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.S)) {
        memberships.forEach { club ->
            ClubBookCard(club.name, "Reading this book", "Open discussion") {
                onOpenThread(ClubThreadTarget(club.id.toString(), null, null, account))
            }
        }
        TextButton(onClick = onStartClub) { Text("Read with a club") }
    }
}

@Composable
internal fun rememberClubHostingPermission(clubs: ClubsFacade): Boolean? {
    val account by clubs.account.collectAsState()
    val accountID = account?.id
    val permission by produceState<Boolean?>(initialValue = null, key1 = clubs, key2 = accountID) {
        value = null
        if (accountID != null) {
            value = try {
                clubs.canHostClubs().takeIf { clubs.account.value?.id == accountID }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                false
            }
        }
    }
    return permission.takeIf { accountID != null }
}

@Composable
private fun rememberLinkedClubs(clubs: ClubsFacade, bookKey: String): ClubBookState? {
    val account by clubs.account.collectAsState()
    val links by clubs.copyLinks.collectAsState()
    val linked = remember(links, bookKey) { clubLinksFor(bookKey, links) }
    val accountID = account?.id
    var state by remember(bookKey) { mutableStateOf<ClubBookState?>(null) }
    LaunchedEffect(accountID, linked) {
        state = null
        if (accountID == null || linked.isEmpty()) return@LaunchedEffect
        val summaries = mutableListOf<ClubBookSummary>()
        val unavailable = mutableListOf<ClubCopyLink>()
        for (link in linked) {
            try {
                val club = clubs.club(link.clubID)
                if (club.current?.id == link.readID) {
                    clubBookSummary(club, clubs.read(link.clubID, link.readID), accountID)?.let(summaries::add)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                unavailable += link
            }
        }
        state = ClubBookState(summaries, unavailable)
    }
    return state
}

@Composable
private fun ClubBookCard(title: String, detail: String, action: String, onOpen: () -> Unit) {
    val palette = Hearth.palette
    val eink = Hearth.eink
    val shape = RoundedCornerShape(if (eink.sharpCorners) 0.dp else Hearth.Radius.Inner)
    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = Hearth.Spacing.XL)
            .clip(shape)
            .background(palette.bgElevated)
            .border(if (eink.active) 1.5.dp else 1.dp, if (eink.active) palette.text else palette.hairline, shape)
            .padding(Hearth.Spacing.M)
            .testTag("detail-club-card"),
        verticalArrangement = Arrangement.spacedBy(Hearth.Spacing.XS),
    ) {
        Overline("Book club")
        Text(title, style = HearthText.Label, color = palette.text, maxLines = 2, overflow = TextOverflow.Ellipsis)
        Text(detail, style = HearthText.Caption, color = palette.textSecondary)
        QuietButton(action, onOpen)
    }
}

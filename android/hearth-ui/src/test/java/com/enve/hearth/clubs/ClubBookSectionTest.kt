package com.enve.hearth.clubs

import com.enve.engine.clubs.ClubAccount
import com.enve.engine.clubs.ClubCheckpoint
import com.enve.engine.clubs.ClubCompletion
import com.enve.engine.clubs.ClubCopyLink
import com.enve.engine.clubs.ClubDetails
import com.enve.engine.clubs.ClubRead
import com.enve.engine.clubs.ClubReadDetails
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ClubBookSectionTest {
    private val me = ClubAccount("me", "Reader")
    private val host = ClubAccount("host", "Host")
    private val read = ClubRead("read-1", "The Book")
    private val first = ClubCheckpoint("cp-1", "Part One", dueAt = 1_000L, sortOrder = 0)
    private val second = ClubCheckpoint("cp-2", "Part Two", sortOrder = 1)
    private val club = ClubDetails(
        id = "club-1", name = "Night Readers", ownerID = host.id, members = listOf(host, me),
        reads = listOf(read), activity = emptyList(), blockedIDs = emptyList(),
    )

    @Test
    fun linksMatchTheExactSavedBookKeyOnly() {
        val links = listOf(
            ClubCopyLink("club-1", "read-1", "connection-a:42"),
            ClubCopyLink("club-2", "read-2", "connection-b:42"),
        )

        assertEquals(listOf(links[0]), clubLinksFor("connection-a:42", links))
        assertTrue(clubLinksFor("LOCAL:42", links).isEmpty())
    }

    @Test
    fun summaryPointsAtTheNextUnfinishedCheckpointOfTheActiveRead() {
        val details = details(completed = listOf(first.id))

        val summary = clubBookSummary(club, details, me.id)!!

        assertEquals("Night Readers", summary.clubName)
        assertEquals(second, summary.next)
        assertEquals(ClubThreadTarget("club-1", "read-1", "cp-2"), summary.target)
        assertEquals("Next checkpoint: Part Two", clubCheckpointLine(summary))
    }

    @Test
    fun dueDateAppearsOnlyWhenTheCheckpointHasOne() {
        val summary = clubBookSummary(club, details(completed = emptyList()), me.id)!!

        assertEquals(first, summary.next)
        assertTrue(clubCheckpointLine(summary).startsWith("Next checkpoint: Part One · due "))
    }

    @Test
    fun otherMembersCompletionsDoNotAdvanceMyCheckpoint() {
        val details = ClubReadDetails(
            read, listOf(first, second), emptyList(),
            listOf(ClubCompletion(first.id, host.id)),
        )

        assertEquals(first, clubBookSummary(club, details, me.id)!!.next)
    }

    @Test
    fun finishedPlanFallsBackToTheGeneralDiscussion() {
        val summary = clubBookSummary(club, details(completed = listOf(first.id, second.id)), me.id)!!

        assertNull(summary.next)
        assertNull(summary.target.checkpointID)
        assertEquals("Reading plan complete", clubCheckpointLine(summary))
    }

    @Test
    fun closedOrReplacedReadsAreNotActive() {
        val closed = ClubReadDetails(read.copy(closedAt = 5L), listOf(first), emptyList(), emptyList())
        val movedOn = club.copy(reads = listOf(read.copy(closedAt = 5L), ClubRead("read-2", "Next Book")))

        assertNull(clubBookSummary(club.copy(reads = listOf(read.copy(closedAt = 5L))), closed, me.id))
        assertNull(clubBookSummary(movedOn, details(completed = emptyList()), me.id))
    }

    @Test
    fun checkpointOrderUsesTheReadingPlanOrder() {
        val reversed = details(completed = emptyList()).copy(checkpoints = listOf(second, first))
        assertEquals(first, clubBookSummary(club, reversed, me.id)!!.next)
    }

    @Test
    fun unreachedCheckpointThreadKeepsTheSpoilerGate() {
        val details = details(completed = listOf(first.id))

        val ahead = clubThread(details, me.id, second.id)
        val reached = clubThread(details, me.id, first.id)
        val general = clubThread(details, me.id, null)

        assertEquals(second, ahead.checkpoint)
        assertFalse(ahead.seen)
        assertTrue(reached.seen)
        assertNull(general.checkpoint)
        assertTrue(general.seen)
        assertEquals(read, ahead.read)
    }

    private fun details(completed: List<String>) = ClubReadDetails(
        read, listOf(first, second), emptyList(), completed.map { ClubCompletion(it, me.id) },
    )
}

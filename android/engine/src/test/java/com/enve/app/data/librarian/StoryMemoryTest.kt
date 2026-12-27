package com.enve.app.data.librarian

import com.enve.core.data.model.AppMediaType
import com.enve.core.data.model.HistorySession
import org.junit.Assert.*
import org.junit.Test

class StoryMemoryTest {
    private val book = LibrarianBookRef("77", "LOCAL", "home", "Mystery", null, "epub", 0.5)
    private val now = 500_000_000L
    private val recent = HistorySession("1", "77", book.stableId, "home", book.source, AppMediaType.EBOOK,
        now - 120_000, now - 60_000, 60, 0.1f, 0.5f)

    @Test fun timeAwayUsesOnlyMatchingReadingHistoryBeforeTheStop() {
        val others = listOf(recent.copy(bookId = "99"), recent.copy(connectionId = "away"),
            recent.copy(endProgress = 0.8f), recent.copy(endTimeMs = now + 100))
        assertEquals(ReturnWindow.NORMAL, returnWindow(lastReadingSession(book, others, 0.5, now), now))
        assertEquals(ReturnWindow.BRIEF, returnWindow(lastReadingSession(book, others + recent, 0.5, now), now))
        assertEquals(ReturnWindow.EXTENDED, returnWindow(recent, now + 300_000_000))
    }

    @Test fun typedQuestionsMatchTheButtonWithoutInterceptingSpecificQuestions() {
        for (q in listOf("What’s happened?", "Catch me up.", "What just happened?", "Where did I leave off?")) {
            assertEquals(LibrarianEvidence.Intent.RECAP, LibrarianEvidence.intent(q))
        }
        assertEquals(LibrarianEvidence.Intent.QUESTION, LibrarianEvidence.intent("What happened to the lighthouse?"))
    }

    @Test fun rejectsChangedActorsAndPreservesTheLastVisibleAction() {
        val text = "Mara unlocked the gate and set him free. Ivo could speak again. Mara went back to the boat."
        val chunk = EbookContextChunk("1", "a", null, "a.xhtml", 0, 0.0, 1.0, text)
        val passage = ReadingPassage(chunk, text, text.length, 0, text, "")
        val recap = StoryRecap.build(listOf(listOf(passage)), emptyList(), ReturnWindow.NORMAL)!!
        assertFalse(recap.accepts("Mara unlocked the gate and set her free. Mara went back to the boat."))
        assertFalse(recap.accepts("Mara unlocked the gate and could speak again. Mara went back to the boat."))
        assertTrue(recap.accepts("Mara unlocked the gate and set him free. Ivo could speak again."))
        val session = passage.clipped(text.indexOf("Ivo"), text.indexOf("Mara went"))!!
        assertEquals("Ivo could speak again.", session.excerpt)
        assertFalse(session.citation().locatorJson.contains("boat"))
    }

    @Test fun earlierGoalsAreSeparateFromTheSceneAndRewindsClipCitations() {
        val stop = "Mara opened the prison gate."
        val chunks = listOf(
            "Mara wanted to free her brother from the prison before sunrise.",
            "Ivo promised to steal the keys for Mara if she helped him first.",
            "Mara found the keys hidden in a coat. $stop Ivo betrayed Mara.",
        ).mapIndexed { index, text ->
            EbookContextChunk("$index", "book", "", "$index.xhtml", index, index / 3.0, (index + 1) / 3.0, text)
        }
        val groups = readingParts(chunks, LibrarianReadingAnchor("2.xhtml", stop, selected = true), 1.0)!!.groups
        val notes = groups.dropLast(1).map(ChapterMemory::read)
        assertEquals(0, notes.first().characters["Mara"])
        assertEquals(0, notes.last().summary)
        assertEquals(listOf(0), notes.last().events)
        val recap = StoryRecap.build(groups, notes, ReturnWindow.EXTENDED)!!
        assertTrue(recap.recent.endsWith(stop))
        assertTrue(recap.prompt.contains("brother"))
        assertFalse(recap.prompt.contains("betrayed"))
        assertFalse(recap.citations.any { it.locatorJson.contains("betrayed") })
        assertFalse(recap.accepts("Mara discovered the murder of Arthur at the lighthouse."))
        assertTrue(StoryRecap.build(groups, notes, ReturnWindow.BRIEF)!!.background.isEmpty())
    }
    @Test fun keepsAnOrderAndItsImmediateConsequence() {
        val scene = "“Open the gates!” the Captain shouted from the tower. Nobody moved."
        val answer = LocalRecap.tell(scene, ReturnWindow.NORMAL)
        assertTrue(answer.contains("Open the gates!"))
        assertTrue(answer.endsWith("Nobody moved."))
    }

    @Test fun onlyJoinsAnAccusationWithAnExplicitAdmission() {
        val claim = "“You’re a spy!” said Mara.\n"
        val admission = "“I am a spy!” said Ivo."
        val denial = "“I am no spy!” said Ivo."
        assertTrue(LocalRecap.tell(claim + admission, ReturnWindow.NORMAL).contains("Ivo admitted it"))
        assertFalse(LocalRecap.tell(claim + denial, ReturnWindow.NORMAL).contains("admitted"))
    }

    @Test fun tiesARefusalToAnExplicitProposal() {
        val reply = "“I refuse,” answered Mara."
        val offer = "“My proposal is simple. Will you marry me?” asked Ivo.\n"
        assertTrue(LocalRecap.tell(offer + reply, ReturnWindow.NORMAL).contains("marriage proposal"))
        assertFalse(LocalRecap.tell("“Accept my proposal,” said Ivo.\n" + reply, ReturnWindow.NORMAL).contains("marriage"))
    }
}

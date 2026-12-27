package com.enve.app.data.librarian

import org.junit.Assert.*
import org.junit.Test

class LibrarianEvidenceTest {
    private fun answer(text: String, question: String): String {
        val chunk = EbookContextChunk("a", "book", "Story", "a", 0, 0.0, 1.0, text)
        val context = BookContextRetriever.rankedContext(listOf(chunk), BookIntelligenceScope.BOOK_SO_FAR, 1.0, question)
        return context.extractiveReadingAnswer(question, "Basic Local").text
    }

    @Test fun rejectsConflatedEventsAndSwappedActors() {
        val evidence = listOf("Anne had been at Green Gables for a fortnight before Mrs. Lynde arrived to inspect her.",
            "Matthew and Marilla adopted a child.", "Diana saw an island in the brook.")
        assertFalse(LibrarianEvidence.supported("Anne arrived at Green Gables to inspect her.", evidence))
        assertFalse(LibrarianEvidence.supported("Anne adopted an island in the brook.", evidence))
        assertTrue(LibrarianEvidence.supported("Mrs. Lynde arrived to inspect Anne.", evidence))
    }

    @Test fun generatedAnswersCannotInventNamesOrMeetingDetails() {
        val evidence = listOf("Mara met Otto at the store on Monday while buying bread.")
        assertTrue(LibrarianEvidence.supported("Mara met Otto on Monday.", evidence))
        assertFalse(LibrarianEvidence.supported("Mara met Felix at the store on Monday while buying bread.", evidence))
        assertFalse(LibrarianEvidence.supported("Mara met Otto at the store on Friday.", evidence))
        assertFalse(LibrarianEvidence.supported("Mara met Otto at the station on Monday.", evidence))
        assertFalse(LibrarianEvidence.supported("ZORBAX", evidence))
    }

    @Test fun directQuestionsUseWholeWordsAndRejectUnknownPeople() {
        val text = "Mara said good morning. Alan was a doctor. The lantern was hidden in the gallery."
        assertTrue(answer(text, "Who is Alan?").contains("doctor"))
        assertEquals(INSUFFICIENT_READING_CONTEXT, answer(text, "Who is Lan?"))
        assertEquals(INSUFFICIENT_READING_CONTEXT, answer(text, "Where did Zorbax hide the lantern?"))
        assertEquals(INSUFFICIENT_READING_CONTEXT, answer(text, "How did Zorbax meet Mara?"))
    }

    @Test fun answersKeepTheExplanationAndTheReply() {
        val scene = "Matthew went to Bright River. We’re getting a little boy from an orphan asylum in Nova Scotia and he’s coming on the train tonight."
        assertTrue(answer(scene, "Why did Matthew go to Bright River?").contains("orphan asylum"))
        val letting = "Netherfield is taken by a young man of large fortune. “What is his name?”\n“Bingley.”"
        assertTrue(answer(letting, "Who rented Netherfield Park?").contains("Bingley"))
    }

    @Test fun promptsPullDifferentEvidenceAndAvoidResolvedQuestions() {
        val text = "Mara waved. Mara rescued Otto from the river. The missing ledger was still unexplained."
        assertTrue(answer(text, "Who was involved?").contains("rescued Otto"))
        assertTrue(answer(text, "Important details").contains("rescued Otto"))
        assertFalse(answer(text, "Important details").contains("waved"))
        assertTrue(answer(text, "Open threads").contains("ledger"))
        assertEquals(INSUFFICIENT_READING_CONTEXT, answer("$text Mara found out where the missing ledger was.", "Open threads"))
        assertEquals(INSUFFICIENT_READING_CONTEXT, answer("Otto opened the window but it was still cold.", "Open threads"))
    }

    @Test fun openThreadsIncludeTheQuestionsThemselves() {
        val scene = "What caused the man's death? Whose blood was on the floor? There was no sign of a struggle. These questions were unsolved."
        val result = answer(scene, "Open threads")
        assertTrue(result.contains("Whose blood"))
        assertTrue(result.contains("death"))
    }

    @Test fun summariesCoverTheWholeBookWithoutEditorialText() {
        val opening = "Mara discovered a sealed letter hidden behind a loose stone near the entrance to the library."
        val middle = (1..60).joinToString(" ") { "The birds flew above the hills." }
        val ending = "Otto confessed that he wrote the letter and gave up his claim to the estate."
        val text = "Preface\nSecret ending.\nCHAPTER I.\n$opening\n$middle\nCHAPTER II.\n$ending\n*** END OF THE PROJECT GUTENBERG EBOOK ***\nLicense terms."
        val result = answer(text, "Summarize the entire book")
        assertTrue(result.contains("sealed letter"))
        assertTrue(result.contains("confessed"))
        assertFalse(result.contains("Secret ending"))
        assertFalse(result.contains("License"))
    }
}

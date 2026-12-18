package com.enve.app.viewmodel

import com.enve.app.ui.screens.vocabularyExport
import com.enve.core.data.model.VocabEntry
import com.enve.core.data.vocab.SentenceExtractor
import com.enve.core.data.vocab.VocabStudyPlan
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VocabStudyPlanTest {
    private val word = VocabEntry("card", "book", "art", "Art is part of life.")

    @Test
    fun practiceMatchesTheFilteredListAndBook() {
        val selection = VocabSelection("LiFe", VocabStageFilter.REVIEWING, "en", "book")
        val review = word.copy(studyBox = 2, sourceLanguage = "EN")
        assertEquals(listOf(review), listOf(
            word, review, review.copy(bookStableId = "other"), review.copy(sourceLanguage = "fr"),
            review.copy(studyBox = 1), review.copy(studyBox = 5), review.copy(sentence = "art"),
        ).filter(selection::matches))
    }

    @Test
    fun hidesWholeWordsOnly() {
        assertEquals("____ is part of life.", word.maskedSentence)
        assertNull(word.copy(sentence = "Only part.").maskedSentence)
        assertNull(word.copy(sentence = "Art!").maskedSentence)
        assertEquals("The art was hers.", SentenceExtractor.enclosingSentence("We saw art. The ", "art", " was hers."))
    }

    @Test
    fun separatesJoinedParagraphsAroundTheSelection() {
        assertEquals("The river bank was muddy.", SentenceExtractor.enclosingSentence("We arrived.The river ", "bank", " was muddy.Upstream, a boat waited."))
    }

    @Test
    fun ankiExportCombinesRepeatedWordsAndPreservesFieldBoundaries() {
        val card = word.copy(sentence = "Art & life.", definitionSnapshot = "<form>\tof\nexpression")
        val second = word.copy(bookStableId = "b", word = "Art", sentence = "Her work.")
        val text = vocabularyExport(listOf(card, second), mapOf("book" to "One", "b" to "Two"))
        assertTrue(text.endsWith("art\t&lt;form&gt; of<br>expression<br>Art &amp; life.<br>One<hr>Her work.<br>Two\n"))
    }

    @Test
    fun exportsSeparateNotesForHomographsAcrossLanguages() {
        val cards = listOf(word.copy(sourceLanguage = "EN"), word.copy(sourceLanguage = "fr"))
        val text = vocabularyExport(cards, emptyMap())
        assertTrue("art [en]\t" in text && "art [fr]\t" in text)
    }

    @Test
    fun repeatedSessionsRespectLimitAndPrioritizeReviews() {
        val now = System.currentTimeMillis()
        val reviewed = word.copy(
            id = "reviewed", studyBox = 1, nextReviewAt = now + 86_400_000,
            firstReviewedAt = now, lastReviewedAt = now,
        )
        val entries = listOf(word, reviewed)
        val today = VocabStudyPlan(entries, 1, now)
        assertEquals(1, today.reviewedToday)
        assertTrue(today.queue(false).isEmpty())
        assertEquals(listOf(reviewed, word), VocabStudyPlan(entries, 1, now + 90_000_000).queue(false))
        val backlog = List(25) { reviewed.copy(id = it.toString(), nextReviewAt = now) }
        assertEquals(backlog.take(20), VocabStudyPlan(backlog + word, 10, now).queue(false))
    }
}

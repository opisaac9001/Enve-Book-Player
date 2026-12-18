package com.enve.app.ui.screens.reader

import com.enve.core.data.model.Chapter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LinkedAudioHandoffTest {
    private fun chapters(vararg titles: String) = titles.mapIndexed { index, title ->
        Chapter(index = index, title = title, startTime = index * 600L, endTime = (index + 1) * 600L)
    }

    @Test
    fun passagePreviewNamesTheAudioChapterAtTheSeekPosition() {
        val preview = LinkedAudioHandoff.passage(1_234.5678, "  It was\n a dark night. ", chapters("Opening", "Chapter 1", "Chapter 2"))
        assertEquals(LinkedHandoffPreview(1_234_568L, "Chapter 2", "It was a dark night.", chapterStart = false), preview)
        assertEquals("", LinkedAudioHandoff.passage(10.0, "x", emptyList()).chapter)
        assertEquals(0L, LinkedAudioHandoff.passage(-1.0, "x", emptyList()).positionMs)
    }

    @Test
    fun chapterFallbackMatchesNamesAcrossNumberingStyles() {
        val audio = chapters("Opening Credits", "Chapter 1: Arrival", "Chapter 2: The Storm", "Epilogue")
        assertEquals("Chapter 2: The Storm", LinkedAudioHandoff.matchingChapter("2. The Storm", audio)?.title)
        assertEquals("Chapter 1: Arrival", LinkedAudioHandoff.matchingChapter("Arrival", audio)?.title)
        assertEquals("Epilogue", LinkedAudioHandoff.matchingChapter("EPILOGUE", audio)?.title)
    }

    @Test
    fun chapterFallbackMatchesBareNumbersAndPicksTheFirstSplitPart() {
        val audio = chapters("01", "02 - Part 1", "02 - Part 2", "Chapter Three")
        assertEquals("02 - Part 1", LinkedAudioHandoff.matchingChapter("Chapter 2", audio)?.title)
        assertEquals("Chapter Three", LinkedAudioHandoff.matchingChapter("Chapter III: The Road", audio)?.title)
        assertEquals("01", LinkedAudioHandoff.matchingChapter("Chapter One", audio)?.title)
    }

    @Test
    fun chapterFallbackRefusesUnsafeMatches() {
        val audio = chapters("Interlude", "Chapter 4", "Interlude", "Part 2")
        assertNull(LinkedAudioHandoff.matchingChapter("Interlude", audio))
        assertNull(LinkedAudioHandoff.matchingChapter("Chapter 2", audio))
        assertNull(LinkedAudioHandoff.matchingChapter("  ", audio))
        assertNull(LinkedAudioHandoff.matchingChapter("One Last Thing", chapters("Chapter 1")))
        assertNull(LinkedAudioHandoff.matchingChapter("1. Arrival", chapters("1. Departure")))
    }

    @Test
    fun chapterStartPreviewSeeksToTheChapterBeginning() {
        val preview = LinkedAudioHandoff.chapterStart("Chapter 2", chapters("Chapter 1", " Chapter 2 "))
        assertEquals(LinkedHandoffPreview(600_000L, "Chapter 2", "", chapterStart = true), preview)
        assertNull(LinkedAudioHandoff.chapterStart("Chapter 9", chapters("Chapter 1")))
    }

    @Test
    fun timestampsFormatWithAndWithoutSeconds() {
        assertEquals("0:00", LinkedAudioHandoff.timestamp(-5))
        assertEquals("9:05", LinkedAudioHandoff.timestamp(545_999))
        assertEquals("1:02:03", LinkedAudioHandoff.timestamp(3_723_000))
        assertEquals("1h 2m", LinkedAudioHandoff.timestamp(3_723_000, seconds = false))
    }
}

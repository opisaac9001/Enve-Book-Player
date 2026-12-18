package com.enve.app.readium

import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReadBackSleepTest {
    private fun service(scope: kotlinx.coroutines.CoroutineScope, spoken: MutableList<Pair<String, String>>) =
        EbookTTSService(
            scope,
            speak = { text, id -> spoken.add(text to id); true },
            stopSpeech = {},
            onNavigate = {},
            onFailure = {},
        ).also { it.setReady(true) }

    @Test
    fun paragraphSleepPausesAfterTheCurrentParagraphAndResumesWithTheNext() = runBlocking {
        val spoken = mutableListOf<Pair<String, String>>()
        val tts = service(this, spoken)
        val paragraphs = listOf("First paragraph.", "Second paragraph.").iterator()
        tts.start { if (paragraphs.hasNext()) EbookTTSParagraph(paragraphs.next()) else null }
        yield()
        tts.setSleep(ReadBackSleep.Paragraph)
        tts.onDone(spoken.last().second)
        yield()

        assertEquals(1, spoken.size)
        assertTrue(tts.state.value.active)
        assertFalse(tts.state.value.playing)
        assertNull(tts.state.value.sleep)

        tts.resume()
        yield()
        assertEquals("Second paragraph.", spoken.last().first)
        tts.stop()
    }

    @Test
    fun chapterSleepIgnoresParagraphsWithoutChapterLocations() = runBlocking {
        val spoken = mutableListOf<Pair<String, String>>()
        val tts = service(this, spoken)
        val paragraphs = listOf("One.", "Two.").iterator()
        tts.start { if (paragraphs.hasNext()) EbookTTSParagraph(paragraphs.next()) else null }
        yield()
        tts.setSleep(ReadBackSleep.Chapters(1))
        tts.onDone(spoken.last().second)
        yield()

        assertEquals("Two.", spoken.last().first)
        assertTrue(tts.state.value.playing)
        assertEquals(ReadBackSleep.Chapters(1), tts.state.value.sleep)
        tts.stop()
    }

    @Test
    fun sleepIsIgnoredWhileReadBackIsInactive() {
        val tts = EbookTTSService(
            kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Unconfined),
            speak = { _, _ -> true },
            stopSpeech = {},
            onNavigate = {},
            onFailure = {},
        )
        tts.setSleep(ReadBackSleep.Paragraph)
        assertNull(tts.state.value.sleep)
    }
}

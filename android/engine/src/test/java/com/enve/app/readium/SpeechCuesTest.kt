package com.enve.app.readium

import com.enve.app.readium.pronunciation.PronunciationMatcher
import com.enve.app.readium.pronunciation.PronunciationRule
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SpeechCuesTest {
    private val settings = SpeechCues(
        boxes = SpeechCues.Mode.Speak,
        opening = "Begin",
        closing = "End",
        breaks = SpeechCues.Mode.Speak,
        line = "Break",
    )

    @Test
    fun legacyTuningDefaultsOffAndSavedCuesAreBounded() {
        val old = Json.decodeFromString(ReadBackTuning.serializer(), """{"sentencePauseMs":500}""")
        assertFalse(old.speechCues.active)
        val tuning = old.copy(speechCues = settings.copy(
            opening = "a".repeat(79) + "🍊",
            closing = "  ",
            line = "\n",
            boxPauseMs = -100,
            linePauseMs = 6000,
        )).sanitized()
        assertEquals(500, tuning.sentencePauseMs)
        assertEquals("a".repeat(79), tuning.speechCues.opening)
        assertEquals("", tuning.speechCues.closing)
        assertEquals("Line break", tuning.speechCues.line)
        assertEquals(250, tuning.speechCues.boxPauseMs)
        assertEquals(5000, tuning.speechCues.linePauseMs)
        val json = Json.encodeToString(ReadBackTuning.serializer(), tuning)
        assertEquals(tuning, Json.decodeFromString(ReadBackTuning.serializer(), json))
    }

    @Test
    fun importedBoxAndRepeatedLinesUseReadiumProgression() {
        val markup = SpeechMarkup.parse("""<html><body><p>Same<br/><br/><span class="story-quote">Same<br/>Final</span></p></body></html>""")
        assertNull(markup.match("Same", null))
        val plain = checkNotNull(markup.match("Same", 0.0))
        val quote = checkNotNull(markup.match("Same", 1.0 / 3))
        val final = checkNotNull(markup.match("Final", 2.0 / 3))
        assertNull(plain.box)
        assertNotNull(quote.box)
        assertEquals(quote.box, final.box)
        assertFalse(quote.single)
        assertFalse(quote.closes)
        assertTrue(final.single)
        assertTrue(final.closes)
    }

    @Test
    fun nativeQuoteGroupsNestedParagraphsAndKeepsWhitespaceOutside() {
        val markup = SpeechMarkup.parse("<blockquote><p>First</p><blockquote><p>Second</p></blockquote></blockquote><p>Outside</p>")
        val first = checkNotNull(markup.match("First", null))
        val second = checkNotNull(markup.match("Second", null))
        assertNotNull(first.box)
        assertEquals(first.box, second.box)
        assertTrue(second.closes)
        assertNull(markup.match("Outside", null)?.box)
    }

    @Test
    fun breaksCoalesceAndBoxCuesReplaceTheirSurroundingBreaks() {
        val line = EbookTTSParagraph("🌿 A\r\nB\n\nC", box = "quote")
        val other = EbookTTSParagraph("Other")
        val single = settings.copy(scope = SpeechCues.Scope.Single)
        val cues = single.plan(line.text, other, line)
        assertEquals(listOf("Begin", "Break", "End"), cues.map { it.phrase })
        assertEquals(line.text.indexOf("B"), cues[1].offset)
        assertTrue(settings.plan(other.text, line, other).isEmpty())
        val pauses = settings.copy(breaks = SpeechCues.Mode.Pause, scope = SpeechCues.Scope.Paragraph)
        assertEquals(line.text.indexOf("C"), pauses.plan(line.text, null, line).single { it.pauseMs > 0 }.offset)
        assertTrue(settings.plan(line.text, other, line.copy(literal = true)).isEmpty())
    }

    @Test
    fun speechOnlyPartsDoNotNavigateOrDistortPronunciationAndProgress() = runBlocking {
        val spoken = mutableListOf<Pair<String, String>>()
        val matcher = PronunciationMatcher(listOf(PronunciationRule(written = "Dr", spoken = "Doctor")))
        val service = EbookTTSService(
            this,
            speak = { text, id -> spoken += text to id; true },
            stopSpeech = {},
            onNavigate = { error("Cue navigation") },
            onFailure = { error(it) },
            pronounce = matcher::speak,
        ).apply { setReady(true); speechCues = settings.copy(opening = "Dr") }
        val paragraphs = listOf(EbookTTSParagraph("Dr Ada", box = "1"), EbookTTSParagraph("Next")).iterator()
        service.start { if (paragraphs.hasNext()) paragraphs.next() else null }
        yield()
        val opening = spoken.single().second
        service.onStart(opening)
        service.onRangeStart(opening, 1)
        assertEquals("", service.state.value.passage)
        service.onDone(opening)
        service.onStart(spoken.last().second)
        assertEquals("Dr Ada", service.state.value.passage)
        service.onDone(spoken.last().second)
        val closing = spoken.last().second
        service.onStart(closing)
        assertEquals("Dr Ada", service.state.value.passage)
        service.pause()
        service.onDone(closing)
        assertEquals(0, service.state.value.paragraph)
        service.resume()
        service.onDone(spoken.last().second)
        yield()
        assertEquals(listOf("Dr", "Doctor Ada", "End", "End", "Next"), spoken.map { it.first })
        service.stop()
    }
}

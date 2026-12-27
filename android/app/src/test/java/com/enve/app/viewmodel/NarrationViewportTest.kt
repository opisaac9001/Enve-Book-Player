package com.enve.app.viewmodel

import com.enve.app.data.reader.NarrationFollow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class NarrationViewportTest {
    private val sentence = NarrationBounds(430.0, 510.0)
    private val short = NarrationViewport(600.0, NarrationBounds(400.0, 800.0), sentence, null, true)

    @Test fun shortParagraphMovesOnceWhenItDoesNotFitBelowTheSentence() {
        assertEquals(0.0, short.target(NarrationFollow.SENTENCE).scrollDistance(short.height), 0.01)
        val paragraph = short.target(NarrationFollow.PARAGRAPH)
        assertEquals(300.0, paragraph.scrollDistance(short.height), 0.01)
        assertEquals(0.0, NarrationBounds(100.0, 500.0).scrollDistance(short.height), 0.01)
        assertNull(short.nextFraction())
    }

    @Test fun tallParagraphFallsBackToSpokenSentenceThenWord() {
        val tall = short.copy(paragraph = NarrationBounds(-180.0, 900.0))
        assertEquals(sentence, tall.target(NarrationFollow.PARAGRAPH))
        val long = tall.copy(sentence = tall.paragraph, word = NarrationBounds(700.0, 719.0))
        assertEquals(long.word, long.target(NarrationFollow.PARAGRAPH))
        assertEquals(long.word, long.target(NarrationFollow.SENTENCE))
    }

    @Test fun paragraphLengthAudioClipsAdvanceWithOverlapUntilTheLastLineIsVisible() {
        var line = NarrationBounds(0.0, 1900.0)
        var previous = -1.0
        repeat(3) {
            val viewport = short.copy(paragraph = line, sentence = line)
            val fraction = requireNotNull(viewport.nextFraction())
            check(fraction > previous)
            previous = fraction
            val delta = line.scrollDistance(viewport.height, fraction)
            check(delta > 0 && delta < viewport.height)
            line = NarrationBounds(line.top - delta, line.bottom - delta)
        }
        assertEquals(short.height, line.bottom, 0.01)
        assertNull(short.copy(sentence = line).nextFraction())
    }
}

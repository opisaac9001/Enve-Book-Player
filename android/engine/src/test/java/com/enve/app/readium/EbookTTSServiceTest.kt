package com.enve.app.readium

import com.enve.app.readium.pronunciation.PronunciationMatcher
import com.enve.app.readium.pronunciation.PronunciationRule
import com.enve.app.readium.pronunciation.SpokenText
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class EbookTTSServiceTest {
    private class Playback(
        scope: CoroutineScope,
        maxInputLength: Int = 4_000,
        holdsSpeech: Boolean = false,
        startTimeoutMs: Long? = null,
        pronounce: (String) -> SpokenText = { SpokenText(it) },
    ) {
        val spoken = mutableListOf<Pair<String, String>>()
        val prepared = mutableListOf<String>()
        val failures = mutableListOf<String>()
        var acceptsSpeech = true
        var stops = 0
        var resumes = 0
        val service = EbookTTSService(
            scope,
            speak = { text, id -> spoken.add(text to id); acceptsSpeech },
            stopSpeech = { stops++ },
            onNavigate = {},
            onFailure = failures::add,
            startTimeoutMs = { startTimeoutMs },
            maxInputLength = maxInputLength,
            prepareSpeech = prepared::add,
            pauseSpeech = { holdsSpeech },
            resumeSpeech = { resumes++; holdsSpeech },
            pronounce = pronounce,
        ).also { it.setReady(true) }

        fun start(vararg text: String) {
            val paragraphs = text.iterator()
            service.start { if (paragraphs.hasNext()) EbookTTSParagraph(paragraphs.next()) else null }
        }
    }

    @Test
    fun engineDeathBeforeStartKeepsThePassageForRetry() = runBlocking {
        val playback = Playback(this, startTimeoutMs = 20)
        playback.start("Remember this.", "Later.")
        kotlinx.coroutines.withTimeout(1000) {
            while (playback.failures.isEmpty()) kotlinx.coroutines.delay(5)
        }
        val service = playback.service
        assertFalse(service.state.value.playing)
        assertFalse(service.state.value.preparing)
        assertTrue(service.state.value.active)
        assertEquals(playback.failures.single(), service.state.value.failure)
        val previous = playback.spoken.single().second
        service.resume()
        assertEquals(null, service.state.value.failure)
        service.onStart(previous)
        assertTrue(service.state.value.preparing)
        service.onStart(playback.spoken.last().second)
        kotlinx.coroutines.delay(40)
        assertEquals(1, playback.failures.size)
        assertEquals(listOf("Remember this.", "Remember this."), playback.spoken.map { it.first })
        assertTrue(service.state.value.playing)
        service.stop()
    }

    @Test
    fun pauseDuringInitialContentLoadWaitsForExplicitResume() = runBlocking {
        val playback = Playback(this)
        val pending = CompletableDeferred<EbookTTSParagraph>()
        playback.service.start { pending.await() }
        yield()
        playback.service.pause()
        pending.complete(EbookTTSParagraph("First paragraph."))
        yield()

        assertTrue(playback.spoken.isEmpty())
        assertTrue(playback.service.state.value.active)
        assertFalse(playback.service.state.value.playing)
        playback.service.resume()
        assertEquals("First paragraph.", playback.spoken.single().first)
        playback.service.stop()
    }

    @Test
    fun resumeRetainsTheLastSpokenWordAndRejectsTheInterruptedCallback() = runBlocking {
        val playback = Playback(this)
        playback.start("First second third.", "Next paragraph.")
        yield()
        val firstId = playback.spoken.last().second
        playback.service.onStart(firstId)
        playback.service.onRangeStart(firstId, 6)
        playback.service.pause()
        playback.service.restart()
        assertEquals(1, playback.spoken.size)

        playback.service.resume()
        val resumedId = playback.spoken.last().second
        assertNotEquals(firstId, resumedId)
        assertEquals("second third.", playback.spoken.last().first)
        playback.service.onDone(firstId)
        assertEquals(0, playback.service.state.value.paragraph)
        assertTrue(playback.service.state.value.playing)
        playback.service.onDone(resumedId)
        yield()
        assertEquals("Next paragraph.", playback.spoken.last().first)
        playback.service.stop()
    }

    @Test
    fun pausedParagraphSkipsStayPausedAndResumeAtTheChosenParagraph() = runBlocking {
        val playback = Playback(this)
        playback.start("One.", "Two.", "Three.")
        yield()
        playback.service.pause()
        playback.service.next()
        yield()
        playback.service.next()
        yield()
        playback.service.previous()
        assertEquals(1, playback.spoken.size)
        assertEquals(1, playback.service.state.value.paragraph)
        assertFalse(playback.service.state.value.playing)
        playback.service.resume()
        assertEquals("Two.", playback.spoken.last().first)
        playback.service.stop()
    }

    @Test
    fun changingVoiceWhilePausedDoesNotLoseAnUnstartedUtterance() = runBlocking {
        val playback = Playback(this)
        playback.start("Still at the beginning.")
        yield()
        playback.service.pause()
        playback.service.restart()
        playback.service.resume()
        assertEquals(listOf("Still at the beginning.", "Still at the beginning."), playback.spoken.map { it.first })
        playback.service.stop()
    }

    @Test
    fun lateContentFromAStoppedSessionCannotReplaceTheCurrentBook() = runBlocking {
        val playback = Playback(this)
        val pending = CompletableDeferred<EbookTTSParagraph>()
        playback.service.start { withContext(NonCancellable) { pending.await() } }
        yield()
        playback.start("Current book.")
        yield()
        pending.complete(EbookTTSParagraph("Stale book."))
        yield()
        assertEquals(listOf("Current book."), playback.spoken.map { it.first })
        playback.service.stop()
    }

    @Test
    fun failedSynthesisCanResumeTheSamePassage() = runBlocking {
        val playback = Playback(this)
        playback.acceptsSpeech = false
        playback.start("Retry this passage.")
        yield()
        assertFalse(playback.service.state.value.playing)
        assertTrue(playback.failures.isNotEmpty())
        playback.acceptsSpeech = true
        playback.service.resume()
        assertEquals("Retry this passage.", playback.spoken.last().first)
        assertTrue(playback.service.state.value.playing)
        playback.service.stop()
    }

    @Test
    fun failedContentLoadCanBeRetriedWithoutADeadPlayButton() = runBlocking {
        val playback = Playback(this)
        var attempts = 0
        playback.service.start {
            if (attempts++ == 0) error("Temporary read failure")
            EbookTTSParagraph("Recovered passage.")
        }
        yield()
        assertFalse(playback.service.state.value.playing)
        playback.service.resume()
        yield()
        assertEquals("Recovered passage.", playback.spoken.single().first)
        playback.service.stop()
    }

    @Test
    fun aVoiceBecomingReadyCannotUnpausePendingSpeech() = runBlocking {
        val playback = Playback(this)
        playback.service.setReady(false)
        playback.start("Wait for the voice.")
        yield()
        playback.service.pause()
        playback.service.setReady(true)
        assertTrue(playback.spoken.isEmpty())
        playback.service.resume()
        assertEquals("Wait for the voice.", playback.spoken.single().first)
        playback.service.stop()
    }

    @Test
    fun longParagraphsKeepAllTextAndNeverSplitASurrogatePair() = runBlocking {
        val playback = Playback(this, maxInputLength = 12)
        val text = "abcdefghijk\uD83D\uDE42and a long paragraph with every word retained."
        playback.start(text)
        yield()
        repeat(30) {
            if (playback.service.state.value.active) {
                playback.service.onDone(playback.spoken.last().second)
                yield()
            }
        }
        assertFalse(playback.service.state.value.active)
        assertEquals(text, playback.spoken.joinToString("") { it.first })
        assertTrue(playback.spoken.all { it.first.length <= 12 && !it.first.last().isHighSurrogate() })
    }

    @Test
    fun longParagraphsBreakAtSentenceEndsAndPrepareTheNextChunk() = runBlocking {
        val playback = Playback(this, maxInputLength = 40)
        playback.start("One short sentence here. Then a second sentence follows on.")
        yield()
        assertEquals("One short sentence here. ", playback.spoken.single().first)
        assertEquals(listOf("Then a second sentence follows on."), playback.prepared)
        playback.service.onDone(playback.spoken.last().second)
        assertEquals("Then a second sentence follows on.", playback.spoken.last().first)
        playback.service.stop()
    }

    @Test
    fun heldPauseResumesTheSameUtteranceWithoutSpeakingAgain() = runBlocking {
        val playback = Playback(this, holdsSpeech = true)
        playback.start("Keep this utterance.")
        yield()
        val id = playback.spoken.single().second
        playback.service.onStart(id)
        val stopsBeforePause = playback.stops
        playback.service.pause()
        playback.service.pause()
        assertEquals(stopsBeforePause, playback.stops)
        assertFalse(playback.service.state.value.playing)

        playback.service.resume()
        assertEquals(1, playback.resumes)
        assertEquals(1, playback.spoken.size)
        playback.service.onStart(id)
        assertTrue(playback.service.state.value.playing)
        assertFalse(playback.service.state.value.preparing)
        playback.service.onDone(id)
        yield()
        assertFalse(playback.service.state.value.active)
    }

    @Test
    fun changingSettingsWhileHeldDiscardsTheHeldAudioAndStaysPaused() = runBlocking {
        val playback = Playback(this, holdsSpeech = true)
        playback.start("Change my voice.")
        yield()
        playback.service.pause()
        playback.service.restart()
        assertFalse(playback.service.state.value.playing)
        assertEquals(1, playback.spoken.size)

        playback.service.resume()
        assertEquals(0, playback.resumes)
        assertEquals(listOf("Change my voice.", "Change my voice."), playback.spoken.map { it.first })
        assertTrue(playback.service.state.value.playing)
        playback.service.stop()
    }

    @Test
    fun theNextParagraphIsLoadedAndPreparedBeforeTheCurrentOneEnds() = runBlocking {
        val playback = Playback(this)
        val paragraphs = listOf("First.", "Second.").iterator()
        var loads = 0
        playback.service.start {
            loads++
            if (paragraphs.hasNext()) EbookTTSParagraph(paragraphs.next()) else null
        }
        yield()
        yield()
        assertEquals(2, loads)
        assertEquals(listOf("Second."), playback.prepared)

        playback.service.onDone(playback.spoken.last().second)
        assertEquals("Second.", playback.spoken.last().first)
        assertEquals(1, playback.service.state.value.paragraph)
        assertEquals(2, loads)
        playback.service.stop()
    }

    @Test
    fun previousWhileTheNextParagraphLoadsStaysOnTheCurrentParagraph() = runBlocking {
        val playback = Playback(this)
        val second = CompletableDeferred<EbookTTSParagraph?>()
        var loads = 0
        playback.service.start { if (loads++ == 0) EbookTTSParagraph("First.") else second.await() }
        yield()
        playback.service.next()
        assertEquals(0, playback.service.state.value.paragraph)
        playback.service.previous()
        second.complete(EbookTTSParagraph("Second."))
        yield()
        assertEquals(0, playback.service.state.value.paragraph)
        assertEquals(listOf("First.", "First."), playback.spoken.map { it.first })

        playback.service.next()
        assertEquals(1, playback.service.state.value.paragraph)
        assertEquals("Second.", playback.spoken.last().first)
        playback.service.stop()
    }

    @Test
    fun aLookaheadThatFindsNoMoreTextEndsTheSessionWhenSpeechFinishes() = runBlocking {
        val playback = Playback(this)
        playback.start("Only paragraph.")
        yield()
        yield()
        playback.service.onDone(playback.spoken.single().second)
        assertFalse(playback.service.state.value.active)
        assertTrue(playback.failures.isEmpty())
    }

    private val nasa = PronunciationMatcher(listOf(PronunciationRule(written = "NASA", spoken = "Nasa space agency")))

    @Test
    fun pronunciationsAreSpokenWhileThePassageKeepsTheSourceText() = runBlocking {
        val playback = Playback(this, pronounce = nasa::speak)
        playback.start("NASA launched today.")
        yield()
        val id = playback.spoken.single().second
        assertEquals("Nasa space agency launched today.", playback.spoken.single().first)
        playback.service.onStart(id)
        assertEquals("NASA launched today.", playback.service.state.value.passage)
        playback.service.stop()
    }

    @Test
    fun chunksAreCutInSpokenTextAndMappedBackToSourceRanges() = runBlocking {
        val playback = Playback(this, maxInputLength = 20, pronounce = nasa::speak)
        playback.start("NASA launched today.")
        yield()
        val first = playback.spoken.single()
        assertEquals("Nasa space agency ", first.first)
        playback.service.onStart(first.second)
        assertEquals("NASA", playback.service.state.value.passage)

        playback.service.onDone(first.second)
        val second = playback.spoken.last()
        assertEquals("launched today.", second.first)
        playback.service.onStart(second.second)
        assertEquals("launched today.", playback.service.state.value.passage)
        playback.service.stop()
    }

    @Test
    fun literalParagraphsAreNeverRewritten() = runBlocking {
        val playback = Playback(this, pronounce = nasa::speak)
        val paragraphs = listOf(EbookTTSParagraph("NASA", literal = true)).iterator()
        playback.service.start { if (paragraphs.hasNext()) paragraphs.next() else null }
        yield()
        assertEquals("NASA", playback.spoken.single().first)
        playback.service.stop()
    }

    @Test
    fun refreshingPronunciationsResumesFromTheSameSourceWord() = runBlocking {
        var matcher = PronunciationMatcher.Empty
        val playback = Playback(this, pronounce = { matcher.speak(it) })
        playback.start("NASA launched today.")
        yield()
        val id = playback.spoken.single().second
        playback.service.onStart(id)
        playback.service.onRangeStart(id, 5)

        matcher = nasa
        playback.service.refreshPronunciations()
        assertEquals("launched today.", playback.spoken.last().first)
        playback.service.onStart(playback.spoken.last().second)
        assertEquals("launched today.", playback.service.state.value.passage)
        playback.service.stop()
    }

    @Test
    fun refreshingPronunciationsWhilePausedWaitsForResume() = runBlocking {
        var matcher = PronunciationMatcher.Empty
        val playback = Playback(this, pronounce = { matcher.speak(it) })
        playback.start("NASA launched today.")
        yield()
        playback.service.pause()
        matcher = nasa
        playback.service.refreshPronunciations()
        assertEquals(1, playback.spoken.size)

        playback.service.resume()
        assertEquals("Nasa space agency launched today.", playback.spoken.last().first)
        playback.service.stop()
    }
}

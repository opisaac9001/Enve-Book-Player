package com.enve.app.readium

import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ReadBackTuningTest {
    @Test
    fun speedsArePerEngineAndOnlyRememberedOnceForDefaults() {
        val tuning = ReadBackTuning()
            .withSpeed(SYSTEM_SPEECH_ENGINE, 1.5f)
            .rememberingSpeed(SYSTEM_SPEECH_ENGINE, 2f)
            .rememberingSpeed("KOKORO", 9f)

        assertEquals(1.5f, tuning.speed(SYSTEM_SPEECH_ENGINE))
        assertEquals(MAX_READ_BACK_SPEED, tuning.speed("KOKORO"))
        assertNull(tuning.speed("POCKET"))
    }

    @Test
    fun sanitizedClampsPausesAndBuffer() {
        val tuning = ReadBackTuning(sentencePauseMs = -5, ellipsisPauseMs = 99_999, narratorBuffer = 20, preservesPitch = false).sanitized()

        assertEquals(0, tuning.sentencePauseMs)
        assertEquals(MAX_SPEECH_PAUSE_MS, tuning.ellipsisPauseMs)
        assertEquals(MAX_NARRATOR_BUFFER, tuning.narratorBuffer)
        assertEquals(false, tuning.preservesPitch)
    }

    @Test
    fun sentenceAndEllipsisPausesSplitSpeechAndWaitBeforeContinuing() = runBlocking {
        val spoken = mutableListOf<Pair<String, String>>()
        val service = EbookTTSService(
            this,
            speak = { text, id -> spoken.add(text to id); true },
            stopSpeech = {},
            onNavigate = {},
            onFailure = {},
        ).apply {
            pauses = SpeechPauses(sentenceMs = 60, ellipsisMs = 30)
            setReady(true)
        }
        var pending = true
        service.start { if (pending) { pending = false; EbookTTSParagraph("Wait… then go. Mr. Vale said e.g. nothing. Done!") } else null }
        yield()

        assertEquals(listOf("Wait… "), spoken.map { it.first })
        service.onDone(spoken.last().second)
        assertEquals(1, spoken.size)
        delay(80)
        assertEquals("then go. ", spoken.last().first)
        service.onDone(spoken.last().second)
        delay(100)
        assertEquals("Mr. Vale said e.g. nothing. ", spoken.last().first)
        service.pause()
        service.stop()
    }

    @Test
    fun pausingDuringASilenceGapResumesAtTheNextSentence() = runBlocking {
        val spoken = mutableListOf<Pair<String, String>>()
        val service = EbookTTSService(
            this,
            speak = { text, id -> spoken.add(text to id); true },
            stopSpeech = {},
            onNavigate = {},
            onFailure = {},
        ).apply {
            pauses = SpeechPauses(sentenceMs = 200)
            setReady(true)
        }
        var pending = true
        service.start { if (pending) { pending = false; EbookTTSParagraph("First one. Second one.") } else null }
        yield()
        service.onDone(spoken.last().second)
        service.pause()
        delay(250)
        assertEquals(1, spoken.size)
        service.resume()

        assertEquals("Second one.", spoken.last().first)
        service.stop()
    }

    @Test
    fun narratorBufferPreparesSeveralChunksAhead() = runBlocking {
        val prepared = mutableListOf<String>()
        val service = EbookTTSService(
            this,
            speak = { _, _ -> true },
            stopSpeech = {},
            onNavigate = {},
            onFailure = {},
            maxInputLength = 12,
            prepareSpeech = prepared::add,
        ).apply {
            prepareAhead = 3
            setReady(true)
        }
        var pending = true
        service.start { if (pending) { pending = false; EbookTTSParagraph("aaaa bbbb cccc dddd eeee ffff gggg") } else null }
        yield()

        assertEquals(3, prepared.size)
        service.stop()
    }
}

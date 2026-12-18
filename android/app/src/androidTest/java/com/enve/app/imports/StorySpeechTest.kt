package com.enve.app.imports

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.enve.app.readium.EbookTTSParagraph
import com.enve.app.readium.EbookTTSService
import com.enve.app.readium.ReadBackSleep
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.readium.r2.shared.publication.Locator
import org.readium.r2.shared.util.Url
import org.readium.r2.shared.util.mediatype.MediaType

@RunWith(AndroidJUnit4::class)
class StorySpeechTest {
    @Test fun handoffUsesSpokenSentenceAndTimerStopsAtTheNextChapter() = runBlocking<Unit> {
        val spoken = mutableListOf<String>()
        val tts = EbookTTSService(this,
            speak = { _, id -> spoken.add(id); true },
            stopSpeech = {}, onNavigate = {}, onFailure = {},
        )
        tts.setReady(true)
        val text = "Arden looked around. The lantern was still lit."
        val paragraphs = listOf(
            EbookTTSParagraph(text, Locator(checkNotNull(Url("first.xhtml")), MediaType.XHTML)),
            EbookTTSParagraph("Next chapter.", Locator(checkNotNull(Url("second.xhtml")), MediaType.XHTML)),
        ).iterator()
        tts.start { if (paragraphs.hasNext()) paragraphs.next() else null }
        yield()
        tts.onStart(spoken.last())
        tts.onRangeStart(spoken.last(), text.indexOf("lantern"))
        assertEquals("The lantern was still lit.", tts.narrationAnchor()?.text?.highlight)
        tts.setSleep(ReadBackSleep.Chapters(1))
        tts.onDone(spoken.last())
        yield()
        assertFalse(tts.state.value.playing)
        assertNull(tts.state.value.sleep)
        assertEquals(1, spoken.size)
        tts.resume()
        yield()
        assertEquals("Next chapter.", tts.narrationAnchor()?.text?.highlight)
        tts.stop()
    }
}

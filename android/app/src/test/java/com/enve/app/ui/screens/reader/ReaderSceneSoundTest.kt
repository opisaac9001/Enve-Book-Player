package com.enve.app.ui.screens.reader

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReaderSceneSoundTest {
    @Test
    fun streamLinksRequirePublicUnsignedHttps() {
        assertEquals(
            ReaderStreamLink.Accepted("https://radio.example.com/rain.mp3", "radio.example.com"),
            checkReaderStreamLink("  https://radio.example.com/rain.mp3 "),
        )
        assertTrue(checkReaderStreamLink("https://radio.example.com/live?format=mp3") is ReaderStreamLink.Accepted)
        listOf(
            "http://radio.example.com/rain.mp3",
            "https://user:pass@radio.example.com/rain.mp3",
            "https://192.168.1.4/rain.mp3",
            "https://nas.local/rain.mp3",
            "https://media/rain.mp3",
            "https://[::1]/rain.mp3",
            "https://cdn.example.com/rain.mp3?X-Amz-Signature=abc",
            "https://cdn.example.com/rain.mp3?token=abc",
            "not a link",
        ).forEach { assertTrue(it, checkReaderStreamLink(it) is ReaderStreamLink.Rejected) }
    }

    @Test
    fun localNetworkHostsCoverPrivateRanges() {
        listOf("localhost", "10.0.0.2", "172.20.1.1", "127.0.0.1", "169.254.3.3", "100.70.0.1", "fd12::1", "fe80::1", "box.lan")
            .forEach { assertTrue(it, isLocalNetworkHost(it)) }
        listOf("8.8.8.8", "172.32.0.1", "example.com", "2606:4700::1111", "1.2.3")
            .forEach { assertFalse(it, isLocalNetworkHost(it)) }
    }

    @Test
    fun startersDefaultToTheirBundledSoundsUntilEdited() {
        val settings = ReaderSceneSoundSettings()
        val rainy = ReaderSceneKeys.starter(ReaderStarterScene.RAINY_EVENING)
        assertEquals(ReaderBundledSound.RAIN.sourceId, settings.binding(rainy).sourceId)
        assertNull(settings.binding(ReaderSceneKeys.starter(ReaderStarterScene.QUIET_STUDY)).sourceId)
        assertNull(settings.binding(ReaderSceneKeys.profile("p1")).sourceId)
        val edited = settings.binding(rainy, ReaderSceneSoundBinding(ReaderBundledSound.OCEAN.sourceId, 0.4f))
        assertEquals(ReaderSceneSoundBinding(ReaderBundledSound.OCEAN.sourceId, 0.4f), edited.binding(rainy))
        assertEquals(ReaderBundledSound.OCEAN.weather, edited.source(edited.binding(rainy).sourceId)?.weather)
    }

    @Test
    fun removingAStreamClearsScenesThatUsedIt() {
        val stream = ReaderSoundStream("s1", "Radio", "https://radio.example.com/live")
        val settings = ReaderSceneSoundSettings(streams = listOf(stream))
            .binding(ReaderSceneKeys.profile("p1"), ReaderSceneSoundBinding(stream.sourceId, 0.6f))
        assertTrue(settings.source(stream.sourceId)!!.remote)
        val removed = settings.removingStream("s1")
        assertTrue(removed.streams.isEmpty())
        assertEquals(ReaderSceneSoundBinding(null, 0.6f), removed.binding(ReaderSceneKeys.profile("p1")))
        assertNull(removed.source(stream.sourceId))
    }

    @Test
    fun importedFilesAreLocalAndRemovingClearsScenes() {
        val file = ReaderSoundFile("f1", "Cabin", "/data/profile/files/reader-sounds/f1")
        val key = ReaderSceneKeys.profile("p1")
        val settings = ReaderSceneSoundSettings(files = listOf(file)).binding(key, ReaderSceneSoundBinding(file.sourceId, 0.5f))
        val source = settings.source(file.sourceId)!!
        assertFalse(source.remote)
        assertTrue(source.imported)
        assertEquals("file:///data/profile/files/reader-sounds/f1", source.uri)
        assertFalse(settings.source(ReaderBundledSound.FIRE.sourceId)!!.imported)
        val removed = settings.removingFile("f1")
        assertTrue(removed.files.isEmpty())
        assertEquals(ReaderSceneSoundBinding(null, 0.5f), removed.binding(key))
    }

    @Test
    fun importedFileNamesAndLimits() {
        assertEquals("Night rain", readerSoundFileName("  Night rain.mp3"))
        assertEquals("My sound", readerSoundFileName(null))
        assertEquals("My sound", readerSoundFileName(".ogg"))
        assertEquals(40, readerSoundFileName("x".repeat(80) + ".m4a").length)
        assertNull(readerSoundImportProblem(0, null))
        assertNull(readerSoundImportProblem(MAX_READER_SOUND_FILES - 1, MAX_READER_SOUND_FILE_BYTES))
        assertTrue(readerSoundImportProblem(MAX_READER_SOUND_FILES, 10L) != null)
        assertTrue(readerSoundImportProblem(0, MAX_READER_SOUND_FILE_BYTES + 1) != null)
    }

    @Test
    fun settingsWithoutFilesStillDecode() {
        val json = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }
        val decoded = json.decodeFromString(ReaderSceneSoundSettings.serializer(), """{"volume":0.3,"streams":[]}""")
        assertTrue(decoded.files.isEmpty())
        assertEquals(0.3f, decoded.volume)
    }

    @Test
    fun forgettingASceneDisablesItsSuggestion() {
        val key = ReaderSceneKeys.profile("p1")
        val settings = ReaderSceneSoundSettings(suggestion = ReaderSceneSuggestion(enabled = true, sceneKey = key, lastOfferedEpochDay = 9))
            .binding(key, ReaderSceneSoundBinding(ReaderBundledSound.FIRE.sourceId))
        val forgotten = settings.forgettingScene(key)
        assertFalse(key in forgotten.bindings)
        assertFalse(forgotten.suggestion.enabled)
        assertEquals(9L, forgotten.suggestion.lastOfferedEpochDay)
    }

    @Test
    fun sceneKeysRoundTrip() {
        assertEquals(ReaderStarterScene.FIRELIGHT, ReaderSceneKeys.starterOf(ReaderSceneKeys.starter(ReaderStarterScene.FIRELIGHT)))
        assertEquals("abc", ReaderSceneKeys.profileIdOf(ReaderSceneKeys.profile("abc")))
        assertNull(ReaderSceneKeys.starterOf(ReaderSceneKeys.profile("abc")))
        assertNull(ReaderSceneKeys.profileIdOf("starter:FIRELIGHT"))
    }

    @Test
    fun suggestionIsDueOncePerDayAfterItsTime() {
        val suggestion = ReaderSceneSuggestion(enabled = true, minuteOfDay = 20 * 60)
        assertFalse(suggestion.isDue(19 * 60 + 59, 100))
        assertTrue(suggestion.isDue(20 * 60, 100))
        assertFalse(suggestion.copy(lastOfferedEpochDay = 100).isDue(21 * 60, 100))
        assertTrue(suggestion.copy(lastOfferedEpochDay = 99).isDue(21 * 60, 100))
        assertFalse(suggestion.copy(enabled = false).isDue(21 * 60, 100))
    }

    @Test
    fun ambientGainDucksUnderSpeechAndFadesAtSleep() {
        assertEquals(0.4f, readerAmbientGain(0.5f, 0.8f, speaking = false, sleepScale = 1f), 0.0001f)
        assertEquals(0.4f * READER_SPEECH_DUCK, readerAmbientGain(0.5f, 0.8f, speaking = true, sleepScale = 1f), 0.0001f)
        assertEquals(1f, readerSleepScale(null))
        assertEquals(1f, readerSleepScale(READER_SLEEP_FADE_MS * 2))
        assertEquals(0.5f, readerSleepScale(READER_SLEEP_FADE_MS / 2), 0.0001f)
        assertEquals(0f, readerSleepScale(0L))
        assertEquals(0f, readerAmbientGain(1f, 1f, speaking = false, sleepScale = readerSleepScale(0L)))
    }

    @Test
    fun sleepLabelRoundsUp() {
        assertEquals("Stops in 45 s", readerSleepLabel(44_200L))
        assertEquals("Stops in 2 min", readerSleepLabel(61_000L))
        assertEquals("Stops in 15 min", readerSleepLabel(15 * 60_000L))
    }

    @Test
    fun pageTurnsClassifyAndScaleWithSpeed() {
        assertNull(readerPageTurn(0))
        assertEquals(ReaderPageTurn.SINGLE, readerPageTurn(-1))
        assertEquals(ReaderPageTurn.RIFFLE, readerPageTurn(5))
        assertEquals(0f, readerRustleSpeed(5_000L))
        assertEquals(1f, readerRustleSpeed(50L))
        assertTrue(readerRustleSpeed(400L) in 0.01f..0.99f)
        assertEquals(3, readerRiffleFlips(2))
        assertEquals(14, readerRiffleFlips(-300))
    }

    @Test
    fun synthesizedRustlesAreAudibleBoundedAndDeterministic() {
        val slow = synthesizeRustle(22_050, 0f, 7L)
        val fast = synthesizeRustle(22_050, 1f, 7L)
        assertTrue(fast.size < slow.size)
        assertArrayEquals(slow, synthesizeRustle(22_050, 0f, 7L))
        assertTrue(slow.any { it.toInt() != 0 })
        val riffle = synthesizeRiffle(22_050, 10, 3L)
        assertTrue(riffle.size > slow.size)
        assertTrue(riffle.all { kotlin.math.abs(it.toInt()) <= Short.MAX_VALUE * 0.7f + 1 })
    }

    @Test
    fun pageTrackerIgnoresOpeningReflowAndSilentStates() {
        val tracker = ReaderPageTurnTracker()
        assertNull(tracker.observe(40, 300, "a", tracking = true, audible = true, nowMs = 0L))
        assertNull(tracker.observe(41, 300, "a", tracking = true, audible = true, nowMs = 1_000L))
        assertEquals(1, tracker.observe(42, 300, "a", tracking = true, audible = true, nowMs = 2_000L))
        assertEquals(-12, tracker.observe(30, 300, "a", tracking = true, audible = true, nowMs = 3_000L))
        assertNull(tracker.observe(31, 300, "a", tracking = true, audible = false, nowMs = 4_000L))
        assertNull(tracker.observe(50, 320, "b", tracking = true, audible = true, nowMs = 5_000L))
        assertNull(tracker.observe(51, 320, "b", tracking = true, audible = true, nowMs = 6_000L))
        assertEquals(1, tracker.observe(52, 320, "b", tracking = true, audible = true, nowMs = 7_000L))
        assertNull(tracker.observe(53, 320, "b", tracking = false, audible = true, nowMs = 8_000L))
        assertNull(tracker.observe(60, 320, "b", tracking = true, audible = true, nowMs = 9_000L))
    }

    @Test
    fun glimpseFadesInHoldsAndFadesOut() {
        assertEquals(0f, readerGlimpseAlpha(0f))
        assertEquals(1f, readerGlimpseAlpha(0.4f))
        assertTrue(readerGlimpseAlpha(0.9f) in 0.01f..0.99f)
        assertEquals(0f, readerGlimpseAlpha(1f))
    }
}

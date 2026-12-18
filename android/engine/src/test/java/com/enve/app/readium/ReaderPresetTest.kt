package com.enve.app.readium

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReaderPresetTest {
    @Test
    fun recognisesExplicitAuthorNotesOnly() {
        assertTrue(ReaderPresetAuthorNotes.isAuthorNote("A/N: Thanks for reading!"))
        assertTrue(ReaderPresetAuthorNotes.isAuthorNote("Author's Note — next chapter is late."))
        assertTrue(ReaderPresetAuthorNotes.isAuthorNote("**Authors notes** patreon is up"))
        assertTrue(ReaderPresetAuthorNotes.isAuthorNote("(T/N: a pun in the original)"))
        assertTrue(ReaderPresetAuthorNotes.isAuthorNote("Translator’s note: honorifics kept."))
        assertFalse(ReaderPresetAuthorNotes.isAuthorNote("The author noted the rain."))
        assertFalse(ReaderPresetAuthorNotes.isAuthorNote("Anna walked home."))
        assertFalse(ReaderPresetAuthorNotes.isAuthorNote("She left an author's note on the desk."))
    }

    @Test
    fun silencedNoteSpeaksNothingAndKeepsSourceOffsets() {
        val note = "A/N: see you next week"
        val spoken = ReaderPresetAuthorNotes.silenced(note)
        assertEquals("", spoken.text)
        assertEquals(note, spoken.source)
        assertEquals(note.length, spoken.sourceOffset(0))
        assertEquals(0, spoken.sourceOffset(0, end = true))
        assertEquals(0, spoken.spokenOffset(note.length))
    }

    @Test
    fun presetsSaveReplaceAndDeleteByProfileId() {
        val night = ReaderPresetSpeech(voice = "en-gb-x-1", skipAuthorNotes = true)
        val day = ReaderPresetSpeech(narratorPack = "POCKET", narratorVoice = "alba")
        val saved = ReaderPresets().saving("night", night).saving("day", day).saving("night", night.copy(voice = "en-us-x-2"))
        assertEquals(setOf("night", "day"), saved.speech.keys)
        assertEquals("en-us-x-2", saved.speech.getValue("night").voice)
        assertEquals(setOf("day"), saved.deleting("night").speech.keys)
    }

    @Test
    fun presetsRoundTripAndTolerateUnknownFields() {
        val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
        val presets = ReaderPresets(skipAuthorNotes = true).saving("p", ReaderPresetSpeech(voice = "v"))
        val encoded = json.encodeToString(ReaderPresets.serializer(), presets)
        assertEquals(presets, json.decodeFromString(ReaderPresets.serializer(), encoded))
        val future = """{"skipAuthorNotes":false,"speech":{"p":{"voice":"v","pitch":1.2}},"extra":1}"""
        assertEquals("v", json.decodeFromString(ReaderPresets.serializer(), future).speech.getValue("p").voice)
    }
}

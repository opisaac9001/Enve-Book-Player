package com.enve.app.ui.screens.reader

import com.enve.app.data.reader.ReaderFont
import com.enve.app.data.reader.ReaderPreferences
import com.enve.app.data.reader.ReaderStudioProfile
import com.enve.app.data.reader.ReaderStudioTheme
import com.enve.app.data.reader.ReaderTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReaderSceneTest {
    private val reading = ReaderPreferences(
        theme = ReaderTheme.LIGHT,
        scroll = true,
        readAloudSyncOffsetMs = 250,
        volumeButtonNavigation = false,
    )

    @Test
    fun startersChangeAppearanceButKeepLayoutAndNavigation() {
        ReaderStarterScene.entries.forEach { scene ->
            val applied = scene.applied(reading)
            assertTrue(applied.scroll)
            assertEquals(250, applied.readAloudSyncOffsetMs)
            assertEquals(false, applied.volumeButtonNavigation)
        }
        assertEquals(ReaderFont.LITERATA, ReaderStarterScene.RAINY_EVENING.applied(reading).font)
        assertEquals(ReaderTheme.SEPIA, ReaderStarterScene.FIRELIGHT.applied(reading).theme)
    }

    @Test
    fun startersClearCustomThemeAndFont() {
        val custom = reading.copy(
            customFontName = "Mine",
            studio = reading.studio.copy(customTheme = ReaderStudioTheme(name = "Night", text = 0, background = 0, accent = 0)),
        )
        val applied = ReaderStarterScene.QUIET_STUDY.applied(custom)
        assertNull(applied.customFontName)
        assertNull(applied.studio.customTheme)
    }

    @Test
    fun chainedPreviewsRevertToTheFirstOriginal() {
        val first = ReaderScenePreview.starter(ReaderStarterScene.FIRELIGHT, reading, null)
        val second = ReaderScenePreview.starter(ReaderStarterScene.QUIET_STUDY, first.candidate, first)
        assertEquals(reading, second.original)
        val profile = ReaderStudioProfile(name = "Mine", preferences = ReaderPreferences(fontSize = 1.3f))
        val third = ReaderScenePreview.saved(profile, second.candidate, second)
        assertEquals(reading, third.original)
        assertEquals(1.3f, third.candidate.fontSize)
        assertEquals(250, third.candidate.readAloudSyncOffsetMs)
    }

    @Test
    fun changesDescribeOnlyDifferences() {
        val same = ReaderScenePreview("Same", reading, reading)
        assertTrue(same.changes.isEmpty())
        val font = ReaderScenePreview("Font", reading, reading.copy(font = ReaderFont.LEXEND, fontSize = 1.2f))
        assertEquals(listOf("font", "text size"), font.changes)
    }

    @Test
    fun samplerUsesSelectionCollapsedOrFallback() {
        assertEquals(READER_SAMPLER_FALLBACK, readerSamplerText("   "))
        assertEquals("One two", readerSamplerText(" One\n\n two "))
        assertEquals(320, readerSamplerText("a".repeat(500)).length)
    }

    @Test
    fun missingGlyphsAreDistinctAndSkipWhitespace() {
        val missing = missingGlyphs("Ωa Ω\n😀") { it == "a" }
        assertEquals(listOf("Ω", "😀"), missing)
    }
}

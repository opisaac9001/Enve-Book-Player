package com.enve.app.viewmodel

import com.enve.app.data.reader.ReaderPreferences
import com.enve.app.data.reader.ReaderRulerSettings
import com.enve.app.data.reader.ReaderStudioSettings
import com.enve.app.data.reader.ReaderStudioTheme
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StudioPreferenceChangeTest {
    private val base = ReaderPreferences()

    @Test
    fun overlayAndCssChangesAreStudioOnly() {
        val changed = base.copy(
            studio = ReaderStudioSettings(ruler = ReaderRulerSettings(enabled = true), customCss = "p { margin: 0; }"),
        )
        assertTrue(isStudioOnlyPreferenceChange(base, changed))
    }

    @Test
    fun customThemeChangeResubmitsReaderPreferences() {
        val theme = ReaderStudioTheme(name = "Dusk", text = 0xEEEEEE, background = 0x202020, accent = 0xF5921A)
        assertFalse(isStudioOnlyPreferenceChange(base, base.copy(studio = ReaderStudioSettings(customTheme = theme))))
    }

    @Test
    fun weightChangeIsNotStudioOnly() {
        assertFalse(isStudioOnlyPreferenceChange(base, base.copy(fontWeight = 1.5f)))
    }
}

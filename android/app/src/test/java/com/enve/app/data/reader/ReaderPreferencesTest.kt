package com.enve.app.data.reader

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.readium.r2.navigator.preferences.ColumnCount
import org.readium.r2.shared.ExperimentalReadiumApi

@OptIn(ExperimentalReadiumApi::class)
class ReaderPreferencesTest {
    @Test
    fun popupFootnotesDefaultOnAndRetainOptOut() {
        val json = kotlinx.serialization.json.Json
        val serializer = ReaderPreferences.serializer()
        val previous = json.decodeFromString(serializer, "{}")
        assertTrue(previous.popupFootnotes)
        val encoded = json.encodeToString(serializer, previous.copy(popupFootnotes = false))
        assertEquals(false, json.decodeFromString(serializer, encoded).popupFootnotes)
    }

    @Test
    fun supportsLargeAccessibilityFontScale() {
        val preferences = ReaderPreferences(fontSize = MAX_READER_FONT_SCALE)

        assertEquals(4.0f, preferences.fontSize, 0.0f)
        assertTrue(MAX_READER_FONT_SCALE > 2.0f)
    }

    @Test
    fun preservesUserColumnPreferenceOnStandardDisplays() {
        assertEquals(
            ColumnCount.TWO,
            ReaderColumns.TWO.toReadiumColumnCount(einkActive = false),
        )
    }

    @Test
    fun forcesSingleColumnWhenEinkOptimizationsAreActive() {
        assertEquals(
            ColumnCount.ONE,
            ReaderColumns.TWO.toReadiumColumnCount(einkActive = true),
        )
    }

}

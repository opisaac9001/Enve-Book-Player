package com.enve.app.data.reader

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RecentPlacesTest {
    private fun place(progression: Double, savedAt: Long = 1L, locator: String = "{\"href\":\"ch.xhtml\"}") =
        ReaderPlace(locatorJson = locator, progression = progression, label = "Chapter", savedAt = savedAt)

    @Test
    fun smallMovesAreNotRemembered() {
        assertNull(RecentPlaces.remember(emptyList(), place(0.40), destination = 0.405))
    }

    @Test
    fun jumpsWithUnknownDestinationAreRemembered() {
        assertEquals(listOf(0.40), RecentPlaces.remember(emptyList(), place(0.40), destination = null)?.map { it.progression })
    }

    @Test
    fun theLeavingPlaceIsFirstAndReplacesNearbyEntries() {
        val existing = listOf(place(0.20), place(0.401), place(0.70))
        val result = RecentPlaces.remember(existing, place(0.40, savedAt = 2L), destination = 0.90)
        assertEquals(listOf(0.40, 0.20, 0.70), result?.map { it.progression })
        assertEquals(2L, result?.first()?.savedAt)
    }

    @Test
    fun theDestinationIsDroppedFromHistory() {
        val existing = listOf(place(0.20), place(0.70))
        val result = RecentPlaces.remember(existing, place(0.40), destination = 0.701)
        assertEquals(listOf(0.40, 0.20), result?.map { it.progression })
    }

    @Test
    fun historyKeepsTheNewestEightPlaces() {
        val existing = (1..RecentPlaces.LIMIT).map { place(it / 10.0) }
        val result = RecentPlaces.remember(existing, place(0.95), destination = 0.0)
        assertEquals(RecentPlaces.LIMIT, result?.size)
        assertEquals(0.95, result?.first()?.progression)
        assertEquals(0.7, result?.last()?.progression)
    }

    @Test
    fun sanitizedDropsCorruptEntries() {
        val places = listOf(
            place(0.5),
            place(-0.1),
            place(1.5),
            place(0.3, savedAt = 0L),
            place(0.2, locator = " "),
        ) + (1..10).map { place(it / 20.0) }
        val clean = RecentPlaces.sanitized(places)
        assertEquals(RecentPlaces.LIMIT, clean.size)
        assertEquals(0.5, clean.first().progression, 0.0)
    }
}

package com.enve.hearth.design

import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CoverTransitionTest {
    @Test
    fun bookAndPlayerJourneysNeverShareAKey() {
        assertNotEquals(bookCoverFlightKey("abs:42"), playerCoverFlightKey("abs:42"))
    }

    @Test
    fun flightOnlyBindsTheCoverItWasOpenedFor() {
        val flight = CoverFlight("book:abs:42", "https://example.test/cover.jpg", "Dune", CoverFlightRole.Source(visible = true))
        assertTrue(flight.matches("https://example.test/cover.jpg", "Dune"))
        assertFalse(flight.matches("https://example.test/cover.jpg", null))
        assertFalse(flight.matches("https://example.test/other.jpg", "Dune"))
    }

    @Test
    fun missingCoverStillMatchesByTitle() {
        val flight = CoverFlight("player:abs:7", null, "Hyperion", CoverFlightRole.Source(visible = false))
        assertTrue(flight.matches(null, "Hyperion"))
        assertFalse(flight.matches(null, "Endymion"))
    }
}

package com.enve.hearth.clubs

import org.junit.Assert.assertEquals
import org.junit.Test

class LibrarySharePassageTest {
    @Test
    fun composesOnlyTheExcerptAndTheExplicitClubComment() {
        assertEquals("“Three winters”", passageMessage(" Three winters ", "  "))
        assertEquals("“Three winters”\n\nA clue?", passageMessage("Three winters", " A clue? "))
    }
}
